package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.LockedNotes
import com.cairnlabs.core.backup.set.LockedRemove
import com.cairnlabs.core.backup.set.Outbox
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.isUp
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/** How [LockedFetch.look] ended. */
enum class LookEnd {
    /** What the vault left is on Drive, and the lists for the next opening are whole. Of the previews and small files some may be missing: the next look goes on. */
    LOOKED,

    /** The set has no finished place for this phone. The next opening hears of it, and only a sync of the open vault can go on. Nothing was written there. */
    NOT_OURS,

    /** Another phone took this one's place (§26.7). The next opening hears of it. Nothing was written there. */
    REMOVED,

    /** Asked to stop, the vault was opened, or Drive is off or on another account by now. What came stays; the lists are the last whole ones. */
    STOPPED,
}

/**
 * docs/DESIGN_CLOUD_2.md, part B: what the background job does at its Drive set after it sent ([OutboxRun]), **without any key**. In this order:
 *
 * 1. One listing of the set. A phone alone in its set asks for no record after it.
 * 2. This phone's `seen` and `info`, and a snapshot, that the open vault sealed ([LockedNotes], [com.cairnlabs.core.backup.set.LockedSnap]): only once the
 *    change record is up that has to be there before them.
 * 3. The files that the open vault cleared ([LockedRemove], §26.9): it lists the set again, and deletes nothing if another phone wrote a record that
 *    this one has not read, by names and open headers alone. Should any be needed after all, it is still there.
 * 4. The records of the other phones, for the next opening ([LockedLists]).
 * 5. The previews this phone lacks, and every small file that is new since the last look; those that are wanted ([com.cairnlabs.core.backup.set.Wanted]) first.
 * 6. The large files that are wanted ([LockedQueue]).
 *
 * It opens nothing it reads, and never changes `lists/` while the vault is open. One at a time, on this phone's turn at Drive ([DriveTurn]).
 *
 * @param holds whether the vault has a piece, by its name on Drive.
 * @param stop asked before every request.
 * @param mayStill whether the vault is still locked, and Drive still on, for the same account. Asked with [stop], and right before the lists are changed.
 * @param hasRoom whether the phone has room for more previews and files.
 */
class LockedFetch(
    private val store: SyncStore,
    private val lists: LockedLists,
    private val bundles: BackupSetStore,
    private val holds: (String) -> Boolean,
    private val stop: () -> Boolean,
    private val mayStill: () -> Boolean,
    private val now: () -> Long,
    private val smallUpTo: Long = SetSync.SMALL_FILE_BYTES,
    private val hasRoom: () -> Boolean = { true },
    private val outbox: () -> Outbox? = bundles::readOutbox,
    private val queue: LockedQueue? = null,
) {
    private class Stopped : Exception()

    private fun goOn() {
        if (stop() || !mayStill()) throw Stopped()
    }

    /** The set as it was right after [at], but for what this very job did there since. [own]: the records it wrote itself, which need no download. */
    private class Seen(var at: Long, var names: MutableMap<String, Long>, val own: HashMap<String, ByteArray> = HashMap())

    /** Throws as [store] does. [notes]: of the set of [store], on [account]. */
    fun look(notes: LockedNotes, account: String): LookEnd = try {
        lookOnce(notes, account)
    } catch (e: Stopped) {
        LookEnd.STOPPED
    }

    private fun lookOnce(notes: LockedNotes, account: String): LookEnd {
        val me = notes.deviceId
        // Before it is asked whether Drive is still on: whatever is forgotten from here on is not made again.
        val since = lists.moment()
        val files = queue?.moment() ?: 0L
        goOn()
        val seen = Seen(now(), HashMap()).also { it.names = store.list().toMutableMap() }
        val ours = SyncNames.KEYS in seen.names && SyncNames.info(me) in seen.names && SyncNames.snap(me) in seen.names
        val removed = SyncNames.revoked(me) in seen.names
        // §26.11: with a `head` there an older app may be reading the set, and new ones stop writing. The open vault tells which it is.
        val remove = if (ours && !removed && SyncNames.HEAD !in seen.names) {
            sendNotes(notes, seen)
            sendSnap(notes, seen)
            removeCleared(notes, seen)
        } else {
            null
        }

        val listed = seen.names.map { (name, size) -> store.mark(name).let { LockedLists.Entry(name, size, store.fingerprint(name), it?.id.orEmpty(), it?.modified.orEmpty()) } }
        val fetch = lists.begin(notes.setId, account, me, seen.at, listed, since)
        for (name in fetch.missing) {
            fetch.put(name, seen.own[name] ?: run {
                goOn()
                if (name == SyncNames.HEAD) store.readRange(name, 0, SetSync.HEAD_BYTES_READ - 1L) else store.read(name)
            })
        }
        if (!fetch.finish { !stop() && mayStill() }) return LookEnd.STOPPED
        if (!ours || removed) {
            fetch.settled(smallUpTo, emptySet())
            return if (removed) LookEnd.REMOVED else LookEnd.NOT_OURS
        }
        bring(fetch, except = remove?.names.orEmpty().toSet(), notes.setId, account)
        queue?.run(store, notes.setId, account, seen.names, holds, smallUpTo, files, ::goOn)
        return LookEnd.LOOKED
    }

    // ---- What the open vault sealed --------------------------------------------------------------

    /** `seen` first, as a sync writes them. Another phone may take it for leave to delete files, so the record that may keep one is up before it. */
    private fun sendNotes(notes: LockedNotes, seen: Seen) {
        if (!notes.waits || !isUp(notes.after, outbox())) return
        val me = notes.deviceId
        var left = notes
        if (notes.seen != null && !notes.seenSent) {
            if (!write(SyncNames.seen(me), notes.seen, me, seen)) return
            left = bundles.changeNotes(left) { it.with(seenSent = true) }
        }
        if (notes.info != null && !notes.infoSent && write(SyncNames.info(me), notes.info, me, seen)) bundles.changeNotes(left) { it.with(infoSent = true) }
    }

    /** False, and nothing is written, once another phone took this one's place: asked before every upload, as [OutboxRun] does. */
    private fun write(name: String, bytes: ByteArray, me: com.cairnlabs.core.format.ObjectId, seen: Seen): Boolean {
        goOn()
        if (store.isThere(SyncNames.revoked(me))) return false
        // The vault may have been opened during that request.
        goOn()
        store.write(name, bytes)
        seen.names[name] = bytes.size.toLong()
        seen.own[name] = bytes
        return true
    }

    /**
     * The snapshot, never over a younger one; then the change records it covers go (§26.1), but not the newest, which shows that its number is used, nor
     * one that the index does not count yet.
     */
    private fun sendSnap(notes: LockedNotes, seen: Seen) {
        val snap = bundles.readSnap() ?: return
        val me = notes.deviceId
        if (snap.setId != notes.setId || snap.deviceId != me || !snap.tag.contentEquals(notes.tag) || !isUp(snap.after, outbox())) return
        goOn()
        val there = DeviceRecordV1.snapshotNOf(store.readRange(SyncNames.snap(me), 0, DeviceRecordV1.HEADER_BYTES - 1L), me) ?: -1L
        if (there < snap.n && !write(SyncNames.snap(me), snap.record, me, seen)) return
        if (there <= snap.n) for (name in seen.names.keys.toList()) {
            val log = SyncNames.parse(name) as? SyncNames.Log ?: continue
            if (log.device != me || log.n >= snap.n || log.n >= snap.committedN) continue
            goOn()
            store.delete(name)
            seen.names -= name
        }
        bundles.dropSnap()
    }

    // ---- What may leave Drive ----------------------------------------------------------------------

    /** What the list names, whether it could go or not; null: there is none for this set. */
    private fun removeCleared(notes: LockedNotes, seen: Seen): LockedRemove? {
        val list = bundles.readRemove()?.takeIf { it.setId == notes.setId && it.deviceId == notes.deviceId && it.tag.contentEquals(notes.tag) } ?: return null
        if (list.names.none { it in seen.names } || !isUp(list.after, outbox())) return list
        goOn()
        val at = now()
        val afresh = store.list().toMutableMap()
        seen.at = at
        seen.names = afresh
        // What another phone wrote in the moment before counts as young too.
        seen.own.clear()
        if (!nothingNew(list, afresh)) return list
        for (name in list.names) if (name in afresh) {
            goOn()
            store.delete(name)
            afresh -= name
        }
        return list
    }

    /**
     * As a sync asks before it removes ([com.cairnlabs.core.sync.SetSync.push], §26.9): [names], just listed, have no record or snapshot of another phone that
     * this one had not read when it made the [list], and no phone that it did not know. What cannot be told counts as new.
     */
    private fun nothingNew(list: LockedRemove, names: Map<String, Long>): Boolean {
        val me = list.deviceId
        if (SyncNames.revoked(me) in names || SyncNames.HEAD in names || SyncNames.KEYS !in names) return false
        val phones = list.phones.associateBy { it.id }
        for (name in names.keys) {
            val device = SyncNames.deviceFolder(name)?.takeIf { it != me } ?: continue
            val phone = phones[device] ?: return false
            if (!phone.inSet && phone.upTo == null) return false
            val log = SyncNames.parse(name) as? SyncNames.Log ?: continue
            if (log.n > phone.read && log.n <= (phone.upTo ?: Long.MAX_VALUE)) return false
        }
        for (phone in list.phones) {
            if (!phone.inSet) continue
            if (SyncNames.snap(phone.id) !in names) return false
            goOn()
            val n = DeviceRecordV1.snapshotNOf(store.readRange(SyncNames.snap(phone.id), 0, DeviceRecordV1.HEADER_BYTES - 1L), phone.id) ?: return false
            if (n > phone.read) return false
        }
        return true
    }

    // ---- Previews and small files --------------------------------------------------------------------

    /** Whatever ends it: what came is there for the next opening, and what did not is still new at the next look. */
    private fun bring(fetch: LockedLists.Fetch, except: Set<String>, setId: com.cairnlabs.core.format.ObjectId, account: String) {
        // Part C: those that are wanted, in their order, before what is only new; and small files that no job would fetch by itself.
        val queued = queue?.wanted(setId, account).orEmpty()
        val first = queued.toHashSet()
        val asked = fetch.named(queued, smallUpTo)
        val wanted = (asked + fetch.pieces(smallUpTo).filter { it.name !in first }).filter { it.name !in except && !holds(it.name) }
        val still = wanted.mapTo(HashSet()) { it.name }
        val came = HashSet<String>()
        var failed = 0
        try {
            for (file in wanted) {
                goOn()
                if (!hasRoom()) return
                // What the owner asked for leaves a tenth of the phone free; the rest of a preview or two is not held back by that.
                if (file.name in first && queue?.hasRoomFor(file.size) == false) continue
                val bytes = try {
                    store.read(file.name)
                } catch (e: DestinationException) {
                    // Gone since the listing, most likely, and the others may well be there. But not on and on.
                    if (e.problem != Problem.FAILED || ++failed >= GIVES_UP_AFTER) throw e
                    continue
                }
                failed = 0
                if (fetch.putPiece(file.name, bytes)) {
                    still -= file.name
                    if (file.name in first) came += file.name
                    // Each time the whole list is written: not for every preview.
                    if (came.size >= SAID_AT_ONCE) {
                        queue?.came(setId, account, came)
                        came.clear()
                    }
                }
            }
        } finally {
            queue?.came(setId, account, came)
            fetch.settled(smallUpTo, still)
        }
    }

    private companion object {
        /** So many files in a row that Drive does not give: it is not the files. */
        const val GIVES_UP_AFTER = 3

        /** So many that came are taken off what is wanted in one go. Stopped before that, they are found here the next time. */
        const val SAID_AT_ONCE = 200
    }
}

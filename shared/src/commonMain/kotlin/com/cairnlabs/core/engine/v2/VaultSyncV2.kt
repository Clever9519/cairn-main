package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.sync.HeadToWrite
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/** What one [syncWithSet] did, for the screens (P34.6, P34.7). */
sealed interface VaultSyncOutcome {
    /** The area has no set to sync with, or is a decoy: nothing moved. */
    object NotAttached : VaultSyncOutcome

    /** Another phone stopped this one (§26.7). Sync is off for this area; nothing was deleted. */
    class Revoked(val proven: Boolean) : VaultSyncOutcome

    class Synced(
        val received: Int,
        /** Another phone's changes were merged, so the screens must read the index again. */
        val changed: Boolean,
        val uploaded: Int,
        val removed: Int,
        val devices: List<DeviceView>,
        /** Deletes from another phone held for the owner (the mass-delete guard, §26.8). */
        val heldDeletes: Int,
        /** An older app wrote the set's head (§26.11): this phone uploads nothing until it is updated or removed. */
        val oldAppSeen: Boolean,
    ) : VaultSyncOutcome
}

/** This area's place in a Drive set; null when it is in none, or another phone revoked it ([SyncState.takenOver]). */
val UnlockedVaultV2.activeSync: SyncState? get() = manifest.sync?.takeIf { !it.takenOver }

/** §26.7: another phone took over and the owner has not read so yet. */
val UnlockedVaultV2.takenOverUnread: Boolean get() = manifest.sync?.takenOverUnread == true

/** The owner read that another phone took over. */
fun UnlockedVaultV2.markTakenOverRead(): Unit = change {
    val s = manifest.sync ?: return@change
    if (s.takenOverUnread) commitIndex(manifest.copy(generation = manifest.generation + 1, sync = s.asTakenOver(read = true)), recordSync = false)
}

/**
 * P34.6: makes an area that backs up to Drive a device of the set [setId]
 * (§26.11, §26.12's first step), from its v1 set if it had one. Refused for
 * a decoy ([mayUseDriveSync]). Does nothing if already attached.
 *
 * P35.10: only the index is written here, so a run that stops keeps the one
 * `device_id`; the first [syncWithSet] after it writes this phone's `info`
 * and `snap`. A phone another one revoked joins again as a new device and
 * keeps what it knew (which photos are held as their Drive copy).
 */
fun UnlockedVaultV2.attachToSet(store: SyncStore, setId: ObjectId, now: () -> Long): Unit = change {
    check(mayUseDriveSync) { "this area does not sync" }
    if (activeSync != null) return@change
    val fresh = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random).newDevice(setId)
    val before = manifest.sync
    val state = if (before == null) fresh else fresh.copy(clock = maxOf(fresh.clock, before.clock), meta = before.meta, contentAbsent = before.contentAbsent)
    commitIndex(manifest.copy(generation = manifest.generation + 1, sync = state), recordSync = false)
}

/**
 * P34.6, §26.6: one sync of this unlocked area with its set: pull, one
 * commit of what merged, push, one commit of this phone's new place. The keys
 * never leave the vault. Items another phone deleted lose their files here too.
 *
 * P35.10: **the change lock is never held while Drive is read or written**, so
 * the app works as usual during a sync. The set is read and its pieces are
 * downloaded first; then, under the lock, the same reads are merged with the
 * index as it is by then and committed; then this phone's side goes up, and
 * only what went up leaves `pending`. One sync runs at a time (the caller's).
 * A lock ends it at its next read or commit; nothing half done is committed.
 */
fun UnlockedVaultV2.syncWithSet(store: SyncStore, device: SyncDevice, now: () -> Long): VaultSyncOutcome {
    if (!mayUseDriveSync || activeSync == null) return VaultSyncOutcome.NotAttached
    val reads = ReadOnce(store, ::ensureUnlocked)
    val sync = SetSync(reads, syncKeys(), VaultPieces(fsForSync, paths), now, random)

    // 1. Everything the network is needed for. Its merge is thrown away: the index may change before step 2.
    val received = when (val first = sync.pull(manifest, manifest.itemsAsFound())) {
        is PullResult.Revoked -> {
            // Stop writing; keep everything on this phone (§26.7).
            change {
                activeSync?.let { commitIndex(manifest.copy(generation = manifest.generation + 1, sync = it.asTakenOver(read = false)), recordSync = false) }
            }
            return VaultSyncOutcome.Revoked(first.proven)
        }
        is PullResult.Merged -> first.received
    }

    // 2. The same reads, merged with the index as it is now.
    var changed = false
    val r = change {
        val state = activeSync ?: return@change null
        val r = sync.pull(manifest, manifest.itemsAsFound()) as? PullResult.Merged ?: return@change null
        changed = r.state.seen != state.seen
        val before = manifest.items
        val copies = copiesFoundAsItems(manifest, r) { fsForSync.exists(paths.blob(it)) }
        val copiesBefore = state.meta.items.mapNotNull { m -> m.driveCopy?.let { m.id to it.id } }.toMap()
        // P35.28: with the merge, so a head is due from this commit on, whatever stops the push.
        val merged = r.state.copy(clock = sync.clockForHead(r.state, merged = changed || copies.isNotEmpty()))
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                items = if (copies.isEmpty()) r.shared.items else r.shared.items.filter { it.id !in copies },
                albums = r.shared.albums,
                areaSettings = r.shared.settings,
                sync = if (copies.isEmpty()) merged else merged.copy(meta = merged.meta.copy(items = merged.meta.items.filter { it.id !in copies })),
            ),
            recordSync = false,
        )
        destroyGone(before, copiesBefore)
        r
    } ?: return VaultSyncOutcome.NotAttached
    reads.forget()

    // 3. This phone's side, from one snapshot of the index. A head is made only when nothing is mid-fold (§24.9).
    val sent = manifest
    val state = sent.sync ?: return VaultSyncOutcome.NotAttached
    val pushed = sync.push(sent, device, head = if (sent.items.any { it.pendingFold != null }) null else ({
        // P35.28: the clock of the index the head shows, already committed ([SetSync.headStands]).
        val generation = state.clock
        HeadToWrite(
            BackupSetV1.writeHead(
                // An older app reads only the head, so it names what is on Drive: the copy, where a photo has one (§26.10).
                sent.withCopies(sent.driveCopies()),
                area, keys.indexKey, keys.backupInfoKey, vaultId,
                state.setId.toByteArray(), generation, now(), random,
            ),
            generation,
        )
    }))

    // 4. This phone's new place; what changed during the push stays waiting for the next one.
    change {
        val current = activeSync ?: return@change
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = afterPush(current, state, pushed.state)), recordSync = false)
    }
    return VaultSyncOutcome.Synced(
        received = received,
        changed = changed,
        uploaded = pushed.uploaded,
        removed = pushed.removed,
        devices = r.devices,
        heldDeletes = r.held?.ops?.size ?: 0,
        oldAppSeen = r.oldAppHead != null,
    )
}

/**
 * The state after a push made from [sent] ended as [pushed], when commits may have moved it on to [current]
 * meanwhile. Those only append to `pending` and `removals` (LocalRecord), so what is past [sent]'s part is new.
 */
internal fun afterPush(current: SyncState, sent: SyncState, pushed: SyncState): SyncState {
    val ops = pushed.pending?.ops.orEmpty() + current.pending?.ops.orEmpty().drop(sent.pending?.ops?.size ?: 0)
    return current.copy(
        nextN = pushed.nextN,
        pending = SyncChange(ops).takeIf { ops.isNotEmpty() },
        removals = pushed.removals + current.removals.drop(sent.removals.size),
    )
}

/**
 * [store], answering a second pull from what the first one read, so that one needs no network: records and the
 * listing, never a piece's bytes (they are on the phone by then). A failed read fails the same way again. [forget]
 * ends that: the push lists and reads afresh. Every call first asks [check], which throws once the vault is locked:
 * no downloaded byte is written after a lock, and no new file starts up. One already going up is let finish, since
 * stopping a long video would send it again from zero.
 */
private class ReadOnce(private val store: SyncStore, private val check: () -> Unit) : SyncStore by store {
    private var listing: Map<String, Long>? = null
    private val records = HashMap<String, Result<ByteArray>>()
    private var head: Result<ByteArray>? = null
    private var keep = true

    fun forget() {
        keep = false
        listing = null
        records.clear()
        head = null
    }

    override fun list(): Map<String, Long> {
        check()
        return listing ?: store.list().also { if (keep) listing = it }
    }

    override fun read(name: String): ByteArray {
        check()
        if (!keep) return store.read(name)
        return records.getOrPut(name) { runCatching { store.read(name) } }.getOrThrow().also { check() }
    }

    override fun write(name: String, bytes: ByteArray) { check(); store.write(name, bytes) }
    override fun upload(name: String, source: RandomAccessSource) { check(); store.upload(name, source) }
    override fun delete(name: String) { check(); store.delete(name) }

    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
        check()
        // Asked again once the bytes are here: a lock meanwhile must keep them from being written to the vault.
        if (!keep || name != SyncNames.HEAD) return store.readRange(name, from, toInclusive).also { check() }
        return (head ?: runCatching { store.readRange(name, from, toInclusive) }.also { head = it }).getOrThrow()
    }
}

/**
 * The files of the items of [before] that the commit just made left out, and their Drive copies ([copiesBefore]). After
 * the commit, so a crash leaves an orphan for the sweep, never a hole; and not a file a kept photo opens from.
 */
private fun UnlockedVaultV2.destroyGone(before: List<ItemV2>, copiesBefore: Map<ObjectId, ObjectId>) {
    val kept = manifest.items.mapTo(HashSet()) { it.id }
    val gone = before.filter { it.id !in kept }
    if (gone.isEmpty()) return
    val used = blobsInUse()
    for (item in gone) {
        for (id in listOfNotNull(item.id, copiesBefore[item.id])) {
            if (paths.blob(id) !in used) runCatching { destroy(paths.blob(id)) }
        }
        runCatching { destroy(paths.thumb(item.thumbId)) }
    }
}

/** P35.17: what [SetSync.pull] takes as found: only before the first merge with the set. */
private fun ManifestV2.itemsAsFound(): Set<ObjectId> {
    val state = sync?.takeIf { it.seen.isEmpty() } ?: return emptySet()
    return items.filter { it.isAsFound(state) }.mapTo(HashSet()) { it.id }
}

/** An item as a repair makes it of a loose file, that nobody has touched since: what it is and how big, and nothing else. */
private fun ItemV2.isAsFound(state: SyncState): Boolean {
    val m = state.meta.item(id)
    return createdAt == 0L && originalName.isEmpty() && caption.isEmpty() && title.isEmpty() && preview.isEmpty() && !favourite &&
        albumIds.isEmpty() && linkedIds.isEmpty() && marksMs.isEmpty() && deletedAt == 0L && deleteAfter == 0L && noteKind == 0L &&
        journalDay == 0 && source == 0L && pendingFold == null &&
        (m == null || (m.clocks.isEmpty() && m.albumClocks.isEmpty() && m.driveCopy == null && m.supersedes == null))
}

/**
 * P35.16, §26.10: a repair that lost the index also finds the Drive copies of photos as files of their own. Sent as
 * items they would be a second picture of each photo on every phone. The ids of those [before] held that the merge [r]
 * shows to be the copy of a photo that is live: they leave the index, and the photo opens from the file, which stays.
 * Anything less sure keeps the item: the photo is gone, in Recently deleted or has a delete waiting; the set itself
 * or anything here uses the id as an item; the sizes differ; the file is not here.
 */
private fun copiesFoundAsItems(before: ManifestV2, r: PullResult.Merged, isHere: (ObjectId) -> Boolean): Set<ObjectId> {
    val state = before.sync?.takeIf { it.seen.isEmpty() } ?: return emptySet()
    val found = before.items.filter { it.id !in r.namedByOthers && it.mediaType == ItemV2.MEDIA_PHOTO && it.isAsFound(state) }.associateBy { it.id }
    if (found.isEmpty()) return emptySet()
    val live = r.shared.items.associateBy { it.id }
    val waiting = r.state.heldDeletes?.ops.orEmpty().mapNotNullTo(HashSet()) { it.targetItem }
    val used = r.shared.items.flatMapTo(HashSet()) { it.linkedIds }
    r.shared.albums.mapNotNullTo(used) { it.coverItemId }
    return r.shared.meta.items.mapNotNullTo(HashSet()) { m ->
        val copy = m.driveCopy ?: return@mapNotNullTo null
        val item = found[copy.id] ?: return@mapNotNullTo null
        val photo = live[m.id] ?: return@mapNotNullTo null
        copy.id.takeIf {
            photo.id != item.id && photo.mediaType == ItemV2.MEDIA_PHOTO && photo.deletedAt == 0L && photo.pendingFold == null &&
                photo.id !in waiting && item.id !in used && item.plaintextSize == copy.plaintextSize && isHere(it)
        }
    }
}

private fun UnlockedVaultV2.syncKeys() = SyncKeys(keys.syncKey, keys.backupInfoKey, vaultId, area)

/**
 * §26.8, P34.7: the owner's answer to deletes another phone made that the
 * mass-delete guard held back. [keep] true puts the items back for every
 * phone (sent at the next sync); false lets the deletes through here, and
 * the files of items now gone are destroyed after the commit.
 */
fun UnlockedVaultV2.decideHeldDeletes(keep: Boolean, nowMs: Long): Unit = change {
    if (!mayUseDriveSync) return@change
    val s = manifest.sync ?: return@change
    if (s.heldDeletes == null) return@change
    val before = manifest.items
    val copiesBefore = s.meta.items.mapNotNull { m -> m.driveCopy?.let { m.id to it.id } }.toMap()
    val next = if (keep) LocalRecord.keepHeld(manifest, nowMs) else LocalRecord.applyHeld(manifest, nowMs)
    commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
    if (!keep) destroyGone(before, copiesBefore)
}

/**
 * §26.7, P34.7: "Remove" on the Devices page. [target] stops writing to the
 * set at its next sync; what it wrote up to [afterN] (what this phone has
 * merged of it) still counts. Its phone keeps everything it holds.
 */
fun UnlockedVaultV2.removeSyncDevice(store: SyncStore, target: ObjectId, afterN: Long, now: () -> Long) {
    if (!mayUseDriveSync) return
    val s = activeSync ?: return
    // Drive first, without the change lock (P35.10); then this phone's mark.
    val next = SetSync(store, syncKeys(), VaultPieces(fsForSync, paths), now, random).revoke(s, target, afterN, REVOKE_REMOVED)
    change {
        val current = activeSync ?: return@change
        val sync = current.copy(revoked = next.revoked, clock = maxOf(current.clock, next.clock))
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = sync), recordSync = false)
    }
}

/** `SyncRevoke.reason` for a phone removed on the Devices page (§26.7). */
private const val REVOKE_REMOVED = 2

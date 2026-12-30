package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.PhoneRoom
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.FilesByName
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.cloudItemsAway
import com.cairnlabs.core.engine.v2.filesToFetch
import com.cairnlabs.core.engine.v2.heldIn
import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.engine.v2.keepViewCopy
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.engine.v2.onlyOnDrive
import com.cairnlabs.core.engine.v2.standsBehindTheOriginal
import com.cairnlabs.core.engine.v2.stillWanted
import com.cairnlabs.core.engine.v2.takeInArrived
import com.cairnlabs.core.engine.v2.takeInPiece
import com.cairnlabs.core.engine.v2.takeOffWhatIsHere
import com.cairnlabs.core.engine.v2.unsentItems
import com.cairnlabs.core.engine.v2.viewFromCache
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/** What the queue does now, for its page. No wording. */
sealed interface DownloadState {
    /** Nothing is wanted. */
    data object None : DownloadState

    /** [done] of [total] files since this began, previews among them, and [bytes] of [totalBytes]. */
    data class Running(val done: Int, val total: Int, val bytes: Long, val totalBytes: Long) : DownloadState

    /** "Use mobile data" is off and there is no Wi-Fi. */
    data object WaitsForWifi : DownloadState

    /** No connection, or Drive does not answer: it tries again by itself. */
    data object WaitsForInternet : DownloadState
    data class WaitsForSignIn(val account: String) : DownloadState

    /** The next file would leave less than a tenth of the phone free. Bytes: [needed] is what the rest of the queue takes and that tenth. */
    data class NoSpace(val needed: Long, val free: Long) : DownloadState

    /** All that was wanted since the unlock is here. */
    data object Done : DownloadState
}

/** What is still to come ([DownloadQueue.toCome]). [previews] and [files] of [bytes] together. */
data class DownloadsToCome(val previews: Int, val files: Int, val bytes: Long)

/** What [DownloadQueue.everything] would bring: every item that only Drive has, on the account that is on. */
data class DownloadsAhead(val items: Int, val bytes: Long, val fits: Boolean)

/**
 * What came of the last [DownloadQueue.these]. No wording.
 *
 * @property coming how many of the chosen items come to this phone, those that were on their way before among them.
 * @property here how many were on this phone all the time.
 * @property notPossible the others, each with the reason: in another account's backup, only in a folder, in no backup that this phone knows of. [DownloadQueue] cannot bring them.
 * @property noSpace they do not fit beside what is wanted already: nothing was added, and nothing asked for. [coming] is 0 then.
 * @property failed this phone's own storage did not answer, or did not take the wish: nothing was added, and asking again may help. The rest is 0 then.
 */
data class ChosenDownloads(
    val coming: Int,
    val here: Int,
    val notPossible: List<CloudFailed>,
    val noSpace: DownloadState.NoSpace? = null,
    val failed: Boolean = false,
)

/**
 * docs/DESIGN_CLOUD_2.md, part C: the one queue of files that come from the owner's backup on Google Drive to stay on this phone, after a restore, "Download
 * everything", or for notes that are read without asking. What is wanted, and in which order, is in `backupset/wanted` ([com.cairnlabs.core.backup.set.Wanted]), so it
 * goes on after a stop; while the vault is open this class works on it, after the app was closed a job without keys does ([LockedQueue]).
 *
 * Previews and small files go straight into the vault. A large one goes to `vault/arriving/` first, goes on there where it was cut off, is compared with Drive's SHA-256, and is
 * moved into the vault once it opened whole ([takeInArrived]). It never leaves less than a tenth of the phone free ([PhoneRoom]), and with "Use mobile data" off it
 * goes on Wi-Fi only. As [CloudOpen] it only reads, so it takes neither the phone's turn at Drive nor the sync's.
 *
 * One per open vault, from [of]; null where there is nothing of this: the switch is off, or the area is a decoy. Public calls on the main thread, the work on
 * [worker], results on [main]; [worker] is one of its own, since a round can take hours. [later] runs a task on [main] after so many ms.
 * [changed]: the vault has files or previews that it did not have, so the screens read it again.
 */
class DownloadQueue private constructor(
    private val vault: UnlockedVaultV2,
    private val sync: DeviceSync,
    private val bundles: BackupSetStore,
    private val arriving: ArrivingFiles,
    private val states: AutoBackupStateStore,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val changed: () -> Unit,
    private val smallFiles: Long,
) {
    private var shown by mutableStateOf<DownloadState>(DownloadState.None)
    private var shownToCome by mutableStateOf<DownloadsToCome?>(null)
    private var shownAhead by mutableStateOf<DownloadsAhead?>(null)
    private var shownChosen by mutableStateOf<ChosenDownloads?>(null)

    /** [DownloadState.None] once the vault locked. */
    val state: DownloadState get() = if (vault.isLocked) DownloadState.None else shown

    /** Null: not known yet. */
    val toCome: DownloadsToCome? get() = shownToCome.takeIf { !vault.isLocked }

    /** For "Download everything". Null: not known yet. */
    val ahead: DownloadsAhead? get() = shownAhead.takeIf { !vault.isLocked }

    /** What came of the last [these]; null before the first, while it is being looked at, and after [stop] or [everything]. */
    val chosen: ChosenDownloads? get() = shownChosen.takeIf { !vault.isLocked }

    /** Main thread only: a round is on, and another one is due after it. */
    private var working = false
    private var again = false
    private var tries = 0

    /** Grows when what is wanted is changed by the owner: the round that is on begins anew. */
    @kotlin.concurrent.Volatile
    private var wish = 0L

    /** The app opened the vault, and its lists are merged. [notesAway]: notes that are only in the backup ([Opening.notesAway]); they come first. */
    fun opened(notesAway: Set<String> = emptySet()) = change { account ->
        val setId = vault.activeSync?.setId ?: return@change
        val known = vault.manifest.heldIn(setId, account).values.mapTo(HashSet()) { com.cairnlabs.core.sync.SyncNames.blob(it.copy?.id ?: it.id) }
        val notes = notesAway.filter { it in known }
        if (notes.isNotEmpty()) bundles.changeWanted(setId, account) { all -> notes + (all - notes.toSet()) }
    }

    /**
     * "Download everything": all that only the backup on the account that is on now has, in place of what was wanted before. [alsoDeleted]: what is in Recently deleted too, before
     * the owner lets go of the backup.
     */
    fun everything(alsoDeleted: Boolean = false) {
        wish++
        shownChosen = null
        change { account ->
            val index = vault.manifest
            // Its own set; else one that this phone was in before, on the same account.
            val sets = listOfNotNull(vault.activeSync?.setId) + index.backupOnly.filter { it.kind == BackupHold.DRIVE && it.place.equals(account, ignoreCase = true) }.map { it.setId }
            val setId = sets.firstOrNull { index.heldIn(it, account).isNotEmpty() } ?: return@change
            val names = index.filesToFetch(setId, account, alsoDeleted, lacks = vault.stillWanted()) { true }
            bundles.changeWanted(setId, account) { names }
        }
    }

    /**
     * docs/PLAN_CLOUD_3.md, job 4: the chosen [items] come to this phone and stay, behind what is wanted already. [chosen] says what comes of it: an item that cannot be brought
     * is named there with its reason, never passed over. The room is asked for first, for these and for what is wanted already: without it nothing is added.
     */
    fun these(items: List<ItemV2>) {
        if (vault.isLocked || items.isEmpty()) return
        // The round that is on ends, or this would wait behind all of it: the worker does one thing at a time.
        val mine = ++wish
        shownChosen = null
        worker {
            // Something else was asked for meanwhile ([stop] above all), and that is what counts.
            val answer = runCatching { if (vault.isLocked || mine != wish) null else add(items.distinctBy { it.id }) { mine == wish } }
                .getOrElse { ChosenDownloads(0, 0, emptyList(), failed = true) }
            main {
                if (answer != null && mine == wish && !vault.isLocked) shownChosen = answer
                go()
            }
        }
    }

    /** On the worker, for [these]: null when the vault's backup is not this phone's any more, or [still] says that the owner wants something else. */
    private fun add(items: List<ItemV2>, still: () -> Boolean): ChosenDownloads? {
        if (sync.refuses(vault)) return null
        val index = vault.manifest
        val known = index.items.mapTo(HashSet()) { it.id }
        // One listing for what is on the list; only what is not is asked for by its name.
        val listed = vault.cloudItemsAway()
        val (away, here) = items.partition { it.id in listed || it.id !in known || !vault.hasContainer(it.id) }
        val account = account()
        val setId = account?.let { setFor(index, it, away) }
        val held = if (setId == null) emptyMap() else index.heldIn(setId, account)
        // Nor a smaller copy of an older set, where the current one has the original.
        val (coming, others) = away.partition { item -> item.id in known && held[item.id]?.let { !vault.standsBehindTheOriginal(item.id, it.copy, account, index) } == true }
        val notPossible = if (others.isEmpty()) emptyList() else whyNot(index, account, known).let { why -> others.map { CloudFailed(CloudItem.of(it), why(it.id)) } }
        if (coming.isEmpty() || setId == null) return ChosenDownloads(0, here.size, notPossible)

        val wanted = bundles.readWanted()?.takeIf { it.isOf(setId, account) }?.names.orEmpty()
        val names = coming.map { fileOf(held.getValue(it.id)) }
        val total = vault.fsForSync.totalSpace()
        // What the cache has of these needs no new room, and must not go to make some.
        val all = (wanted + names).toHashSet()
        val needed = bytesLeft(index, held.values, all - vault.viewCopies.cache?.names().orEmpty())
        vault.viewCopies.cache?.giveWay(needed + PhoneRoom.staysFree(total), except = all) { !vault.isLocked }
        val free = vault.fsForSync.usableSpace()
        if (needed > 0 && !PhoneRoom.fits(free, total, needed)) return ChosenDownloads(0, here.size, notPossible, DownloadState.NoSpace(needed + PhoneRoom.staysFree(total), free))
        if (!still()) return null
        // False: the backup was turned off this moment.
        if (!bundles.changeWanted(setId, account) { all -> (all + names).distinct() }) return ChosenDownloads(0, here.size, away.map { CloudFailed(CloudItem.of(it), CloudReason.DriveOff) })
        return ChosenDownloads(coming.size, here.size, notPossible)
    }

    private fun fileOf(held: HeldItem) = SyncNames.blob(held.copy?.id ?: held.id)

    /**
     * The set that [items] come from: what is wanted is one list, of one set. While something is still wanted that is its set, so nothing of it is thrown away for these; else the
     * one that this phone is in, or one that it was in before on the same account.
     */
    private fun setFor(index: ManifestV2, account: String, items: List<ItemV2>): ObjectId? {
        bundles.readWanted()?.takeIf { it.isOf(it.setId, account) && it.names.isNotEmpty() }?.let { return it.setId }
        val ids = items.mapTo(HashSet()) { it.id }
        val holds = index.backupOnly.filter { it.kind == BackupHold.DRIVE && it.place.equals(account, ignoreCase = true) }
        return (listOfNotNull(vault.activeSync?.setId) + holds.map { it.setId }).firstOrNull { set -> holds.any { h -> h.setId == set && h.items.any { it.id in ids } } }
    }

    /** What those of [held] that are [wanted] still take, without the parts that wait here already. Previews are small, and not in it. */
    private fun bytesLeft(index: ManifestV2, held: Collection<HeldItem>, wanted: Set<String>): Long {
        val sizes = index.items.associate { it.id to it.plaintextSize }
        val parts = arriving.names().toHashSet()
        return held.associateBy(::fileOf).filterKeys { it in wanted }.entries.sumOf { (name, h) ->
            val whole = ContainerV2.containerSize(ItemKind.BLOB, h.copy?.plaintextSize ?: sizes[h.id] ?: 0L)
            if (name in parts) (whole - arriving.size(name)).coerceAtLeast(0L) else whole
        }
    }

    /**
     * Why this queue cannot bring an item that is not here: by the list and the state alone, nothing is asked. The reasons are those of opening one ([CloudOpen]), and of several
     * the first in its order. [known]: what is in the vault at all.
     */
    private fun whyNot(index: ManifestV2, account: String?, known: Set<ObjectId>): (ObjectId) -> CloudReason {
        val state = states.read()
        val driveIsOn = state.drive?.deleting == false
        val places = HashMap<ObjectId, ArrayList<BackupHold>>()
        for (hold in index.backupOnly) for (item in hold.items) places.getOrPut(item.id) { ArrayList(1) } += hold
        val unsent = vault.activeSync?.unsentItems()
        return { id ->
            val holds = places[id].orEmpty()
            val onDrive = holds.filter { it.kind == BackupHold.DRIVE }
            when {
                id !in known -> CloudReason.Nowhere
                onDrive.isNotEmpty() -> when {
                    index.sync?.takenOver == true -> CloudReason.RemovedFromBackup
                    !driveIsOn -> CloudReason.DriveOff
                    account == null -> CloudReason.SignIn(onDrive.first().place)
                    // On this account, but in another set than the one whose files are still wanted.
                    onDrive.any { it.place.equals(account, ignoreCase = true) } -> CloudReason.OtherAccount(null)
                    else -> CloudReason.OtherAccount(onDrive.first().place)
                }
                holds.any { it.kind == BackupHold.FOLDER } -> CloudReason.FolderNotReachable(state.folder?.takeIf { f -> holds.any { it.place == f.treeUri } }?.label)
                holds.isNotEmpty() -> CloudReason.OtherAccount(null)
                // Another phone told of it, and sends it.
                unsent != null && id !in unsent -> CloudReason.NotHereYet
                else -> CloudReason.Nowhere
            }
        }
    }

    /** Empties the queue. What is here stays; a file that was only half here goes. The notes that only the backup has come again with the next opening. */
    fun stop() {
        wish++
        shownChosen = null
        change { bundles.dropWanted() }
    }

    /** The network is back, "Use mobile data" was turned on, the owner signed in or made room, or a sync ended: it goes on, if it waits. */
    fun wake() {
        if (!vault.isLocked) go()
    }

    /** On the worker; then a round. Nothing while Drive backup is off. */
    private fun change(what: (account: String) -> Unit) {
        if (vault.isLocked) return
        worker {
            runCatching { account()?.let(what) }
            main { go() }
        }
    }

    private fun account(): String? = if (vault.isLocked || sync.refuses(vault)) null else states.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() }?.account

    private fun go() {
        if (vault.isLocked) return
        if (working) {
            again = true
            return
        }
        working = true
        again = false
        worker {
            val round = Round(wish)
            val end = round.run()
            main {
                working = false
                if (vault.isLocked) return@main
                if (round.brought) tries = 0
                end?.takeIf { it != DownloadState.None || shown != DownloadState.Done }?.let { shown = it }
                if (again || end == null) go()
                else if (end == DownloadState.WaitsForInternet) later(syncRetryDelay(tries++)) { if (shown == DownloadState.WaitsForInternet) go() }
                else if (end is DownloadState.NoSpace) roomLook().let { mine -> later(ROOM_AGAIN_MS) { lookForRoom(end, mine) } }
            }
        }
    }

    /** The one look for room that is on, main thread only: a round that ends for want of room starts a new one. */
    private var roomLooks = 0
    private fun roomLook() = ++roomLooks

    /**
     * Main thread, now and then after a round stopped at [end]: the owner may have made room, in Cairn or outside of it, and nobody says so. Only the phone is
     * asked. With more room free than there was then it goes on, and that round tells whether it is enough.
     */
    private fun lookForRoom(end: DownloadState.NoSpace, mine: Int) {
        if (vault.isLocked || mine != roomLooks || shown != end) return
        worker {
            val more = runCatching { !vault.isLocked && vault.fsForSync.usableSpace() > end.free }.getOrDefault(false)
            main { if (!vault.isLocked && mine == roomLooks && shown == end) if (more) go() else later(ROOM_AGAIN_MS) { lookForRoom(end, mine) } }
        }
    }

    /** Thrown to end a round: the vault locked, or the owner wants something else. */
    private class Ended : Exception()

    /** Thrown when a request may not be made now. */
    private class NoNetwork : Exception()

    /** One time through what is wanted, on the worker. */
    private inner class Round(private val mine: Long) {
        var brought = false
            private set
        private var said = 0
        private val byName = FilesByName()

        private fun over() = vault.isLocked || mine != wish
        private fun ask() { if (over()) throw Ended() }
        private fun askNetwork() {
            ask()
            if (!sync.mayConnect()) throw NoNetwork()
        }

        /** Where it ended; null: it has to begin anew. */
        fun run(): DownloadState? = try {
            work()
        } catch (e: Ended) {
            null
        } catch (e: NoNetwork) {
            noNetwork()
        } catch (e: DestinationException) {
            when {
                over() -> null
                e.problem == Problem.SIGNED_OUT -> account()?.let { DownloadState.WaitsForSignIn(it) } ?: DownloadState.None
                !sync.mayConnect() -> noNetwork()
                else -> DownloadState.WaitsForInternet
            }
        } catch (e: Exception) {
            // The vault locked in the middle of it, or this phone's own storage failed. No exception text (rule 2).
            if (over()) null else DownloadState.WaitsForInternet
        }

        private fun noNetwork() = if (sync.isConnected()) DownloadState.WaitsForWifi else DownloadState.WaitsForInternet

        private fun work(): DownloadState {
            val account = account() ?: return DownloadState.None
            // Before Drive's state is asked again below: whatever is let go of from here on is not made again.
            val since = arriving.moment()
            val list = bundles.readWanted()
            if (list != null && !list.isOf(list.setId, account)) {
                // Of another account, or of a vault that is no more.
                bundles.dropWanted()
                return DownloadState.None
            }
            tellAhead(account)
            // What a job brought, first: it needs no network.
            takeIn(list?.names.orEmpty().toHashSet(), list?.setId, account)
            if (list == null) return if (brought) DownloadState.Done else DownloadState.None
            val setId = list.setId
            takeCached(list.names, account)
            val lacks = vault.stillWanted()
            bundles.changeWanted(setId, account) { all -> all.filter(lacks) }
            val names = bundles.readWanted()?.names.orEmpty()
            if (names.isEmpty()) return DownloadState.Done
            askNetwork()
            val store = sync.storeToRead(account, setId.toHex()) { !over() && sync.mayConnect() } ?: return DownloadState.None
            // One listing, a request for a thousand files, and then one request for each preview.
            val onDrive = store.list()
            // What the set does not have cannot come. The list still says where it was, and a tap says why it cannot be had.
            off(setId, account, names.filterTo(HashSet()) { it !in onDrive })
            return fetch(store, setId, account, names.filter { it in onDrive }, onDrive, since)
        }

        /** What was looked at before is here already, sealed: it comes out of the cache ([com.cairnlabs.core.backup.set.OpenedFiles]) as from its page, with nothing asked for. */
        private fun takeCached(names: Collection<String>, account: String) {
            val cached = vault.viewCopies.cache?.names().orEmpty()
            if (cached.isEmpty()) return
            var some = false
            for (name in names) {
                if (name !in cached) continue
                ask()
                val of = byName.file(vault.manifest, name) ?: continue
                val copy = try {
                    vault.viewFromCache(of.item.id, smallerToo = true, ::ask) ?: continue
                } catch (e: Exception) {
                    ask()
                    continue // it cannot be read: from Drive then
                }
                try {
                    // Only the very file that is wanted.
                    if (SyncNames.blob(copy.piece) == name && vault.keepViewCopy(copy, account)) some = true
                } finally {
                    vault.viewCopies.letGo(copy)
                }
            }
            if (some) {
                brought = true
                tellChanged()
            }
        }

        private fun fetch(store: SyncStore, setId: ObjectId, account: String, names: List<String>, onDrive: Map<String, Long>, since: Long): DownloadState {
            val sizes = names.associateWith { onDrive.getValue(it) }
            val totalBytes = sizes.values.sum()
            var bytes = names.sumOf { minOf(sizes.getValue(it), arriving.size(it)) }
            var done = 0
            var failed = 0
            val left = LinkedHashSet(names)
            val came = HashSet<String>()

            fun show() {
                val previews = left.count { it.endsWith(PREVIEW) }
                val now = DownloadState.Running(done, names.size, bytes, totalBytes)
                val toCome = DownloadsToCome(previews, left.size - previews, (totalBytes - bytes).coerceAtLeast(0))
                main { if (!over()) { shown = now; shownToCome = toCome } }
            }

            var arrived = 0L

            /** What came by now is in the vault, off the list and off what is wanted, and the screens hear of it. Large files are opened whole for that. */
            fun settle() {
                if (came.isEmpty()) return
                if (arrived > 0L) takeIn(left + came, setId, account)
                arrived = 0L
                vault.takeOffWhatIsHere()
                off(setId, account, came)
                came.clear()
                tellChanged()
            }
            show()
            try {
                for (name in names) {
                    askNetwork()
                    // Turned off, or to another account: the lines above asked that only once.
                    if (account() != account) throw Ended()
                    val size = sizes.getValue(name)
                    val here = minOf(size, arriving.size(name))
                    val total = vault.fsForSync.totalSpace()
                    vault.viewCopies.cache?.giveWay(size - here + PhoneRoom.staysFree(total), except = left) { !vault.isLocked }
                    val free = vault.fsForSync.usableSpace()
                    if (!PhoneRoom.fits(free, total, size - here)) return DownloadState.NoSpace((totalBytes - bytes).coerceAtLeast(0) + PhoneRoom.staysFree(total), free)
                    val small = name.endsWith(PREVIEW) || size <= smallFiles
                    val before = bytes - here
                    val whole = try {
                        if (small) bring(store, account, name, size) else when (arriving.fetch(store, name, size, since, ::askNetwork) { got -> bytes = before + got; show() }) {
                            Fetched.HERE -> true
                            Fetched.WRONG -> false
                            Fetched.OVER -> throw Ended()
                        }
                    } catch (e: DestinationException) {
                        if (e.problem != Problem.FAILED || ++failed >= GIVES_UP_AFTER) throw e
                        continue
                    }
                    if (!whole) {
                        // Still wanted: another round asks for it again.
                        if (++failed >= GIVES_UP_AFTER) return DownloadState.WaitsForInternet
                        continue
                    }
                    failed = 0
                    done++
                    left -= name
                    brought = true
                    came += name
                    if (small) bytes += size else arrived += size
                    if (came.size >= SAID_AT_ONCE || arrived >= OPENED_AT_ONCE) settle()
                    show()
                }
                settle()
            } finally {
                // Cut off: what is here all the same.
                if (!vault.isLocked) runCatching { settle() }
            }
            tellAhead(account)
            if (left.isEmpty()) {
                main { if (!over()) shownToCome = DownloadsToCome(0, 0, 0) }
                return DownloadState.Done
            }
            return DownloadState.WaitsForInternet
        }

        /** A preview or a small file, whole in one request. False: not what Drive has, or it does not open. */
        private fun bring(store: SyncStore, account: String, name: String, size: Long): Boolean {
            val bytes = store.readRange(name, 0, size - 1)
            ask()
            if (bytes.size.toLong() != size) return false
            val sha = store.fingerprint(name)
            if (sha != null && hexOf(VaultCrypto.streamingSha256().also { it.update(bytes) }.finish()) != sha) return false
            // One that does not open would be the same the next time: it is wanted no more, and a tap says that it is damaged.
            try {
                vault.takeInPiece(name, bytes, account, byName)
            } catch (e: UnsupportedFormatVersionException) {
                // Of a newer app: it is asked for again with the next look at what is only in the backup.
            }
            return true
        }

        /** Moves in what is whole. What does not open is wanted no more. */
        private fun takeIn(wanted: Set<String>, setId: ObjectId?, account: String) {
            val took = vault.takeInArrived(arriving, wanted, account, ask = ::ask) { tellChanged() }
            if (took.items.isNotEmpty()) brought = true
            if (setId != null) off(setId, account, took.bad)
        }

        private fun off(setId: ObjectId, account: String, names: Set<String>) {
            if (names.isEmpty()) return
            val gone = names.toHashSet()
            bundles.changeWanted(setId, account) { all -> all.filter { it !in gone } }
        }

        private fun tellChanged() = main { if (!vault.isLocked) changed() }

        private fun tellAhead(account: String) {
            val only = vault.onlyOnDrive(folder = null, alsoDeleted = false) { it.place.equals(account, ignoreCase = true) }
            val fits = PhoneRoom.fits(vault.fsForSync.usableSpace() + (vault.viewCopies.cache?.used() ?: 0), vault.fsForSync.totalSpace(), only.bytes)
            main { if (!vault.isLocked) shownAhead = DownloadsAhead(only.items, only.bytes, fits) }
        }
    }

    companion object {
        private const val PREVIEW = ".thumb"

        /** So many small ones are taken off the list in one save, which is the whole index. */
        private const val SAID_AT_ONCE = 50

        /** Or once so much of large files waits to be opened. Until then a tap opens one from where it waits ([CloudOpen]). */
        private const val OPENED_AT_ONCE = 64L * 1024 * 1024

        /** How long after one look for room the next one comes. */
        internal const val ROOM_AGAIN_MS = 60_000L

        /** So many files in a row that Drive does not give: it is not the files. */
        private const val GIVES_UP_AFTER = 3

        /** For [vault]; null while the switch [on] is off, and for an area whose backup the phone's is not, a decoy above all. Not on the main thread's time: it may read a file. */
        fun of(
            vault: UnlockedVaultV2,
            sync: DeviceSync,
            bundles: BackupSetStore,
            arriving: ArrivingFiles,
            states: AutoBackupStateStore,
            worker: (() -> Unit) -> Unit,
            main: (() -> Unit) -> Unit,
            later: (Long, () -> Unit) -> Unit = { _, _ -> },
            changed: () -> Unit = {},
            smallFiles: Long = SetSync.SMALL_FILE_BYTES,
            on: Boolean = CLOUD_ITEMS,
        ): DownloadQueue? =
            if (!on || !vault.mayUseDriveSync || sync.refuses(vault)) null else DownloadQueue(vault, sync, bundles, arriving, states, worker, main, later, changed, smallFiles)
    }
}

/**
 * docs/PLAN_CLOUD_3.md, job 5: a photo that is wanted by the name of a smaller copy goes on being wanted once the set has another form of it. [renamed]: the old name to the
 * new one, and the size of the old file. A job brought that one whole, maybe: then it waits to be taken in, is not in [wanted] any more, and does not count by its old name now.
 */
internal fun wantRenamed(bundles: BackupSetStore, arriving: ArrivingFiles?, setId: ObjectId, account: String, wanted: Set<String>, renamed: Map<String, Pair<String, Long>>) {
    val came = renamed.filter { (old, to) -> old !in wanted && runCatching { arriving?.size(old) }.getOrNull() == to.second }.values.map { it.first }
    if (came.isEmpty() && wanted.none { it in renamed }) return
    bundles.changeWanted(setId, account) { all -> (all.map { renamed[it]?.first ?: it } + came).distinct() }
}

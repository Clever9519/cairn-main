package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.v2.ArrivingCopy
import com.cairnlabs.core.engine.v2.BackupParts
import com.cairnlabs.core.engine.v2.FetchedToView
import com.cairnlabs.core.engine.v2.StoreSource
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.ViewCopy
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.fetchToPlay
import com.cairnlabs.core.engine.v2.fetchToView
import com.cairnlabs.core.engine.v2.formsOf
import com.cairnlabs.core.engine.v2.formsOfAll
import com.cairnlabs.core.engine.v2.hasPreviewFile
import com.cairnlabs.core.engine.v2.keepViewCopy
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.engine.v2.tidyCache
import com.cairnlabs.core.engine.v2.unsentItems
import com.cairnlabs.core.engine.v2.viewFromCache
import com.cairnlabs.core.engine.v2.viewPartBytes
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/**
 * docs/DESIGN_CLOUD_2.md, part G: off until the screens for items that are only in a backup exist. Off, the app is as it was. A source
 * test (`cloudItemsStayOffUntilTheScreens`) holds it off; tests turn it on where they make what it guards. **Owner's to switch.**
 */
const val CLOUD_ITEMS = false

/** Room that stays free on the phone beside a file that is fetched. */
private const val CLOUD_SPACE_LEFT = 1024L * 1024 * 1024

/** An item as its page names it while its file is fetched. [kind] is [ItemV2.mediaType]; [size] is that of the original. */
data class CloudItem(val id: ObjectId, val name: String, val kind: Long, val size: Long) {
    companion object {
        fun of(item: ItemV2) = CloudItem(item.id, item.originalName, item.mediaType, item.plaintextSize)
    }
}

/** Where a file is fetched from. */
sealed interface CloudSource {
    data object Drive : CloudSource

    /** [name]: the folder's own, as the owner knows it. */
    data class Folder(val name: String) : CloudSource
}

/** Why an item's file cannot be had now. No wording: the page has its own for each. */
sealed interface CloudReason {
    data object NoInternet : CloudReason
    data object DriveNotAnswering : CloudReason

    /** "Use mobile data" is off and there is no Wi-Fi: nothing was asked for. [size]: of the item. */
    data class WaitsForWifi(val size: Long) : CloudReason

    /** Google wants the owner to sign in again. [account] is null when it is not known which. */
    data class SignIn(val account: String?) : CloudReason
    data object DriveOff : CloudReason

    /** Drive backup is on for another account than the one that has it. Null: the list names a place that this app cannot name or reach. Never "lost". */
    data class OtherAccount(val account: String?) : CloudReason

    /** [name] is null when it is not the folder that is on now, of which only the address is known. */
    data class FolderNotReachable(val name: String?) : CloudReason

    /** Bytes: [needed] is the file and the room that stays free beside it. */
    data class NoSpace(val needed: Long, val free: Long) : CloudReason

    /** What the backup has does not open. */
    data object Damaged : CloudReason

    /** Not here, and in no backup that the vault knows of; all of them were asked. */
    data object Nowhere : CloudReason

    /** Heard of from another phone, which has not sent the file yet. */
    data object NotHereYet : CloudReason

    /** Another phone removed this one from the backup, so Drive backup is off, and the file is only there. */
    data object RemovedFromBackup : CloudReason
}

/** One item from the backup, for its page (part "What the screens must be able to show", 1). */
sealed interface CloudState {
    val item: CloudItem

    /** Nothing is being fetched yet, or it was cancelled. [previewHere]: whether there is a preview to show meanwhile. */
    data class Preview(override val item: CloudItem, val previewHere: Boolean) : CloudState

    /** [got] of [total] bytes of the file as it is stored. */
    data class Loading(override val item: CloudItem, val got: Long, val total: Long, val from: CloudSource) : CloudState

    /**
     * Step 6, a video: it can be watched, and the rest still comes, [got] of [total] bytes of the file as it is stored. The player waits by itself for a part that is not
     * here. [why]: nothing comes now, for this reason. With no internet, a Drive that does not answer or no Wi-Fi it goes on by itself, as soon as it can; with
     * any other the player stops where what came ends, and [CloudOpen.openToPlay] tries again. [CloudReason.Damaged]: all came but a part that the backup has damaged.
     */
    data class Playing(override val item: CloudItem, val got: Long, val total: Long, val from: CloudSource, val why: CloudReason? = null) : CloudState

    /**
     * It is here to be looked at, until [CloudOpen.close]: [UnlockedVaultV2.openItem] reads it. [smallerCopy]: the backup has the photo
     * only smaller than it was. [notKept]: it was asked to stay on this phone, and that could not be saved.
     */
    data class Shown(override val item: CloudItem, val smallerCopy: Boolean, val notKept: Boolean = false) : CloudState

    /** Its file is on this phone, for good. */
    data class Kept(override val item: CloudItem) : CloudState

    data class Stopped(override val item: CloudItem, val why: CloudReason) : CloudState
}

/** Several items at once, for a share or a save out (the same part, 2). Items whose files are here are not counted. */
sealed interface CloudSeveral {
    /** [done] of [total] items, and [got] of [bytes]. */
    data class Fetching(val done: Int, val total: Int, val got: Long, val bytes: Long) : CloudSeveral

    /** They do not all fit, so nothing was fetched. */
    data class NoSpace(val needed: Long, val free: Long) : CloudSeveral

    /** All that could be had can be read until [CloudOpen.closeAll]; [failed] are the others, with the reason for each. */
    data class Ready(val total: Int, val failed: List<CloudFailed>) : CloudSeveral
}

data class CloudFailed(val item: CloudItem, val why: CloudReason)

/** Step 6, in milliseconds: how a video whose internet went away waits. [look]: between two looks whether the phone has a network again, which asks nobody. */
class PlayWaits(val look: Long = 2_000, private val first: Long = 2_000, private val most: Long = 30_000) {
    /** After [failures] tries in a row that brought nothing. */
    fun after(failures: Int): Long = minOf(first shl minOf(failures, 10), most)
}

/**
 * docs/DESIGN_CLOUD_2.md, part A: opens items that are only in a backup. A page that got [com.cairnlabs.core.engine.v2.ItemOnlyInBackupException]
 * calls [open]; the one file is asked for by its name, opened whole with the vault's keys, and shown from a view copy in `tmp/`
 * ([UnlockedVaultV2.openItem] then reads it) that goes with [close], a lock and every launch; a photo's or a video's goes into the cache then ([OpenedFiles]). The list of what is only in a
 * backup stays as it is until the owner keeps the item ([keep]).
 *
 * It takes neither the phone's turn at Drive nor the sync's: it only reads, so it never waits for an upload. It opens a connection only
 * while Drive backup is on (the Drive gate, rule 3), and with "Use mobile data" off only on Wi-Fi.
 *
 * One per open vault, from [of]; null where there is nothing of this: the switch is off, or the area is a decoy.
 *
 * Public calls on the main thread; the work on [worker], results on [main]. [worker] should run several tasks at once, and must
 * not be `vault-io` nor the sync's thread: a request that was cancelled can still take its time to end, and the next must not wait for it.
 */
class CloudOpen private constructor(
    internal val vault: UnlockedVaultV2,
    private val sync: DeviceSync,
    private val folders: FolderHolds,
    private val states: AutoBackupStateStore,
    internal val worker: (() -> Unit) -> Unit,
    internal val main: (() -> Unit) -> Unit,
    /**
     * Part C, **job 5 puts the queue's files here**: what `vault/arriving` has of a piece's file (`<hex>.blob`), from its start, a part or all
     * of it; null for none. It is read, never moved or deleted.
     */
    private val arriving: (name: String) -> FileSource?,
    private val waits: PlayWaits,
    private val clock: () -> Long,
) {
    private var shown by mutableStateOf<CloudState?>(null)
    private var shownSeveral by mutableStateOf<CloudSeveral?>(null)

    /** The item that [open] was called for; null when none is open, and once the vault locked. */
    val state: CloudState? get() = shown.takeIf { !vault.isLocked }

    /** What [openAll] was called for; null as [state] is. */
    val several: CloudSeveral? get() = shownSeveral.takeIf { !vault.isLocked }

    /** Whether one fetch may go on. Its worker asks before each request and each part; the main thread ends it. */
    private open inner class Fetch {
        @kotlin.concurrent.Volatile
        var ended = false

        /** The network this fetch may use went away: it stays over, also if it comes back at once. Its worker only. */
        private var lost = false

        /** For several: why Drive cannot be asked at all, so the rest need not try. Its worker only. */
        var driveSays: CloudReason? = null

        /** What the cache has of this fetch's items: it gives none of these up for the others. */
        open val keeps: Set<String> get() = emptySet()

        /** Step 6: whether it can be watched before it is whole. */
        open val plays: Boolean get() = false

        /** Step 6: the video that is watched while it comes, from its first piece on. Null for everything else. Set by its worker. */
        @kotlin.concurrent.Volatile
        var arrivingCopy: ArrivingCopy? = null

        /** Another backup is asked after this one, and whether none can help with what this one has damaged. Its worker only. */
        var elsewhere = false
        var damageIsFinal = true

        /** For one more try, which is a run of its own. Its worker only. */
        fun anew() {
            lost = false
            driveSays = null
        }

        fun goOn(): Boolean {
            if (!lost && !sync.mayConnect()) lost = true
            return !lost && !over()
        }

        fun over(): Boolean = ended || vault.isLocked
    }

    private inner class One(val item: CloudItem, override val plays: Boolean) : Fetch() {
        /** All below: main thread only. */
        var copy: ViewCopy? = null
        var running = false
        var from: CloudSource = CloudSource.Drive
        var keep = false
        var keeping = false
        var previewHere = false
    }

    /** From when what this fetch brings is, for the cache ([OpenedFiles.moment]). */
    private fun moment(): Long = vault.viewCopies.cache?.moment() ?: 0

    private var one: One? = null
    private var all: Several? = null

    // ---- One item ----------------------------------------------------------------------------

    /** Fetches [item] to look at it, in place of the one before. The same one again goes on, or, after [CloudState.Stopped], tries again. */
    fun open(item: ItemV2) = start(item, keep = false)

    /**
     * Step 6, docs/HANDOFF_STEP_6.md: as [open], and a video can be watched from its first piece on ([CloudState.Playing]): the player reads it by the item's id as any
     * other ([openWhileArriving]). It ends as [CloudState.Shown] once all of it came. The same one again while nothing comes: tries now. Anything but a video is only opened.
     */
    fun openToPlay(item: ItemV2) = start(item, keep = false, play = item.mediaType == ItemV2.MEDIA_VIDEO)

    /**
     * As [open], and then [keep]: for an edit, which puts something new in the item's place and so needs the item on this phone first
     * (nothing that edits reads a view copy). [CloudState.Kept] says that it may start.
     */
    fun openToKeep(item: ItemV2) = start(item, keep = true)

    private fun start(item: ItemV2, keep: Boolean, play: Boolean = false) {
        if (vault.isLocked) return
        one?.takeIf { it.item.id == item.id && shown !is CloudState.Stopped && shown !is CloudState.Kept }?.let {
            if (keep) this.keep()
            if ((shown as? CloudState.Playing)?.why != null) if (it.running) it.arrivingCopy?.hurry() else run(it, first = false)
            return
        }
        close()
        val now = One(CloudItem.of(item), play).also { it.keep = keep }
        one = now
        run(now, first = true)
    }

    private fun run(now: One, first: Boolean) {
        now.running = true
        worker {
            // No area whose backup this is not sees anything of it (P35.16).
            if (now.over() || sync.refuses(vault)) return@worker
            val since = moment()
            if (first) {
                val previewHere = vault.hasPreviewFile(now.item.id)
                main {
                    if (one !== now) return@main
                    now.previewHere = previewHere
                    shown = CloudState.Preview(now.item, previewHere)
                }
            }
            val progress = { got: Long, total: Long, from: CloudSource ->
                val watched = now.arrivingCopy != null
                main {
                    if (one === now && now.copy == null) {
                        now.from = from
                        shown = if (watched) CloudState.Playing(now.item, got, total, from) else CloudState.Loading(now.item, got, total, from)
                    }
                }
            }
            val end = if (now.plays) fetchWatched(now, progress) else fetch(now.item, now, progress)
            // Photos and videos that were opened, not what is only shared or saved out.
            if (end is End.Here && end.copy != null && (now.item.kind == ItemV2.MEDIA_PHOTO || now.item.kind == ItemV2.MEDIA_VIDEO)) {
                runCatching { vault.viewCopies.keepAfter(end.copy, since) }
            }
            main {
                now.running = false
                ended(now, end)
            }
        }
    }

    /** Step 6: [fetch] again and again, as long as what stops it passes by itself. What came stays, and so does the player. On the worker. */
    private fun fetchWatched(now: One, progress: (got: Long, total: Long, from: CloudSource) -> Unit): End {
        var failures = 0
        while (true) {
            now.anew()
            val before = now.arrivingCopy?.got ?: 0
            val end = fetch(now.item, now, progress)
            val copy = now.arrivingCopy
            if (end is End.Not && copy != null && passes(end.why)) {
                tellWhy(now, copy, end.why)
                failures = if (copy.got > before) 0 else failures + 1
                copy.rest(waits.after(failures))
                // Nothing is asked for, and no new way to Drive is opened, while there is no network that it may use.
                while (!now.over() && !(sync.isConnected() && sync.mayConnect())) {
                    tellWhy(now, copy, noNetwork(now.item))
                    copy.rest(waits.look)
                }
                if (!now.over()) continue
            }
            when {
                copy == null -> {}
                now.over() -> copy.discard()
                // The owner has to do something, or the backup's file is damaged: what came can be watched.
                end is End.Not -> copy.giveUp()
                // It is on this phone by another way: whoever reads it here reads it there from now on.
                else -> copy.discard()
            }
            // Also when the phone's own disk spoiled it: the next try begins anew.
            if (!now.over() && copy?.ended == true) now.arrivingCopy = null
            return if (now.over() && end !is End.Here) End.Over else end
        }
    }

    private fun passes(why: CloudReason): Boolean = why is CloudReason.WaitsForWifi || why == CloudReason.NoInternet || why == CloudReason.DriveNotAnswering

    private fun tellWhy(now: One, copy: ArrivingCopy, why: CloudReason) {
        val got = copy.got
        main { if (one === now && now.copy == null) shown = CloudState.Playing(now.item, got, copy.total, now.from, why) }
    }

    private fun ended(now: One, end: End) {
        if (one !== now || vault.isLocked) {
            if (end is End.Here && end.copy != null) letGo(end.copy)
            return
        }
        when (end) {
            is End.Here -> if (end.copy == null) shown = CloudState.Kept(now.item) else {
                now.copy = end.copy
                if (now.keep) keepNow(now, end.copy) else shown = CloudState.Shown(now.item, smallerCopy = end.copy.form != null)
            }
            is End.Not -> now.arrivingCopy.let { copy ->
                shown = if (copy == null) CloudState.Stopped(now.item, end.why) else CloudState.Playing(now.item, copy.got, copy.total, now.from, end.why)
            }
            End.Over -> {}
        }
    }

    /** "Download to this phone": the file that is looked at stays, and the item is off the list. While it is still being fetched, once it is here. */
    fun keep() {
        val now = one ?: return
        now.keep = true
        now.copy?.let { keepNow(now, it) }
    }

    private fun keepNow(now: One, copy: ViewCopy) {
        if (now.keeping || shown is CloudState.Kept) return
        now.keeping = true
        // A hold of its own: the page may close before this is done, and the owner asked for it all the same.
        val held = vault.viewCopies.hold(copy.item)
        worker {
            val kept = runCatching { vault.keepViewCopy(copy, states.read().drive?.takeIf { !it.deleting }?.account) }.getOrDefault(false) || runCatching { vault.hasContainer(copy.item) }.getOrDefault(false)
            held?.let { vault.viewCopies.letGo(it) }
            main {
                now.keeping = false
                if (one !== now || vault.isLocked) return@main
                shown = if (kept) CloudState.Kept(now.item) else CloudState.Shown(now.item, smallerCopy = copy.form != null, notKept = true)
            }
        }
    }

    /** Ends a fetch that is still going, and what came so far goes. The preview stays. */
    fun cancel() {
        val now = one?.takeIf { it.copy == null && (shown is CloudState.Preview || shown is CloudState.Loading || shown is CloudState.Playing) } ?: return
        end(now)
        one = null
        shown = CloudState.Preview(now.item, now.previewHere)
    }

    /** The page closed: the view copy goes, unless it is being shared or read. */
    fun close() {
        one?.let { now ->
            end(now)
            now.copy?.let(::letGo)
        }
        one = null
        shown = null
    }

    /** Its worker stops, and what came goes unless it is a view copy by now. A player that waits for a piece is let go at once. */
    private fun end(now: One) {
        now.ended = true
        now.arrivingCopy?.let { copy ->
            copy.end()
            worker { copy.discard() }
        }
    }

    private fun letGo(copy: ViewCopy) = worker { vault.viewCopies.letGo(copy) }

    // ---- Several -------------------------------------------------------------------------------

    private inner class Several : Fetch() {
        /** Set by its worker. */
        override var keeps: Set<String> = emptySet()

        /** Main thread only. */
        val copies = ArrayList<ViewCopy>()
    }

    /**
     * For a share or a save out: fetches those of [items] that are not here, one after the other, each to look at only. First of all
     * whether they fit together. The caller starts the share at [CloudSeveral.Ready] and then calls [closeAll]; a share holds
     * what it still needs itself ([com.cairnlabs.core.engine.v2.holdViewCopies]).
     */
    fun openAll(items: List<ItemV2>) {
        if (vault.isLocked) return
        closeAll()
        val now = Several()
        all = now
        fun show(what: CloudSeveral) = main { if (all === now && !vault.isLocked) shownSeveral = what }
        worker {
            if (now.over() || sync.refuses(vault)) return@worker
            val away = items.distinctBy { it.id }.filter { !vault.hasContainer(it.id) }.map { CloudItem.of(it) }
            val bytes = away.sumOf { sealedSize(it.size) }
            // What the cache has needs no new room, and must not go to make some.
            val cached = vault.viewCopies.cache?.names().orEmpty()
            val forms = if (cached.isEmpty()) null else vault.manifest.formsOfAll()
            fun inCache(item: CloudItem) = forms?.invoke(item.id).orEmpty().map { SyncNames.blob(it?.id ?: item.id) }.filter { it in cached }
            val toFetch = away.filter { inCache(it).isEmpty() }
            now.keeps = away.flatMapTo(HashSet()) { inCache(it) }
            val needed = toFetch.sumOf { sealedSize(it.size) } + CLOUD_SPACE_LEFT
            val free = couldBeFree(needed, now.keeps)
            if (toFetch.isNotEmpty() && free < needed) {
                show(CloudSeveral.NoSpace(needed, free))
                return@worker
            }
            val copies = ArrayList<ViewCopy>()
            val failed = ArrayList<CloudFailed>()
            var before = 0L
            show(CloudSeveral.Fetching(0, away.size, 0, bytes))
            for ((done, item) in away.withIndex()) {
                if (now.over()) break
                when (val end = fetch(item, now) { got, _, _ -> show(CloudSeveral.Fetching(done, away.size, before + got, bytes)) }) {
                    is End.Here -> end.copy?.let { copies += it }
                    is End.Not -> failed += CloudFailed(item, end.why)
                    End.Over -> {}
                }
                before += sealedSize(item.size)
                show(CloudSeveral.Fetching(done + 1, away.size, before, bytes))
            }
            main {
                if (all !== now || vault.isLocked) {
                    copies.forEach(::letGo)
                } else {
                    now.copies += copies
                    shownSeveral = CloudSeveral.Ready(away.size, failed)
                }
            }
        }
    }

    /** Ends it, whether it is still fetching ("cancel") or done: the copies go, but for what is being shared or read. */
    fun closeAll() {
        all?.let { now ->
            now.ended = true
            now.copies.forEach(::letGo)
        }
        all = null
        shownSeveral = null
    }

    // ---- The fetch, on the worker ------------------------------------------------------------------

    private sealed interface End {
        /** [copy] is held for the caller; null: the item's own file is on this phone. */
        class Here(val copy: ViewCopy?) : End
        class Not(val why: CloudReason) : End

        /** Cancelled, closed or locked: nobody waits for it. */
        object Over : End
    }

    /** Thrown through a read to end it. */
    private class Ended : Exception()

    /** Where a file may be, and what a look there says when it is not reached. */
    private sealed interface Place {
        class InFolder(val address: String, val name: String, val setId: ObjectId) : Place
        class OnDrive(val account: String, val setId: ObjectId) : Place
    }

    private fun sealedSize(size: Long) = ContainerV2.containerSize(ItemKind.BLOB, size)

    private fun fetch(item: CloudItem, by: Fetch, progress: (got: Long, total: Long, from: CloudSource) -> Unit): End = try {
        look(item, by, progress)
    } catch (e: Exception) {
        // A lock, the item deleted meanwhile, or something of this phone's own. No exception text (rule 2).
        if (by.over()) End.Over else End.Not(noSpaceFor(item, by) ?: CloudReason.Damaged)
    }

    /** What came of a video already has its room. */
    private fun neededFor(item: CloudItem, by: Fetch): Long = sealedSize(item.size) - (by.arrivingCopy?.got ?: 0) + CLOUD_SPACE_LEFT

    /** Only a question: the cache counts as room, and gives way once the file begins to come ([makeWay]). */
    private fun noSpaceFor(item: CloudItem, by: Fetch): CloudReason.NoSpace? {
        val needed = neededFor(item, by)
        val free = couldBeFree(needed, by.keeps + ownNames(item))
        return if (free < needed) CloudReason.NoSpace(needed, free) else null
    }

    /** What is free on the phone, or, if that is less than [needed], would be if the cache gave way. */
    private fun couldBeFree(needed: Long, except: Set<String>): Long {
        val free = vault.fsForSync.usableSpace()
        return if (free >= needed) free else free + (vault.viewCopies.cache?.couldGive(except) ?: 0)
    }

    /** The backup answered and has the file, or it is on this phone already: now, and not before, the cache gives way for it. Not with what it has of [item] itself, which may be all that can be shown. */
    private fun makeWay(item: CloudItem, by: Fetch) {
        vault.viewCopies.cache?.giveWay(neededFor(item, by), except = by.keeps + ownNames(item)) { !vault.isLocked }
    }

    /** The names that the backup has the file of [item] by, the original and the smaller copy. */
    private fun ownNames(item: CloudItem): Set<String> =
        if (vault.viewCopies.cache == null) emptySet() else vault.manifest.formsOf(item.id).mapTo(HashSet()) { SyncNames.blob(it?.id ?: item.id) }

    /** The cache first. A photo's smaller copy in it only counts at once if no backup is known to have the original, and otherwise when nothing better can be had now. */
    private fun look(item: CloudItem, by: Fetch, progress: (Long, Long, CloudSource) -> Unit): End {
        if (vault.viewCopies.cache == null || by.over() || by.arrivingCopy != null || vault.hasContainer(item.id) || vault.viewCopies.of(item.id) != null) return lookOutside(item, by, progress)
        // A cache that cannot be read is as one that has nothing: it never stands in the way of the backup.
        fun cached(smallerToo: Boolean): End? = try {
            vault.viewFromCache(item.id, smallerToo) { if (by.over()) throw Ended() }?.let { End.Here(it) }
        } catch (e: Exception) {
            if (by.over()) End.Over else null
        }
        val originalElsewhere = vault.manifest.backupOnly.any { h -> h.items.any { it.id == item.id && it.copy == null } }
        cached(smallerToo = !originalElsewhere)?.let { return it }
        val end = lookOutside(item, by, progress)
        if (end is End.Not && originalElsewhere && by.arrivingCopy == null) cached(smallerToo = true)?.let { return it }
        return end
    }

    private fun lookOutside(item: CloudItem, by: Fetch, progress: (Long, Long, CloudSource) -> Unit): End {
        if (by.over()) return End.Over
        val index = vault.manifest
        if (index.items.none { it.id == item.id }) return End.Not(CloudReason.Nowhere)
        if (vault.hasContainer(item.id)) return End.Here(null)
        // Another page, or a share, has it already.
        vault.viewCopies.hold(item.id)?.let { return End.Here(it) }

        // Part C: the queue has all of it already, so nothing is asked for.
        if (noSpaceFor(item, by) == null) {
            val arrived = take(item, by, { null }, { null }) { got, total -> if (by.plays) progress(got, total, CloudSource.Drive) }
            if (arrived is FetchedToView.Ready) return End.Here(arrived.copy)
        }

        val state = states.read()
        val folder = state.folder
        val drive = state.drive?.takeIf { !it.deleting }
        val removed = index.sync?.takenOver == true
        val whys = ArrayList<CloudReason>()
        val noDrive = if (removed) CloudReason.RemovedFromBackup else CloudReason.DriveOff

        // What the list says, those with the original first, and of two such the folder: it needs no internet.
        val named = ArrayList<Place>()
        val holds = index.backupOnly.mapNotNull { h -> h.items.firstOrNull { it.id == item.id }?.let { h to it } }
        for ((hold, _) in holds.sortedWith(compareBy({ it.second.copy != null }, { it.first.kind != BackupHold.FOLDER }))) {
            val place = hold.place
            when (hold.kind) {
                BackupHold.FOLDER ->
                    if (folder != null && folder.treeUri == place) named += Place.InFolder(folder.treeUri, folder.label, hold.setId)
                    else whys += CloudReason.FolderNotReachable(null)
                BackupHold.DRIVE -> when {
                    drive == null -> whys += noDrive
                    drive.account.isEmpty() -> whys += CloudReason.SignIn(place)
                    drive.account.equals(place, ignoreCase = true) -> named += Place.OnDrive(drive.account, hold.setId)
                    else -> whys += CloudReason.OtherAccount(place)
                }
                else -> whys += CloudReason.OtherAccount(null)
            }
        }
        val cut = ArrayList<Place>()
        for ((i, place) in named.withIndex()) {
            by.elsewhere = i < named.lastIndex
            by.damageIsFinal = !by.elsewhere && whys.none(::passes)
            lookIn(place, item, by, whys, progress)?.let { return it }
            if (by.elsewhere && by.arrivingCopy?.cutShort == true) cut += place
        }
        // Step 6: the others did not have the damaged piece either, or cannot be asked now. All but that one can still come.
        for (place in cut) {
            by.elsewhere = false
            by.damageIsFinal = whys.none(::passes)
            lookIn(place, item, by, whys, progress)?.let { return it }
        }
        by.elsewhere = false
        by.damageIsFinal = true
        // Nobody said why, and nobody has it. Before it counts as in no backup, those that are on now are asked, whatever the list says.
        if (whys.isEmpty()) {
            val others = ArrayList<Place>()
            if (folder != null) folders.currentSet(vault)?.let { others += Place.InFolder(folder.treeUri, folder.label, it) }
            val driveSet = vault.activeSync?.setId ?: folders.currentSet(vault)
            when {
                drive == null -> if (holds.isEmpty() && index.sync != null) whys += noDrive
                drive.account.isEmpty() -> whys += CloudReason.SignIn(null)
                driveSet != null -> others += Place.OnDrive(drive.account, driveSet)
            }
            for (place in others.filter { o -> named.none { same(it, o) } }) lookIn(place, item, by, whys, progress)?.let { return it }
        }
        if (by.over()) return End.Over
        whys.minByOrNull(::rank)?.let { return End.Not(it) }
        // Not on the list, and this phone has no word of its own on it that still waits: another phone told of it, and sends it.
        val heardOf = holds.isEmpty() && vault.activeSync?.let { item.id !in it.unsentItems() } == true
        return End.Not(if (heardOf) CloudReason.NotHereYet else CloudReason.Nowhere)
    }

    private fun same(a: Place, b: Place): Boolean = when (a) {
        is Place.InFolder -> b is Place.InFolder && a.address == b.address && a.setId == b.setId
        is Place.OnDrive -> b is Place.OnDrive && a.account == b.account && a.setId == b.setId
    }

    /** Of several reasons, first what passes by itself or what the owner can do something about; "damaged" only if nothing else may still have it. */
    private fun rank(why: CloudReason): Int = when (why) {
        is CloudReason.NoSpace -> 0
        is CloudReason.WaitsForWifi -> 1
        CloudReason.NoInternet -> 2
        CloudReason.DriveNotAnswering -> 3
        is CloudReason.SignIn -> 4
        CloudReason.DriveOff -> 5
        is CloudReason.OtherAccount -> if (why.account != null) 6 else 9
        is CloudReason.FolderNotReachable -> if (why.name != null) 7 else 8
        CloudReason.RemovedFromBackup -> 10
        CloudReason.NotHereYet -> 11
        CloudReason.Damaged -> 12
        CloudReason.Nowhere -> 13
    }

    /** Null: not from there; a reason, if there is one, is in [whys] then. */
    private fun lookIn(place: Place, item: CloudItem, by: Fetch, whys: MutableList<CloudReason>, progress: (Long, Long, CloudSource) -> Unit): End? {
        if (by.over()) return End.Over
        // Before anything is asked for: the file, and what stays free.
        noSpaceFor(item, by)?.let { whys += it; return null }
        val got = when (place) {
            is Place.InFolder -> fromFolder(place, item, by, whys, progress)
            is Place.OnDrive -> fromDrive(place, item, by, whys, progress)
        }
        if (by.over()) {
            if (got is FetchedToView.Ready) vault.viewCopies.letGo(got.copy)
            return End.Over
        }
        return when (got) {
            is FetchedToView.Ready -> End.Here(got.copy)
            FetchedToView.Damaged -> null.also { whys += CloudReason.Damaged }
            FetchedToView.NotThere, null -> null
        }
    }

    /** The one file of [item], whole before anybody reads it, or for a video that is watched, piece by piece. */
    private fun take(
        item: CloudItem, by: Fetch, open: (name: String) -> FileSource?, parts: (name: String) -> BackupParts?, progress: (got: Long, total: Long) -> Unit,
    ): FetchedToView {
        val ask = { if (by.over()) throw Ended() }
        fun <S : AutoCloseable> once(there: (name: String) -> S?): (String) -> S? = { name -> there(name)?.also { makeWay(item, by) } }
        return if (!by.plays) vault.fetchToView(item.id, once(open), once(arriving), progress, ask)
        else vault.fetchToPlay(item.id, by.arrivingCopy, once(parts), once(arriving), clock, started = { by.arrivingCopy = it }, progress, ask, by.elsewhere, by.damageIsFinal)
    }

    private fun fromFolder(place: Place.InFolder, item: CloudItem, by: Fetch, whys: MutableList<CloudReason>, progress: (Long, Long, CloudSource) -> Unit): FetchedToView? = try {
        val files = folders.filesToRead(place.address, place.setId)
        val from = CloudSource.Folder(place.name)
        if (files == null) FetchedToView.NotThere else take(item, by, { files.open(it) }, { name -> files.open(name)?.let { BackupParts.of(it) } }) { got, total -> progress(got, total, from) }
    } catch (e: Exception) {
        // The folder's provider throws what it likes; it may also be this phone that is full.
        if (!by.over()) whys += noSpaceFor(item, by) ?: CloudReason.FolderNotReachable(place.name)
        null
    }

    private fun fromDrive(place: Place.OnDrive, item: CloudItem, by: Fetch, whys: MutableList<CloudReason>, progress: (Long, Long, CloudSource) -> Unit): FetchedToView? {
        if (!by.goOn()) {
            if (!by.over()) whys += noNetwork(item)
            return null
        }
        by.driveSays?.let { whys += it; return null }
        return try {
            val got = onLine(place, by) { store ->
                take(
                    item, by,
                    { name -> store.find(name)?.let { StoreSource(store, name, it, viewPartBytes(it)) } },
                    { name -> store.find(name)?.let { size -> BackupParts(size) { from, to -> stillOn(place); store.readRange(name, from, to) } } },
                ) { got, total -> progress(got, total, CloudSource.Drive) }
            }
            if (got == null) whys += CloudReason.DriveOff
            got
        } catch (e: Exception) {
            if (!by.over()) whys += whyNotDrive(e, place, item, by)
            null
        }
    }

    /** Step 6: a video is watched for long. Drive turned off, or on for another account, meanwhile: nothing more is asked of this one, and the next look says why. */
    private fun stillOn(place: Place.OnDrive) {
        val on = states.read().drive
        if (on == null || on.deleting || !on.account.equals(place.account, ignoreCase = true)) throw DestinationException(Problem.FAILED)
    }

    private fun noNetwork(item: CloudItem): CloudReason = if (sync.isConnected()) CloudReason.WaitsForWifi(item.size) else CloudReason.NoInternet

    private fun whyNotDrive(e: Exception, place: Place.OnDrive, item: CloudItem, by: Fetch): CloudReason {
        val problem = (e as? DestinationException)?.problem
        return when {
            // Refused by our own rule, or the connection went with the Wi-Fi.
            !by.goOn() -> noNetwork(item)
            states.read().drive == null -> CloudReason.DriveOff
            problem == Problem.SIGNED_OUT -> CloudReason.SignIn(place.account)
            problem == Problem.UNREACHABLE -> if (sync.isConnected()) CloudReason.DriveNotAnswering else CloudReason.NoInternet
            else -> return noSpaceFor(item, by) ?: CloudReason.DriveNotAnswering // of this one file: the next may do better
        }.also { by.driveSays = it }
    }

    // ---- The way to Drive ------------------------------------------------------------------------------

    /** One way to one set, for one fetch at a time ([SyncStore] is for one thread). [goOn] is that of the fetch that has it. */
    private class Line(val account: String, val setHex: String) {
        @kotlin.concurrent.Volatile
        var goOn: () -> Boolean = { false }
        var store: SyncStore? = null
    }

    /** The last one that worked waits here, so the next photo needs neither a new token nor a look for the set's folder. */
    private var idle: Line? = null
    private val lines = UseGuard()

    /** Null where there is no Drive. One that failed is not used again; one that found nothing is not trusted to know the set's folder still. */
    private fun onLine(place: Place.OnDrive, by: Fetch, block: (SyncStore) -> FetchedToView): FetchedToView? {
        val setHex = place.setId.toHex()
        val used = lines.exclusive { idle?.takeIf { it.account == place.account && it.setHex == setHex }.also { idle = null } }
        used?.let { line -> on(line, by, block)?.takeIf { it != FetchedToView.NotThere }?.let { return it } }
        val line = Line(place.account, setHex)
        line.store = sync.storeToRead(place.account, setHex) { line.goOn() }
        return on(line, by, block)
    }

    private fun on(line: Line, by: Fetch, block: (SyncStore) -> FetchedToView): FetchedToView? {
        val store = line.store ?: return null
        line.goOn = by::goOn
        val got = block(store)
        line.goOn = { false }
        if (got != FetchedToView.NotThere) lines.exclusive { idle = line }
        return got
    }

    companion object {
        /** For [vault]'s pages; null while the switch [on] is off, and for an area whose backup the phone's is not, a decoy above all. Not on the main thread's time: it may read a file. */
        fun of(
            vault: UnlockedVaultV2,
            sync: DeviceSync,
            folders: FolderHolds,
            states: AutoBackupStateStore,
            worker: (() -> Unit) -> Unit,
            main: (() -> Unit) -> Unit,
            arriving: (name: String) -> FileSource? = { null },
            on: Boolean = CLOUD_ITEMS,
            waits: PlayWaits = PlayWaits(),
            /** Where what was looked at stays. Null: nowhere, and it is deleted when its page closes. */
            cache: OpenedFiles? = null,
            clock: () -> Long = kotlin.time.TimeSource.Monotonic.markNow().let { start -> { start.elapsedNow().inWholeMilliseconds } },
        ): CloudOpen? = if (!on || !vault.mayUseDriveSync || sync.refuses(vault)) null
        else CloudOpen(vault, sync, folders, states, worker, main, arriving, waits, clock).also {
            if (cache != null) worker { useCache(vault, sync, states, cache, on) }
        }

        /**
         * [vault] keeps what is looked at of its backup in [cache]. **At every opening, before anything can be deleted for good** (the app does it with the locked lists): until then the vault knows of no cache,
         * and what it deletes stays in it until the next opening. Does nothing for a decoy, and where [of] gives null. Never throws. Not on the main thread.
         */
        fun useCache(vault: UnlockedVaultV2, sync: DeviceSync, states: AutoBackupStateStore, cache: OpenedFiles, on: Boolean = CLOUD_ITEMS) {
            if (!on || vault.isLocked || !vault.mayUseDriveSync || sync.refuses(vault)) return
            vault.viewCopies.useCache(cache) { id -> vault.manifest.items.any { it.id == id } && !vault.hasContainer(id) }
            // What a stop left over, and what was deleted where nobody could tell the cache.
            runCatching {
                if (states.read().let { it.folder == null && it.drive?.deleting != false }) cache.clear()
                cache.deleteLetGo { !vault.isLocked }
                vault.tidyCache(alsoHere = true)
                cache.makeRoom(0) { !vault.isLocked }
                cache.trim { !vault.isLocked }
            }
        }
    }
}

/**
 * For "Free up space" (docs/HANDOFF_STEP_6.md, "The cache"): how many bytes the opened photos and videos take that stay on this phone. **Asked of what [CloudOpen.of] gave, null too:** a decoy has
 * none, and hears what an owner hears whose cache is empty, 0. Nothing here looks at the folder for it, or fails.
 */
fun CloudOpen?.cacheUsed(then: (bytes: Long) -> Unit) {
    if (this == null) return then(0)
    worker {
        val used = runCatching { vault.viewCopies.cache?.used() }.getOrNull() ?: 0
        main { if (!vault.isLocked) then(used) }
    }
}

/**
 * "Clear cache": all of it goes from this phone, and one that is being looked at does not come back to it. The backup and what was downloaded to this phone stay as they are. [then] is
 * told whether it worked. In a decoy it says that it worked, as it does for an empty cache, and the owner's stays: a phone with more free space afterwards would say that there was one.
 */
fun CloudOpen?.clearCache(then: (Boolean) -> Unit = {}) {
    if (this == null) return then(true)
    worker {
        val done = runCatching { vault.viewCopies.cache?.clear() }.isSuccess
        main { if (!vault.isLocked) then(done) }
    }
}

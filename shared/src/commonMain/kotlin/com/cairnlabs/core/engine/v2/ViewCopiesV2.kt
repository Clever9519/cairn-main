@file:OptIn(ExperimentalAtomicApi::class)

package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.SyncNames
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/*
 * docs/DESIGN_CLOUD_2.md, part A; §26.14, "Looking at one item". An item that is only in a backup is shown from a view copy: the
 * backup's own sealed file, fetched into `tmp/` and opened whole with this vault's keys before anything reads it. It changes
 * nothing in the index, and the item does not count as here: [hasContainer][UnlockedVaultV2.hasContainer] and [awayItems] know
 * nothing of it, only [openItem][UnlockedVaultV2.openItem] does.
 */

/**
 * The view copy of [item]: the backup's file of [piece], sealed, at [path]. [form]: null, the original; else the smaller copy that
 * this is (§26.10).
 */
internal class ViewCopy(val item: ObjectId, val piece: ObjectId, val form: DriveCopy?, val path: String, /** It was in the cache ([OpenedFiles]). */ val cached: Boolean = false)

/**
 * One open vault's view copies, in memory; the files are in `tmp/`. Each stays while somebody holds it (the page that shows it, a share,
 * a reader that is open) and goes with the last hold: away, or into the cache if it is for that ([keepAfter]). At a lock all of them go so, whoever holds what, and the launch
 * sweep deletes what a process that died left. Any thread. Never held while the vault's change lock is asked for.
 */
internal class ViewCopies(private val fs: VaultFileSystem, private val paths: PathsV2, private val random: (Int) -> ByteArray) {

    private class Held(val copy: ViewCopy) {
        var holds = 1

        /** From when it is ([OpenedFiles.moment]), if it goes into the cache once nobody holds it. */
        var keepSince: Long? = null
    }

    /** The cache; null for none: then every copy is deleted. Set once, before anything is looked at. */
    @Volatile
    var cache: OpenedFiles? = null
        private set
    private var isLive: (ObjectId) -> Boolean = { false }

    @Volatile
    private var turn: OpenedFiles.OwnerIsHere? = null

    /** [isLive]: whether the item is still in the vault, and only in the backup. */
    fun useCache(files: OpenedFiles, isLive: (ObjectId) -> Boolean) {
        this.isLive = isLive
        cache = files
        turn = OpenedFiles.ownerOpened()
        if (locking) lockBegins()
    }

    /** [copy] goes into the cache once nobody looks at it any more, if it fits: room is made for it now, so that a lock has only to move it. Not on the main thread. */
    fun keepAfter(copy: ViewCopy, since: Long) {
        val files = cache ?: return
        if (!copy.cached && !files.mayGrow() || !files.makeRoom(fs.size(copy.path), goOn = { !locking })) return
        mark(copy, since)
        // Asked behind it: a delete that comes meanwhile takes the mark off ([letGoOfDeleted]).
        if (!isLive(copy.item)) mark(copy, null)
    }

    private fun mark(copy: ViewCopy, since: Long?) = guard.exclusive { here[copy.item]?.takeIf { it.copy === copy }?.keepSince = since }

    /** After a commit: items were deleted, and what is looked at of them does not stay. */
    fun letGoOfDeleted() {
        val now = guard.exclusive { here.values.filter { it.keepSince != null }.map { it.copy } }
        for (copy in now) if (!isLive(copy.item)) mark(copy, null)
    }

    /** Nobody holds [copy] any more, and it is not in [here]. */
    private fun leave(copy: ViewCopy, since: Long?, atLock: Boolean) {
        val files = cache
        val name = SyncNames.blob(copy.piece)
        fun keep(atLock: Boolean) = files != null && since != null && runCatching { files.keep(copy.path, name, since, atLock) { !locking } }.getOrDefault(false)
        // The vault can lock in the middle of it: then nothing more is deleted for it.
        if (keep(atLock) || !atLock && locking && keep(atLock = true)) {
            // A delete that came between the two. Not while a lock closes the list.
            if (!atLock && !locking && runCatching { !isLive(copy.item) }.getOrDefault(false)) runCatching { files?.destroy(name) }
        } else if (atLock || locking) {
            runCatching { fs.delete(copy.path) }
        } else {
            destroy(copy.path)
        }
    }

    private val guard = UseGuard()
    private val here = HashMap<ObjectId, Held>()

    /** Files being written: a lock deletes these too. */
    private val coming = HashSet<String>()

    /** Step 6: those that can be watched while they still arrive. Their files are in [coming] until they are whole. */
    private val arriving = HashMap<ObjectId, ArrivingCopy>()
    private var closed = false

    /** The vault is locking, or locked: whoever lets go of a copy now leaves its file to [closeForLock], which comes behind all that is wiped. */
    @Volatile
    private var locking = false

    /** Before anything is wiped: closing a reader must not move or delete a file. */
    fun lockBegins() {
        locking = true
        turn?.over = true
    }

    /**
     * A name for one more file, its own each time: a download of the same item writes `tmp/<piece>.blob`, and deletes what is there
     * first. It says nothing of the item. It ends in `.blob`, so the launch sweep destroys it as any container.
     */
    fun newPath(): String = guard.exclusive {
        if (closed) throw VaultLockedException()
        "${paths.tmp}/view-${hexOf(random(ObjectId.BYTES))}.blob".also { coming += it }
    }

    /** The file at [path] did not become a copy: it goes. */
    fun drop(path: String) {
        val (mine, locked) = guard.exclusive { coming.remove(path) to closed }
        // Once: a second caller would make an empty file of one that is gone. A lock has deleted it, unless it was made just after.
        if (mine) destroy(path) else if (locked) runCatching { fs.delete(path) }
    }

    /**
     * [copy] is whole and may be read from now on. The caller holds what this returns: [copy], or the one that the item has
     * already, and then this file goes.
     */
    fun put(copy: ViewCopy): ViewCopy {
        val first = guard.exclusive {
            coming -= copy.path
            if (closed) {
                runCatching { fs.delete(copy.path) }
                throw VaultLockedException()
            }
            val there = here[copy.item]
            if (there == null) here[copy.item] = Held(copy) else there.holds++
            there?.copy
        } ?: return copy
        destroy(copy.path)
        return first
    }

    /** [copy] has begun: a player can read it ([openWhileArriving]). In place of one of the same item that ended. */
    fun arrives(copy: ArrivingCopy) = guard.exclusive {
        if (closed) throw VaultLockedException()
        arriving[copy.item] = copy
    }

    fun arrivingOf(id: ObjectId): ArrivingCopy? = guard.exclusive { arriving[id] }

    /** It is whole, or ended. */
    fun arrivesNoMore(copy: ArrivingCopy) = guard.exclusive { if (arriving[copy.item] === copy) arriving.remove(copy.item) }

    fun of(id: ObjectId): ViewCopy? = guard.exclusive { here[id]?.copy }

    /** The copy of [id], with one more hold; null if there is none. */
    fun hold(id: ObjectId): ViewCopy? = guard.exclusive { here[id]?.also { it.holds++ }?.copy }

    /** As [hold], with its file open. Both at once, so that [moveIn] cannot come between. */
    fun open(id: ObjectId): Pair<ViewCopy, FileSource>? = guard.exclusive {
        val held = here[id] ?: return@exclusive null
        val source = fs.openRead(held.copy.path)
        held.holds++
        held.copy to source
    }

    /** One hold less; with the last one the file goes. Nothing for a copy that is no more. */
    fun letGo(copy: ViewCopy) {
        if (locking) return
        val last = guard.exclusive {
            val held = here[copy.item]?.takeIf { it.copy === copy } ?: return@exclusive null
            held.holds--
            held.takeIf { it.holds == 0 }?.also { here.remove(copy.item) }
        } ?: return
        leave(copy, last.keepSince, atLock = false)
    }

    /**
     * The file of [copy] goes to its place in `files/`, or away if that place is taken: a download of the same item was faster.
     * Whoever reads it goes on reading. False if it is no more. Under the vault's change lock.
     */
    fun moveIn(copy: ViewCopy): Boolean = guard.exclusive {
        if (here[copy.item]?.copy !== copy) return@exclusive false
        val to = paths.blob(copy.piece)
        if (fs.exists(to)) {
            destroy(copy.path)
        } else {
            fs.rename(copy.path, to)
            fs.setModifiedTime(to, PathsV2.FIXED_MTIME)
        }
        here.remove(copy.item)
        true
    }

    /**
     * The vault locked: every file goes now, those for the cache with one rename each. Only deleted, without the overwriting that [destroy] waits for: a lock may not wait
     * (rule 5), and the same sealed bytes are still in the backup.
     */
    fun closeForLock() {
        val still = ArrayList<ArrivingCopy>()
        val whole = ArrayList<Held>()
        val parts = guard.exclusive {
            closed = true
            still += arriving.values
            arriving.clear()
            whole += here.values
            here.clear()
            coming.toList().also { coming.clear() }
        }
        for (copy in still) copy.endForLock()
        for (path in parts) runCatching { fs.delete(path) }
        for (held in whole) leave(held.copy, held.keepSince, atLock = true)
    }

    /** What cannot be destroyed is the launch sweep's. */
    private fun destroy(path: String) {
        runCatching { if (fs.exists(path)) UnlockedVaultV2.destroyTmp(fs, path, random) }
    }
}

/**
 * Until the answer is called, the view copies that [ids] have now stay: while they are shared, saved out or open in another app
 * (the page that showed them may close before). Null: none of them has one, as for every item that is here. Any thread; the
 * answer may delete files, so not on the main thread, and it may be called twice.
 */
fun UnlockedVaultV2.holdViewCopies(ids: Collection<ObjectId>): (() -> Unit)? {
    val held = ids.mapNotNull { viewCopies.hold(it) }
    if (held.isEmpty()) return null
    val done = AtomicBoolean(false)
    return { if (!done.exchange(true)) held.forEach(viewCopies::letGo) }
}

/** Whether [id] can be read here only from a view copy. What is made of it must not take the item's place: it has to be brought back first. */
internal fun UnlockedVaultV2.isOnlyViewed(id: ObjectId): Boolean = !hasContainer(id) && viewCopies.of(id) != null

/** Whether the file of [id]'s preview is here, whatever it holds. */
internal fun UnlockedVaultV2.hasPreviewFile(id: ObjectId): Boolean =
    manifest.items.firstOrNull { it.id == id }?.let { fsForSync.exists(paths.thumb(it.thumbId)) } == true

/**
 * §26.14, the cache: [id]'s file if it was looked at before, as a view copy that the caller holds; null if it is not there. Every part of it is opened first, where it lies: a page that closes or a lock
 * meanwhile leaves it there, and one that is damaged goes. [smallerToo]: also the smaller copy of a photo. Not on the main thread.
 */
internal fun UnlockedVaultV2.viewFromCache(id: ObjectId, smallerToo: Boolean, ask: () -> Unit = {}): ViewCopy? {
    val cache = viewCopies.cache ?: return null
    val index = manifest
    val item = index.items.firstOrNull { it.id == id } ?: return null
    for (form in index.formsOf(id)) {
        if (form != null && !smallerToo) continue
        val piece = form?.id ?: id
        val name = SyncNames.blob(piece)
        val since = cache.moment()
        val there = cache.find(name) ?: continue
        val source = runCatching { fsForSync.openRead(there) }.getOrNull() ?: continue
        if (!source.use { opensWhole(it, piece, form?.plaintextSize ?: item.plaintextSize, ask) }) {
            cache.drop(name)
            continue
        }
        val path = viewCopies.newPath()
        if (!cache.take(name, path)) {
            viewCopies.drop(path)
            continue
        }
        return viewCopies.put(ViewCopy(id, piece, form, path, cached = true)).also { viewCopies.keepAfter(it, since) }
    }
    return null
}

/** After a commit, and at an opening, until this vault locks: the cache has nothing of an item that is gone. One in Recently deleted is still there. [alsoHere]: nor of one whose file is on this phone by now. Under the change lock or not. */
internal fun UnlockedVaultV2.tidyCache(alsoHere: Boolean = false) {
    val cache = viewCopies.cache ?: return
    viewCopies.letGoOfDeleted()
    val names = cache.allNames()
    if (names.isEmpty()) return
    val left = names.mapNotNullTo(HashSet()) { (SyncNames.parse(it) as? SyncNames.Piece)?.id }
    val index = manifest
    val live = index.items.mapTo(HashSet()) { it.id }
    left -= live
    if (left.isNotEmpty()) for (id in live) index.sync?.meta?.item(id)?.driveCopy?.let { left -= it.id }
    if (left.isNotEmpty()) for (hold in index.backupOnly) for (held in hold.items) if (held.id in live) held.copy?.let { left -= it.id }
    for (id in left) if (!isLocked) cache.destroy(SyncNames.blob(id))
    if (alsoHere) for (name in cache.names()) if (!isLocked && fsForSync.exists("${paths.files}/$name")) cache.drop(name)
}

/** How a look for one item's file in one backup ended ([fetchToView]). */
internal sealed interface FetchedToView {
    /** Whole, and opened with this vault's keys. The caller holds it. */
    class Ready(val copy: ViewCopy) : FetchedToView

    /** That backup has none of the item's files. */
    object NotThere : FetchedToView

    /** What it has does not open whole. */
    object Damaged : FetchedToView
}

/** A file up to this size comes in parts of [SMALL_PART_BYTES], so that a photo's progress moves and "cancel" is heard soon. */
private const val SMALL_FILE_BYTES = 16L * 1024 * 1024
private const val SMALL_PART_BYTES = 1024L * 1024

/** How much of a file of [size] bytes is asked for at once. */
internal fun viewPartBytes(size: Long): Long = if (size <= SMALL_FILE_BYTES) SMALL_PART_BYTES else VaultPieces.PART_BYTES

/**
 * §26.14: [id]'s file from one backup, to look at: into `tmp/` under a name of its own, and opened whole before anybody can read it.
 * [open] gives the backup's file of a name, or null; the original first, then the copy that the record names, then the
 * list's ([formsOf]). [arrived]: the start of a file, or all of it, that the phone has already (step 2, part C); it is used
 * first, and left as it is. [ask] runs before every part and may throw to end it; nothing is left then.
 *
 * It only reads the index, so it takes no change lock and no turn at Drive. A failure of the network throws. Not on the main thread.
 */
internal fun UnlockedVaultV2.fetchToView(
    id: ObjectId,
    open: (name: String) -> FileSource?,
    arrived: (name: String) -> FileSource? = { null },
    progress: (got: Long, total: Long) -> Unit = { _, _ -> },
    ask: () -> Unit = {},
): FetchedToView {
    ensureUnlocked()
    val index = manifest
    val item = index.items.firstOrNull { it.id == id } ?: return FetchedToView.NotThere
    var found: FetchedToView = FetchedToView.NotThere
    for (form in index.formsOf(id)) {
        val piece = form?.id ?: id
        val name = SyncNames.blob(piece)
        val size = form?.plaintextSize ?: item.plaintextSize
        val total = ContainerV2.containerSize(ItemKind.BLOB, size)
        fun receive(first: FileSource?, rest: FileSource?): FetchedToView.Ready? =
            receiveToView(piece, size, total, first, rest, progress, ask)?.let { FetchedToView.Ready(viewCopies.put(ViewCopy(id, piece, form, it))) }

        val ready = arrived(name).use { first ->
            // All of it is here already: nothing is asked for.
            (if (first != null && first.size >= total) receive(first, null) else null) ?: run {
                ask()
                val theirs = open(name)
                if (theirs == null) null else theirs.use { rest ->
                    found = FetchedToView.Damaged
                    when {
                        rest.size != total -> null
                        first == null || first.size >= total -> receive(null, rest)
                        // What came before may be the part that is damaged.
                        else -> receive(first, rest) ?: receive(null, rest)
                    }
                }
            }
        }
        if (ready != null) return ready
    }
    return found
}

/** [first] as far as it goes, then [rest], written durably; its path once it opens whole under this vault's key, else null and no file. */
private fun UnlockedVaultV2.receiveToView(
    piece: ObjectId,
    size: Long,
    total: Long,
    first: FileSource?,
    rest: FileSource?,
    progress: (got: Long, total: Long) -> Unit,
    ask: () -> Unit,
): String? {
    val path = viewCopies.newPath()
    try {
        fsForSync.openWrite(path).use { sink ->
            val there = minOf(first?.size ?: 0L, total)
            val most = viewPartBytes(total)
            var at = 0L
            while (at < total) {
                ensureUnlocked()
                ask()
                val from = checkNotNull(if (at < there) first else rest) { "nothing to read from" }
                val part = ByteArray(minOf(most, (if (at < there) there else total) - at).toInt())
                from.readFully(at, part, 0, part.size)
                sink.write(part, 0, part.size)
                at += part.size
                progress(at, total)
            }
            // Durable now: if the owner keeps it, it is only renamed.
            sink.sync()
        }
        if (fsForSync.openRead(path).use { opensWhole(it, piece, size, ask) }) return path
    } catch (e: Throwable) {
        viewCopies.drop(path)
        throw e
    }
    viewCopies.drop(path)
    return null
}

/**
 * §26.14, "Download to this phone": the file that is looked at becomes the item's own. The order is the one of every item that
 * comes back: the whole file into its place, then one save that takes the item off the list. False, and nothing
 * changed, if the item is gone, or no longer names that form, or if it is a smaller copy and the original can be had ([standsBehindTheOriginal], with [account]).
 * Not on the main thread.
 */
internal fun UnlockedVaultV2.keepViewCopy(copy: ViewCopy, account: String?): Boolean = change {
    val index = manifest
    if (index.items.none { it.id == copy.item } || copy.form !in index.formsOf(copy.item)) return@change false
    if (standsBehindTheOriginal(copy.item, copy.form, account, index)) return@change false
    if (!viewCopies.moveIn(copy)) return@change hasContainer(copy.item)
    fsForSync.syncDirectory(paths.files)
    fsForSync.syncDirectory(paths.tmp)
    val named = index.sync?.meta?.item(copy.item)?.driveCopy
    takeOffWithPiece(copy.item, copy.piece, asNow = copy.form?.takeIf { it != named }?.let { HeldItem(copy.item, it) })
    // §26.10, for one that was on no list: another phone's photo, here only as its smaller copy from now on.
    val state = manifest.sync
    if (state != null && standIn(copy.item) != null && copy.item !in state.contentAbsent) {
        commitIndex(
            manifest.copy(
                generation = manifest.generation + 1,
                sync = state.copy(contentAbsent = (state.contentAbsent + copy.item).distinct().sortedWith(Hlc::compareIds)),
            ),
            recordSync = false,
        )
    }
    hasContainer(copy.item)
}

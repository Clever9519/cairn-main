package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetFiles
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.InTheWay
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.NoteAnswer
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore

/*
 * §8.4 and §26.14: a file leaves this phone while a backup keeps it, and comes back.
 *
 * The one rule: **the last copy of an item is never lost, whatever stops when.** A file is destroyed only after the index
 * was saved with where the proven copy is. Stopped before that save, nothing happened. Stopped after it, a file that is
 * still here wins at the next unlock ([takeOffWhatIsHere]), and one parked in `tmp/` is finished by the launch sweep.
 *
 * Nothing in the app calls [freeToDrive] or [freeToFolder] yet (a source test holds that until "Free up space" is built).
 */

/** The item's content is only in a backup (§8.4): not damaged and not lost, it has to be brought back first. */
class ItemOnlyInBackupException internal constructor() : Exception("That item is only in a backup.")

/** Why nothing (more) may leave this phone now. No wording: the page has its own for each. */
sealed interface FreeRefusal {
    /** The 12 words are not saved: without them no backup opens. */
    object WordsNotSaved : FreeRefusal

    /** This area is a decoy, or a duress erase is under way: the phone's backup is not its. */
    object NotItsBackup : FreeRefusal

    /** Deletes of another phone wait for the owner's answer (§26.8). */
    object HeldDeletes : FreeRefusal

    /** The backup is off, being deleted, or was changed meanwhile. */
    object BackupNotOn : FreeRefusal

    /** Something else writes to that backup now. */
    object Busy : FreeRefusal

    /** What the set on Drive or its other phones say against it (§26.14). */
    class Drive(val because: List<InTheWay>) : FreeRefusal

    /** The folder's head is not this vault's for that set, or is half replaced: a run to the folder first. */
    object FolderNotReady : FreeRefusal

    /** The backup could not be reached or read. */
    class Unreached(val problem: Problem) : FreeRefusal
}

/**
 * What a free did: the items whose files left the phone, how many of those asked for stayed, and why it ended early, if it
 * did. What was freed before that stays freed.
 */
class FreeResult(val freed: Set<ObjectId>, val left: Int, val refused: FreeRefusal? = null)

/** How bringing one item back ended. A network that fails throws, and the item stays on the list. */
enum class BroughtBack {
    /** Its file is here. */
    HERE,

    /** It is not on the list, or not in the vault any more. */
    NOT_LISTED,

    /** This backup does not have it, in a form that this phone could read it from. */
    NOT_THERE,

    /** What the backup has does not open whole under this vault's key. */
    DAMAGED,
}

/** How many items go in one save (§26.14). */
internal const val FREE_AT_ONCE = 25

// ---- Freeing ---------------------------------------------------------------------------

/**
 * §26.14: the files of [items] leave this phone; the Drive set at [place] (the account), read through [store], keeps them. The
 * caller holds the phone's turn at Drive until this returns, so no sync and no job writes there meanwhile, and says with
 * [stillOn] whether Drive backup is on, for this account, and not being deleted. [folderIsOn]: an item that is here only as its
 * smaller copy then stays: the folder may have that copy alone, and names it only while it is here. Worker thread.
 *
 * Only once a sync with this very set and account ended since this unlock: before it, "sent" may mean sent to another account.
 *
 * In batches, each in the order of part C: may it at all; the note, then the set listed again; the proof; the preview; one
 * index save; the files. An item that fails anything is left as it is and counted.
 */
fun UnlockedVaultV2.freeToDrive(
    store: SyncStore,
    device: SyncDevice,
    place: String,
    items: Collection<ObjectId>,
    now: () -> Long,
    folderIsOn: () -> Boolean,
    stillOn: () -> Boolean,
): FreeResult = inBatches(items, BackupHold.DRIVE, waitsForDrive = true, stillOn, originalsOnly = folderIsOn) { some ->
    val setId = activeSync?.setId?.takeIf { hasSyncedWith(it, place) } ?: return@inBatches Batch.No(FreeRefusal.Drive(listOf(InTheWay.NotInSet)))
    // 2. The note is on Drive before anything goes, and what is there is asked after it.
    when (val answer = relyOnSet(store, device, place, some.map { it.id }, now)) {
        is NoteAnswer.No -> return@inBatches Batch.No(if (answer.because.any { it is InTheWay.HeldDeletes }) FreeRefusal.HeldDeletes else FreeRefusal.Drive(answer.because))
        NoteAnswer.May -> {}
    }
    val there = store.list()
    Batch.Proven(setId, place, some.mapNotNull { item -> provenOnDrive(store, there, item)?.takeIf { previewOpens(item) } })
}

/**
 * §26.14: as [freeToDrive], for the set [setId] in the folder [place] (its address), which [folder] reads. The caller holds the
 * folder's run, so nothing else writes there. [driveIsOn]: an item that still has to go to Drive then stays until it is
 * there. A folder needs no note: it has one writer.
 */
fun UnlockedVaultV2.freeToFolder(
    folder: BackupDestination,
    setId: ObjectId,
    place: String,
    items: Collection<ObjectId>,
    driveIsOn: Boolean,
    stillOn: () -> Boolean,
): FreeResult = inBatches(items, BackupHold.FOLDER, driveIsOn, stillOn) { some ->
    val files = folder.readBack() ?: return@inBatches Batch.No(FreeRefusal.FolderNotReady)
    val named = piecesTheFolderNames(files, setId) ?: return@inBatches Batch.No(FreeRefusal.FolderNotReady)
    Batch.Proven(setId, place, some.mapNotNull { item -> provenInFolder(files, named, item)?.takeIf { previewOpens(item) } })
}

private sealed interface Batch {
    class No(val because: FreeRefusal) : Batch
    class Proven(val setId: ObjectId, val place: String, val items: List<HeldItem>) : Batch
}

private fun UnlockedVaultV2.inBatches(
    items: Collection<ObjectId>,
    kind: Long,
    waitsForDrive: Boolean,
    stillOn: () -> Boolean,
    originalsOnly: () -> Boolean = { false },
    prove: (List<ItemV2>) -> Batch,
): FreeResult {
    ensureUnlocked()
    // An area opened by its own secret is known for a decoy only by the areas it accounts for. Asked once, before the first.
    settleAreasHeld()
    val asked = items.toSet()
    val freed = HashSet<ObjectId>()
    fun ended(refused: FreeRefusal?) = FreeResult(freed, asked.size - freed.size, refused)
    // Those that may not leave at all do not stand in the way of a batch of the rest.
    val wanted = manifest.let { index -> val may = index.mayLeave(waitsForDrive); index.items.filter { it.id in asked && may(it) }.map { it.id } }
    for (ids in wanted.chunked(FREE_AT_ONCE)) {
        ensureUnlocked()
        // 1. Asked anew for every batch: hours may pass between the first and the last.
        whyNotAtAll(stillOn)?.let { return ended(it) }
        val originals = originalsOnly()
        val some = manifest.let { index -> val may = index.mayLeave(waitsForDrive); index.items.filter { it.id in ids && may(it) && mayGoAsItIs(it.id, kind, originals) } }
        if (some.isEmpty()) continue
        val batch = try {
            prove(some)
        } catch (e: DestinationException) {
            return ended(FreeRefusal.Unreached(e.problem))
        }
        when (batch) {
            is Batch.No -> return ended(batch.because)
            is Batch.Proven -> {
                if (batch.items.isEmpty()) continue
                val (gone, refused) = listAndDestroy(kind, batch, waitsForDrive, stillOn, originalsOnly)
                freed += gone
                if (refused != null) return ended(refused)
            }
        }
    }
    return ended(null)
}

/** 1: what forbids it whatever the item is. [holdsADecoysAreas] is false where that is not known: an area that syncs is no decoy's. */
private fun UnlockedVaultV2.whyNotAtAll(stillOn: () -> Boolean): FreeRefusal? = when {
    !wordsSaved -> FreeRefusal.WordsNotSaved
    isDecoyForBackup || holdsADecoysAreas -> FreeRefusal.NotItsBackup
    activeSync?.heldDeletes != null -> FreeRefusal.HeldDeletes
    !stillOn() -> FreeRefusal.BackupNotOn
    else -> null
}

/**
 * The items whose content may leave this phone for a backup. Never a note, a journal page or the history (small, and read
 * without asking), nothing in Recently deleted, still sealed for the inbox, or already on the list. [waitsForDrive]: nor one
 * whose record or smaller copy still has to go up.
 */
private fun ManifestV2.mayLeave(waitsForDrive: Boolean): (ItemV2) -> Boolean {
    val listed = listedItems()
    val unsent = sync?.takeIf { waitsForDrive && !it.takenOver }?.unsentItems().orEmpty()
    return { it.pendingFold == null && it.deletedAt == 0L && it.mediaType != ItemV2.MEDIA_NOTE && !it.isHistoryItem && it.id !in listed && it.id !in unsent }
}

/**
 * Whether the file of [id] is here in a form that may go. For Drive with [originals]: the original. For a folder: not beside a
 * smaller copy. That one stays here until Drive's was compared with it ([freeSentCopies]), and without either file nobody could any more.
 */
private fun UnlockedVaultV2.mayGoAsItIs(id: ObjectId, kind: Long, originals: Boolean): Boolean {
    val original = fsForSync.exists(paths.blob(id))
    if (!original) return !originals && hasContainer(id)
    val copy = manifest.sync?.meta?.item(id)?.driveCopy
    return kind != BackupHold.FOLDER || copy == null || !fsForSync.exists(paths.blob(copy.id))
}

/**
 * 5 and 6, under the change lock: one save that puts the proven items on the list, then their files are destroyed as every
 * delete does it. What changed since the proof is left out. Nothing is destroyed if the save fails.
 */
private fun UnlockedVaultV2.listAndDestroy(kind: Long, batch: Batch.Proven, waitsForDrive: Boolean, stillOn: () -> Boolean, originalsOnly: () -> Boolean): Pair<Set<ObjectId>, FreeRefusal?> = change {
    whyNotAtAll(stillOn)?.let { return@change emptySet<ObjectId>() to it }
    val index = manifest
    val state = index.sync
    if (kind == BackupHold.DRIVE && activeSync?.setId != batch.setId) return@change emptySet<ObjectId>() to FreeRefusal.BackupNotOn
    val byId = index.items.associateBy { it.id }
    val may = index.mayLeave(waitsForDrive)
    val originals = originalsOnly()
    val removing = state?.removals.orEmpty().mapTo(HashSet()) { it.name }
    val files = { id: ObjectId -> listOfNotNull(paths.blob(id), state?.meta?.item(id)?.driveCopy?.let { paths.blob(it.id) }) }
    var going = batch.items.filter { held ->
        val item = byId[held.id] ?: return@filter false
        // The proof was for one form, and it must be the one that a phone would look for.
        val same = if (kind == BackupHold.DRIVE) state?.meta?.item(held.id)?.driveCopy == held.copy && SyncNames.blob(held.piece) !in removing else standIn(held.id) == held.copy
        may(item) && same && mayGoAsItIs(held.id, kind, originals)
    }
    // A file can be another item's too (P35.17), and then stays for that one: so does this item, whole. Asked until none is left out.
    do {
        val before = going.size
        val leaving = going.mapTo(HashSet()) { it.id }
        val needed = index.items.filter { it.id !in leaving }.flatMapTo(HashSet()) { files(it.id) }
        going = going.filter { held -> files(held.id).none { it in needed } }
    } while (going.size < before)
    if (going.isEmpty()) return@change emptySet<ObjectId>() to null
    val ids = going.mapTo(HashSet()) { it.id }
    val mine = index.backupOnly.firstOrNull { it.kind == kind && it.setId == batch.setId && it.place.equals(batch.place, ignoreCase = kind == BackupHold.DRIVE) }
    val hold = BackupHold(kind, batch.setId, mine?.place ?: batch.place, mine?.items.orEmpty().filter { it.id !in ids } + going)
    val copies = going.filter { it.copy != null }.map { it.id }
    commitIndex(
        index.copy(
            generation = index.generation + 1,
            backupOnly = if (mine == null) index.backupOnly + hold else index.backupOnly.map { if (it === mine) hold else it },
            sync = state?.copy(contentAbsent = (state.contentAbsent + copies).distinct().sortedWith(Hlc::compareIds)),
        ),
        recordSync = false,
    )
    val kept = HashSet<ObjectId>()
    for (id in ids) {
        for (path in files(id)) try {
            destroy(path)
        } catch (e: Exception) {
            // It is on the list and here: as after a stop, what is here wins.
            kept += id
        }
    }
    if (kept.isNotEmpty()) runCatching { takeOffWhatIsHere() }
    (ids - kept) to null
}

/** The piece that a backup holds for this item. */
private val HeldItem.piece: ObjectId get() = copy?.id ?: id

/** 4: a photo or a video without a real preview would leave nothing to show; anything else needs one that opens. */
private fun UnlockedVaultV2.previewOpens(item: ItemV2): Boolean {
    val bytes = try {
        readThumbnail(item.id)
    } catch (e: Exception) {
        ensureUnlocked()
        return false
    }
    val real = bytes.isNotEmpty()
    VaultCrypto.wipe(bytes)
    return real || (item.mediaType != ItemV2.MEDIA_PHOTO && item.mediaType != ItemV2.MEDIA_VIDEO)
}

// ---- The proof -------------------------------------------------------------------------

/** When the photo's record named its copy: its own clock, or that of the whole record. */
private fun clockOfCopy(meta: ItemMeta): Long = meta.clocks.firstOrNull { it.field == ItemFields.DRIVE_COPY_CLOCK }?.clock ?: meta.clockOf(ItemFields.ID)

/** 3, Drive: [item] as the set has it, if that is there and whole; else null. [there] is a listing made after the note. */
private fun UnlockedVaultV2.provenOnDrive(store: SyncStore, there: Map<String, Long>, item: ItemV2): HeldItem? {
    val state = activeSync ?: return null
    // Without a record no other phone knows of it, and a piece that no record names is swept from Drive.
    val meta = state.meta.item(item.id) ?: return null
    val copy = meta.driveCopy
    val held = HeldItem(item.id, copy)
    val name = SyncNames.blob(held.piece)
    if (state.removals.any { it.name == name }) return null
    val size = copy?.plaintextSize ?: item.plaintextSize
    if (there[name] != ContainerV2.containerSize(ItemKind.BLOB, size)) return null
    // Without its preview there a restore would leave the item out.
    val preview = SyncNames.thumb(item.thumbId)
    if (there[preview] != ContainerV2.containerSize(ItemKind.THUMBNAIL, 0) || state.removals.any { it.name == preview }) return null
    val whole = when {
        fsForSync.exists(paths.blob(held.piece)) -> isOnDrive(store, held.piece)
        // Without its copy here there is nothing to compare: it was compared when it left the phone, or it is read once now.
        copy == null -> false
        state.copiesCheckedFrom != 0L && clockOfCopy(meta) >= state.copiesCheckedFrom -> true
        else -> opensWhole(StoreSource(store, name, there.getValue(name)), held.piece, size)
    }
    return held.takeIf { whole }
}

/** The pieces that the folder's own head names; null if there is no whole head of this vault, for this set, and nothing else. */
internal fun UnlockedVaultV2.piecesTheFolderNames(files: SetFiles, setId: ObjectId): Set<String>? {
    // One that is there means a head half replaced: which of the two a restore takes is not settled.
    if (BackupSetV1.HEAD_NEW in files.names) return null
    return files.open(BackupSetV1.HEAD)?.use { BackupSetV1.piecesNamed(it, area, keys.indexKey, keys.backupInfoKey, vaultId, setId.toByteArray()) }
}

/**
 * §26.14, before the set on Drive goes: those of the listed items at [place] whose file really is in that folder's set, named by
 * its head and of the right length. The folder may be gone by now, and the list does not know. Not on the main thread.
 */
fun UnlockedVaultV2.stillInFolder(place: String, open: (setId: ObjectId) -> BackupDestination?): Set<ObjectId> {
    val there = HashSet<ObjectId>()
    val items = manifest.items.associateBy { it.id }
    for (hold in manifest.backupOnly) {
        if (hold.kind != BackupHold.FOLDER || hold.place != place) continue
        val files = try {
            open(hold.setId)?.readBack()
        } catch (e: DestinationException) {
            null
        } ?: continue
        val named = try {
            piecesTheFolderNames(files, hold.setId)
        } catch (e: DestinationException) {
            null
        } ?: continue
        for (held in hold.items) {
            ensureUnlocked()
            val size = held.copy?.plaintextSize ?: items[held.id]?.plaintextSize ?: continue
            val name = BackupSetV1.pieceName(held.piece, ItemKind.BLOB)
            val whole = try {
                name in named && files.open(name)?.use { it.size == ContainerV2.containerSize(ItemKind.BLOB, size) } == true
            } catch (e: DestinationException) {
                false
            }
            if (whole) there += held.id
        }
    }
    return there
}

/** What a sync saw on Drive of an item that is in a folder too: its form there, and Drive's own SHA-256 of that file, if it gives one. */
internal class SeenOnDrive(val held: HeldItem, val sha256: String?)

/**
 * §26.14, before the folder [place] is let go of: those of its items whose file on Drive is proven too, by what the last sync saw
 * there ([UnlockedVaultV2.onDriveForSure]). A smaller copy was compared when it left a phone. Any other file must be the very
 * one that the folder has: its SHA-256 is Drive's. Opens no connection, and nothing at all unless the vault has items in both. Not on the main thread.
 */
fun UnlockedVaultV2.alsoOnDrive(place: String, open: (setId: ObjectId) -> BackupDestination?): Set<ObjectId> {
    val seen = onDriveForSure
    val proven = HashSet<ObjectId>()
    if (seen.isEmpty()) return proven
    for (hold in manifest.backupOnly) {
        if (hold.kind != BackupHold.FOLDER || hold.place != place) continue
        val here = hold.items.filter { it.id in seen }
        here.filter { isComparedCopy(seen.getValue(it.id).held) }.mapTo(proven) { it.id }
        val same = here.filter { it.id !in proven && it.copy == seen.getValue(it.id).held.copy && seen.getValue(it.id).sha256 != null }
        if (same.isEmpty()) continue
        try {
            val files = open(hold.setId)?.readBack() ?: continue
            for (held in same) files.open(BackupSetV1.pieceName(held.piece, ItemKind.BLOB))?.use { if (sha256Of(it) == seen.getValue(held.id).sha256) proven += held.id }
        } catch (e: DestinationException) {
            continue // what cannot be read is not proven
        }
    }
    return proven
}

/** Whether Drive's file of this smaller copy was compared, by this phone or another, before the last one here was let go of. */
private fun UnlockedVaultV2.isComparedCopy(held: HeldItem): Boolean {
    val state = activeSync ?: return false
    val meta = state.meta.item(held.id) ?: return false
    return held.copy != null && held.copy == meta.driveCopy && state.copiesCheckedFrom != 0L && clockOfCopy(meta) >= state.copiesCheckedFrom && !fsForSync.exists(paths.blob(held.piece))
}

private fun UnlockedVaultV2.sha256Of(source: RandomAccessSource): String {
    val sha = VaultCrypto.streamingSha256()
    val buffer = ByteArray(READ_AT_ONCE)
    var at = 0L
    while (at < source.size) {
        ensureUnlocked()
        val n = minOf(buffer.size.toLong(), source.size - at).toInt()
        try {
            source.readFully(at, buffer, 0, n)
        } catch (e: Exception) {
            throw e as? DestinationException ?: DestinationException(Problem.UNREACHABLE)
        }
        sha.update(buffer, 0, n)
        at += n
    }
    return hexOf(sha.finish())
}

/**
 * §26.14: how many items this phone has only heard of: not here and not on the list, and in the set, whose files are [there]. They
 * are still on their way here, and the phone that sent one may have none of it any more. With them the set is needed.
 */
internal fun UnlockedVaultV2.stillToCome(there: Set<String>): Int {
    val index = manifest
    val listed = index.listedItems()
    val copies = index.driveCopies()
    val files = fsForSync.list(paths.files).toHashSet()
    return index.items.count { item ->
        val pieces = listOfNotNull(item.id, copies[item.id]?.id).map(SyncNames::blob)
        item.pendingFold == null && item.id !in listed && pieces.none { it in files } && pieces.any { it in there }
    }
}

/**
 * §26.14: the set [setId] at [place] is about to be deleted, with nothing on this phone that needs it: no item says any more that
 * it is there. If it is not deleted after all, the next sync finds the items there and says so again.
 */
internal fun UnlockedVaultV2.forgetDriveHold(setId: ObjectId, place: String): Unit = change {
    val kept = manifest.backupOnly.filterNot { it.kind == BackupHold.DRIVE && it.setId == setId && it.place.equals(place, ignoreCase = true) }
    if (kept.size != manifest.backupOnly.size) commitIndex(manifest.copy(generation = manifest.generation + 1, backupOnly = kept), recordSync = false)
}

/** 3, folder: the file of [item] that is here, if the head names it and the folder's own reads back the very same; else null. */
private fun UnlockedVaultV2.provenInFolder(files: SetFiles, named: Set<String>, item: ItemV2): HeldItem? {
    val held = HeldItem(item.id, standIn(item.id))
    val name = BackupSetV1.pieceName(held.piece, ItemKind.BLOB)
    val preview = BackupSetV1.pieceName(item.thumbId, ItemKind.THUMBNAIL)
    // Without its preview there a restore would leave the item out.
    if (name !in named || preview !in named || preview !in files.names) return null
    // One file of the folder that cannot be read says nothing of the others.
    return files.open(name)?.use { theirs -> held.takeIf { isSameAsHere(theirs, held.piece) } }
}

private fun UnlockedVaultV2.isSameAsHere(theirs: RandomAccessSource, piece: ObjectId): Boolean {
    val file = runCatching { fsForSync.openRead(paths.blob(piece)) }.getOrNull() ?: return false
    return file.use { mine ->
        if (mine.size != theirs.size) return@use false
        val a = ByteArray(READ_AT_ONCE)
        val b = ByteArray(READ_AT_ONCE)
        var at = 0L
        while (at < mine.size) {
            ensureUnlocked()
            val n = minOf(a.size.toLong(), mine.size - at).toInt()
            if (runCatching { mine.readFully(at, a, 0, n) }.isFailure) return@use false
            try {
                theirs.readFully(at, b, 0, n)
            } catch (e: Exception) {
                throw e as? DestinationException ?: DestinationException(Problem.UNREACHABLE)
            }
            for (i in 0 until n) if (a[i] != b[i]) return@use false
            at += n
        }
        true
    }
}

/** Whether [source] is the container of [piece] with [size] bytes of content: every part of it opens under this vault's key. [ask] may throw to end it. */
internal fun UnlockedVaultV2.opensWhole(source: RandomAccessSource, piece: ObjectId, size: Long, ask: () -> Unit = {}): Boolean {
    if (source.size != ContainerV2.containerSize(ItemKind.BLOB, size)) return false
    return try {
        // An open item of the vault's, so that a lock wipes its key at once. [source] is the caller's to close.
        val theirs = object : FileSource, RandomAccessSource by source {
            override fun close() = Unit
        }
        openArriving(theirs, piece, size).use { it.reader.readAll(ByteSink { _, _, _ -> ensureUnlocked(); ask() }) == size }
    } catch (e: VaultTamperedException) {
        false
    } catch (e: IllegalStateException) {
        ensureUnlocked()
        throw e
    }
}

/** One part of a sealed file in memory at a time. */
private const val READ_AT_ONCE = 1024 * 1024

/** A piece on Drive read from its start to its end without a file on the phone: one part at a time, in few requests of up to [most] bytes. */
internal class StoreSource(private val store: SyncStore, private val name: String, override val size: Long, private val most: Long = VaultPieces.PART_BYTES) : FileSource {
    private var from = 0L
    private var part = ByteArray(0)

    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && length >= 0 && position + length <= size) { "read past the end" }
        var done = 0
        while (done < length) {
            val at = position + done
            if (at < from || at >= from + part.size) {
                val to = minOf(size, at + most)
                part = store.readRange(name, at, to - 1)
                from = at
                if (part.size.toLong() != to - at) throw DestinationException(Problem.FAILED)
            }
            val n = minOf(length - done, (from + part.size - at).toInt())
            part.copyInto(into, offset + done, (at - from).toInt(), (at - from).toInt() + n)
            done += n
        }
    }

    override fun close() {
        part = ByteArray(0)
    }
}

// ---- Bringing back ---------------------------------------------------------------------

/**
 * §26.14: [id]'s file from the Drive set that [store] reads: into `tmp/`, opened whole with this vault's key, into place, off
 * the list. The caller holds the phone's turn at Drive. A failure of the network throws, and nothing changed.
 */
fun UnlockedVaultV2.bringBackFromDrive(store: SyncStore, id: ObjectId): BroughtBack {
    val there = store.list()
    return bringBack(id) { name -> there[name]?.let { StoreSource(store, name, it) } }
}

/** As [bringBackFromDrive], from a set in a folder: [folder] is the one that the hold names, which need not be the current set. */
fun UnlockedVaultV2.bringBackFromFolder(folder: BackupDestination, id: ObjectId): BroughtBack {
    val files = folder.readBack() ?: return BroughtBack.NOT_THERE
    return bringBack(id) { name -> files.open(name) }
}

/**
 * §26.14: the forms that a backup may have of [id], in the order they are looked for: the original (null), the smaller copy that the
 * photo's record names, then those that the list says.
 */
internal fun ManifestV2.formsOf(id: ObjectId): List<DriveCopy?> {
    val older = if (sync == null) emptyList() else backupOnly.flatMap { h -> h.items.filter { it.id == id }.map { it.copy } }
    return (listOf(null, sync?.meta?.item(id)?.driveCopy) + older).distinct()
}

/** [formsOf] for many items of this one index: the holds are gone through once. */
internal fun ManifestV2.formsOfAll(): (ObjectId) -> List<DriveCopy?> {
    val older = HashMap<ObjectId, ArrayList<DriveCopy?>>()
    if (sync != null) for (hold in backupOnly) for (item in hold.items) older.getOrPut(item.id) { ArrayList(1) } += item.copy
    val meta = sync?.meta
    return { id -> (listOf(null, meta?.item(id)?.driveCopy) + older[id].orEmpty()).distinct() }
}

/**
 * docs/PLAN_CLOUD_3.md, job 5: whether [form], a smaller copy of [id] that only another backup has (a folder, an older set), must not become the photo's own file:
 * the set that this phone is in has the original by the list, and the record names it. Taken in, the copy would be named for every phone, and go up as the one form of the photo.
 * [account]: that of Drive backup now. Null, it is off: the original is out of reach, so nothing stands before the copy. Empty, the owner has to sign in again: that may be to
 * any account, so the original counts wherever it is.
 */
internal fun UnlockedVaultV2.standsBehindTheOriginal(id: ObjectId, form: DriveCopy?, account: String?, index: ManifestV2 = manifest): Boolean {
    if (account == null) return false
    val state = index.sync?.takeIf { !it.takenOver } ?: return false
    if (form == null || state.meta.item(id)?.driveCopy != null) return false
    // The set id is the same on another account: what that one has is out of reach, and says nothing of this one.
    return index.backupOnly.any { h ->
        h.kind == BackupHold.DRIVE && h.setId == state.setId && (account.isEmpty() || h.place.equals(account, ignoreCase = true)) && h.items.any { it.id == id && it.copy == null }
    }
}

/** The file [piece] of [id] is in place now: off the list. One file can be another item's too (P35.17): that one is back as well. */
internal fun UnlockedVaultV2.takeOffWithPiece(id: ObjectId, piece: ObjectId, asNow: HeldItem?) {
    val back = manifest.let { now -> val copies = now.driveCopies(); now.listedItems().filterTo(HashSet()) { it == id || it == piece || copies[it]?.id == piece } }
    takeOffWhatIsHere(only = back, asNow = asNow)
}

private fun UnlockedVaultV2.bringBack(id: ObjectId, open: (name: String) -> FileSource?): BroughtBack {
    val index = manifest
    val item = index.items.firstOrNull { it.id == id } ?: return BroughtBack.NOT_LISTED
    if (id !in index.listedItems()) return BroughtBack.NOT_LISTED
    val copy = index.sync?.meta?.item(id)?.driveCopy
    var found = BroughtBack.NOT_THERE
    for (form in index.formsOf(id)) {
        val piece = form?.id ?: id
        val name = SyncNames.blob(piece)
        val size = form?.plaintextSize ?: item.plaintextSize
        if (fetch(name, piece, size, open) ?: continue) {
            takeOffWithPiece(id, piece, asNow = form?.takeIf { it != copy }?.let { HeldItem(id, it) })
            if (id in manifest.listedItems()) return BroughtBack.NOT_THERE
            bringPreview(id, open)
            return BroughtBack.HERE
        }
        found = BroughtBack.DAMAGED
    }
    return found
}

/**
 * The preview of [id], if it was still to come: once the item is here nobody goes to that backup for it any more, and after a change of account
 * no other one would have it. The file is here without it, so nothing that goes wrong with it counts.
 */
private fun UnlockedVaultV2.bringPreview(id: ObjectId, open: (name: String) -> FileSource?) {
    val item = manifest.items.firstOrNull { it.id == id } ?: return
    if (fsForSync.exists(paths.thumb(item.thumbId))) return
    val name = SyncNames.thumb(item.thumbId)
    try {
        val theirs = open(name) ?: return
        if (theirs.size != ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)) theirs.close() else if (putPreview(name, item.thumbId, theirs)) forgetCached(id)
    } catch (e: Exception) {
        ensureUnlocked()
    }
}

private class NotWhole : Exception()

/** True once the piece is in place, proven whole; false if what is there does not open; null if it is not there. */
internal fun UnlockedVaultV2.fetch(name: String, piece: ObjectId, size: Long, open: (name: String) -> FileSource?): Boolean? {
    ensureUnlocked()
    val source = open(name) ?: return null
    return source.use { theirs ->
        if (theirs.size != ContainerV2.containerSize(ItemKind.BLOB, size)) return@use false
        try {
            VaultPieces(fsForSync, paths).receive(
                name, theirs.size,
                read = { from, to ->
                    ensureUnlocked()
                    ByteArray((to - from + 1).toInt()).also { theirs.readFully(from, it, 0, it.size) }
                },
                check = { if (!opensWhole(it, piece, size)) throw NotWhole() },
            )
            true
        } catch (e: NotWhole) {
            false
        }
    }
}

// ---- A file that is here wins ------------------------------------------------------------

/**
 * [m] with [held]'s copy as what its photo's record names: only that one is here, and a copy is of use only under the name that the
 * record gives it ([standIn]). The other phones hear of it, unless the photo has a delete waiting: a change now would answer for the owner.
 */
private fun UnlockedVaultV2.withCopyNamed(m: ManifestV2, held: HeldItem): ManifestV2 {
    val state = m.sync ?: return m
    val meta = state.meta.item(held.id)
    if (state.takenOver || state.heldDeletes?.ops.orEmpty().any { it.targetItem == held.id }) {
        return m.copy(sync = state.copy(meta = state.meta.copy(items = state.meta.items.map { if (it.id == held.id) it.copy(driveCopy = held.copy) else it })))
    }
    return LocalRecord.setCopies(m, mapOf(held.id to ItemMeta(held.id, supersedes = meta?.supersedes, driveCopy = held.copy)), syncClock(), ::pendingChanges)
}

/**
 * §8.4: an item whose file is here is not on the list, whatever the list says: at every unlock, for a free that stopped between
 * its save and its files, and after one came back. One listing of `files/` and at most one save. An item that is here only
 * as its smaller copy is `content_absent` from then on; one that is here itself is not. [asNow]: the smaller copy that came back
 * is none that the record names, so the same save names it.
 */
internal fun UnlockedVaultV2.takeOffWhatIsHere(only: Set<ObjectId>? = null, asNow: HeldItem? = null) {
    val listed = manifest.listedItems().let { if (only == null) it else it intersect only }
    if (listed.isEmpty()) return
    change {
        val index = if (asNow == null || manifest.items.none { it.id == asNow.id }) manifest else withCopyNamed(manifest, asNow)
        val copies = index.driveCopies()
        val files = if (only == null) fsForSync.list(paths.files).toHashSet() else null
        fun isHere(id: ObjectId) = if (files == null) fsForSync.exists(paths.blob(id)) else SyncNames.blob(id) in files
        val asItself = listed.filterTo(HashSet()) { isHere(it) }
        val asCopy = listed.filterTo(HashSet()) { id -> id !in asItself && copies[id]?.let { isHere(it.id) } == true }
        if (asItself.isEmpty() && asCopy.isEmpty()) return@change
        val state = index.sync
        commitIndex(
            index.copy(
                generation = manifest.generation + 1,
                backupOnly = index.backupOnly.map { h -> h.copy(items = h.items.filter { it.id !in asItself && it.id !in asCopy }) },
                sync = state?.copy(contentAbsent = (state.contentAbsent.filter { it !in asItself } + asCopy).distinct().sortedWith(Hlc::compareIds)),
            ),
            recordSync = false,
        )
    }
}

package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.PendingChanges
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import com.cairnlabs.core.sync.hasSynced
import com.cairnlabs.core.sync.waitsForCopy

/**
 * P34.6: the platform's half of photo quality. Worker thread. Makes a JPEG
 * of [item] with no metadata: [crop] of the oriented photo, its long side at
 * most [longEdge] (null: as it is), at JPEG [jpegQuality]. The caller wipes
 * the JPEG. Throws when the photo cannot be read or decoded.
 */
fun interface PhotoJpegMaker {
    fun jpeg(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, longEdge: Int?, jpegQuality: Int): EditedPhoto

    /**
     * §26.10.1: the same as [jpeg] for the whole photo, as an AVIF at [avifQuality] (0 to 100), in [EditedPhoto.jpeg].
     * Null when this phone cannot make one; the copy is then a JPEG. Throws as [jpeg] does.
     */
    fun avif(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int?, avifQuality: Int): EditedPhoto? = null
}

/**
 * P35.26: the photos with nothing (more) to make at a level: a copy was made and not kept, so they go as they are.
 * True of the photo wherever it goes; what one Drive holds is [UnlockedVaultV2.driveHolds]. Any thread: what a reader sees
 * is whole, and it never waits (a lock reads it). Ids only, in memory.
 */
internal class SkippedCopies {
    private val writes = UseGuard()

    @kotlin.concurrent.Volatile
    private var all: Set<Pair<ObjectId, Int>> = emptySet()

    fun has(id: ObjectId, quality: PhotoQuality): Boolean = (id to quality.level) in all

    fun add(id: ObjectId, quality: PhotoQuality): Unit = writes.exclusive { all = all + (id to quality.level) }
}

/** P36.18: a photo's copy is only made while the phone keeps at least this much free after it. */
internal const val COPY_SPACE_LEFT = 64L * 1024 * 1024

/**
 * §26.10, P34.6: the owner chose how photos go to Drive. Recorded as one op
 * for the set; nothing happens when this area is not attached to one. P36.18: it counts for the photos that are not on
 * Drive yet. Returns false when it was not recorded.
 */
fun UnlockedVaultV2.setDriveQuality(quality: PhotoQuality, nowMs: Long): Boolean = change {
    if (!mayUseDriveSync) return@change false
    val next = LocalRecord.setQuality(manifest, quality.level, nowMs) ?: return@change false
    if (next !== manifest) commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
    true
}

/**
 * P36.18: Drive backup goes to another account from now on, or starts anew: what the last sync saw there says nothing of it.
 *
 * §26.6: nor may a change number stand for two records. The old account may hold one this index does not count yet, sent by a
 * job without keys or by a sync that stopped before its commit. The same number used on the new account would hide, on coming
 * back, that the old one lacks changes, items not on this phone any more among them. So the numbers such records can have are
 * skipped; a reader sees the gap closed by a snapshot, as after every change of account (P35.14).
 *
 * And what this phone has read of each other one starts again: a mark is one number for both accounts, so what it read on
 * the one would have it pass over records of the other. Reading a record twice changes nothing: its clocks decide.
 */
internal fun UnlockedVaultV2.forgetWhatDriveHolds() {
    driveHolds = emptySet()
    driveNamed = emptySet()
    onDriveForSure = emptyMap()
    syncedWith = null
    heardSetAt = 0
    // Another account, or none. One that knows of a removal may have to ask there too (§26.7); the first look says so.
    asksAboutPhone = knowsOfRemoved
    sharedWith = emptySet()
    notCome = emptySet()
    driveLacks = emptySet()
    setLook = null
    change {
        val s = activeSync ?: return@change
        // §26.12: nor may what a restore still has to remove there count for owed on the new account. The owner is asked about those phones instead (§26.7).
        if (!s.hasSynced && s.removalsOwed.isEmpty()) return@change
        commitIndex(manifest.copy(generation = manifest.generation + 1, sync = s.copy(nextN = s.nextN + SetSync.NUMBERS_SKIPPED, seen = emptyList())), recordSync = false)
    }
}

/** P36.18: how much of a vault is on Google Drive: [onDrive] of its [total] items, each there with a record that names it. */
data class DriveCount(val onDrive: Int, val total: Int) {
    val left: Int get() = total - onDrive
}

/**
 * P36.18, any thread, memory only. [recorded] is what the state file last kept for this account; the index knows what
 * changed since, so the lower of the two is never too much. A capture the locked inbox still has the key of is in no record. [originalsThere]: the area joined over a finished backup of
 * originals; until its first step the index lists all of them as still to be sent.
 */
fun UnlockedVaultV2.driveCount(recorded: Int, originalsThere: Boolean): DriveCount {
    val index = manifest
    return DriveCount(minOf(recorded, index.items.count(mayBeOnDrive(index, originalsThere))), index.items.size)
}

/** Whether [index] says of each item if Drive has it: it is in a set, and its first step there is not still to come ([driveCount]). */
internal fun tellsOfDrive(index: ManifestV2, originalsThere: Boolean): Boolean =
    index.sync?.takeIf { !it.takenOver }?.let { !(originalsThere && (it.nextN == 1L || it.isNew)) } == true

/** What [driveCount] may count: by [index] where that tells, else everything but a capture the locked inbox still has the key of. */
internal fun UnlockedVaultV2.mayBeOnDrive(index: ManifestV2, originalsThere: Boolean): (ItemV2) -> Boolean {
    if (!tellsOfDrive(index, originalsThere)) return { it.pendingFold == null }
    val unsent = index.sync?.unsentItems().orEmpty()
    val named = driveNamed
    return { it.pendingFold == null && (it.id !in unsent || it.id in named) }
}

/** P36.18: after a step of a sync: the items a record on Drive names, by the index just committed. */
internal fun UnlockedVaultV2.itemsRecorded(): Int {
    val index = manifest
    val unsent = index.sync?.unsentItems().orEmpty()
    return index.items.count { it.pendingFold == null && it.id !in unsent }
}

/** P36.18: how many of this vault's photos are ready for Drive: [waiting] of [total] are not, and are not backed up yet. */
data class PhotosForDrive(val total: Int, val waiting: Int, val phoneFull: Boolean) {
    val ready: Int get() = total - waiting
}

/**
 * P36.18, any thread, memory only: photos stand still while they wait for their copy, which is only made while the vault is
 * open. [PhotosForDrive.phoneFull]: the last one could not be made for want of space.
 */
fun UnlockedVaultV2.photosForDrive(): PhotosForDrive {
    val index = manifest
    val photos = index.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO && it.deletedAt == 0L }
    val state = index.sync?.takeIf { !it.takenOver } ?: return PhotosForDrive(photos.size, 0, phoneFull = false)
    val unsent = state.unsentItems()
    val waits = waitsForCopy(state)
    val copies = index.driveCopies()
    val lost = driveFiles?.lost.orEmpty()
    val waiting = photos.count { it.id in unsent && it.id !in lost && waits(it, copies[it.id]) }
    return PhotosForDrive(photos.size, waiting, phoneFull = waiting > 0 && driveCopyNoSpace)
}

/** The items that a waiting change puts on Drive. */
internal fun SyncState.unsentItems(): Set<ObjectId> =
    pending?.ops.orEmpty().mapNotNullTo(HashSet()) { op -> op.targetItem?.takeIf { op.kind == SyncOp.PUT_ITEM } }

/** P36.18: this area is in a set and has pushed no change to it yet. Joining at High or Saver is one, so a first sync ends it. */
internal fun UnlockedVaultV2.isBeforeFirstPush(): Boolean = activeSync?.let { it.nextN == 1L || it.isNew } == true

/** Whether a photo not on Drive yet still needs its copy, by what is in memory ([com.cairnlabs.core.sync.waitsForCopy]). */
internal fun UnlockedVaultV2.waitsForCopy(state: SyncState): (ItemV2, DriveCopy?) -> Boolean {
    val quality = PhotoQuality.of(state.meta.quality)
    val absent = state.contentAbsent.toHashSet()
    val skipped = driveCopySkipped
    val there = driveHolds
    val listed = manifest.listedItems()
    return { item, copy -> waitsForCopy(item, copy, quality) { it in absent || it in there || it in listed || skipped.has(it, quality) } }
}

/** P36.18: where a commit's changes go among those that wait ([PendingChanges]); null while no one knows what a sealed outbox holds. */
internal fun UnlockedVaultV2.pendingChanges(state: SyncState): PendingChanges? {
    val (n, count) = driveSealed ?: return null
    val quality = PhotoQuality.of(state.meta.quality)
    val absent = state.contentAbsent.toHashSet()
    val skipped = driveCopySkipped
    val there = driveHolds
    val noFile = driveFiles?.notReady.orEmpty()
    val listed = manifest.listedItems()
    return PendingChanges(if (n == state.nextN) count else 0, quality, noFile = { it in noFile || (it in listed && it !in there) }) {
        it in absent || it in there || it in listed || skipped.has(it, quality)
    }
}

/** What Drive lacks of one photo, and what this phone has to do about it before the photo can go up. */
private enum class CopyNeed { NONE, MAKE, DROP }

/**
 * P36.18: [onDrive] is what the set holds, or null when that is not known: then only photos with no copy that wait to be
 * sent need one. Else also those whose copy at another level never went up, and those whose copy is neither on Drive nor
 * on this phone any more (it leaves the phone once it is on Drive). A copy made without knowing that the photo's original
 * is there is let go: Drive has one form, and that one stays. §8.4: none for a photo that is [listed] and not here: its file is in a
 * backup, and stays there as it is, whatever the quality is now.
 */
private fun UnlockedVaultV2.copyNeed(item: ItemV2, state: SyncState, copy: DriveCopy?, unsent: Boolean, absent: Boolean, listed: Set<ObjectId>, onDrive: Map<String, Long>?): CopyNeed {
    if (absent || item.pendingFold != null) return CopyNeed.NONE
    if (onDrive != null && SyncNames.blob(copy?.id ?: item.id) in onDrive) return CopyNeed.NONE
    if ((item.id in listed || item.id in notCome) && !fsForSync.exists(paths.blob(item.id))) return CopyNeed.NONE
    val quality = PhotoQuality.of(state.meta.quality)
    // A repair can take a photo in as a file, and the set still name its copy: that one is let go of as well, once it is nowhere.
    val makes = item.mediaType == ItemV2.MEDIA_PHOTO && quality != PhotoQuality.ORIGINAL && PhotoQuality.copies(item.mimeType) && !driveCopySkipped.has(item.id, quality)
    // One kept over a purge waits for a sync: its original may be on the set, and a copy that a job sent meanwhile would be named in its place.
    if (copy == null) return if (makes && (if (onDrive == null) unsent && item.id !in driveHolds && !state.meta.isPurged(item.id) else true)) CopyNeed.MAKE else CopyNeed.NONE
    if (onDrive == null) return CopyNeed.NONE
    val original = SyncNames.blob(item.id) in onDrive
    if (!original && fsForSync.exists(paths.blob(copy.id)) && !(unsent && copy.level != quality.level)) return CopyNeed.NONE
    // Without its original here there is nothing to make it of, and the copy may be the only one.
    if (!fsForSync.exists(paths.blob(item.id))) return CopyNeed.NONE
    if (original) return CopyNeed.DROP
    return if (makes) CopyNeed.MAKE else CopyNeed.DROP
}

/** P36.18: the photos that must not go up yet, asked of a sync's own snapshot [index]; none that is [lost]. */
internal fun UnlockedVaultV2.photosWaiting(index: ManifestV2, onDrive: Map<String, Long>, lost: Set<ObjectId>): Set<ObjectId> {
    val state = index.sync ?: return emptySet()
    val unsent = state.unsentItems()
    val absent = state.contentAbsent.toHashSet()
    val copies = index.driveCopies()
    val listed = index.listedItems()
    return index.items.filter { it.id !in lost && copyNeed(it, state, copies[it.id], it.id in unsent, it.id in absent, listed, onDrive) != CopyNeed.NONE }.mapTo(HashSet()) { it.id }
}

/** What one [makeDriveCopies] did: [changed] copies made or dropped, [asTheyAre] photos found to go as they are. */
internal class CopiesMade(val changed: Int, val asTheyAre: Int, val phoneFull: Boolean)

/**
 * §26.10, P34.6: makes the copies this phone's photos need before they can go to Drive at the set's quality. At High or
 * Saver, a photo that Drive does not have yet, and whose original is on this phone, gets a JPEG sealed as an item
 * container under a random copy id, `files/<copy_id>.blob`, named in its `drive_copy`. A copy
 * that would not be smaller than the original is not kept; that photo goes
 * as it is ([SkippedCopies] remembers it, so it is not tried at every sync).
 *
 * P36.18: what is on Drive stays as it is, whatever the quality was then or is now. [onDrive] ([copyNeed]) is the set's
 * listing, for a sync; without it, ahead of one, only photos that wait to be sent and have no copy get one. A copy that
 * never went up is made again when the quality changed since, or dropped at Original. **A phone short of space makes none
 * and says so** ([CopiesMade.phoneFull]): the photo waits, its original does not go instead.
 *
 * Each copy is made outside the change lock and committed one at a time, at
 * most [limit] per call. P35.26: two threads may be here at once, a sync's and the one that makes copies ahead: they take
 * turns photo by photo ([UnlockedVaultV2.driveCopyGuard]), and look again whether the next one still needs a copy.
 * [goOn] is asked before each.
 */
internal fun UnlockedVaultV2.makeDriveCopies(
    maker: PhotoJpegMaker,
    nowMs: () -> Long,
    limit: Int = 25,
    onDrive: Map<String, Long>? = null,
    spaceLeft: Long = COPY_SPACE_LEFT,
    goOn: () -> Boolean = { true },
): CopiesMade {
    val start = activeSync?.takeIf { mayUseDriveSync } ?: return CopiesMade(0, 0, phoneFull = false)
    val unsent = start.unsentItems()
    val absent = start.contentAbsent.toHashSet()
    val copies = manifest.driveCopies()
    val lost = driveFiles?.lost.orEmpty()
    val listed = manifest.listedItems()
    var changed = 0
    var asTheyAre = 0
    for (item in manifest.items) {
        if (changed >= limit) break
        if (item.id in lost) continue
        if (copyNeed(item, start, copies[item.id], item.id in unsent, item.id in absent, listed, onDrive) == CopyNeed.NONE) continue
        if (!goOn()) return CopiesMade(changed, asTheyAre, phoneFull = false)
        when (driveCopyGuard.exclusive { makeDriveCopy(maker, item, onDrive, nowMs, spaceLeft) }) {
            Made.CHANGED -> changed++
            Made.AS_IT_IS -> asTheyAre++
            Made.NOTHING -> {}
            Made.NO_SPACE -> {
                // Ahead of a sync it stops earlier: that is not a full phone yet.
                if (spaceLeft <= COPY_SPACE_LEFT) driveCopyNoSpace = true
                return CopiesMade(changed, asTheyAre, phoneFull = true)
            }
        }
    }
    driveCopyNoSpace = false
    return CopiesMade(changed, asTheyAre, phoneFull = false)
}

private enum class Made { CHANGED, AS_IT_IS, NOTHING, NO_SPACE }

/** One photo's copy, under [UnlockedVaultV2.driveCopyGuard]; looks again whether it still needs one. */
private fun UnlockedVaultV2.makeDriveCopy(maker: PhotoJpegMaker, item: ItemV2, onDrive: Map<String, Long>?, nowMs: () -> Long, spaceLeft: Long): Made {
    ensureUnlocked()
    val state = activeSync ?: return Made.NOTHING
    val had = state.meta.item(item.id)?.driveCopy
    val unsent = state.pending?.ops.orEmpty().any { it.kind == SyncOp.PUT_ITEM && it.targetItem == item.id }
    when (copyNeed(item, state, had, unsent, item.id in state.contentAbsent, manifest.listedItems(), onDrive)) {
        CopyNeed.NONE -> return Made.NOTHING
        CopyNeed.DROP -> {
            if (onDrive != null && SyncNames.blob(item.id) in onDrive) driveHolds += item.id
            return if (dropDriveCopy(item.id, nowMs)) Made.CHANGED else Made.NOTHING
        }
        CopyNeed.MAKE -> {}
    }
    val quality = PhotoQuality.of(state.meta.quality)
    /** It goes as it is, so a copy it had, of another level or lost, must not be what its record names. */
    fun asItIs(): Made {
        driveCopySkipped.add(item.id, quality)
        if (had != null) dropDriveCopy(item.id, nowMs)
        return Made.AS_IT_IS
    }
    // Its file is gone from the phone: nothing can be made, nor sent as it is ([DriveFiles.lost]).
    if (!fsForSync.exists(paths.blob(item.id))) return Made.NOTHING
    // Asked first, since a decode for nothing costs as much as one that is kept.
    if (fsForSync.usableSpace() < spaceLeft + (driveCopyNeeds?.takeIf { it.first == item.id }?.second ?: 0)) return Made.NO_SPACE
    val longEdge = quality.longEdgeFor(item.width.toInt(), item.height.toInt())
    // §26.10.1: a Saver copy is an AVIF while every phone of the set reads one, and this phone can make it.
    val avif = if (quality == PhotoQuality.SAVER && state.avifCopies) {
        try {
            maker.avif(this, item, longEdge, PhotoQuality.SAVER_AVIF_QUALITY)
        } catch (e: Throwable) {
            if (e is VaultLockedException || isLocked) throw e
            null // the JPEG is tried as before
        }
    } else {
        null
    }
    val made = avif ?: try {
        maker.jpeg(this, item, NormRect.FULL, longEdge, quality.jpegQuality)
    } catch (e: Throwable) {
        // Anything else is this photo's own trouble, also a picture too big for the phone's memory.
        if (e is VaultLockedException || isLocked) throw e
        return asItIs()
    }
    val format = if (avif != null) DriveCopy.AVIF else DriveCopy.JPEG
    try {
        val size = made.jpeg.size.toLong()
        if (size >= item.plaintextSize) return asItIs()
        if (fsForSync.usableSpace() < size + spaceLeft) {
            driveCopyNeeds = item.id to size
            return Made.NO_SPACE
        }
        val copyId = ObjectId.random(random)
        var old: ObjectId? = null
        val kept = change {
            val s = activeSync ?: return@change false
            // The owner may have deleted it, or changed the level, while it was being made; or a phone that reads no
            // AVIF joined meanwhile.
            if (manifest.items.none { it.id == item.id } || s.meta.quality != quality.level) return@change false
            if (format == DriveCopy.AVIF && !s.avifCopies) return@change false
            var at = 0
            val (_, sha) = writeBlob(copyId, ByteSource { into ->
                if (at >= made.jpeg.size) -1 else {
                    val n = minOf(into.size, made.jpeg.size - at)
                    made.jpeg.copyInto(into, 0, at, at + n)
                    at += n
                    n
                }
            })
            VaultCrypto.wipe(sha)
            fsForSync.syncDirectory(paths.files)
            val cur = s.meta.item(item.id)
            val copy = DriveCopy(copyId, quality.level, size, made.width.toLong(), made.height.toLong(), format)
            val next = LocalRecord.setCopies(manifest, mapOf(item.id to ItemMeta(item.id, supersedes = cur?.supersedes, driveCopy = copy)), nowMs(), ::pendingChanges)
            commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
            old = cur?.driveCopy?.id
            true
        }
        if (!kept) return Made.NOTHING
        old?.let { destroyCopyFile(it) }
        return Made.CHANGED
    } catch (e: Exception) {
        // Filled up while it was written: nothing was committed, and the next launch sweeps what is left of the file.
        if (isLocked || fsForSync.usableSpace() >= spaceLeft) throw e
        return Made.NO_SPACE
    } finally {
        VaultCrypto.wipe(made.jpeg)
        made.thumbnail?.let { VaultCrypto.wipe(it) }
    }
}

/** The photo [id] goes as its original: its record says so first, then the copy's file leaves the phone. */
private fun UnlockedVaultV2.dropDriveCopy(id: ObjectId, nowMs: () -> Long): Boolean {
    val old = change {
        val meta = activeSync?.meta?.item(id)?.takeIf { it.driveCopy != null } ?: return@change null
        val next = LocalRecord.setCopies(manifest, mapOf(id to ItemMeta(id, supersedes = meta.supersedes, driveCopy = null)), nowMs(), ::pendingChanges)
        commitIndex(next.copy(generation = manifest.generation + 1), recordSync = false)
        meta.driveCopy?.id
    } ?: return false
    destroyCopyFile(old)
    return true
}

/** After the commit that let go of it, and only if nothing else is read from it. */
private fun UnlockedVaultV2.destroyCopyFile(id: ObjectId) {
    if (paths.blob(id) !in blobsInUse()) runCatching { destroy(paths.blob(id)) }
}

/**
 * P36.18: the copies that are on Drive ([onDrive]), proven whole there ([isOnDrive], §26.14), leave this phone; their records stay,
 * so none is made or sent again. Only after the commit that names them, and **never a file that may be the only one**: the photo's
 * original must be here and not marked absent, and the file must be no item's own. A failure leaves a file for later.
 *
 * A few at a time: whoever else has a change to make goes in between, while the next ones are looked up. A lock ends it at
 * the next file.
 */
internal fun UnlockedVaultV2.freeSentCopies(store: SyncStore, onDrive: Map<String, Long>) {
    val left = manifest.driveCopies().filterValues { SyncNames.blob(it.id) in onDrive }.keys.toMutableSet()
    while (left.isNotEmpty()) {
        ensureUnlocked()
        val here = fsForSync.list(paths.files).toHashSet()
        fun isHere(id: ObjectId) = paths.blob(id).substringAfterLast('/') in here
        val some = manifest.driveCopies().filter { (id, copy) -> id in left && isHere(copy.id) && isHere(id) }.keys.take(FREED_AT_ONCE)
        if (some.isEmpty()) return
        left -= some.toSet()
        // Before the lock is taken: a copy is never written again, so what is found here still holds.
        val proven = some.filterTo(HashSet()) { id ->
            val copy = manifest.driveCopies()[id] ?: return@filterTo false
            onDrive[SyncNames.blob(copy.id)] == runCatching { fsForSync.size(paths.blob(copy.id)) }.getOrNull() && isOnDrive(store, copy.id)
        }
        if (proven.isEmpty()) continue
        change {
            val state = activeSync ?: return@change
            val copies = manifest.driveCopies()
            val absent = state.contentAbsent.toHashSet()
            val items = manifest.items.mapTo(HashSet()) { it.id }
            for (id in proven) {
                ensureUnlocked()
                val copy = copies[id] ?: continue
                if (id in absent || id !in items || copy.id in items) continue
                val size = onDrive[SyncNames.blob(copy.id)] ?: continue
                val path = paths.blob(copy.id)
                runCatching { if (fsForSync.exists(paths.blob(id)) && fsForSync.size(path) == size) destroy(path) }
            }
        }
    }
}

/**
 * §26.14: whether Drive's file of the piece [id], which is here, has the very same bytes: by its own SHA-256, or, where Drive gives
 * none, by reading it from there and comparing part by part. Both files are sealed, and never whole in memory. A failure of
 * the network throws; a file here that cannot be read is no proof.
 */
internal fun UnlockedVaultV2.isOnDrive(store: SyncStore, id: ObjectId): Boolean {
    val name = SyncNames.blob(id)
    val theirs = store.fingerprint(name)
    val file = runCatching { fsForSync.openRead(paths.blob(id)) }.getOrNull() ?: return false
    return file.use { mine ->
        val sha = if (theirs == null) null else VaultCrypto.streamingSha256()
        val buffer = ByteArray(COMPARED_AT_ONCE)
        var at = 0L
        while (at < mine.size) {
            ensureUnlocked()
            val n = minOf(buffer.size.toLong(), mine.size - at).toInt()
            if (runCatching { mine.readFully(at, buffer, 0, n) }.isFailure) return@use false
            if (sha != null) {
                sha.update(buffer, 0, n)
            } else {
                val there = store.readRange(name, at, at + n - 1)
                if (there.size != n || (0 until n).any { there[it] != buffer[it] }) return@use false
            }
            at += n
        }
        sha == null || hexOf(sha.finish()) == theirs
    }
}

/** A SHA-256 as Drive gives it. */
internal fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** One part of a file in memory at a time, when it is compared with Drive's. */
private const val COMPARED_AT_ONCE = 1024 * 1024

/** P36.18: at most this many copies are destroyed under one hold of the change lock. */
private const val FREED_AT_ONCE = 25

/**
 * §26.10: this item with [copy]'s bytes as its content, under [id]: a JPEG (or, §26.10.1, an AVIF) of the copy's size,
 * its name ending in `.jpg` (`.avif`) when the original was another type, and no `capture_sha256`, which is the
 * original's. Everything else is kept.
 */
internal fun ItemV2.asCopy(id: ObjectId, copy: DriveCopy, linkedIds: List<ObjectId> = this.linkedIds): ItemV2 {
    val (type, ext) = if (copy.isAvif) "image/avif" to "avif" else "image/jpeg" to "jpg"
    val same = if (copy.isAvif) mimeType.lowercase() == "image/avif" else mimeType.lowercase() in setOf("image/jpeg", "image/jpg", "image/pjpeg")
    val name = when {
        same || originalName.isBlank() -> originalName
        originalName.substringAfterLast('.', "").lowercase() in replaced(copy) -> originalName.substringBeforeLast('.') + ".$ext"
        else -> "$originalName.$ext"
    }
    return ItemV2(
        id, thumbId, mediaType, type, copy.plaintextSize, createdAt, addedAt, copy.width, copy.height, durationMs, albumIds,
        modifiedOnImport, deletedAt, favourite, caption, name, null, deleteAfter, linkedIds, marksMs, title,
        preview, noteKind, journalDay, source, pageCount, pendingFold,
    )
}

/** The name endings a copy's own takes the place of: a JPEG copy's as before, an AVIF copy's also a JPEG's. */
private fun replaced(copy: DriveCopy): Set<String> =
    if (copy.isAvif) setOf("heic", "heif", "webp", "jpg", "jpeg", "png") else setOf("heic", "heif", "hif", "webp", "png", "avif")

/**
 * [from] (this vault's index) for a backup that names each item by its own container: a `.vault` file (§15) or the
 * folder's set (§24). An item this phone holds only as its Drive copy goes in as that copy ([withCopies]).
 */
internal fun UnlockedVaultV2.manifestForBackup(from: ManifestV2 = manifest): ManifestV2 =
    from.withCopies(copiesHeld(from))

/** §26.10: the Drive copy of every photo of this index that has one, by the photo's id. */
internal fun ManifestV2.driveCopies(): Map<ObjectId, DriveCopy> =
    sync?.meta?.items.orEmpty().mapNotNull { m -> m.driveCopy?.let { m.id to it } }.toMap()

/**
 * [standIn] for a whole index: one listing of `files/` and no scan per item, since a lock seals with it (rule 5). §8.4: an item with
 * no file here at all is named as the folder has it, so that its copier never takes that piece for one nobody needs.
 */
private fun UnlockedVaultV2.copiesHeld(from: ManifestV2): Map<ObjectId, DriveCopy> {
    val inFolder = from.backupOnly.filter { it.kind == BackupHold.FOLDER }
    val absent = from.sync?.contentAbsent.orEmpty().toHashSet()
    if (absent.isEmpty() && inFolder.isEmpty()) return emptyMap()
    val here = fsForSync.list(paths.files).toHashSet()
    fun isHere(id: ObjectId) = paths.blob(id).substringAfterLast('/') in here
    val out = HashMap<ObjectId, DriveCopy>(absent.size * 2)
    for (m in from.sync?.meta?.items.orEmpty()) {
        val copy = m.driveCopy ?: continue
        if (m.id in absent && !isHere(m.id) && isHere(copy.id)) out[m.id] = copy
    }
    for (held in inFolder.flatMap { it.items }) held.copy?.let { if (held.id !in out && !isHere(held.id)) out[held.id] = it }
    return out
}

/**
 * This index with each item of [copies] as that copy, under the copy's id, with links and album covers following. No id twice ([oneOfEach]).
 * `sync` is left out: it is one phone's place in a set, and a restore makes a new vault that is in none. So is
 * `backup_only` (§8.4): it says what this phone does not hold, and never leaves it.
 */
internal fun ManifestV2.withCopies(copies: Map<ObjectId, DriveCopy>): ManifestV2 {
    if (copies.isEmpty()) return copy(sync = null, backupOnly = emptyList())
    fun now(id: ObjectId) = copies[id]?.id ?: id
    return copy(
        items = items.map { item ->
            val links = if (item.linkedIds.any { it in copies }) item.linkedIds.map(::now) else item.linkedIds
            copies[item.id]?.let { item.asCopy(it.id, it, links) } ?: if (links === item.linkedIds) item else item.copy(linkedIds = links)
        }.oneOfEach(),
        albums = albums.map { a -> a.coverItemId?.takeIf { it in copies }?.let { a.copy(coverItemId = now(it)) } ?: a },
        sync = null,
        backupOnly = emptyList(),
    )
}

/**
 * §26.10: after a lost index a repair may have made an item of a photo's smaller copy, a file of its own to it. Once the photo is
 * back from the set, that item and the photo as its copy have one id and are the same picture. A backup names an id once, so the one
 * the owner knows more of stays: with a name, a date or albums. It is in Recently deleted, or has a timer, only if both are or have.
 */
private fun List<ItemV2>.oneOfEach(): List<ItemV2> {
    val byId = groupBy { it.id }
    if (byId.size == size) return this
    return byId.values.map { same ->
        if (same.size == 1) return@map same[0]
        same.maxBy { it.known() }.copy(
            deletedAt = if (same.any { it.deletedAt == 0L }) 0 else same.maxOf { it.deletedAt },
            deleteAfter = if (same.any { it.deleteAfter == 0L }) 0 else same.maxOf { it.deleteAfter },
        )
    }
}

/** How much an entry says of its picture. One that a repair made of a loose file, and nobody touched since, says nothing. */
private fun ItemV2.known(): Int = listOf(originalName.isNotEmpty(), createdAt != 0L, albumIds.isNotEmpty(), caption.isNotEmpty(), favourite).count { it }

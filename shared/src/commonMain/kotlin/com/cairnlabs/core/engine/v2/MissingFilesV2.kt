package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.sync.SyncNames

/**
 * P36.18: what this phone lacks of what still has to go to Drive, as the last look at its folders found it ([lookForFiles]).
 * Ids only, in memory only.
 */
internal class DriveFiles(
    /**
     * Items whose file is gone: neither here nor known to be on Drive. They can never go up, so no backup waits for them; and
     * no record and no head on Drive names them (§26.10's rule for what is held back), so none is counted as backed up.
     */
    val lost: Set<ObjectId>,
    /** [lost] and [elsewhere], and photos whose copy left the phone with no sign that Drive has it: a job without keys cannot send these. */
    val notReady: Set<ObjectId>,
    /** Thumbnails that are not here, by their own id. Their items go up without one, as in a sync. */
    val noThumb: Set<ObjectId>,
    /**
     * §8.4: items on the list of what is only in a backup, whose piece this Drive does not have: they are in the set of
     * another account, or in a folder. Left out of everything written, as [lost] is, but the owner is not told that they
     * are gone: signing in to that account again makes them reachable.
     */
    val elsewhere: Set<ObjectId> = emptySet(),
    /** Step 2: items of another phone whose file is not on the set yet, as far as the last read knows ([UnlockedVaultV2.notCome]). Not [lost]. */
    val onItsWay: Set<ObjectId> = emptySet(),
) {
    /** What no record and no head may name now, and no backup waits for. */
    val neverSent: Set<ObjectId> get() = if (elsewhere.isEmpty()) lost else lost + elsewhere
}

/** §8.4: the items that are only in a backup, by the list alone: a file that is here all the same wins. */
internal fun ManifestV2.listedItems(): Set<ObjectId> =
    if (backupOnly.isEmpty()) emptySet() else backupOnly.flatMapTo(HashSet()) { h -> h.items.map { it.id } }

/** §8.4: the items that are away now: listed, and no file here. Readers skip them; they are not damaged. */
internal fun UnlockedVaultV2.awayItems(): Set<ObjectId> = manifest.listedItems().filterTo(HashSet()) { !hasContainer(it) }

/**
 * §26.14: the items that only the folder [place] has, so that it may not be let go of. Drive counts for an item when it is on for
 * [driveAccount] and the last sync since this unlock ended there, found the item's file and left this phone's note; the list
 * alone would go on naming a set that somebody deleted meanwhile. And that file must be [proven] ([alsoOnDrive], asked just before):
 * the sync knows no more of it than its length.
 */
internal fun UnlockedVaultV2.heldOnlyInFolder(place: String, driveAccount: String?, proven: Set<ObjectId>): Set<ObjectId> {
    val index = manifest
    val held = index.heldAt(BackupHold.FOLDER, place)
    val live = activeSync?.setId
    if (held.isEmpty() || live == null || !hasSyncedWith(live, driveAccount)) return held
    return held - index.heldAt(BackupHold.DRIVE, driveAccount) { it.setId == live }.filterTo(HashSet()) { it in onDriveForSure && it in proven }
}

/** §8.4: the listed items that the backup of this [kind] at [place] has; null: none is on. */
internal fun ManifestV2.heldAt(kind: Long, place: String?, which: (BackupHold) -> Boolean = { true }): Set<ObjectId> = if (place.isNullOrEmpty()) emptySet() else backupOnly
    .filter { it.kind == kind && it.place.equals(place, ignoreCase = kind == BackupHold.DRIVE) && which(it) }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }

/**
 * One listing of each of the two folders. [onDrive]: what the set holds, for a sync, which looks at every item; without it only what
 * still waits to be sent, or, in no set yet, everything. An item held here only as another phone's ([contentAbsent][com.cairnlabs.core.format.v2.SyncState.contentAbsent])
 * is no lost one, nor is one still to be taken in from the locked inbox. A file the listing lacks is asked for by its name
 * before it counts as gone: a folder that cannot be listed looks empty.
 */
internal fun UnlockedVaultV2.findFiles(index: ManifestV2 = manifest, onDrive: Map<String, Long>? = null): DriveFiles {
    val state = index.sync?.takeIf { !it.takenOver }
    val unsent = state?.unsentItems().orEmpty()
    val touched = state?.pending?.ops.orEmpty().mapNotNullTo(HashSet()) { it.targetItem }
    val absent = state?.contentAbsent.orEmpty().toHashSet()
    val copies = index.driveCopies()
    val there = driveHolds
    val listed = index.listedItems()
    val files = fsForSync.list(paths.files).toHashSet()
    val thumbs = fsForSync.list(paths.thumbs).toHashSet()
    val lost = HashSet<ObjectId>()
    val notReady = HashSet<ObjectId>()
    val noThumb = HashSet<ObjectId>()
    val elsewhere = HashSet<ObjectId>()
    val onItsWay = HashSet<ObjectId>()
    val coming = notCome - unsent
    for (item in index.items) {
        if (item.pendingFold != null) continue
        if (item.id in touched && SyncNames.thumb(item.thumbId) !in thumbs && !fsForSync.exists(paths.thumb(item.thumbId))) noThumb += item.thumbId
        // Asked before the next line: a listed item held as its smaller copy is on the list of those too.
        val away = item.id in listed && SyncNames.blob(item.id) !in files && !fsForSync.exists(paths.blob(item.id))
        if ((!away && item.id in absent) || (onDrive == null && state != null && item.id !in unsent)) continue
        val pieceId = copies[item.id]?.id ?: item.id
        val goesUpAs = SyncNames.blob(pieceId)
        if (goesUpAs in files || (if (onDrive != null) goesUpAs in onDrive else item.id in there) || fsForSync.exists(paths.blob(pieceId))) continue
        notReady += item.id
        if (away) elsewhere += item.id else if (SyncNames.blob(item.id) !in files && !fsForSync.exists(paths.blob(item.id))) {
            if (item.id in coming) onItsWay += item.id else lost += item.id
        }
    }
    return DriveFiles(lost, notReady, noThumb, elsewhere, onItsWay)
}

/**
 * Looks ([findFiles]) and remembers it, off the main thread. What cannot go up then stands last among the waiting changes, or
 * the record a lock seals would end before it ([sealOutbox]).
 */
internal fun UnlockedVaultV2.lookForFiles(onDrive: Map<String, Long>? = null): DriveFiles = change {
    findFiles(onDrive = onDrive).also { found ->
        driveFiles = found
        val state = activeSync ?: return@also
        val ops = state.pending?.ops.orEmpty()
        val order = pendingChanges(state) ?: return@also
        if (ops.none { it.targetItem != null && it.targetItem in found.notReady }) return@also
        val arranged = order.settle(ops)
        if (arranged != ops) commitIndex(manifest.copy(generation = manifest.generation + 1, sync = state.copy(pending = SyncChange(arranged))), recordSync = false)
    }
}

/** P36.18: how many items of this vault cannot be backed up, since their file is gone from the phone. Not on the main thread. */
fun UnlockedVaultV2.itemsLost(): Int {
    val lost = (driveFiles ?: lookForFiles()).lost
    return if (lost.isEmpty()) 0 else manifest.items.count { it.id in lost }
}

/** P36.18: something waits for Drive that a sync or a job could send, now or once its copy is made. */
fun UnlockedVaultV2.hasMoreForDrive(): Boolean {
    val never = driveFiles?.neverSent.orEmpty()
    return activeSync?.pending?.ops.orEmpty().any { it.targetItem == null || it.targetItem !in never }
}

package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.sync.SyncNames

/**
 * Cloud storage step 1c: the items [driveCount] does not count, one by one, by the same rules and from memory. [recorded] and
 * [originalsThere] as there. Where the index tells nothing yet, a job without keys sends the [sealed] list from its start, so
 * the first [recorded] of that are there; null: there is no such list, or it cannot be trusted. Where the index counts more
 * than was recorded, the newest are the doubtful ones. In doubt an item is in the answer.
 */
internal fun UnlockedVaultV2.notOnDrive(recorded: Int, originalsThere: Boolean, sealed: () -> List<ObjectId>?): Set<ObjectId> {
    val index = manifest
    val mayBe = index.items.filter(mayBeOnDrive(index, originalsThere)).map { it.id }
    val there = if (tellsOfDrive(index, originalsThere)) {
        mayBe.take(recorded).toHashSet()
    } else {
        val sent = sealed().orEmpty().take(recorded).toHashSet()
        mayBe.filterTo(HashSet()) { it in sent }
    }
    return index.items.mapNotNullTo(HashSet()) { item -> item.id.takeIf { it !in there } }
}

/**
 * Step 1c: the items whose file is not among [files], those of a list the backup folder has. One held here only as its smaller
 * copy goes to a folder as that copy (§26.10).
 */
internal fun UnlockedVaultV2.notAmong(files: Set<ObjectId>): Set<ObjectId> {
    val index = manifest
    val absent = index.sync?.contentAbsent.orEmpty().toHashSet()
    val copies = if (absent.isEmpty()) emptyMap() else index.driveCopies()
    return index.items.filter { it.pendingFold != null || !(it.id in files || (it.id in absent && copies[it.id]?.id in files)) }
        .mapTo(HashSet()) { it.id }
}

/**
 * Step 1c: of [items], the photos and videos of the grid whose file is on this phone. One that is missing, or only in a backup,
 * has nothing to send; one in Recently deleted is not in the grid. One listing of the folder; only what that lacks is asked
 * for by its name ([findFiles]). Not on the main thread.
 */
internal fun UnlockedVaultV2.picturesHere(items: Set<ObjectId>): Set<ObjectId> {
    val pictures = this.items.filter { it.id in items && (it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO) }
    if (pictures.isEmpty()) return emptySet()
    val files = fsForSync.list(paths.files).toHashSet()
    return pictures.filter { it.pendingFold != null || SyncNames.blob(it.id) in files || hasContainer(it.id) }.mapTo(HashSet()) { it.id }
}

/**
 * Step 1c: the files that [folder]'s own list for the set [setId] names and that are there; none when there is no such set. Null
 * when it does not say, as while its list is being replaced. Reads the folder once and changes nothing. Not on the main thread.
 */
internal fun UnlockedVaultV2.filesInFolder(folder: BackupDestination, setId: ObjectId): Set<ObjectId>? {
    val files = folder.readBack() ?: return emptySet()
    val named = piecesTheFolderNames(files, setId) ?: return null
    return named.filter { it in files.names }.mapNotNullTo(HashSet(), ::idOfBlob)
}

/** The item id in the name of a sealed file; null for a thumbnail's. */
internal fun idOfBlob(name: String): ObjectId? = name.removeSuffix(".blob").takeIf { it.length == 32 && it != name }
    ?.let { hex -> ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }) }

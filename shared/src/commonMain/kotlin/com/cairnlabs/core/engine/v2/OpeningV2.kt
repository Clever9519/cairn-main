package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.namesFile

/*
 * docs/DESIGN_CLOUD_2.md, part B, "at opening": what the open vault does with what a job without keys fetched for it. No network.
 * The order is [com.cairnlabs.core.backup.auto.DeviceSync.openFromLists]'s; the merge itself is [mergeLists].
 */

/**
 * The owner opened the vault, and its lists are merged first ([UnlockedVaultV2.listsFirst]). Main thread, before anything that sweeps can
 * be queued. [com.cairnlabs.core.backup.auto.DeviceSync.openFromLists] ends it, however that ends.
 */
fun UnlockedVaultV2.waitForLists() {
    listsFirst = true
}

/**
 * The previews and small files that the job left in [came], each opened whole with this vault's key and then copied into place, since the
 * two folders are on roots of their own. What does not open is thrown away and fetched again. What no item names is on its way
 * with a later record, unless [onDrive], the listing, has it no more. Whether anything came.
 *
 * An item whose file came is off the list, in one save after all of them. Stopped before that, the next unlock does it (§8.4).
 */
internal fun UnlockedVaultV2.putInWhatCame(came: LockedLists, onDrive: Map<String, Long>?): Boolean {
    // The previews first: with its file here and no preview, one would be made anew.
    val names = came.pieces().sortedBy { !it.endsWith(".thumb") }
    if (names.isEmpty()) return false
    val index = manifest
    val byPreview = index.items.associateBy { it.thumbId }
    val byId = index.items.associateBy { it.id }
    val byCopy = index.driveCopies().entries.associate { (id, copy) -> copy.id to (id to copy.plaintextSize) }
    var previews = false
    var files = false
    for (name in names) {
        ensureUnlocked()
        val piece = SyncNames.parse(name) as? SyncNames.Piece ?: continue
        val copyOf = if (piece.thumb) null else byCopy[piece.id]
        val item: ItemV2? = if (piece.thumb) byPreview[piece.id] else byId[piece.id] ?: copyOf?.let { byId[it.first] }
        if (item == null) {
            if (onDrive != null && name !in onDrive) came.dropPiece(name)
            continue
        }
        val here = if (piece.thumb) fsForSync.exists(paths.thumb(piece.id)) else fsForSync.exists(paths.blob(piece.id)) || hasContainer(item.id)
        if (!here) {
            val whole = try {
                if (piece.thumb) fetchPreview(came, name, piece.id)
                else fetch(name, piece.id, if (item.id == piece.id) item.plaintextSize else copyOf!!.second, came::openPiece)
            } catch (e: UnsupportedFormatVersionException) {
                continue // of a newer app: it waits for this one's update
            } catch (e: Exception) {
                // Most likely no room on the phone: the rest stays there for the next opening.
                ensureUnlocked()
                break
            }
            if (whole == true) {
                if (piece.thumb) {
                    previews = true
                    forgetCached(item.id)
                } else {
                    files = true
                }
            } else {
                came.dropBadPiece(name)
                continue
            }
        }
        came.dropPiece(name)
    }
    if (files) takeOffWhatIsHere()
    return previews || files
}

private class NoPreview : Exception()

/** As [fetch], for the preview [id]. */
private fun UnlockedVaultV2.fetchPreview(came: LockedLists, name: String, id: ObjectId): Boolean? {
    return putPreview(name, id, came.openPiece(name) ?: return null)
}

/** [source], the preview [id] as the backup has it, opened whole and then in its place. False if it does not open. */
internal fun UnlockedVaultV2.putPreview(name: String, id: ObjectId, source: FileSource): Boolean =
    source.use { theirs ->
        try {
            VaultPieces(fsForSync, paths).receive(
                name, theirs.size,
                read = { from, to ->
                    ensureUnlocked()
                    ByteArray((to - from + 1).toInt()).also { theirs.readFully(from, it, 0, it.size) }
                },
                check = { if (!opensAsPreview(it, id)) throw NoPreview() },
            )
            true
        } catch (e: NoPreview) {
            false
        }
    }

private fun UnlockedVaultV2.opensAsPreview(source: FileSource, id: ObjectId): Boolean = try {
    ContainerV2Reader.open(source, ItemKind.THUMBNAIL, ContainerContext.Vault(vaultId, area), id.toByteArray(), KeyRegionOpener.Wrapped(keys.thumbKey))
        .use { r -> r.readAll(ByteSink { _, _, _ -> ensureUnlocked() }) }
    true
} catch (e: VaultTamperedException) {
    false
} catch (e: IllegalStateException) {
    ensureUnlocked()
    throw e
}

/**
 * Step 6: the files and previews of this vault that the set lacks by its listing [onDrive], and that are here, go up with the next
 * record a job sends ([UnlockedVaultV2.driveLacks], [sealOutbox]). Every sync did that before step 2. How many items.
 *
 * Not what waits to be sent anyway, and nothing by a listing from before this phone's last record: what that record brought is not in it.
 */
internal fun UnlockedVaultV2.sendWhatDriveLacks(onDrive: Map<String, Long>, now: () -> Long): Int = change {
    driveLacks = emptySet()
    val state = activeSync?.takeIf { mayUseDriveSync } ?: return@change 0
    if (state.nextN > 1 && SyncNames.log(state.deviceId, state.nextN - 1) !in onDrive) return@change 0
    val index = manifest
    val unsent = state.unsentItems()
    val copies = index.driveCopies()
    val files = fsForSync.list(paths.files).toHashSet()
    val thumbs = fsForSync.list(paths.thumbs).toHashSet()
    val lacks = HashSet<String>()
    val items = HashSet<ObjectId>()
    for (item in index.items) {
        if (item.pendingFold != null || item.id in unsent) continue
        val file = SyncNames.blob(copies[item.id]?.id ?: item.id)
        val preview = SyncNames.thumb(item.thumbId)
        val some = listOfNotNull(file.takeIf { it !in onDrive && it in files }, preview.takeIf { it !in onDrive && it in thumbs })
        if (some.isEmpty()) continue
        lacks += some
        items += item.id
    }
    if (items.isEmpty()) return@change 0
    val said = state.pending?.ops.orEmpty().filter { it.namesFile }.mapNotNullTo(HashSet()) { it.targetItem }
    val next = LocalRecord.sayAgain(index, items - said, now(), ::pendingChanges)
    if (next !== index) commitIndex(next.copy(generation = index.generation + 1), recordSync = false)
    driveLacks = lacks
    items.size
}

/**
 * Step 2: the notes and the history among the items that are only in a backup, by the name of the file that has them. They are read
 * without asking, so the open vault wants them here: `backupset/wanted` is where a job would be told.
 */
internal fun UnlockedVaultV2.notesAway(): Set<String> {
    val index = manifest
    if (index.backupOnly.isEmpty()) return emptySet()
    val notes = index.items.filter { it.mediaType == ItemV2.MEDIA_NOTE || it.isHistoryItem }.mapTo(HashSet()) { it.id }
    return index.backupOnly.flatMap { it.items }.filter { it.id in notes && !hasContainer(it.id) }.mapTo(HashSet()) { SyncNames.blob(it.copy?.id ?: it.id) }
}

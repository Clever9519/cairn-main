package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.sync.SyncNames

/*
 * docs/PLAN_CLOUD_3.md, job 1: which items are only in a backup, for a whole vault at once. One pass over the list of §8.4, one listing of the folder, and never a
 * question to the disk for each item: after a restore the list can be as long as the vault.
 */

/**
 * An item that is only in a backup. [bytes]: the size of the file that would come down, as it is stored there: the original's where a backup has that, else the smaller
 * copy's. [onDrive]: a set on Google Drive has it, on whichever account; false: only a folder. Where that backup is (email, address) is not said.
 */
data class InCloud(val bytes: Long, val onDrive: Boolean)

/**
 * What the list says, by the index alone: a file that is here all the same is not known yet ([cloudItemsAway]). What is in Recently deleted is in it too. Never a
 * note, a journal page or the history: those come without asking (docs/PLAN_CLOUD_3.md, rule 9). */
internal fun ManifestV2.cloudItems(): Map<ObjectId, InCloud> {
    if (backupOnly.isEmpty()) return emptyMap()

    class Held(var original: Boolean, var copy: DriveCopy?, var onDrive: Boolean)

    val held = HashMap<ObjectId, Held>()
    for (hold in backupOnly) for (item in hold.items) {
        val h = held.getOrPut(item.id) { Held(original = false, copy = null, onDrive = false) }
        val copy = item.copy
        if (copy == null) h.original = true else if (h.copy == null) h.copy = copy
        if (hold.kind == BackupHold.DRIVE) h.onDrive = true
    }
    val found = HashMap<ObjectId, InCloud>(held.size * 2)
    for (item in items) {
        val h = held[item.id]?.takeIf { item.mediaType != ItemV2.MEDIA_NOTE && !item.isHistoryItem } ?: continue
        val size = h.copy?.takeIf { !h.original }?.plaintextSize ?: item.plaintextSize
        found[item.id] = InCloud(ContainerV2.containerSize(ItemKind.BLOB, size), h.onDrive)
    }
    return found
}

/**
 * [cloudItems] without those whose file is on this phone, the original or the smaller copy: a file that is here always wins. A copy that is only being looked at lies
 * elsewhere, so it does not count. One listing of the folder, and none when nothing is on the list. Not on the main thread.
 */
internal fun UnlockedVaultV2.cloudItemsAway(): Map<ObjectId, InCloud> {
    val index = manifest
    val listed = index.cloudItems()
    if (listed.isEmpty()) return listed
    val files = fsForSync.list(paths.files).toHashSet()
    val copies = index.driveCopies()
    return listed.filterKeys { id -> SyncNames.blob(id) !in files && copies[id]?.let { SyncNames.blob(it.id) in files } != true }
}

/** Whether [id] alone is on the list and not here. For many items [cloudItemsAway]. */
internal fun UnlockedVaultV2.isAway(id: ObjectId): Boolean = manifest.backupOnly.any { h -> h.items.any { it.id == id } } && !hasContainer(id)

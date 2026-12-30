package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.SetFiles
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.BroughtBack
import com.cairnlabs.core.engine.v2.FreeRefusal
import com.cairnlabs.core.engine.v2.FreeResult
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.alsoOnDrive
import com.cairnlabs.core.engine.v2.bringBackFromFolder
import com.cairnlabs.core.engine.v2.filesInFolder
import com.cairnlabs.core.engine.v2.freeToFolder
import com.cairnlabs.core.engine.v2.stillInFolder
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold

/**
 * §26.14 for the folder backup, as [DeviceSync] does it for Drive: files leave the phone while the folder keeps them, and come
 * back. No run copies to the folder meanwhile. Worker thread. [openFolder] opens the set of an id in the folder at an address.
 */
class FolderHolds(
    private val sets: BackupSets,
    private val states: AutoBackupStateStore,
    private val openFolder: (treeUri: String, setId: ByteArray) -> BackupDestination?,
) {
    /** **Nothing calls this before "Free up space" is built** (a source test). */
    fun takeOffPhone(vault: UnlockedVaultV2, items: Collection<ObjectId>): FreeResult {
        fun no(why: FreeRefusal) = FreeResult(emptySet(), items.toSet().size, why)
        if (closedTo(vault, sets.settle(vault))) return no(FreeRefusal.NotItsBackup)
        return BackupRun.besidesNoFolderRun {
            val state = states.read()
            val place = state.folder?.treeUri ?: return@besidesNoFolderRun no(FreeRefusal.BackupNotOn)
            if (sets.status(vault) != SetStatus.OWNED) return@besidesNoFolderRun no(FreeRefusal.BackupNotOn)
            val setId = sets.setIdHex()?.let(::idOf) ?: return@besidesNoFolderRun no(FreeRefusal.BackupNotOn)
            val folder = openFolder(place, setId.toByteArray()) ?: return@besidesNoFolderRun no(FreeRefusal.BackupNotOn)
            val driveIsOn = state.drive?.let { !it.deleting && it.account.isNotEmpty() } == true
            vault.freeToFolder(folder, setId, place, items, driveIsOn) { states.read().folder?.treeUri == place }
        } ?: no(FreeRefusal.Busy)
    }

    /** From the folder that is on now, and from the set there that the list names, which need not be the current one. Null: a run is at it. */
    fun bringBack(vault: UnlockedVaultV2, id: ObjectId): BroughtBack? = BackupRun.besidesNoFolderRun {
        val place = states.read().folder?.treeUri ?: return@besidesNoFolderRun BroughtBack.NOT_THERE
        if (closedTo(vault, sets.standing(vault))) return@besidesNoFolderRun BroughtBack.NOT_THERE
        var end = BroughtBack.NOT_THERE
        for (hold in vault.manifest.backupOnly) {
            if (hold.kind != BackupHold.FOLDER || hold.place != place || hold.items.none { it.id == id }) continue
            end = vault.bringBackFromFolder(openFolder(place, hold.setId.toByteArray()) ?: continue, id)
            if (end == BroughtBack.HERE) break
        }
        end
    }

    /**
     * Step 2, part A, for [CloudOpen]: a look at the set [setId] in the folder at [place], to read one item's file from; null: it has no
     * such set. It takes no turn, as [filesThere], and changes nothing. A folder that cannot be reached throws. Seconds, so never on `vault-io`.
     */
    internal fun filesToRead(place: String, setId: ObjectId): SetFiles? = openFolder(place, setId.toByteArray())?.readBack()

    /** The set that this phone's backup of [vault] is now, by its own bundle; null if that is not [vault]'s. */
    internal fun currentSet(vault: UnlockedVaultV2): ObjectId? = if (sets.owns(vault)) sets.setIdHex()?.let(::idOf) else null

    /** Of the listed items of [vault], those that the folder that is on now really has, for "turn off and delete" of Drive. None while a run is at it. */
    fun stillThere(vault: UnlockedVaultV2): Set<ObjectId> = BackupRun.besidesNoFolderRun {
        states.read().folder?.treeUri?.let { place -> vault.stillInFolder(place) { openFolder(place, it.toByteArray()) } }.orEmpty()
    }.orEmpty()

    /**
     * Of the items of [vault] that the folder that is on now holds, those whose file on Drive is proven too, before the folder is
     * let go of. None while a run is at it. It reads those files, so not on the main thread; without items in both it opens nothing.
     */
    fun alsoOnDrive(vault: UnlockedVaultV2): Set<ObjectId> = BackupRun.besidesNoFolderRun {
        states.read().folder?.treeUri?.let { place -> vault.alsoOnDrive(place) { openFolder(place, it.toByteArray()) } }.orEmpty()
    }.orEmpty()

    /**
     * Step 1c: the files that the folder that is on now has of its own list for [setId], for the grid's "not backed up yet"; null when it
     * cannot be told. It takes no turn, so it never keeps a run from starting: a list that opens is whole, and a file counts only
     * if the same look at the folder showed it. Reads the folder, so on a thread of its own.
     */
    fun filesThere(vault: UnlockedVaultV2, setId: ObjectId): Set<ObjectId>? {
        if (!sets.owns(vault)) return null
        val place = states.read().folder?.treeUri ?: return null
        return openFolder(place, setId.toByteArray())?.let { vault.filesInFolder(it, setId) }
    }

    private fun idOf(hex: String) = ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
}

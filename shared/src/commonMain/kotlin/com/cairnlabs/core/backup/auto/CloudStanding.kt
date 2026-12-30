package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.format.v2.BackupHold

/**
 * docs/DESIGN_CLOUD_2.md, "What the screens must be able to show", 4: how the open vault stands with what is only in its backup, as values. No screen shows it
 * yet. Null for a decoy, for an area whose backup this is not, and while the switch is off ([CLOUD_ITEMS]).
 *
 * @property checkedAt when the lists of the other phones were made that this vault has read since the unlock (ms); null: none since then.
 * @property onlyOnDrive how many items are not on this phone and are on Drive, on whichever account.
 * @property onlyInFolder how many are in a folder and nowhere else.
 * @property firstBackupGoesOn Drive backup is on, and this phone's first sync with its set has not ended: it was cut off, or is still to come.
 */
data class CloudStanding(val checkedAt: Long?, val onlyOnDrive: Int, val onlyInFolder: Int, val firstBackupGoesOn: Boolean)

/**
 * The one gate for whatever tells of items that are only in a backup ([cloudStanding], [Whereabouts]): the switch is [on], the phone's backup is this vault's ([owns]), and
 * it is no decoy. Anything else gets nothing, as if there were no backup.
 */
internal fun tellsOfCloud(vault: UnlockedVaultV2, owns: Boolean, on: Boolean): Boolean = on && owns && vault.mayUseDriveSync

/** Any thread, memory only. [owns]: the phone's backup is this vault's ([closedTo]). */
fun cloudStanding(vault: UnlockedVaultV2, state: AutoBackupState, view: DriveSyncView?, owns: Boolean, on: Boolean = CLOUD_ITEMS): CloudStanding? {
    if (!tellsOfCloud(vault, owns, on)) return null
    fun held(kind: Long) = vault.manifest.backupOnly.filter { it.kind == kind }.flatMapTo(HashSet()) { h -> h.items.map { it.id } }
    val drive = held(BackupHold.DRIVE)
    return CloudStanding(view?.checkedAt, drive.size, (held(BackupHold.FOLDER) - drive).size, state.drive?.let { !it.deleting && !it.synced } == true)
}

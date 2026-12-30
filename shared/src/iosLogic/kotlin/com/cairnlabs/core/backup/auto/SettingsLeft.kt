package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.session.isSurelyMain

/**
 * Whether [vault] may turn the backup to a folder on (iPhone, Owner 2026-12-29). The phone has one plain settings file for every vault. When the list that says whose
 * backup it is ([standing]) is lost or damaged, the settings of that backup stay behind ([saved]): the owner's folder, how often, when it last ran. Turning a folder on
 * would write over them, and only a decoy that the app can't tell apart (a decoy's own decoy, or one repaired without its index) gets as far as this. So while such
 * settings are left, only a vault that is surely the main one may, and as long as they can't be read, since they may be anybody's. The page then says what it says of
 * any folder it can't use, never why.
 *
 * The price: a main vault that can't prove itself (it or its decoy was repaired without an index) can't turn a folder on either once its list is lost too. A backup
 * file by hand still works there. It changes nothing by itself: the settings, the folder's bookmark and the copy stay as they are.
 *
 * A vault that shares its Drive backup is refused a folder a step later, with words of its own.
 */
fun mayTurnAFolderOn(vault: UnlockedVaultV2, standing: SetStatus, saved: AutoBackupStateStore.Intact): Boolean =
    vault.isSurelyMain || vault.activeSync != null || standing != SetStatus.NONE || when (saved) {
        AutoBackupStateStore.Intact.Missing -> true
        AutoBackupStateStore.Intact.Damaged -> false
        is AutoBackupStateStore.Intact.Present -> !saved.state.anyOn && saved.state.oldDriveSet == null
    }

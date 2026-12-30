package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.UnlockedVault
import com.cairnlabs.core.engine.VaultStore
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlock.RefusedChoiceWait
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform

/**
 * The iPhone's backup set and its repair, made here and not in the host, so that `IphoneRepairKeepsBackupTest` runs the very
 * wiring the app runs: a photo that is damaged on the phone may have its only good copy in the backup, and a repair, or a new
 * PIN with the recovery words ([RepairReason.FORGOT]), must not lose it there.
 */
internal fun iphoneBackupSets(store: BackupSetStore, states: AutoBackupStateStore, clock: () -> Long, beforeForget: () -> Unit): BackupSets =
    BackupSets(
        store = store,
        clock = clock,
        beforeForget = beforeForget,
        // As Android's App: what the set may drop, and which set a repaired or restored vault goes on with, depends on
        // where the backup is now. Without the folder, a list after a repair could leave out what only the old set had.
        folderNow = { states.read().folder?.treeUri },
        driveNow = { states.read().drive?.deleting == false },
        accountNow = { states.read().drive?.takeIf { !it.deleting }?.account },
        asksNow = { states.read().mayHaveToAsk(it) },
    )

internal fun iphoneRepairFlow(
    files: VaultFileSystem,
    sets: BackupSets,
    platform: UnlockPlatform,
    worker: (() -> Unit) -> Unit,
    main: (() -> Unit) -> Unit,
    calibrate: () -> Argon2idCalibration,
    reason: RepairReason,
    onRepaired: (RepairResultV2) -> Unit,
    onUpgrade: (UnlockedVault, SecretBytes) -> Unit,
    /** The attempt counter was damaged when a refused new PIN was counted: the auto-wipe stands down. */
    onCounterDamaged: () -> Unit = {},
    /** The host's one, so that leaving the reset and coming back does not skip a refused choice's wait. */
    refusedWait: RefusedChoiceWait = RefusedChoiceWait(),
): RepairFlow =
    RepairFlow(
        store = VaultStoreV2(files),
        legacy = VaultStore(files),
        onUpgrade = onUpgrade,
        kindStore = UnlockKindStore(files),
        platform = platform,
        worker = worker,
        main = main,
        calibrate = calibrate,
        reason = reason,
        onRepaired = onRepaired,
        // The backup folder may have the only good copy of what a repair leaves out.
        beforeLeavingOut = sets::keepInFolder,
        onCounterDamaged = onCounterDamaged,
        refusedWait = refusedWait,
    )

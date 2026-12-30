package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.AesGcmShim
import com.cairnlabs.core.crypto.EnclaveShim
import com.cairnlabs.core.crypto.IosHardwareKey
import com.cairnlabs.core.crypto.KeychainStore
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.iosVaultEraser
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.setup.IosSetupPlatform
import com.cairnlabs.core.setup.SetupPlatform
import com.cairnlabs.core.unlock.Fingerprint
import com.cairnlabs.core.unlock.IosFaceId
import com.cairnlabs.core.unlock.IosFaceIdSlot
import com.cairnlabs.core.unlock.IosUnlockPlatform
import com.cairnlabs.core.unlock.UnlockPlatform

/**
 * The iPhone's key pieces, made once by `IosStartup.launch` from the Keychain and the two Swift shims (P33.4), for the
 * app host (P33.6) to use. One [IosHardwareKey] and one [IosFaceIdSlot] serve every user of them.
 *
 * @param worker the vault's one serial queue (kept for the debug check, `IosDebugCheck`).
 */
internal class IosKeys(
    files: VaultFileSystem,
    val keychain: KeychainStore,
    /** Also the debug check page's (P33.0b, Debug builds only), which makes a throwaway key and stores nothing. */
    val enclave: EnclaveShim,
    aes: AesGcmShim,
    val worker: (() -> Unit) -> Unit,
) {
    val hardwareKey = IosHardwareKey(keychain, enclave)
    val faceIdSlot = IosFaceIdSlot(keychain, aes)
    val unlockPlatform: UnlockPlatform = IosUnlockPlatform(hardwareKey, faceIdSlot)
    val setupPlatform: SetupPlatform = IosSetupPlatform(hardwareKey)
    val fingerprint: Fingerprint = IosFaceId(files, faceIdSlot, worker)

    /** The full erase and the auto-wipe: every Keychain item of the app goes (P33.4 decision 3). */
    val eraser: VaultEraser = iosVaultEraser(files, keychain) { forgetBackups() }

    /** Set at launch: the backup set and the folder's saved permission go inside the erase, so one cut short takes them too. */
    var forgetBackups: () -> Unit = {}
}

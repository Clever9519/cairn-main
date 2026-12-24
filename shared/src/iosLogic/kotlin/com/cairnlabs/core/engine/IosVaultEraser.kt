package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.KeychainStore
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The full erase's and the auto-wipe's eraser on iPhone, as `androidVaultEraser` is on Android: [VaultEraser], whose
 * key step deletes **every Keychain item of the app** ([KeychainStore.deleteAll]; P33.4 decision 3), the Enclave key's
 * wrapped form and the Face ID key among them. `IosStartup` also uses it at launch to finish an erase cut short.
 *
 * The duress erase (VAULT_FORMAT §13, W-7) does not come here: it keeps both items, as Android keeps both keys (the
 * decoy needs the Enclave key; slot 2 is made random, so the face opens nothing).
 */
internal fun iosVaultEraser(files: VaultFileSystem, keychain: KeychainStore, forgetBackups: () -> Unit = {}): VaultEraser =
    VaultEraser(files, deleteKeys = {
        keychain.deleteAll()
        // P33.12: back to asking about originals. A failure here must not stop the erase.
        runCatching { com.cairnlabs.core.files.OriginalsChoice(files).delete() }
        // P33.22: Get Started's ticks, so nothing says that a vault was here.
        runCatching { com.cairnlabs.core.guide.GuideStore(files).delete() }
        // P33.14a: before the erase counts as done, so one the app was killed in takes them at the next launch.
        runCatching(forgetBackups)
    })

package com.cairnlabs.core.settings

import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.io.VaultFileSystem

/**
 * About security's figures: the unlock Argon2id cost written in the open vault's `vault.hdr` (format 3, the only
 * one an open vault has), and where the device key lives ([keyStorage]; a failure to ask shows as not checked, and
 * the cost still shows). Reads the header's unencrypted prefix; no key work.
 */
internal fun readProtectionInfo(fs: VaultFileSystem, keyStorage: () -> HardwareSecurityLevel?): ProtectionInfo {
    val p = HeaderV2.decode(fs.readBytes("vault/vault.hdr")).unlockParameters
    return ProtectionInfo(runCatching(keyStorage).getOrNull(), p.memLimit, p.opsLimit)
}

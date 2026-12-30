package com.cairnlabs.core.crypto

/**
 * The pattern-to-unlock-key derivation of docs/VAULT_FORMAT.md §3.2:
 *
 * ```
 * pattern_key     = Argon2id(pattern_bytes, unlock_salt, unlock_opslimit, unlock_memlimit)
 * hardware_secret = HardwareSecret("com.cairn.studio/hw-secret/v1" || vault_id || pattern_key)
 * unlock_key      = BLAKE2b(key = hardware_secret, message = "vault/unlock/v2" || vault_id || pattern_key)
 * ```
 *
 * `pattern_key` goes into the hardware call, so every candidate pattern needs
 * the device, not just the first; and into the last step, so the pattern binds
 * the unlock key even if the hardware call ignored part of its input (N-4).
 * Every intermediate value is wiped before this returns, success or failure.
 */
object UnlockPath {

    /**
     * Derives the unlock key from [patternBytes] (§3.2: dot indices 0–8, or PIN
     * digits as ASCII). The caller still owns [patternBytes] and wipes it.
     * The §2.1 Argon2id bounds are enforced before anything runs.
     *
     * @throws HardwareSecretUnavailableException if the hardware key is gone.
     */
    fun deriveUnlockKey(
        patternBytes: ByteArray,
        vaultId: ByteArray,
        unlockSalt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        hardwareSecret: HardwareSecret,
    ): SecretBytes {
        require(patternBytes.isNotEmpty()) { "an empty pattern is not a pattern" }
        val patternKey = VaultCrypto.deriveKeyFromPassword(patternBytes, unlockSalt, opsLimit, memLimit)
        try {
            val input = VaultCrypto.hardwareSecretInput(vaultId, patternKey)
            try {
                val secret = hardwareSecret.compute(input)
                try {
                    check(secret.size == VaultCrypto.KEY_BYTES) {
                        "hardware secret must be ${VaultCrypto.KEY_BYTES} bytes, was ${secret.size}"
                    }
                    return VaultCrypto.deriveUnlockKey(secret, vaultId, patternKey)
                } finally {
                    secret.close()
                }
            } finally {
                VaultCrypto.wipe(input)
            }
        } finally {
            patternKey.close()
        }
    }
}

package com.cairnlabs.core.crypto

/**
 * Where the iPhone's Enclave key is made, found and deleted (VAULT_FORMAT §25.2; P33.4 plan §2), as
 * `AndroidKeystoreHardwareSecret`'s companion is on Android.
 *
 * - **Made only** by [getOrCreate]: at vault creation (`SetupPlatform.hardwareSecret()`) and by a recovery-words reset
 *   (`UnlockPlatform.deviceKeyForReset()`), and only when the Keychain says the item is not there.
 * - **Never at unlock:** [existing] makes nothing and reads nothing; [IosEnclaveHardwareSecret.compute] reports a key that
 *   is gone. A key made at unlock would turn "gone" into a wrong guess, and count it.
 * - One key serves any vault, as on Android: the input includes `vault_id`.
 */
class IosHardwareKey(
    private val keychain: KeychainStore,
    private val enclave: EnclaveShim,
) {
    /** At unlock: the key that must already exist. Makes nothing; a missing key shows in [HardwareSecret.compute]. */
    fun existing(): IosEnclaveHardwareSecret = IosEnclaveHardwareSecret(keychain, enclave)

    /**
     * At vault creation and a recovery-words reset: the existing key, or a new one **only if the Keychain says there is
     * none**. Worker thread.
     *
     * @throws NoSecureEnclaveException if a key is needed and the phone has no Secure Enclave (no vault, §25.2).
     * @throws HardwareSecretTemporarilyUnavailableException if the Keychain or the Enclave could not answer (a locked
     *   phone, for one); nothing is made then.
     */
    fun getOrCreate(): IosEnclaveHardwareSecret {
        when (val status = keychain.probe(KeychainCodes.ACCOUNT_DEVICE_KEY)) {
            KeychainCodes.SUCCESS -> return existing()
            KeychainCodes.ITEM_NOT_FOUND -> create()
            else -> throw HardwareSecretTemporarilyUnavailableException(EnclaveFailures.KeychainFailure(status))
        }
        return existing()
    }

    /** Deletes the key's Keychain item, which leaves the Enclave key unusable. Returns the `OSStatus`. */
    fun delete(): Int = keychain.delete(KeychainCodes.ACCOUNT_DEVICE_KEY)

    private fun create() {
        if (!enclave.isAvailable()) throw NoSecureEnclaveException()
        val failure = IntArray(2)
        val wrapped = enclave.createKey(failure)
            ?: throw if (failure[0] == EnclaveCodes.DOMAIN_NO_ENCLAVE) {
                NoSecureEnclaveException()
            } else {
                HardwareSecretTemporarilyUnavailableException(EnclaveFailures.EnclaveFailure(failure[0], failure[1]))
            }
        try {
            if (wrapped.isEmpty()) throw HardwareSecretTemporarilyUnavailableException()
            val status = keychain.write(KeychainCodes.ACCOUNT_DEVICE_KEY, wrapped, KeychainCodes.PROTECTION_DEVICE_KEY)
            if (status != KeychainCodes.SUCCESS) {
                runCatching { keychain.delete(KeychainCodes.ACCOUNT_DEVICE_KEY) }
                throw HardwareSecretTemporarilyUnavailableException(EnclaveFailures.KeychainFailure(status))
            }
        } finally {
            VaultCrypto.wipe(wrapped)
        }
    }
}

/** This iPhone has no Secure Enclave, so it cannot keep a vault (VAULT_FORMAT §25.2). There is no fallback. */
class NoSecureEnclaveException : Exception("This iPhone cannot keep a vault: it has no Secure Enclave.")

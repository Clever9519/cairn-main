package com.cairnlabs.core.crypto

/**
 * Sorts a failure of the iPhone's hardware secret into "the key is gone" or "try again" (VAULT_FORMAT §25.2; review
 * finding 6). Neither is ever a wrong guess. Returns the exception; the caller throws it.
 *
 * - **Gone** ([HardwareSecretUnavailableException]), only the 12 words help: the Keychain says the item is not there
 *   ([KeychainCodes.ITEM_NOT_FOUND]), or the Enclave says the key is not its own. **That Enclave list starts empty**: which
 *   CryptoKit errors mean it is learnt from the §25.6 phone check (item deleted, garbled wrapped key, locked phone), and
 *   added to [ENCLAVE_GONE] then.
 * - **Temporary** ([HardwareSecretTemporarilyUnavailableException]): everything else, a locked phone included, and
 *   anything unknown. Retrying costs nothing; wrongly saying the key is gone sends the owner to the 12 words for no reason.
 *
 * Only failures **before `Z` exists** come here: after it, [IosEnclaveHardwareSecret] throws [GuessSpentException].
 */
object EnclaveFailures {

    /** `[domain, code]` pairs from [EnclaveCodes] that mean the Enclave does not know the key. Empty until the phone check. */
    private val ENCLAVE_GONE: Set<Pair<Int, Int>> = emptySet()

    /** A failed read of the Enclave key's Keychain item, by its `OSStatus`. */
    fun keychain(status: Int): Exception =
        if (status == KeychainCodes.ITEM_NOT_FOUND) {
            HardwareSecretUnavailableException()
        } else {
            HardwareSecretTemporarilyUnavailableException(KeychainFailure(status))
        }

    /** A failed [EnclaveShim.agree], by the `[domain, code]` it reported. No valid candidate is temporary (§25.1). */
    fun enclave(domain: Int, code: Int): Exception =
        if ((domain to code) in ENCLAVE_GONE) {
            HardwareSecretUnavailableException(EnclaveFailure(domain, code))
        } else {
            HardwareSecretTemporarilyUnavailableException(EnclaveFailure(domain, code))
        }

    /** The cause kept for a Keychain failure: the status only, which is not secret. */
    class KeychainFailure(val status: Int) : Exception("Keychain status $status")

    /** The cause kept for an Enclave failure: where it came from and its number, neither secret. */
    class EnclaveFailure(val domain: Int, val code: Int) : Exception("Enclave failure $domain/$code")
}

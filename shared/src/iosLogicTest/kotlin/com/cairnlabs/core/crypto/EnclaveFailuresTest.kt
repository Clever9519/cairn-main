package com.cairnlabs.core.crypto

import kotlin.test.Test
import kotlin.test.assertIs

/** [EnclaveFailures] (VAULT_FORMAT §25.2, review finding 6): gone only when certain, everything else temporary. */
class EnclaveFailuresTest {

    @Test
    fun onlyAnItemThatIsNotThereIsGone() {
        assertIs<HardwareSecretUnavailableException>(EnclaveFailures.keychain(KeychainCodes.ITEM_NOT_FOUND))
    }

    @Test
    fun everyOtherKeychainStatusIsTemporary() {
        val others = listOf(
            KeychainCodes.INTERACTION_NOT_ALLOWED, // a locked phone
            KeychainCodes.AUTH_FAILED,
            KeychainCodes.USER_CANCELED,
            KeychainCodes.DUPLICATE_ITEM,
            -34018, // no entitlement
            KeychainCodes.SUCCESS, // a read that said success and gave nothing
            Int.MIN_VALUE, 1, 99_999,
        )
        for (status in others) assertIs<HardwareSecretTemporarilyUnavailableException>(EnclaveFailures.keychain(status), "status $status")
    }

    @Test
    fun theEnclaveGoneListStartsEmptySoEveryEnclaveFailureIsTemporary() {
        val domains = listOf(
            EnclaveCodes.DOMAIN_NO_VALID_POINT, EnclaveCodes.DOMAIN_NO_ENCLAVE, EnclaveCodes.DOMAIN_CRYPTOKIT,
            EnclaveCodes.DOMAIN_OSSTATUS, EnclaveCodes.DOMAIN_BAD_ARGUMENT, EnclaveCodes.DOMAIN_OTHER,
            EnclaveCodes.DOMAIN_CORECRYPTO, EnclaveCodes.DOMAIN_TOKENKIT, EnclaveCodes.DOMAIN_LOCALAUTH, 0, 10, 77, -1,
        )
        // -3 and -9 are TKErrorCodeCorruptedData and TKErrorCodeObjectNotFound; -2, -4, -5 are LocalAuthentication's
        // cancels and its failure: unknown until the §25.6 phone check, so temporary.
        val codes = listOf(0, 1, 2, 3, 4, 5, 6, 7, -2, -3, -4, -5, -9, KeychainCodes.ITEM_NOT_FOUND, -1, Int.MAX_VALUE, Int.MIN_VALUE)
        for (d in domains) for (c in codes) {
            assertIs<HardwareSecretTemporarilyUnavailableException>(EnclaveFailures.enclave(d, c), "$d/$c")
        }
    }

    @Test
    fun theCauseCarriesOnlyNumbers() {
        val e = EnclaveFailures.enclave(EnclaveCodes.DOMAIN_CRYPTOKIT, 3)
        val cause = assertIs<EnclaveFailures.EnclaveFailure>(e.cause)
        kotlin.test.assertEquals("Enclave failure 3/3", cause.message)
    }
}

package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [IosHardwareKey] (VAULT_FORMAT §25.2; P33.4 plan §2): the key is made only at vault creation and a reset, only when the
 * Keychain says there is none, and never at unlock.
 */
class IosHardwareKeyTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val input = ByteArray(VaultCrypto.HW_SECRET_INPUT_BYTES) { (it + 9).toByte() }
    private val keychain = FakeKeychain()
    private val enclave = FakeEnclave()
    private val key = IosHardwareKey(keychain, enclave)

    @Test
    fun aKeyIsMadeWhenThereIsNoneAndSavedThisDeviceOnly() {
        key.getOrCreate()
        assertEquals(1, enclave.keysMade)
        assertEquals(listOf(KeychainCodes.ACCOUNT_DEVICE_KEY to KeychainCodes.PROTECTION_DEVICE_KEY), keychain.writes)
        assertContentEquals(enclave.wrapped(), keychain.items.getValue(KeychainCodes.ACCOUNT_DEVICE_KEY).value)
        key.existing().compute(input).close()
    }

    @Test
    fun anExistingKeyIsKeptNotMadeAgain() {
        key.getOrCreate()
        val first = key.existing().compute(input).bytes()
        key.getOrCreate()
        assertEquals(1, enclave.keysMade, "a second vault or a reset reuses the key")
        assertContentEquals(first, key.existing().compute(input).bytes())
    }

    @Test
    fun aKeyIsNeverMadeAtUnlock() {
        val atUnlock = key.existing()
        assertFailsWith<HardwareSecretUnavailableException> { atUnlock.compute(input) }
        assertFailsWith<HardwareSecretUnavailableException> { key.existing().compute(input) }
        assertEquals(0, enclave.keysMade)
        assertTrue(keychain.writes.isEmpty(), "nothing written at unlock")
    }

    @Test
    fun aKeychainThatCannotSayMakesNothing() {
        for (status in listOf(KeychainCodes.INTERACTION_NOT_ALLOWED, KeychainCodes.AUTH_FAILED, -34018)) {
            keychain.readStatus[KeychainCodes.ACCOUNT_DEVICE_KEY] = status
            assertFailsWith<HardwareSecretTemporarilyUnavailableException>("status $status") { key.getOrCreate() }
        }
        assertEquals(0, enclave.keysMade, "a locked phone never leads to a new key")
    }

    @Test
    fun noSecureEnclaveMeansNoVault() {
        enclave.available = false
        assertFailsWith<NoSecureEnclaveException> { key.getOrCreate() }
        enclave.available = true
        enclave.createFailure = EnclaveCodes.DOMAIN_NO_ENCLAVE to 0
        assertFailsWith<NoSecureEnclaveException> { key.getOrCreate() }
        assertTrue(keychain.items.isEmpty())
    }

    @Test
    fun aFailedCreateOrSaveIsTemporaryAndLeavesNothing() {
        enclave.createFailure = EnclaveCodes.DOMAIN_CRYPTOKIT to 2
        assertFailsWith<HardwareSecretTemporarilyUnavailableException> { key.getOrCreate() }
        assertTrue(keychain.items.isEmpty())

        enclave.createFailure = null
        keychain.writeStatus = KeychainCodes.INTERACTION_NOT_ALLOWED
        assertFailsWith<HardwareSecretTemporarilyUnavailableException> { key.getOrCreate() }
        assertTrue(keychain.items.isEmpty())
        assertTrue(KeychainCodes.ACCOUNT_DEVICE_KEY in keychain.deletes, "a half-saved item is removed")
    }

    @Test
    fun theWrappedKeyIsWipedAfterSaving() {
        val made = mutableListOf<ByteArray>()
        val watching = object : EnclaveShim by enclave {
            override fun createKey(failureOut: IntArray): ByteArray? = enclave.createKey(failureOut)?.also { made += it }
        }
        IosHardwareKey(keychain, watching).getOrCreate()
        assertTrue(made.single().allZero())
        assertContentEquals(enclave.wrapped(), keychain.items.getValue(KeychainCodes.ACCOUNT_DEVICE_KEY).value, "the Keychain kept its own copy")
    }

    @Test
    fun deleteRemovesTheItem() {
        key.getOrCreate()
        assertEquals(KeychainCodes.SUCCESS, key.delete())
        assertFailsWith<HardwareSecretUnavailableException> { key.existing().compute(input) }
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, key.delete())
    }
}

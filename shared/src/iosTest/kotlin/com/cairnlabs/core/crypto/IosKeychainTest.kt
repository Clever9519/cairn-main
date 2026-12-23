package com.cairnlabs.core.crypto

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * P33.4: [IosKeychain] against the simulator's real Keychain, on test accounts of its own. The Face ID item needs an
 * enrolled face, so it is checked on the iPhone (docs/ios/CHECKS.md), not here.
 *
 * A test binary may get no Keychain without an app (`errSecMissingEntitlement`, -34018, or `errSecNotAvailable`, -25291,
 * which the Codemagic simulator gave on 2026-12-16: Kotlin/Native tests run as a plain process, not an app). Then each test
 * prints [UNAVAILABLE_MARKER] and stops, and the check moves to the app's run (P33.6), as the P33.4 plan §6 says. It
 * does not pass silently: .github/workflows/ios-keys.yml looks for the marker in the test results and puts a warning on
 * the run and in its summary.
 */
class IosKeychainTest {

    private val keychain = IosKeychain()
    private val account = "vault.test.ios.v1"
    private val other = "vault.test2.ios.v1"

    @AfterTest
    fun tearDown() {
        keychain.delete(account)
        keychain.delete(other)
    }

    /** False, with a note, when the simulator gives this binary no Keychain. */
    private fun keychainReachable(): Boolean {
        val status = keychain.write(account, byteArrayOf(1), KeychainCodes.PROTECTION_DEVICE_KEY)
        keychain.delete(account)
        if (status == MISSING_ENTITLEMENT || status == NOT_AVAILABLE) {
            println("$UNAVAILABLE_MARKER IosKeychainTest: no Keychain for a test binary ($status); checked in the app's run instead")
            return false
        }
        assertEquals(KeychainCodes.SUCCESS, status)
        return true
    }

    @Test
    fun writeReadProbeDelete() {
        if (!keychainReachable()) return
        val value = ByteArray(300) { (it * 7).toByte() }
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, keychain.probe(account))
        assertEquals(KeychainCodes.SUCCESS, keychain.write(account, value, KeychainCodes.PROTECTION_DEVICE_KEY))
        assertEquals(KeychainCodes.SUCCESS, keychain.probe(account))
        val status = IntArray(1) { 99 }
        assertContentEquals(value, keychain.read(account, null, status))
        assertEquals(KeychainCodes.SUCCESS, status[0])
        assertEquals(KeychainCodes.SUCCESS, keychain.delete(account))
        assertNull(keychain.read(account, null, status))
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, status[0])
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, keychain.delete(account))
    }

    @Test
    fun writeReplacesTheOldValue() {
        if (!keychainReachable()) return
        assertEquals(KeychainCodes.SUCCESS, keychain.write(account, byteArrayOf(1, 2, 3), KeychainCodes.PROTECTION_DEVICE_KEY))
        assertEquals(KeychainCodes.SUCCESS, keychain.write(account, byteArrayOf(4, 5), KeychainCodes.PROTECTION_DEVICE_KEY))
        val status = IntArray(1)
        assertContentEquals(byteArrayOf(4, 5), keychain.read(account, null, status))
    }

    @Test
    fun accountsAreSeparate() {
        if (!keychainReachable()) return
        keychain.write(account, byteArrayOf(1), KeychainCodes.PROTECTION_DEVICE_KEY)
        keychain.write(other, byteArrayOf(2), KeychainCodes.PROTECTION_DEVICE_KEY)
        keychain.delete(account)
        val status = IntArray(1)
        assertContentEquals(byteArrayOf(2), keychain.read(other, null, status))
    }

    @Test
    fun deleteAllRemovesEveryItem() {
        if (!keychainReachable()) return
        keychain.write(account, byteArrayOf(1), KeychainCodes.PROTECTION_DEVICE_KEY)
        keychain.write(other, byteArrayOf(2), KeychainCodes.PROTECTION_DEVICE_KEY)
        assertEquals(KeychainCodes.SUCCESS, keychain.deleteAll())
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, keychain.probe(account))
        assertEquals(KeychainCodes.ITEM_NOT_FOUND, keychain.probe(other))
        assertEquals(KeychainCodes.SUCCESS, keychain.deleteAll(), "nothing left is still done")
    }

    @Test
    fun badArgumentsAreStatusesNotExceptions() {
        val status = IntArray(1)
        assertNull(keychain.read(account, "not an LAContext", status))
        assertEquals(IosKeychain.PARAM, status[0])
        assertEquals(IosKeychain.PARAM, keychain.write(account, byteArrayOf(1), 99))
    }

    private companion object {
        const val MISSING_ENTITLEMENT = -34018
        const val NOT_AVAILABLE = -25291

        /** The fixed line the workflow looks for. Changing it means changing ios-keys.yml too. */
        const val UNAVAILABLE_MARKER = "KEYCHAIN-UNAVAILABLE-IN-TEST"
    }
}

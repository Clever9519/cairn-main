package com.cairnlabs.core.crypto

import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyStore
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The real Android Keystore key of docs/VAULT_FORMAT.md §3.3, on a device.
 * Uses its own aliases so a developer's real `vault.hw.v2` is never touched.
 */
class KeystoreHardwareSecretTest {

    private val alias = "vault.test.hw"
    private val rfcAlias = "vault.test.rfc4231"

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AndroidKeystoreHardwareSecret.delete(alias)
        AndroidKeystoreHardwareSecret.delete(rfcAlias)
    }

    @AfterTest
    fun tearDown() {
        AndroidKeystoreHardwareSecret.delete(alias)
        AndroidKeystoreHardwareSecret.delete(rfcAlias)
    }

    @Test
    fun keyIsCreatedAndItsLocationReported() {
        val secret = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val level = secret.securityLevel
        println("P4.1 device: hardware secret security level = $level")
        assertTrue(level in HardwareSecurityLevel.entries)
    }

    @Test
    fun outputIs32BytesDeterministicAndInputDependent() {
        val secret = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val a = secret.compute("input one".encodeToByteArray())
        val b = secret.compute("input one".encodeToByteArray())
        val c = secret.compute("input two".encodeToByteArray())
        assertEquals(32, a.size)
        assertTrue(a.contentEquals(b))
        assertFalse(a.contentEquals(c))
        listOf(a, b, c).forEach { it.close() }
    }

    /** The key persists: a later instance computes the same value, and getOrCreate reuses it. */
    @Test
    fun keyPersistsAcrossInstances() {
        val first = AndroidKeystoreHardwareSecret.getOrCreate(alias).compute(byteArrayOf(1, 2, 3))
        val again = AndroidKeystoreHardwareSecret.existing(alias).compute(byteArrayOf(1, 2, 3))
        val reused = AndroidKeystoreHardwareSecret.getOrCreate(alias).compute(byteArrayOf(1, 2, 3))
        assertTrue(first.contentEquals(again))
        assertTrue(first.contentEquals(reused))
        listOf(first, again, reused).forEach { it.close() }
    }

    /** After a factory reset the key is gone: unlock reports that, and never makes a new key. */
    @Test
    fun missingKeyIsReportedAndNeverRecreated() {
        assertFailsWith<HardwareSecretUnavailableException> { AndroidKeystoreHardwareSecret.existing(alias) }
        val held = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        AndroidKeystoreHardwareSecret.delete(alias)
        assertFailsWith<HardwareSecretUnavailableException> { held.compute(byteArrayOf(1)) }
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias))
    }

    /**
     * The Keystore computes standard HMAC-SHA256: RFC 4231 test cases 1 and 3,
     * with their known keys imported under a test-only alias.
     */
    @Test
    fun keystoreHmacMatchesRfc4231() {
        fun keystoreHmac(key: ByteArray, data: ByteArray): String {
            AndroidKeystoreHardwareSecret.delete(rfcAlias)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.setEntry(
                rfcAlias,
                KeyStore.SecretKeyEntry(SecretKeySpec(key, KeyProperties.KEY_ALGORITHM_HMAC_SHA256)),
                KeyProtection.Builder(KeyProperties.PURPOSE_SIGN).build(),
            )
            return AndroidKeystoreHardwareSecret.existing(rfcAlias).compute(data).use { it.toHex() }
        }
        assertEquals(
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            keystoreHmac(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray()),
        )
        assertEquals(
            "773ea91e36800e46854db8ebd09181a72959098b3ef8c122d9635514ced565fe",
            keystoreHmac(ByteArray(20) { 0xaa.toByte() }, ByteArray(50) { 0xdd.toByte() }),
        )
    }

    /** §3.2 end to end with the real Keystore: the unlock slot opens only with the right pattern and vault. */
    @Test
    fun unlockSlotOpensOnlyWithTheRightPatternOnThisDevice() {
        val hw = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val vaultId = VaultCrypto.randomBytes(16)
        val salt = VaultCrypto.randomBytes(16)
        val ops = VaultCrypto.OPSLIMIT_MIN
        val mem = VaultCrypto.MEMLIMIT_MIN
        val pattern = byteArrayOf(0, 3, 6, 7, 8, 5)
        fun unlock(p: ByteArray, vid: ByteArray = vaultId) = UnlockPath.deriveUnlockKey(p, vid, salt, ops, mem, hw)

        VaultKeys.create().use { keys ->
            val slot = unlock(pattern).closing { key ->
                keys.useVmk { vmk -> KeySlots.seal(key, vmk, vaultId, 0, salt, ops, mem) }
            }
            unlock(pattern).closing { key ->
                val vmk = KeySlots.open(key, slot, vaultId, 0, salt, ops, mem)
                assertTrue(vmk != null && keys.useVmk { vmk.contentEquals(it) })
                vmk?.close()
            }
            unlock(byteArrayOf(0, 3, 6, 7, 8, 4)).closing { wrong ->
                assertEquals(null, KeySlots.open(wrong, slot, vaultId, 0, salt, ops, mem))
            }
            val otherVault = VaultCrypto.randomBytes(16)
            unlock(pattern, otherVault).closing { other ->
                assertEquals(null, KeySlots.open(other, slot, vaultId, 0, salt, ops, mem))
            }
        }
    }
}

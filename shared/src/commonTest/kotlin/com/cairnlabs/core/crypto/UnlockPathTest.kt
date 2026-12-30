package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The §3.2 unlock path with a stand-in hardware secret. The real Keystore runs
 * in the device tests; here the point is the derivation and the wiping.
 */
class UnlockPathTest {

    /** Keyed BLAKE2b under a fixed key: deterministic, input-dependent, like the Keystore HMAC. */
    private class FakeHardwareSecret(private val key: ByteArray = ByteArray(32) { 7 }) : HardwareSecret {
        var calls = 0
        val inputs = mutableListOf<ByteArray>()
        var unavailable = false
        override val securityLevel = HardwareSecurityLevel.SOFTWARE
        override fun compute(input: ByteArray): SecretBytes {
            if (unavailable) throw HardwareSecretUnavailableException()
            calls++
            inputs += input // the live array, to check it is wiped afterwards
            return SecretBytes.of(key).closing { VaultCrypto.keyedHash(input, it) }
        }
    }

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val salt = ByteArray(16) { (it + 40).toByte() }
    private val pattern = byteArrayOf(0, 1, 2, 5, 8, 7)
    private val ops = VaultCrypto.OPSLIMIT_MIN
    private val mem = VaultCrypto.MEMLIMIT_MIN

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun derive(p: ByteArray = pattern, hw: HardwareSecret = FakeHardwareSecret(), vid: ByteArray = vaultId) =
        UnlockPath.deriveUnlockKey(p, vid, salt, ops, mem, hw)

    /** The three steps of §3.2, computed by hand and compared. */
    @Test
    fun followsTheSpecDerivation() {
        val hw = FakeHardwareSecret()
        val expected = VaultCrypto.deriveKeyFromPassword(pattern, salt, ops, mem).closing { patternKey ->
            val input = "com.cairn.studio/hw-secret/v1".encodeToByteArray() + vaultId +
                patternKey.copyToUnmanagedByteArray()
            FakeHardwareSecret().compute(input).closing { secret ->
                VaultCrypto.keyedHash(
                    "vault/unlock/v2".encodeToByteArray() + vaultId + patternKey.copyToUnmanagedByteArray(),
                    secret,
                )
            }
        }
        derive(hw = hw).closing { assertTrue(it.contentEquals(expected)) }
        assertEquals(1, hw.calls, "exactly one hardware call per attempt")
        expected.close()
    }

    /**
     * N-4: a Keystore that ignored the end of its input would return the same
     * secret for every pattern. The pattern must still decide the unlock key,
     * so a wrong pattern cannot open the slot.
     */
    @Test
    fun aKeystoreThatIgnoresItsInputStillNeedsTheRightPattern() {
        val ignoresInput = object : HardwareSecret {
            override val securityLevel = HardwareSecurityLevel.SOFTWARE
            override fun compute(input: ByteArray) = SecretBytes.of(ByteArray(32) { 9 })
        }
        val wrong = byteArrayOf(0, 1, 2, 5, 8, 6)
        VaultKeys.create().use { keys ->
            val slot = derive(pattern, ignoresInput).closing { right ->
                keys.useVmk { vmk -> KeySlots.seal(right, vmk, vaultId, 0, salt, ops, mem) }
            }
            derive(wrong, ignoresInput).closing { other ->
                assertNull(KeySlots.open(other, slot, vaultId, 0, salt, ops, mem), "a wrong pattern opened the slot")
            }
        }
    }

    @Test
    fun isDeterministicAndDependsOnPatternVaultAndHardware() {
        val a = derive()
        val b = derive()
        val otherPattern = derive(p = byteArrayOf(0, 1, 2, 5, 8, 6))
        val otherVault = derive(vid = ByteArray(16))
        val otherDevice = derive(hw = FakeHardwareSecret(ByteArray(32) { 9 }))
        assertTrue(a.contentEquals(b))
        for (k in listOf(otherPattern, otherVault, otherDevice)) assertFalse(a.contentEquals(k))
        listOf(a, b, otherPattern, otherVault, otherDevice).forEach { it.close() }
    }

    /** §3.2: pattern_key is inside the hardware input, so each guess needs its own hardware call. */
    @Test
    fun everyGuessNeedsItsOwnHardwareCall() {
        val hw = FakeHardwareSecret()
        derive(hw = hw).close()
        derive(p = byteArrayOf(3, 4, 5, 8), hw = hw).close()
        assertEquals(2, hw.calls)
    }

    @Test
    fun hardwareInputIsWipedAfterUse() {
        val hw = FakeHardwareSecret()
        derive(hw = hw).close()
        assertTrue(hw.inputs.single().all { it == 0.toByte() }, "the input held pattern_key and must be wiped")
    }

    @Test
    fun opensTheUnlockSlotOnlyWithTheRightPattern() {
        val hw = FakeHardwareSecret()
        VaultKeys.create().use { keys ->
            val slot = derive(hw = hw).closing { unlockKey ->
                keys.useVmk { vmk -> KeySlots.seal(unlockKey, vmk, vaultId, 0, salt, ops, mem) }
            }
            derive(hw = hw).closing { key ->
                val vmk = assertNotNull(KeySlots.open(key, slot, vaultId, 0, salt, ops, mem))
                keys.useVmk { assertTrue(vmk.contentEquals(it)) }
                vmk.close()
            }
            derive(p = byteArrayOf(0, 1, 2), hw = hw).closing { wrong ->
                assertNull(KeySlots.open(wrong, slot, vaultId, 0, salt, ops, mem))
            }
        }
    }

    @Test
    fun missingHardwareKeyIsItsOwnErrorNotAWrongPattern() {
        val hw = FakeHardwareSecret().apply { unavailable = true }
        assertFailsWith<HardwareSecretUnavailableException> { derive(hw = hw) }
    }

    @Test
    fun boundsAndEmptyPatternAreRefused() {
        assertFailsWith<IllegalArgumentException> { derive(p = ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> {
            UnlockPath.deriveUnlockKey(pattern, vaultId, salt, VaultCrypto.OPSLIMIT_MAX + 1, mem, FakeHardwareSecret())
        }
    }

    @Test
    fun aShortHardwareSecretIsRejected() {
        val broken = object : HardwareSecret {
            override val securityLevel = HardwareSecurityLevel.SOFTWARE
            override fun compute(input: ByteArray) = SecretBytes.of(ByteArray(16))
        }
        assertFailsWith<IllegalStateException> { derive(hw = broken) }
        assertContentEquals(byteArrayOf(0, 1, 2, 5, 8, 7), pattern, "the caller's pattern is left alone")
    }
}

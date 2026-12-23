package com.cairnlabs.core.crypto

import com.cairnlabs.core.io.Crc32
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Key slots (§2.2 layout A), [VaultKeys] (§3.1, §3.5), the recovery path (§3.4) and CRC32 (§0). */
class KeySlotsTest {

    private lateinit var vaultId: ByteArray
    private lateinit var salt: ByteArray
    private val ops = 2L
    private val mem = VaultCrypto.MEMLIMIT_MIN

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vaultId = VaultCrypto.randomBytes(16)
        salt = VaultCrypto.randomBytes(16)
    }

    private fun sealed(key: SecretBytes, vmk: SecretBytes, index: Int, s: ByteArray = salt) =
        KeySlots.seal(key, vmk, vaultId, index, s, ops, mem)

    @Test
    fun slotRoundTripsAndHasTheSpecLayout() {
        VaultCrypto.randomKey().closing { key ->
            VaultCrypto.randomKey().closing { vmk ->
                val slot = sealed(key, vmk, 3)
                assertEquals(128, slot.size)
                // Bytes 24..72 are the sealed VMK, opened by hand from the spec layout.
                val byHand = VaultCrypto.unwrapKey(
                    key,
                    slot.copyOfRange(0, 24),
                    slot.copyOfRange(24, 72),
                    VaultCrypto.slotAssociatedData(vaultId, 3, salt, ops, mem),
                )
                assertTrue(byHand.contentEquals(vmk))
                val opened = assertNotNull(KeySlots.open(key, slot, vaultId, 3, salt, ops, mem))
                assertTrue(opened.contentEquals(vmk))
                byHand.close()
                opened.close()
            }
        }
    }

    @Test
    fun nonceAndPaddingAreFreshAndRandom() {
        VaultCrypto.randomKey().closing { key ->
            VaultCrypto.randomKey().closing { vmk ->
                val a = sealed(key, vmk, 0)
                val b = sealed(key, vmk, 0)
                assertFalse(a.copyOfRange(0, 24).contentEquals(b.copyOfRange(0, 24)), "nonce")
                assertFalse(a.copyOfRange(72, 128).contentEquals(b.copyOfRange(72, 128)), "padding")
                assertFalse(a.copyOfRange(72, 128).all { it == 0.toByte() }, "padding must not be zero")
            }
        }
    }

    /** Every field of the associated data matters: index, vault, salt and both parameters. */
    @Test
    fun slotOpensOnlyWithItsExactContext() {
        VaultCrypto.randomKey().closing { key ->
            VaultCrypto.randomKey().closing { vmk ->
                val slot = sealed(key, vmk, 2)
                assertNull(KeySlots.open(key, slot, vaultId, 1, salt, ops, mem), "moved to another index")
                assertNull(KeySlots.open(key, slot, VaultCrypto.randomBytes(16), 2, salt, ops, mem), "another vault")
                assertNull(KeySlots.open(key, slot, vaultId, 2, VaultCrypto.randomBytes(16), ops, mem), "salt edited")
                assertNull(KeySlots.open(key, slot, vaultId, 2, salt, ops + 1, mem), "opslimit edited")
                assertNull(KeySlots.open(key, slot, vaultId, 2, salt, ops, mem + 1024), "memlimit edited")
                VaultCrypto.randomKey().closing { other ->
                    assertNull(KeySlots.open(other, slot, vaultId, 2, salt, ops, mem), "wrong key")
                }
            }
        }
    }

    /** §2.2: a reader trials all eight slots and must not assume v1's ordering. */
    @Test
    fun trialDecryptionFindsEachKeysSlotAtAnyIndex() {
        val unlockKey = VaultCrypto.randomKey()
        val recoveryKey = VaultCrypto.randomKey()
        val recoverySalt = VaultCrypto.randomBytes(16)
        VaultKeys.create().use { keys ->
            val table = ByteArray(KeySlots.TABLE_BYTES)
            for (i in 0 until 8) KeySlots.unused().copyInto(table, i * 128)
            keys.useVmk { vmk ->
                sealed(unlockKey, vmk, 6).copyInto(table, 6 * 128)
                sealed(recoveryKey, vmk, 4, recoverySalt).copyInto(table, 4 * 128)

                val viaUnlock = assertNotNull(KeySlots.findSlot(unlockKey, table, vaultId, salt, ops, mem))
                assertEquals(6, viaUnlock.index)
                assertTrue(viaUnlock.vmk.contentEquals(vmk))

                val viaRecovery = assertNotNull(KeySlots.findSlot(recoveryKey, table, vaultId, recoverySalt, ops, mem))
                assertEquals(4, viaRecovery.index)
                assertTrue(viaRecovery.vmk.contentEquals(vmk))
                viaUnlock.vmk.close()
                viaRecovery.vmk.close()
            }
            VaultCrypto.randomKey().closing { stranger ->
                assertNull(KeySlots.findSlot(stranger, table, vaultId, salt, ops, mem))
            }
        }
        unlockKey.close()
        recoveryKey.close()
    }

    @Test
    fun slotIndexOutsideTheTableIsRefused() {
        VaultCrypto.randomKey().closing { key ->
            assertFailsWith<IllegalArgumentException> { sealed(key, key, 8) }
            assertFailsWith<IllegalArgumentException> { KeySlots.open(key, ByteArray(128), vaultId, -1, salt, ops, mem) }
        }
    }

    // ---- VaultKeys ------------------------------------------------------------

    @Test
    fun subKeysAreTheSpecDerivationsAndAllDiffer() {
        val keys = VaultKeys.create()
        keys.useVmk { vmk ->
            for ((key, id) in listOf(
                keys.indexKey to VaultCrypto.SubKey.INDEX,
                keys.fileKey to VaultCrypto.SubKey.FILE,
                keys.thumbKey to VaultCrypto.SubKey.THUMB,
                keys.stateKey to VaultCrypto.SubKey.STATE,
            )) {
                VaultCrypto.deriveSubKey(vmk, id).closing { assertTrue(it.contentEquals(key), "$id") }
            }
        }
        val all = listOf(keys.indexKey, keys.fileKey, keys.thumbKey, keys.stateKey)
        for (i in all.indices) for (j in i + 1 until all.size) assertFalse(all[i].contentEquals(all[j]))
        assertTrue(keys.wrappingKeyFor(ItemKind.BLOB) === keys.fileKey)
        assertTrue(keys.wrappingKeyFor(ItemKind.THUMBNAIL) === keys.thumbKey)
        keys.close()
    }

    @Test
    fun closeWipesEveryKey() {
        val keys = VaultKeys.create()
        keys.close()
        assertTrue(keys.isClosed)
        for (k in listOf(keys.indexKey, keys.fileKey, keys.thumbKey, keys.stateKey)) assertTrue(k.isClosed)
        assertFailsWith<IllegalStateException> { keys.useVmk { } }
        keys.close()
    }

    // ---- The recovery path, end to end ---------------------------------------

    /** Phrase → recovery key → recovery slot → VMK → sub-keys, as a restore does it (§3.4, §10). */
    @Test
    fun recoveryPhraseOpensItsSlotAndYieldsTheSameSubKeys() {
        val phrase = RecoveryPhrase.generate()
        val recoverySalt = VaultCrypto.randomBytes(16)
        val original = VaultKeys.create()
        val slot = phrase.deriveRecoveryKey(recoverySalt, Argon2idParameters.FLOOR).closing { recoveryKey ->
            original.useVmk { vmk -> KeySlots.seal(recoveryKey, vmk, vaultId, 1, recoverySalt, 2, mem) }
        }

        val typed = RecoveryPhrase.parse(phrase.words().joinToString(" "))
        val vmk = typed.deriveRecoveryKey(recoverySalt, Argon2idParameters.FLOOR).closing { recoveryKey ->
            assertNotNull(KeySlots.open(recoveryKey, slot, vaultId, 1, recoverySalt, 2, mem))
        }
        VaultKeys.fromVmk(vmk).use { recovered ->
            assertTrue(recovered.fileKey.contentEquals(original.fileKey))
            assertTrue(recovered.indexKey.contentEquals(original.indexKey))
        }
        listOf(phrase, typed, original).forEach { it.close() }
    }

    @Test
    fun unboundedRecoveryKeyMatchesTheBoundedOneInsideTheBounds() {
        RecoveryPhrase.generate().use { phrase ->
            val s = VaultCrypto.randomBytes(16)
            val a = phrase.deriveRecoveryKey(s, Argon2idParameters.FLOOR)
            val b = phrase.deriveRecoveryKeyUnbounded(s, 2, mem)
            assertTrue(a.contentEquals(b))
            a.close()
            b.close()
            // Below the floor: only the internal, test-vector path accepts it.
            phrase.deriveRecoveryKeyUnbounded(s, 1, 8192).close()
        }
    }

    // ---- CRC32 -----------------------------------------------------------------

    @Test
    fun crc32MatchesTheStandardCheckValues() {
        assertEquals(0xCBF43926L, Crc32.of("123456789".encodeToByteArray()))
        assertEquals(0L, Crc32.of(ByteArray(0)))
        val bytes = "xx123456789yy".encodeToByteArray()
        assertEquals(0xCBF43926L, Crc32.of(bytes, 2, 9))
    }
}

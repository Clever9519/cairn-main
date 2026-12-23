package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The sealed box (v2 spec §0, D1a) and the v2 sub-keys: what the inbox and
 * the share file rely on.
 */
class VaultCryptoBoxTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun seed(fill: Int) = SecretBytes.of(ByteArray(VaultCrypto.BOX_SEED_BYTES) { (it + fill).toByte() })

    private fun pair(fill: Int): VaultCrypto.BoxKeyPair {
        val s = seed(fill)
        try {
            return VaultCrypto.boxSeedKeypair(s)
        } finally {
            s.close()
        }
    }

    @Test
    fun constantsMatchLibsodium() {
        assertEquals(32, VaultCrypto.BOX_PUBLIC_KEY_BYTES)
        assertEquals(32, VaultCrypto.BOX_SECRET_KEY_BYTES)
        assertEquals(32, VaultCrypto.BOX_SEED_BYTES)
        assertEquals(48, VaultCrypto.SEALED_BOX_OVERHEAD)
        assertEquals(8, VaultCrypto.SHARE_KDF_CONTEXT.length, "crypto_kdf_CONTEXTBYTES")
    }

    @Test
    fun theV2SubKeyIdsAreFixed() {
        assertEquals(5, VaultCrypto.SubKey.INBOX_SEED.id)
        assertEquals(6, VaultCrypto.SubKey.BACKUP_INFO.id)
        assertEquals(listOf(1, 2, 3), VaultCrypto.ShareSubKey.entries.map { it.id })
    }

    @Test
    fun theSameSeedGivesTheSamePairAndAnotherSeedAnother() {
        val a = pair(1)
        val b = pair(1)
        val c = pair(2)
        a.use { b.use { c.use {
            assertContentEquals(a.publicKey, b.publicKey)
            assertTrue(a.secretKey.contentEquals(b.secretKey))
            assertFalse(a.publicKey.contentEquals(c.publicKey))
        } } }
    }

    @Test
    fun aSealedMessageOpensOnlyWithItsPair() {
        val mine = pair(1)
        val other = pair(9)
        mine.use { other.use {
            val message = ByteArray(512) { it.toByte() }
            val sealed = VaultCrypto.boxSeal(message, mine.publicKey)
            assertEquals(512 + 48, sealed.size)
            VaultCrypto.boxSealOpen(sealed, mine).let { o -> o.use { assertContentEquals(message, it) }; o.close() }
            assertFailsWith<VaultTamperedException> { VaultCrypto.boxSealOpen(sealed, other) }
        } }
    }

    @Test
    fun everyFlippedByteIsRefused() {
        pair(3).use { pair ->
            val sealed = VaultCrypto.boxSeal(ByteArray(40) { 7 }, pair.publicKey)
            for (i in sealed.indices) {
                val bad = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
                assertFailsWith<VaultTamperedException>("byte $i") { VaultCrypto.boxSealOpen(bad, pair) }
            }
            assertFailsWith<VaultTamperedException> { VaultCrypto.boxSealOpen(sealed.copyOf(47), pair) }
        }
    }

    @Test
    fun sealingTwiceGivesDifferentBytes() {
        pair(4).use { pair ->
            val m = ByteArray(16)
            assertFalse(VaultCrypto.boxSeal(m, pair.publicKey).contentEquals(VaultCrypto.boxSeal(m, pair.publicKey)))
        }
    }

    @Test
    fun closingThePairWipesTheSecretKey() {
        val pair = pair(5)
        pair.close()
        assertTrue(pair.secretKey.isClosed)
        assertFailsWith<IllegalStateException> { pair.secretKey.use { } }
        assertEquals("BoxKeyPair(closed=true)", pair.toString())
    }

    @Test
    fun streamingSha256MatchesTheOneShotHash() {
        val data = ByteArray(200_001) { (it * 13).toByte() }
        val s = VaultCrypto.streamingSha256()
        var p = 0
        while (p < data.size) {
            val n = minOf(70_000, data.size - p)
            s.update(data, p, n)
            p += n
        }
        assertContentEquals(VaultCrypto.sha256(data), s.finish())
    }

    @Test
    fun shareSubKeysDifferFromEachOtherAndFromVaultSubKeys() {
        val key = SecretBytes.of(ByteArray(32) { 42 })
        val share = VaultCrypto.ShareSubKey.entries.map { VaultCrypto.deriveShareSubKey(key, it).copyToUnmanagedByteArray() }
        val vault = listOf(VaultCrypto.SubKey.INDEX, VaultCrypto.SubKey.FILE, VaultCrypto.SubKey.THUMB)
            .map { VaultCrypto.deriveSubKey(key, it).copyToUnmanagedByteArray() }
        val all = (share + vault).map { it.toList() }
        assertEquals(all.size, all.toSet().size, "every sub-key is different")
        key.close()
    }
}

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The `keys` file of a v2 set (§26.2). */
class SetKeysV2Test {
    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val setId = ByteArray(16) { (it + 50).toByte() }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun phrase(fill: Int) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it + fill).toByte() })

    private class Built(val keys: ByteArray, val vmk: ByteArray, val area: Int)

    private fun build(area: Int, phrase: RecoveryPhrase): Built {
        val vmk = SecretBytes.random(32)
        val slot = BackupV2.makeBackupSlot(phrase, vmk, area, VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN)
        val manifest = ManifestV2(3, emptyList(), backupSlot = slot)
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        val keys = SetKeysV2.write(manifest, info, vaultId, setId, 1_765_000_000_000)
        info.close()
        return Built(keys, vmk.copyToUnmanagedByteArray(), area).also { vmk.close() }
    }

    @Test
    fun keysIs318BytesAndOpensWithTheWords() {
        val p = phrase(3)
        val b = build(1, p)
        assertEquals(318, b.keys.size)
        assertContentEquals("VBK".encodeToByteArray(), b.keys.copyOf(3))
        SetKeysV2.open(b.keys, p, setId).use { o ->
            assertEquals(1, o.area)
            assertContentEquals(vaultId, o.record.vaultId)
            assertContentEquals(setId, o.record.setId.toByteArray())
            assertEquals(1_765_000_000_000, o.record.createdAt)
            assertContentEquals(b.vmk, o.vmk.copyToUnmanagedByteArray())
        }
    }

    @Test
    fun wrongWordsWrongFolderAndDamageAreRefused() {
        val b = build(0, phrase(3))
        assertFailsWith<WrongRecoveryPhraseException> { SetKeysV2.open(b.keys, phrase(4)) }
        assertFailsWith<DamagedV2Exception> { SetKeysV2.open(b.keys, phrase(3), ByteArray(16)) }
        assertFailsWith<DamagedV2Exception> { SetKeysV2.open(b.keys.copyOf().also { it[200] = (it[200] + 1).toByte() }, phrase(3)) }
        assertFailsWith<DamagedV2Exception> { SetKeysV2.open(b.keys.copyOf(317), phrase(3)) }
    }

    @Test
    fun aNewerKeysFileAsksForAnUpdate() {
        val b = build(0, phrase(3))
        val newer = b.keys.copyOf()
        newer[4] = 3
        // Re-stamp the header's CRC and the trailer so only the version differs.
        com.cairnlabs.core.io.Crc32.of(newer, 0, 48).let { VaultCrypto.u32(it).copyInto(newer, 48) }
        VaultCrypto.hash(newer.copyOf(318 - 32)).copyInto(newer, 318 - 32)
        assertFailsWith<UnsupportedFormatVersionException> { SetKeysV2.open(newer, phrase(3)) }
    }

    @Test
    fun readOwnNeedsNoWords() {
        val b = build(2, phrase(3))
        val vmk = SecretBytes.of(b.vmk)
        val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
        assertNotNull(SetKeysV2.readOwn(b.keys, info, vaultId))
        assertNull(SetKeysV2.readOwn(b.keys, info, ByteArray(16)))
        val other = SecretBytes.random(32)
        assertNull(SetKeysV2.readOwn(b.keys, other, vaultId))
        other.close()
        info.close()
        vmk.close()
    }
}

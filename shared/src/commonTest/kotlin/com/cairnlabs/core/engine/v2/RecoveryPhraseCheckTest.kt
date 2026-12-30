package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * F28: the read-only early check of Forgot your PIN. It says "wrong" only where the repair would refuse too,
 * and writes nothing.
 */
class RecoveryPhraseCheckTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun anotherVaultsPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 11 + 4).toByte() })

    private fun snapshot(fs: MemoryFileSystem) = fs.allFiles().associateWith { fs.readBytes(it).toList() }

    private fun isWrong(fs: MemoryFileSystem, phrase: () -> RecoveryPhrase): Boolean =
        phrase().use { VaultStoreV2(fs).recoveryPhraseIsWrong(it) }

    /** Flips one byte of the slot at [index], so its CRC fails. */
    private fun damageSlot(fs: MemoryFileSystem, index: Int) {
        val header = fs.readBytes("vault/vault.hdr")
        val at = 96 + index * 128 + 40
        header[at] = (header[at].toInt() xor 1).toByte()
        fs.writeDurably("vault/vault.hdr", header)
    }

    @Test
    fun theVaultsOwnWordsAreNotWrongAndNothingIsWritten() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { it.addItem(TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(5_000)), null) }
        val before = snapshot(fs)
        assertFalse(isWrong(fs) { TestVaultsV2.phrase() })
        assertEquals(before, snapshot(fs), "byte for byte unchanged")
    }

    @Test
    fun anotherVaultsWordsAreWrongAndNothingIsWritten() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).close()
        val before = snapshot(fs)
        assertTrue(isWrong(fs) { anotherVaultsPhrase() })
        assertEquals(before, snapshot(fs), "byte for byte unchanged")
    }

    @Test
    fun aDecoysWordsAreNotWrong() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) } }
        val before = snapshot(fs)
        assertFalse(isWrong(fs) { TestVaultsV2.otherPhrase() })
        assertFalse(isWrong(fs) { TestVaultsV2.phrase() })
        assertTrue(isWrong(fs) { anotherVaultsPhrase() })
        assertEquals(before, snapshot(fs), "byte for byte unchanged")
    }

    @Test
    fun aDamagedRecoverySlotIsNeverReportedAsWrong() {
        val fs = MemoryFileSystem()
        val area = TestVaultsV2.create(fs).use { it.area }
        damageSlot(fs, SlotTable.index(area, SlotRole.RECOVERY))
        val before = snapshot(fs)
        assertFalse(isWrong(fs) { anotherVaultsPhrase() }, "a damaged slot might have been this one: the repair decides")
        assertEquals(before, snapshot(fs))
    }

    @Test
    fun aDamagedHeaderIsNeverReportedAsWrong() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).close()
        val header = fs.readBytes("vault/vault.hdr")
        header[30] = (header[30].toInt() xor 1).toByte() // in the prefix: its CRC fails
        fs.writeDurably("vault/vault.hdr", header)
        val before = snapshot(fs)
        val outcome = runCatching { isWrong(fs) { anotherVaultsPhrase() } }
        assertTrue(outcome.isFailure, "a header that does not read throws; it is never a plain \"wrong\"")
        assertEquals(before, snapshot(fs))
    }

    @Test
    fun noVaultThrows() {
        val outcome = runCatching { isWrong(MemoryFileSystem()) { anotherVaultsPhrase() } }
        assertTrue(outcome.isFailure)
    }
}

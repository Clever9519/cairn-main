package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.upgrade.AnyBackup
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.30: the read-only early check of a restore from a backup file. It says "wrong" only where the restore's own
 * opening would refuse the words, and never for a backup it cannot read.
 */
class BackupPhraseCheckTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun anotherPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 11 + 4).toByte() })

    private fun v2Backup(): ByteArray {
        val sink = MemorySink()
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            v.addItem(TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(20_000)), null)
            v.exportBackup(sink, createdAt = 5)
        }
        return sink.toByteArray()
    }

    private fun v1Backup(): ByteArray {
        val sink = MemorySink()
        com.cairnlabs.core.engine.TestVaults.create(MemoryFileSystem()).use { v ->
            v.addItem(com.cairnlabs.core.engine.TestVaults.photo(), com.cairnlabs.core.engine.TestVaults.source(TestVaultsV2.content(20_000)), null)
            v.exportBackup(sink, createdAt = 5)
        }
        return sink.toByteArray()
    }

    private fun isWrong(bytes: ByteArray, phrase: () -> RecoveryPhrase): Boolean =
        phrase().use { AnyBackup.phraseIsWrong(MemorySource(bytes), it) }

    @Test
    fun aV2BackupsOwnWordsAreNotWrongAndOthersAre() {
        val bytes = v2Backup()
        val copy = bytes.copyOf()
        assertFalse(isWrong(bytes) { TestVaultsV2.phrase() })
        assertTrue(isWrong(bytes) { anotherPhrase() })
        assertContentEquals(copy, bytes, "the backup is only read")
    }

    @Test
    fun aV1BackupsOwnWordsAreNotWrongAndOthersAre() {
        val bytes = v1Backup()
        assertFalse(isWrong(bytes) { com.cairnlabs.core.engine.TestVaults.phrase() })
        assertTrue(isWrong(bytes) { anotherPhrase() })
    }

    @Test
    fun aDamagedSlotIsNeverReportedAsWrong() {
        val bytes = v2Backup()
        val at = BackupV2.OFFSET_SLOT + 30
        bytes[at] = (bytes[at].toInt() xor 1).toByte()
        val outcome = runCatching { isWrong(bytes) { anotherPhrase() } }
        assertTrue(outcome.isFailure, "a slot whose CRC fails throws; it is never a plain \"wrong\"")
    }

    @Test
    fun aFileThatIsNotABackupIsNeverReportedAsWrong() {
        val outcome = runCatching { isWrong(ByteArray(4096) { 7 }) { anotherPhrase() } }
        assertTrue(outcome.isFailure)
    }
}

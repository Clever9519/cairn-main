package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Export (spec §10): a byte-for-byte copy of the encrypted vault, readable with the phrase. */
class BackupExportTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun readBlob(backupBytes: ByteArray, item: com.cairnlabs.core.format.ManifestItem): ByteArray =
        TestVaults.phrase().use { phrase ->
            BackupReader.open(MemorySource(backupBytes), phrase).use { backup ->
                backup.openBlob(item).use { reader ->
                    val out = MemorySink()
                    reader.readAll(out)
                    out.toByteArray()
                }
            }
        }

    @Test
    fun exportIsReadableWithThePhraseAndVerifiesWithoutIt() {
        val fs = MemoryFileSystem()
        val bytes = content(150_000)
        val thumb = content(3_000, seed = 4)
        val sink = MemorySink()
        val (item, manifest, length) = TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(bytes), thumb)
            vault.addItem(photo(), source(content(10)), null)
            Triple(item, vault.manifest, vault.exportBackup(sink, createdAt = 1_750_000_000_000))
        }
        val backup = sink.toByteArray()
        assertEquals(backup.size.toLong(), length)
        assertTrue(verifyBackup(MemorySource(backup)))

        val header = BackupReader.readHeader(MemorySource(backup))
        val vaultHeader = VaultHeader.decode(fs.readBytes("vault/vault.hdr"))
        assertEquals(UnlockedVault.RECOVERY_SLOT_INDEX, header.recoverySlotIndex)
        assertContentEquals(vaultHeader.vaultId, header.vaultId)
        assertContentEquals(vaultHeader.recoverySalt, header.recoverySalt)
        assertEquals(vaultHeader.recoveryParameters.opsLimit, header.recoveryOpsLimit)
        assertEquals(vaultHeader.recoveryParameters.memLimit, header.recoveryMemLimit)
        assertEquals(1_750_000_000_000, header.createdAt)

        TestVaults.phrase().use { phrase ->
            BackupReader.open(MemorySource(backup), phrase).use { opened ->
                assertEquals(manifest, opened.manifest)
                assertTrue(opened.isComplete)
                assertTrue(opened.missingThumbnails.isEmpty())
                opened.openThumbnail(item)!!.use { assertContentEquals(thumb, it.readChunk(0)) }
            }
        }
        assertContentEquals(bytes, readBlob(backup, item))
    }

    @Test
    fun theBackupHoldsCiphertextOnly() {
        val fs = MemoryFileSystem()
        val marker = "THIS-PLAINTEXT-MUST-NEVER-APPEAR-IN-A-BACKUP".encodeToByteArray()
        val sink = MemorySink()
        TestVaults.create(fs).use { vault ->
            vault.addItem(photo(), source(marker + marker + marker), marker)
            vault.exportBackup(sink, createdAt = 0)
        }
        val backup = sink.toByteArray()
        val found = (0..backup.size - marker.size).any { i -> marker.indices.all { backup[i + it] == marker[it] } }
        assertFalse(found, "plaintext found in the backup")
    }

    @Test
    fun anEmptyVaultExports() {
        val fs = MemoryFileSystem()
        val sink = MemorySink()
        TestVaults.create(fs).use { it.exportBackup(sink, createdAt = 0) }
        assertTrue(verifyBackup(MemorySource(sink.toByteArray())))
    }

    @Test
    fun aMissingOrWrongSizedItemFileStopsTheExportBeforeAnyByteIsWritten() {
        for (breakIt in listOf<(MemoryFileSystem, String) -> Unit>(
            { fs, path -> fs.delete(path) },
            { fs, path -> fs.writeDurably(path, fs.readBytes(path).copyOf(500)) },
        )) {
            val fs = MemoryFileSystem()
            val vault = TestVaults.create(fs)
            val item = vault.addItem(photo(), source(content(2_000)), null)
            breakIt(fs, "vault/files/${item.id.toHex()}.blob")
            val sink = MemorySink()
            val e = assertFailsWith<DamagedVaultException> { vault.exportBackup(sink, createdAt = 0) }
            assertEquals(DamagedVaultException.Part.ITEM, e.part)
            assertEquals(0, sink.size, "nothing written")
            vault.close()
        }
    }

    @Test
    fun aManifestChangedOnDiskSinceUnlockStopsTheExport() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val vault = TestVaults.open(fs)
        val other = TestVaults.open(fs)
        other.addItem(photo(), source(content(10)), null) // the disk moves on without `vault`
        other.close()
        assertFailsWith<RollbackDetectedException> { vault.exportBackup(MemorySink(), createdAt = 0) }
        vault.close()
    }

    @Test
    fun exportNeedsAnUnlockedVault() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        vault.lock()
        assertFailsWith<VaultLockedException> { vault.exportBackup(MemorySink(), createdAt = 0) }
    }

    @Test
    fun aCutOffBackupFailsVerification() {
        val fs = MemoryFileSystem()
        val sink = MemorySink()
        TestVaults.create(fs).use { vault ->
            vault.addItem(photo(), source(content(70_000)), content(100))
            vault.exportBackup(sink, createdAt = 0)
        }
        val backup = sink.toByteArray()
        for (cut in listOf(0, 1, 80, 208, backup.size / 2, backup.size - 47, backup.size - 1)) {
            assertFalse(verifyBackup(MemorySource(backup.copyOf(cut))), "cut at $cut")
        }
        val flipped = backup.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        assertFalse(verifyBackup(MemorySource(flipped)))
    }
}

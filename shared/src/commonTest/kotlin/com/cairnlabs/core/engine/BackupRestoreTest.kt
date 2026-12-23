package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.readAll
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.BackupFormat
import com.cairnlabs.core.format.BackupHeader
import com.cairnlabs.core.format.BackupWriter
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Restore (spec §10, corrected in P4.3): a new vault, a fresh vault_id, every chunk re-encrypted. */
class BackupRestoreTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val newPattern = byteArrayOf(6, 3, 0, 1, 2)
    private val newPhone = FakeHardwareSecret(ByteArray(32) { 99 })

    private class Original(val fs: MemoryFileSystem, val backup: ByteArray, val items: List<ManifestItem>, val contents: List<ByteArray>, val thumb: ByteArray)

    private fun original(): Original {
        val fs = MemoryFileSystem()
        val contents = listOf(content(150_000), content(10, seed = 2), content(0))
        val thumb = content(3_000, seed = 7)
        val sink = MemorySink()
        val items = TestVaults.create(fs).use { vault ->
            val items = listOf(
                vault.addItem(photo(), source(contents[0]), thumb),
                vault.addItem(photo(), source(contents[1]), null),
                vault.addItem(photo(), source(contents[2]), content(5)),
            )
            vault.exportBackup(sink, createdAt = 1)
            items
        }
        return Original(fs, sink.toByteArray(), items, contents, thumb)
    }

    private fun restore(backup: ByteArray, into: MemoryFileSystem, allowPartial: Boolean = false): RestoreResult =
        TestVaults.phrase().use { phrase ->
            VaultStore(into).restoreFromBackup(
                MemorySource(backup), phrase, newPattern, newPhone, TestVaults.PARAMETERS, allowPartial,
            )
        }

    @Test
    fun restoreRebuildsTheVaultUnderAFreshVaultId() {
        val o = original()
        val fs = MemoryFileSystem()
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = TestVaults.phrase().use { phrase ->
            VaultStore(fs).restoreFromBackup(
                MemorySource(o.backup), phrase, newPattern, newPhone, TestVaults.PARAMETERS,
                onProgress = { done, total -> progress += done to total },
            )
        }
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)
        assertTrue(result.skippedItems.isEmpty())
        assertTrue(result.itemsWithoutThumbnail.isEmpty())
        result.vault.use { vault ->
            assertEquals(1, vault.manifest.generation)
            assertEquals(o.items, vault.manifest.items, "same ids, sizes and metadata")
            o.items.forEachIndexed { i, item -> assertContentEquals(o.contents[i], readAll(vault, item)) }
            assertContentEquals(o.thumb, vault.readThumbnail(o.items[0].id))
        }

        val before = VaultHeader.decode(o.fs.readBytes("vault/vault.hdr"))
        val after = VaultHeader.decode(fs.readBytes("vault/vault.hdr"))
        assertFalse(before.vaultId.contentEquals(after.vaultId), "a fresh vault_id")
        assertContentEquals(before.recoverySalt, after.recoverySalt, "the same phrase still opens it")
        assertFalse(before.unlockSalt.contentEquals(after.unlockSalt))

        // Unlocks with the new pattern on the new phone, and with the phrase; not with the old pattern.
        VaultStore(fs).openWithPattern(newPattern, newPhone).close()
        TestVaults.phrase().use { VaultStore(fs).openWithRecoveryPhrase(it).close() }
        assertFailsWith<WrongCredentialException> { VaultStore(fs).openWithPattern(TestVaults.pattern, newPhone) }
        assertTrue(fs.list("vault/tmp").isEmpty())
        assertFalse(fs.exists("vault.new"))
    }

    /** P16.5: a file's name, source and page count, and its bytes, survive export and restore. */
    @Test
    fun aFileSurvivesBackupAndRestore() {
        val bytes = content(2_000, seed = 5)
        val sink = MemorySink()
        val added = TestVaults.create(MemoryFileSystem()).use { vault ->
            val item = vault.addItem(
                NewItem(
                    ManifestItem.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = 2,
                    originalName = "Lease – 2026.pdf", source = ManifestItem.SOURCE_IMPORT, pageCount = 2,
                ),
                source(bytes), null,
            )
            vault.exportBackup(sink, createdAt = 1)
            item
        }
        restore(sink.toByteArray(), MemoryFileSystem()).vault.use { vault ->
            val back = vault.manifest.items.single()
            assertEquals(ManifestItem.MEDIA_FILE, back.mediaType)
            assertEquals(added.originalName, back.originalName)
            assertEquals("Lease – 2026.pdf", back.originalName)
            assertEquals(3L, back.source)
            assertEquals(2L, back.pageCount)
            assertContentEquals(bytes, readAll(vault, back))
        }
    }

    @Test
    fun containersFromTheOriginalDoNotOpenInTheRestoredVault() {
        val o = original()
        val fs = MemoryFileSystem()
        restore(o.backup, fs).vault.close()
        val blob = "vault/files/${o.items[0].id.toHex()}.blob"
        assertFalse(o.fs.readBytes(blob).contentEquals(fs.readBytes(blob)), "re-encrypted, not copied")
        fs.writeDurably(blob, o.fs.readBytes(blob)) // put the original's container in its place
        VaultStore(fs).openWithPattern(newPattern, newPhone).use { vault ->
            assertFailsWith<VaultTamperedException> { readAll(vault, o.items[0]) }
        }
    }

    @Test
    fun twoRestoresOfOneBackupCannotSwapChunks() {
        val o = original()
        val a = MemoryFileSystem()
        val b = MemoryFileSystem()
        restore(o.backup, a).vault.close()
        restore(o.backup, b).vault.close()
        val blob = "vault/files/${o.items[0].id.toHex()}.blob"
        b.writeDurably(blob, a.readBytes(blob))
        VaultStore(b).openWithPattern(newPattern, newPhone).use { vault ->
            assertFailsWith<VaultTamperedException> { readAll(vault, o.items[0]) }
        }
    }

    @Test
    fun refusalsWriteNothing() {
        val o = original()
        val fs = MemoryFileSystem()
        assertFailsWith<WrongCredentialException> {
            TestVaults.wrongPhrase().use { VaultStore(fs).restoreFromBackup(MemorySource(o.backup), it, newPattern, newPhone, TestVaults.PARAMETERS) }
        }
        assertTrue(fs.allFiles().isEmpty())

        fs.usable = 1_000_000
        assertFailsWith<InsufficientSpaceException> { restore(o.backup, fs) }
        assertTrue(fs.allFiles().isEmpty())
        assertFalse(fs.exists("vault.new"))

        assertFailsWith<VaultAlreadyExistsException> { restore(o.backup, o.fs) }
    }

    /** Flips one byte deep inside the container [file] wherever it sits in [backup]. */
    private fun corrupt(backup: ByteArray, file: ByteArray): ByteArray {
        val probe = file.copyOfRange(0, 128) // the container header is copied verbatim
        val at = (0..backup.size - probe.size).first { i -> probe.indices.all { backup[i + it] == probe[it] } }
        return backup.copyOf().also { it[at + 200] = (it[at + 200].toInt() xor 1).toByte() }
    }

    @Test
    fun aDamagedItemStopsRestoreUnlessThePartialRestoreIsChosen() {
        val o = original()
        val damaged = corrupt(o.backup, o.fs.readBytes("vault/files/${o.items[0].id.toHex()}.blob"))
        assertFalse(verifyBackup(MemorySource(damaged)))

        val strict = MemoryFileSystem()
        val e = assertFailsWith<IncompleteBackupException> { restore(damaged, strict) }
        assertFalse(e.trailerVerified)
        assertTrue(strict.allFiles().isEmpty(), "refused before writing anything")

        val partial = MemoryFileSystem()
        val result = restore(damaged, partial, allowPartial = true)
        assertEquals(listOf(o.items[0].id), result.skippedItems)
        result.vault.use { vault ->
            assertEquals(listOf(o.items[1], o.items[2]), vault.manifest.items)
            assertContentEquals(o.contents[1], readAll(vault, o.items[1]))
        }
        assertEquals(listOf("${o.items[1].id.toHex()}.blob", "${o.items[2].id.toHex()}.blob").sorted(), partial.list("vault/files"))
    }

    @Test
    fun aDamagedThumbnailKeepsTheItemWithoutIt() {
        val o = original()
        val thumbPath = "vault/thumbs/${o.items[0].thumbId!!.toHex()}.thumb"
        val damaged = corrupt(o.backup, o.fs.readBytes(thumbPath))
        val result = restore(damaged, MemoryFileSystem(), allowPartial = true)
        assertTrue(result.skippedItems.isEmpty())
        assertEquals(listOf(o.items[0].id), result.itemsWithoutThumbnail)
        result.vault.use { vault ->
            assertNull(vault.manifest.items[0].thumbId)
            assertNull(vault.readThumbnail(o.items[0].id))
            assertContentEquals(o.contents[0], readAll(vault, o.items[0]))
        }
    }

    @Test
    fun aBackupMissingASectionIsIncomplete() {
        val o = original()
        // The same backup the export would write, but leaving out item 1's blob.
        val header = VaultHeader.decode(o.fs.readBytes("vault/vault.hdr"))
        val sink = MemorySink()
        val writer = BackupWriter(
            sink,
            BackupHeader(header.vaultId, 1, header.recoverySalt, header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, 0),
            header.slotTable.copyOfRange(128, 256),
            o.fs.readBytes("vault/manifest"),
        )
        for (item in o.items) {
            if (item != o.items[1]) {
                writer.writeSection(BackupFormat.TYPE_BLOB, item.id, MemorySource(o.fs.readBytes("vault/files/${item.id.toHex()}.blob")))
            }
            item.thumbId?.let { writer.writeSection(BackupFormat.TYPE_THUMBNAIL, it, MemorySource(o.fs.readBytes("vault/thumbs/${it.toHex()}.thumb"))) }
        }
        writer.finish()
        val backup = sink.toByteArray()
        assertTrue(verifyBackup(MemorySource(backup)), "intact, just incomplete")

        val e = assertFailsWith<IncompleteBackupException> { restore(backup, MemoryFileSystem()) }
        assertTrue(e.trailerVerified)
        assertEquals(listOf(o.items[1].id), e.missingItems)

        val result = restore(backup, MemoryFileSystem(), allowPartial = true)
        assertEquals(listOf(o.items[1].id), result.skippedItems)
        result.vault.use { assertEquals(listOf(o.items[0], o.items[2]), it.manifest.items) }
    }

    @Test
    fun aRestoredVaultExportsAgainAndThatRestoresToo() {
        val o = original()
        val first = MemoryFileSystem()
        val sink = MemorySink()
        restore(o.backup, first).vault.use { it.exportBackup(sink, createdAt = 2) }
        val second = MemoryFileSystem()
        restore(sink.toByteArray(), second).vault.use { vault ->
            o.items.forEachIndexed { i, item -> assertContentEquals(o.contents[i], readAll(vault, item)) }
        }
    }
}

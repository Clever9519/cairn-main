package com.cairnlabs.core.engine.upgrade

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.InsufficientSpaceException
import com.cairnlabs.core.engine.NewItem
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.VaultStore
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.CameraSettingsStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P14.7b: a v1 vault becomes v2 (spec v2 §19). */
class UpgradeV1Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val photoBytes = content(150_000, 1)
    private val videoBytes = content(400_000, 2)
    private val noteBytes = content(700, 3)
    private val recordingBytes = content(90_000, 4)
    private val pdfBytes = content(33_000, 5)
    private val photoThumb = content(3_000, 6)
    private val videoThumb = content(4_000, 7)

    /** A v1 vault with one of everything, an album with a cover, and its ids in order. */
    private fun v1Vault(fs: MemoryFileSystem = MemoryFileSystem()): Pair<MemoryFileSystem, List<ObjectId>> {
        val ids = TestVaults.create(fs).use { v ->
            val photo = v.addItem(TestVaults.photo(), source(photoBytes), photoThumb)
            val video = v.addItem(NewItem(ManifestItem.MEDIA_VIDEO, "video/mp4", 1, 2, width = 1920, height = 1080, durationMs = 12_000), source(videoBytes), videoThumb)
            val note = v.addItem(NewItem(ManifestItem.MEDIA_NOTE, "application/x-vault-note", 1, 3, title = "Shopping", preview = "Milk", noteKind = 1), source(noteBytes), null)
            val rec = v.addItem(NewItem(ManifestItem.MEDIA_AUDIO, "audio/aac", 1, 4, durationMs = 9_000), source(recordingBytes), null)
            val pdf = v.addItem(NewItem(ManifestItem.MEDIA_FILE, "application/pdf", 1, 5, originalName = "lease.pdf", pageCount = 3, source = 2), source(pdfBytes), null)
            val album = v.createAlbum("Été", 9)
            v.addToAlbum(album.id, listOf(photo.id, video.id))
            v.setAlbumCover(album.id, video.id)
            listOf(photo.id, video.id, note.id, rec.id, pdf.id)
        }
        return fs to ids
    }

    private fun upgrade(fs: MemoryFileSystem, leaveOut: Set<ObjectId> = emptySet()): UnlockedVaultV2 {
        val v1 = TestVaults.open(fs)
        return TestVaults.phrase().use { p -> UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware, leaveOut) }
    }

    @Test
    fun everyItemComesAcrossByteForByte() {
        val (fs, ids) = v1Vault()
        upgrade(fs).use { v ->
            assertEquals(ids, v.manifest.items.map { it.id }, "the ids and their order are kept")
            val (photo, video, note, rec, pdf) = v.manifest.items
            assertContentEquals(photoBytes, TestVaultsV2.readAll(v, photo))
            assertContentEquals(videoBytes, TestVaultsV2.readAll(v, video))
            assertContentEquals(noteBytes, TestVaultsV2.readAll(v, note))
            assertContentEquals(recordingBytes, TestVaultsV2.readAll(v, rec))
            assertContentEquals(pdfBytes, TestVaultsV2.readAll(v, pdf))
            assertContentEquals(photoThumb, v.readThumbnail(photo.id))
            assertContentEquals(videoThumb, v.readThumbnail(video.id))
            assertEquals(0, v.readThumbnail(note.id).size, "no v1 thumbnail: a placeholder")
            assertEquals(12_000, video.durationMs)
            assertEquals("Shopping", note.title)
            assertEquals("lease.pdf", pdf.originalName)
            assertEquals(3, pdf.pageCount)
            val album = v.manifest.albums.single()
            assertEquals("Été", album.name)
            assertEquals(video.id, album.coverItemId)
            assertEquals(listOf(album.id), photo.albumIds)
        }
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs))
        assertFalse(fs.exists(VaultEraser.UPGRADE))
        assertFalse(fs.exists(VaultEraser.UPGRADED_FROM))
        assertEquals(fs.list("vault/files").size, fs.list("vault/thumbs").size)
    }

    @Test
    fun theSamePatternAndPhraseOpenIt() {
        val (fs, _) = v1Vault()
        upgrade(fs).close()
        VaultStoreV2(fs).unlock(TestVaults.pattern, TestVaults.hardware).use { assertEquals(5, it.manifest.items.size) }
        TestVaults.phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).use { assertEquals(5, it.manifest.items.size) } }
        assertFailsWith<WrongCredentialException> { VaultStoreV2(fs).unlock(TestVaults.wrongPattern, TestVaults.hardware) }
    }

    @Test
    fun theV1VaultIsLockedAndGoneAndTheFingerprintIsOff() {
        val (fs, _) = v1Vault()
        val v1 = TestVaults.open(fs)
        TestVaults.phrase().use { p -> UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware) }.use { v ->
            assertNull(v.manifest.fingerprintSlotHash)
            assertFalse(v.fingerprintIsMine())
        }
        assertTrue(v1.isLocked)
        assertFailsWith<VaultLockedException> { v1.openItem(v1.manifest.items.first().id) }
    }

    @Test
    fun aWrongPhraseIsRefusedAndNothingIsWritten() {
        val (fs, _) = v1Vault()
        val before = fs.copy()
        val v1 = TestVaults.open(fs)
        assertFalse(TestVaults.wrongPhrase().use { UpgradeV1(fs).checkPhrase(it) })
        TestVaults.wrongPhrase().use { p ->
            assertFailsWith<WrongCredentialException> { UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware) }
        }
        assertFalse(v1.isLocked)
        assertEquals(before.allFiles(), fs.allFiles())
        v1.close()
    }

    @Test
    fun itemsLeftOutAreOmittedAndUnreadableOnesAreNamed() {
        val (fs, ids) = v1Vault()
        // The video's container is damaged after the first chunk's tag.
        fs.overwriteDurably("vault/files/${ids[1].toHex()}.blob", 200, ByteArray(16) { 9 })
        TestVaults.open(fs).use { v1 -> assertEquals(listOf(ids[1]), UpgradeV1(fs).unreadable(v1)) }
        upgrade(fs, leaveOut = setOf(ids[1])).use { v ->
            assertEquals(ids - ids[1], v.manifest.items.map { it.id })
            assertNull(v.manifest.albums.single().coverItemId, "the cover was the item left out")
        }
    }

    @Test
    fun anItemFailingMidWayStopsTheUpgradeAndLeavesTheV1Vault() {
        val (fs, ids) = v1Vault()
        // Damage the video's third chunk: the quick check passes, the copy does not.
        fs.overwriteDurably("vault/files/${ids[1].toHex()}.blob", 200_000, ByteArray(16) { 9 })
        TestVaults.open(fs).use { v1 -> assertTrue(UpgradeV1(fs).unreadable(v1).isEmpty()) }
        val e = assertFailsWith<UnreadableItemException> { upgrade(fs) }
        assertEquals(ids[1], e.itemId)
        assertEquals(VaultFolder.V1, VaultFolder.detect(fs))
        assertFalse(fs.exists(VaultEraser.UPGRADE))
        TestVaults.open(fs).close()
    }

    @Test
    fun notEnoughSpaceWritesNothing() {
        val (fs, _) = v1Vault()
        val v1 = TestVaults.open(fs)
        val need = UpgradeV1(fs).spaceNeeded(v1)
        assertTrue(need > photoBytes.size + videoBytes.size)
        fs.usable = need - 1
        val before = fs.allFiles()
        assertFailsWith<InsufficientSpaceException> {
            TestVaults.phrase().use { p -> UpgradeV1(fs).run(v1, TestVaults.pattern, p, TestVaults.hardware) }
        }
        assertEquals(before, fs.allFiles())
        assertEquals(VaultFolder.V1, VaultFolder.detect(fs))
        v1.close()
    }

    @Test
    fun anOversizedV1ThumbnailBecomesAPlaceholder() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { it.addItem(TestVaults.photo(), source(photoBytes), content(65_536, 8)) }
        upgrade(fs).use { v -> assertEquals(0, v.readThumbnail(v.manifest.items.single().id).size) }
    }

    @Test
    fun theWrongGuessCountCarriesOver() {
        val (fs, _) = v1Vault()
        VaultStore(fs).writeAttempts(AttemptsState.Known(failedAttempts = 3, bootCount = 2))
        upgrade(fs).close()
        val count = VaultStoreV2(fs).readAttempts()
        assertTrue(count is AttemptsState.Known)
        assertEquals(3, count.failedAttempts)
    }

    @Test
    fun theCameraFileMovesIntoTheVault() {
        val (fs, _) = v1Vault()
        CameraSettingsStore(fs).write(com.cairnlabs.core.camera.CameraChoices(selfLight = true))
        val bytes = fs.readBytes(CameraSettingsStore.PATH)
        upgrade(fs).use { v -> assertContentEquals(bytes, v.manifest.areaSettings?.camera) }
        assertFalse(fs.exists(CameraSettingsStore.PATH))
    }

    @Test
    fun aV1BackupRestoresAsAV2Vault() {
        val (fs, ids) = v1Vault()
        val backup = TestVaults.open(fs).use { v -> com.cairnlabs.core.crypto.MemorySink().also { v.exportBackup(it, 1) }.toByteArray() }
        val fresh = MemoryFileSystem()
        TestVaults.phrase().use { p ->
            VaultStoreV2(fresh).restoreFromV1Backup(com.cairnlabs.core.crypto.MemorySource(backup), p, TestVaultsV2.pin, TestVaults.hardware, TestVaults.PARAMETERS)
        }.use { v ->
            assertEquals(ids, v.manifest.items.map { it.id })
            assertContentEquals(videoBytes, TestVaultsV2.readAll(v, v.manifest.items[1]))
            assertContentEquals(photoThumb, v.readThumbnail(ids[0]))
        }
        assertEquals(VaultFolder.V2, VaultFolder.detect(fresh))
        TestVaultsV2.open(fresh).close()
    }

    @Test
    fun aDamagedV1BackupItemIsNamedAndCanBeLeftOut() {
        val (fs, ids) = v1Vault()
        val backup = TestVaults.open(fs).use { v -> com.cairnlabs.core.crypto.MemorySink().also { v.exportBackup(it, 1) }.toByteArray() }
        // Find the video's first sealed chunk in the file and damage it.
        val marker = fs.readBytes("vault/files/${ids[1].toHex()}.blob").copyOfRange(300, 332)
        val at = (0..backup.size - marker.size).first { i -> (marker.indices).all { backup[i + it] == marker[it] } }
        backup[at] = (backup[at] + 1).toByte()
        val e = assertFailsWith<com.cairnlabs.core.engine.IncompleteBackupException> {
            TestVaults.phrase().use { p ->
                VaultStoreV2(MemoryFileSystem()).restoreFromV1Backup(com.cairnlabs.core.crypto.MemorySource(backup), p, TestVaultsV2.pin, TestVaults.hardware, TestVaults.PARAMETERS)
            }
        }
        assertFalse(e.trailerVerified)
        val fresh = MemoryFileSystem()
        TestVaults.phrase().use { p ->
            VaultStoreV2(fresh).restoreFromV1Backup(
                com.cairnlabs.core.crypto.MemorySource(backup), p, TestVaultsV2.pin, TestVaults.hardware, TestVaults.PARAMETERS,
                allowPartial = true, leaveOut = setOf(ids[1]),
            )
        }.use { v -> assertEquals(ids - ids[1], v.manifest.items.map { it.id }) }
    }
}

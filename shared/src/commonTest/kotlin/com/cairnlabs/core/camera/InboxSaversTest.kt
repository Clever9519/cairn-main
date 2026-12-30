package com.cairnlabs.core.camera

import com.cairnlabs.core.camera.PhoneCameraFixtures.find
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxUnavailableException
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.NoVaultReads
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.session.sweepLockedRecordings
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P17.2: the locked camera's savers seal into the inbox with no key, and the next unlock's fold-in turns
 * each capture into a normal item with the right facts (spec §14.2, §14.4; plan E6).
 */
class InboxSaversTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** A vault that exists and is locked, as the locked camera finds it. */
    private fun lockedVault(): MemoryFileSystem = MemoryFileSystem().also { AppVaults.create(it).close() }

    /** The locked camera's recordings, rooted at `noBackupFilesDir/rec` as on the phone. */
    private val rec = MemoryFileSystem().also { it.createDirectories("locked") }
    private val clip = ByteArray(300_000).also { Random(7).nextBytes(it) }

    private var photoThumbnail: ByteArray? = null
    private var videoThumbnail: ByteArray? = null

    private fun savers(
        describePhoto: (ByteArray) -> PhotoFacts = { PhotoFacts(ByteArray(600) { 4 }.also { photoThumbnail = it }, 4000, 3000) },
        describeVideo: (String) -> VideoFacts? = { VideoFacts(ByteArray(500) { 6 }.also { videoThumbnail = it }, 1920, 1080, 10_250) },
    ) = InboxSavers(describePhoto, rec, describeVideo, now = { 1_763_500_000_000 })

    private fun recording(name: String = "locked/0123456789abcdef0123456789abcdef.mp4"): String =
        name.also { rec.writeDurably(it, clip) }

    private fun open(fs: VaultFileSystem, check: (List<ItemV2>, (ItemV2) -> ByteArray, (ItemV2) -> ByteArray) -> Unit) {
        AppVaults.open(fs).use { v -> check(v.manifest.items, { AppVaults.readAll(v, it) }, { v.readThumbnail(it.id) }) }
    }

    @Test
    fun aLockedPhotoFoldsInAsAPhotoWithItsSizeAndNoLocationOrMakerData() {
        val fs = lockedVault()
        val camera = PhoneCameraFixtures.jpegWithGps(PhoneCameraFixtures.makerSegment)
        val input = camera.copyOf()
        val saved = savers().savePhotoLocked(InboxWriterV2(fs), input, keepPreview = true)
        assertTrue(input.all { it == 0.toByte() }, "the camera's JPEG is wiped")
        assertTrue(photoThumbnail!!.all { it == 0.toByte() }, "the saver's own thumbnail is wiped")
        assertContentEquals(ByteArray(600) { 4 }, saved.thumbnail, "the session gets its own copy of the thumbnail")
        assertTrue(saved.jpeg!!.find(PhoneCameraFixtures.makerSegment) >= 0, "the preview is the photo as sealed (P21.21: as taken)")
        assertTrue(saved.jpeg!!.find(PhoneCameraFixtures.latitude) >= 0, "nothing removed (P21.21)")
        assertTrue(fs.list("vault/files").isEmpty(), "nothing readable is written while locked")
        assertEquals(2, fs.list("vault/inbox").size)

        open(fs) { items, read, thumb ->
            val item = items.single()
            assertEquals(saved.id, item.id)
            assertEquals(ItemV2.MEDIA_PHOTO, item.mediaType)
            assertEquals("image/jpeg", item.mimeType)
            assertEquals(ItemV2.SOURCE_VAULT_CAMERA, item.source)
            assertEquals(1_763_500_000_000, item.createdAt)
            assertEquals(4000L, item.width)
            assertEquals(3000L, item.height)
            val stored = read(item)
            assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0, "P21.21: stored as taken")
            assertTrue(stored.find(PhoneCameraFixtures.makerSegment) >= 0, "P21.21: the maker data stays")
            assertTrue(stored.find(PhoneCameraFixtures.pixels) > 0, "the picture is untouched")
            assertContentEquals(ByteArray(600) { 4 }, thumb(item))
            assertContentEquals(VaultCrypto.sha256(stored), item.captureSha256)
            assertContentEquals(stored, saved.jpeg, "the preview is byte for byte what was sealed")
        }
        assertTrue(fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun withoutKeepPreviewNoCopyOfThePhotoIsHandedBack() {
        val fs = lockedVault()
        val saved = savers().savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps())
        assertNull(saved.jpeg)
        assertNotNull(saved.thumbnail)
        InboxSavers.wipe(saved)
        assertTrue(saved.thumbnail!!.all { it == 0.toByte() })
    }

    @Test
    fun aLockedVideoFoldsInWithItsLengthAndItsTempFileIsDeleted() {
        val fs = lockedVault()
        val path = recording()
        val progress = mutableListOf<Float>()
        val saved = savers().saveVideoLocked(InboxWriterV2(fs), path, startedAt = 1_763_400_000_000) { progress += it }
        assertFalse(rec.exists(path), "the rec/ file is deleted once it is encrypted (rule 6)")
        assertEquals(1f, progress.last())
        assertTrue(videoThumbnail!!.all { it == 0.toByte() })
        assertContentEquals(ByteArray(500) { 6 }, saved.thumbnail)
        assertNull(saved.jpeg)

        open(fs) { items, read, thumb ->
            val item = items.single()
            assertEquals(ItemV2.MEDIA_VIDEO, item.mediaType)
            assertEquals("video/mp4", item.mimeType)
            assertEquals(ItemV2.SOURCE_VAULT_CAMERA, item.source)
            assertEquals(1_763_400_000_000, item.createdAt, "when the recording began")
            assertEquals(10_250L, item.durationMs)
            assertEquals(1920L, item.width)
            assertEquals(1080L, item.height)
            assertContentEquals(clip, read(item))
            assertContentEquals(ByteArray(500) { 6 }, thumb(item))
        }
    }

    @Test
    fun aCaptureWhoseFactsCannotBeMadeIsStillSaved() {
        val fs = lockedVault()
        val s = savers(describePhoto = { error("no decoder") }, describeVideo = { null })
        s.savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps())
        s.saveVideoLocked(InboxWriterV2(fs), recording(), 5)
        open(fs) { items, _, thumb ->
            assertEquals(2, items.size)
            assertTrue(items.all { it.width == 0L && thumb(it).isEmpty() }, "a placeholder thumbnail, the size unknown")
        }
    }

    // ---- The locked side reads nothing of the vault ---------------------------------------------

    @Test
    fun nothingLockedSideReadsTheIndexTheStateFilesOrThumbs() {
        val fs = lockedVault()
        val guarded = NoVaultReads(fs)
        val writer = InboxWriterV2(guarded)
        assertTrue(writer.vaultExists())
        assertTrue(writer.available())
        savers().savePhotoLocked(writer, PhoneCameraFixtures.jpegWithGps(), keepPreview = true)
        savers().saveVideoLocked(writer, recording(), 1)
        assertTrue(guarded.touched.isEmpty(), "${guarded.touched}")
        // The guard itself works: an unlock through it is refused.
        assertFails { AppVaults.open(guarded).close() }
        assertTrue(guarded.touched.isNotEmpty(), "the guard itself works: an unlock through it is stopped")
        open(fs) { items, _, _ -> assertEquals(2, items.size) }
    }

    // ---- Failures --------------------------------------------------------------------------------

    @Test
    fun withNoVaultOrNoInboxPubNothingIsWrittenAndTheBytesStillGo() {
        val none = MemoryFileSystem()
        assertFalse(InboxWriterV2(none).vaultExists())
        assertFalse(InboxWriterV2(none).available())

        val fs = lockedVault()
        fs.delete("vault/inbox.pub")
        assertTrue(InboxWriterV2(fs).vaultExists())
        assertFalse(InboxWriterV2(fs).available(), "a vault, but not ready for the locked camera")
        val photo = PhoneCameraFixtures.jpegWithGps()
        assertFailsWith<InboxUnavailableException> { savers().savePhotoLocked(InboxWriterV2(fs), photo) }
        assertTrue(photo.all { it == 0.toByte() }, "the JPEG is wiped after a failure too")
        val path = recording()
        assertFailsWith<InboxUnavailableException> { savers().saveVideoLocked(InboxWriterV2(fs), path, 1) }
        assertFalse(rec.exists(path), "and the rec/ file deleted")
        assertTrue(fs.list("vault/inbox").isEmpty() && fs.list("vault/tmp").isEmpty())
    }

    /** A crash between the thumbnail and the blob: here, the blob's write fails after the thumbnail is in. */
    private class BlobWriteFails(private val inner: VaultFileSystem) : VaultFileSystem by inner {
        override fun openWrite(path: String): FileSink {
            if (path.endsWith(VaultPaths.BLOB_SUFFIX)) throw IllegalStateException("the disk is full")
            return inner.openWrite(path)
        }
    }

    @Test
    fun aSaveCutShortBetweenTheThumbnailAndTheBlobLeavesAnOrphanTheFoldInDrops() {
        val fs = lockedVault()
        val photo = PhoneCameraFixtures.jpegWithGps()
        assertFailsWith<IllegalStateException> { savers().savePhotoLocked(InboxWriterV2(BlobWriteFails(fs)), photo) }
        assertTrue(photo.all { it == 0.toByte() })
        assertEquals(1, fs.list("vault/inbox").count { it.endsWith(".thumb") }, "the orphan thumbnail")
        val path = recording()
        assertFailsWith<IllegalStateException> { savers().saveVideoLocked(InboxWriterV2(BlobWriteFails(fs)), path, 1) }
        assertFalse(rec.exists(path))
        open(fs) { items, _, _ -> assertTrue(items.isEmpty()) }
        assertTrue(fs.list("vault/inbox").isEmpty())
        assertTrue(fs.list("vault/thumbs").isEmpty(), "the fold-in dropped both orphans (§12 rule 3)")
    }

    // ---- Rule 6 ----------------------------------------------------------------------------------

    /** Review I1: a new process has nothing registered, so its launch sweep takes every file a kill left. */
    @Test
    fun aRecordingCutOffByAKillIsSweptAtTheNextLaunch() {
        val files = lockedVault()
        val noBackup = MemoryFileSystem()
        noBackup.createDirectories(VaultPaths.REC_LOCKED)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/clip.mp4", clip)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/other.mp4", clip)
        Housekeeping(files, noBackup).atLaunch()
        assertTrue(noBackup.list(VaultPaths.REC_LOCKED).isEmpty(), "at launch in a new process, every leftover goes")
        // A locked camera opened from the tile at a cold start may already be recording when the sweep runs:
        // only that one file stays; a leftover beside it still goes.
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/now.mp4", clip)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/old.mp4", clip)
        Housekeeping(files, noBackup, lockedCameraFiles = { setOf("locked/now.mp4") }).atLaunch()
        assertEquals(listOf("now.mp4"), noBackup.list(VaultPaths.REC_LOCKED))
    }

    /** Review I1: a lock leaves exactly the files in use, and sweeps the rest of rec/, locked/ included. */
    @Test
    fun aLockLeavesOnlyTheLockedCamerasFilesInUse() {
        val files = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        noBackup.createDirectories(VaultPaths.REC_LOCKED)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/recording.mp4", clip)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/leftover.mp4", clip)
        noBackup.writeDurably("${VaultPaths.REC}/vault-camera.mp4", clip)
        var inUse = setOf("locked/recording.mp4")
        val housekeeping = Housekeeping(files, noBackup, lockedCameraFiles = { inUse })
        housekeeping.onLock()
        assertEquals(listOf("locked"), noBackup.list(VaultPaths.REC), "the open vault camera's recording goes")
        assertEquals(listOf("recording.mp4"), noBackup.list(VaultPaths.REC_LOCKED), "a leftover beside the one in use goes too")
        inUse = emptySet()
        housekeeping.onLock()
        assertTrue(noBackup.list(VaultPaths.REC_LOCKED).isEmpty(), "nothing in use: all of it is swept on the lock")
    }

    /** Review I1: when the locked camera's last recording is done it sweeps its folder itself. */
    @Test
    fun theLockedCamerasOwnSweepLeavesOnlyWhatIsInUse() {
        val noBackup = MemoryFileSystem()
        noBackup.createDirectories(VaultPaths.REC_LOCKED)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/a.mp4", clip)
        noBackup.writeDurably("${VaultPaths.REC_LOCKED}/b.mp4", clip)
        sweepLockedRecordings(noBackup) { setOf("locked/b.mp4") }
        assertEquals(listOf("b.mp4"), noBackup.list(VaultPaths.REC_LOCKED))
        sweepLockedRecordings(noBackup) { emptySet() }
        assertTrue(noBackup.list(VaultPaths.REC_LOCKED).isEmpty())
        assertTrue(noBackup.isDirectory(VaultPaths.REC_LOCKED), "the folder itself stays")
    }
}

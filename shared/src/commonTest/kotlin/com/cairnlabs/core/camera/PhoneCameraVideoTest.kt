package com.cairnlabs.core.camera

import com.cairnlabs.core.camera.PhoneCameraFixtures.find
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.session.LockReason
import kotlin.test.AfterTest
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
 * P8.7: a video from the phone's own camera app, under the one grace with no
 * time limit (docs/OVERNIGHT_PLAN.md decision 1). The camera app is faked as
 * in [PhoneCameraTest]; the lock manager, the lock sweep and the vault are
 * the real ones, with a fake clock.
 */
class PhoneCameraVideoTest {

    private val files = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2
    private lateinit var manager: LockManager

    private var now = 5_000_000L
    private var asleep = 0L
    private val locks = mutableListOf<LockReason>()
    private val events = mutableListOf<String>()
    private val launchedVideos = mutableListOf<Pair<String, Long>>()
    private val launchedPhotos = mutableListOf<String>()
    private val outcomes = mutableListOf<PhoneCameraOutcome>()
    private val progress = mutableListOf<Float>()
    private val work = ArrayDeque<() -> Unit>()
    private var launchAnswer = true
    private val askedLens = mutableListOf<Lens?>()

    private val photoSaver = PhotoSaver(describe = { PhotoFacts(null, 0, 0) }, now = { 1_762_000_000_000 })

    private val videoSaver = VideoSaver(
        temp = files,
        describe = { VideoFacts(ByteArray(300) { 4 }, width = 3840, height = 2160, durationMs = 1_200_000) },
        now = { 1_762_000_500_000 },
    )

    private val permission = object : CameraPermission {
        override fun granted() = true
        override fun request(onResult: (Boolean) -> Unit) = onResult(true)
        override fun openSettings() {}
    }

    private val launcher = object : PhoneCameraLauncher {
        override fun launch(path: String, lens: Lens?): Boolean {
            launchedPhotos += path
            return launchAnswer
        }

        override fun launchVideo(path: String, maxBytes: Long, lens: Lens?): Boolean {
            launchedVideos += path to maxBytes
            askedLens += lens
            return launchAnswer
        }

        override fun revokeAll() { events += "revoke" }
    }

    /** Wired as `AndroidAppHost` wires it. [unlimited] false leaves the video grace at its default. */
    private fun phoneCamera(unlimited: Boolean = true, offersVideo: Boolean = true): PhoneCamera {
        val photoGrace = { manager.beginGrace(GraceKind.CAMERA).let { token -> { token.release() } } }
        val videoGrace = { manager.beginGrace(GraceKind.PHONE_CAMERA_VIDEO).let { token -> { token.release() } } }
        val store: ((UnlockedVaultV2, String, (Float) -> Unit) -> ItemV2)? =
            if (offersVideo) { v, path, report -> videoSaver.savePhoneCameraVideo(v, path, report) } else null
        return PhoneCamera(
            files = files,
            lensOf = { Lens.BACK },
            permission = permission,
            launcher = launcher,
            beginGrace = photoGrace,
            openVault = { manager.vault },
            save = { v, photo -> photoSaver.savePhoneCameraPhoto(v, photo) },
            worker = { work.addLast(it) },
            main = { it() },
            beginVideoGrace = if (unlimited) videoGrace else photoGrace,
            saveVideo = store,
            holdIdle = { manager.holdIdle().let { hold -> { hold.release() } } },
            keepScreenOn = { on -> events += if (on) "screen kept on" else "screen free" },
        ).also { cam -> manager.addLockListener { cam.onLock() } }
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(files)
        val housekeeping = Housekeeping(files, files)
        manager = LockManager(clock = { now }, background = { it() }, onLocked = { housekeeping.onLock() }, asleepMs = { asleep })
        manager.addLockListener { locks += it }
        manager.unlocked(vault)
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    private fun drain() {
        while (work.isNotEmpty()) work.removeFirst()()
    }

    private fun record(cam: PhoneCamera) = cam.record(onProgress = { progress += it }, onDone = { outcomes += it })

    /** The phone's camera app writing into the file it was handed. */
    private fun cameraWrites(bytes: ByteArray) = files.writeDurably(launchedVideos.last().first, bytes)

    private fun captureFolder(): List<String> = files.list(VaultPaths.CAPTURE)

    private fun storedItems(): List<ItemV2> =
        if (vault.isLocked) AppVaults.open(files).use { it.manifest.items.toList() } else vault.manifest.items.toList()

    private fun read(item: ItemV2): ByteArray {
        val out = ArrayList<Byte>()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> for (i in o until o + n) out += b[i] }) }
        return out.toByteArray()
    }

    /** P36.20: a video opens on the side that took the photo before it. */
    @Test
    fun aVideoAfterAPhotoIsAskedForThatPhotosSide() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        files.writeDurably(launchedPhotos.last(), PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        drain()
        record(cam)
        assertEquals(listOf<Lens?>(Lens.BACK), askedLens)
    }

    // ---- A video recorded -----------------------------------------------------------------

    @Test
    fun aTwentyMinuteRecordingIsSavedOnReturnWithNoUnlockAndWithoutItsLocation() {
        val cam = phoneCamera()
        record(cam)
        val (path, _) = launchedVideos.single()
        assertTrue(path.startsWith("${VaultPaths.CAPTURE}/") && path.endsWith(".mp4"), path)
        assertTrue(path.substringAfterLast('/').removeSuffix(".mp4").matches(Regex("[0-9a-f]{32}")), "no date or count in the name")

        manager.onBackground() // the camera app covers the vault
        for (minutes in listOf(1L, 5L, 20L)) {
            now = 5_000_000L + minutes * 60_000
            manager.onDeadline()
            assertTrue(locks.isEmpty(), "still open behind the camera after $minutes min")
        }
        cameraWrites(PhoneCameraFixtures.videoWithLocation())
        manager.onForeground()
        cam.onResult(ok = true)
        assertTrue(cam.busy, "saving")
        drain()

        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes)
        assertTrue(locks.isEmpty(), "the owner is back in the vault with no unlock")
        val item = storedItems().single()
        assertEquals(ItemV2.MEDIA_VIDEO, item.mediaType)
        assertEquals("video/mp4", item.mimeType)
        assertEquals(3840, item.width)
        assertEquals(1_200_000, item.durationMs)
        assertEquals(1_762_000_500_000, item.createdAt, "when it was stored, as for a phone-camera photo")
        assertNotNull(item.thumbId)
        assertFalse(item.modifiedOnImport, "P21.21: stored as the camera app wrote it")
        assertEquals(ItemV2.SOURCE_PHONE_CAMERA, item.source, "spec §8.3 field 25: the phone camera (P18.8 fix round)")
        val stored = read(item)
        assertEquals(PhoneCameraFixtures.videoWithLocation().size, stored.size, "nothing in the file moved")
        assertTrue(stored.find(PhoneCameraFixtures.coordinates) >= 0, "P21.21: stored as the camera app wrote it")
        assertTrue(stored.find(PhoneCameraFixtures.pixels) > 0, "the recording itself is untouched")
        assertFalse(files.exists(path), "the plaintext temp file is gone")
        assertTrue(captureFolder().isEmpty())
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a }, "progress only goes up")
        assertFalse(cam.busy)
    }

    @Test
    fun theSizeLimitIsHalfTheFreeSpaceAfterTheMarginAndNoTimeLimitExists() {
        files.usable = 10L * 1024 * 1024 * 1024
        record(phoneCamera())
        assertEquals((10L * 1024 * 1024 * 1024 - 500L * 1024 * 1024) / 2, launchedVideos.single().second)
    }

    @Test
    fun tooLittleSpaceDoesNotOpenTheCameraOrTakeTheGrace() {
        files.usable = 500L * 1024 * 1024 + 2 * 50L * 1024 * 1024 - 2 // one byte short of a 50 MiB limit
        val cam = phoneCamera()
        record(cam)
        assertEquals(listOf(PhoneCameraOutcome.NO_SPACE), outcomes)
        assertTrue(launchedVideos.isEmpty())
        assertFalse(cam.busy)
        manager.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks, "no grace was taken")
    }

    @Test
    fun aQuickTimeVideoKeepsItsType() {
        val cam = phoneCamera()
        record(cam)
        cameraWrites(PhoneCameraFixtures.videoWithLocation(brand = "qt  ", location = false))
        cam.onResult(ok = true)
        drain()
        val item = storedItems().single()
        assertEquals("video/quicktime", item.mimeType)
        assertFalse(item.modifiedOnImport)
        assertContentEquals(PhoneCameraFixtures.videoWithLocation(brand = "qt  ", location = false), read(item), "byte for byte")
    }

    // ---- The screen turning off: the only thing that ends it early --------------------------

    @Test
    fun theScreenTurningOffMidRecordingLocksDeletesTheTempFileAndSavesNothing() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        now += 8 * 60_000
        cameraWrites(PhoneCameraFixtures.videoWithLocation()) // what it had written so far
        manager.onScreenOff()

        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        assertTrue(vault.isLocked)
        assertTrue(captureFolder().isEmpty(), "the lock sweep deleted the temp video")
        assertEquals("revoke", events.last(), "and the camera app can no longer write there")

        manager.onForeground()
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(storedItems().isEmpty(), "nothing was saved")
        assertFalse(cam.busy)
    }

    @Test
    fun aVideoTheCameraWroteAfterTheScreenOffLockIsStillDeletedOnReturn() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        manager.onScreenOff()
        cameraWrites(PhoneCameraFixtures.videoWithLocation()) // a camera that kept its file open
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(captureFolder().isEmpty())
    }

    @Test
    fun aPhoneThatSleptWhileTheAppWasFrozenLocksOnReturnAndTheVideoIsNotSaved() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        cameraWrites(PhoneCameraFixtures.videoWithLocation())
        now += 30 * 60_000
        asleep += 25 * 60_000 // the screen-off broadcast never arrived
        manager.onForeground()
        assertEquals(listOf(LockReason.SCREEN_OFF), locks)
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(captureFolder().isEmpty())
        assertTrue(storedItems().isEmpty())
    }

    // ---- Photos, and anything not wired for it, still get 60 s -----------------------------

    @Test
    fun aPhoneCameraPhotoStillLocksAfterSixtySeconds() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        manager.onBackground()
        now += 59_999
        manager.onDeadline()
        assertTrue(locks.isEmpty())
        now += 1
        manager.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
    }

    @Test
    fun aVideoGetsTheOrdinarySixtySecondsUnlessTheUnlimitedGraceIsWiredIn() {
        // The unlimited kind is never a default: PhoneCamera falls back to the photo's grace.
        val cam = phoneCamera(unlimited = false)
        record(cam)
        manager.onBackground()
        now += 60_000
        manager.onDeadline()
        assertEquals(listOf(LockReason.GRACE_ENDED), locks)
        assertTrue(vault.isLocked)
    }

    @Test
    fun whereVideosAreNotOfferedNothingOpens() {
        val cam = phoneCamera(offersVideo = false)
        record(cam)
        assertEquals(listOf(PhoneCameraOutcome.NO_CAMERA_APP), outcomes)
        assertTrue(launchedVideos.isEmpty())
        assertFalse(cam.busy)
    }

    // ---- Every other ending deletes it ----------------------------------------------------

    @Test
    fun cancellingSavesNothingAndDeletesWhatTheCameraWrote() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        cameraWrites(PhoneCameraFixtures.videoWithLocation())
        manager.onForeground()
        cam.onResult(ok = false)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.CANCELLED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
        assertTrue(locks.isEmpty())
    }

    @Test
    fun aRecordingThatNeverReachedItsFileSaysSo() {
        // Some camera apps ignore the file they are given for video and save to the gallery.
        for (write in listOf<(() -> Unit)?>(null, { cameraWrites(ByteArray(0)) })) {
            outcomes.clear()
            val cam = phoneCamera()
            record(cam)
            write?.invoke()
            cam.onResult(ok = true)
            drain()
            assertEquals(listOf(PhoneCameraOutcome.MISSING), outcomes)
            assertTrue(storedItems().isEmpty())
            assertTrue(captureFolder().isEmpty())
            assertFalse(cam.busy)
        }
    }

    @Test
    fun somethingThatIsNotAVideoIsRefusedAndDeleted() {
        val cam = phoneCamera()
        record(cam)
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.FAILED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
    }

    @Test
    fun aVideoWithNoMovieBoxIsStoredAsItIs() {
        val cam = phoneCamera()
        record(cam)
        cameraWrites(PhoneCameraFixtures.video()) // no movie box: nothing to check it against
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes, "P21.21: nothing to check, so nothing refused")
        assertEquals(1, storedItems().size)
        assertTrue(captureFolder().isEmpty())
    }

    @Test
    fun leavingTheAppWhileTheVideoIsSavedLocksAtOnceAndKeepsNothing() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        cameraWrites(PhoneCameraFixtures.videoWithLocation())
        manager.onForeground()
        cam.onResult(ok = true)
        manager.onBackground() // Home, before the worker has stored it
        assertEquals(listOf(LockReason.BACKGROUND), locks, "rule 5: no grace covers the save")
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
    }

    @Test
    fun noCameraAppSaysSoAndTheGraceIsGivenBack() {
        launchAnswer = false
        val cam = phoneCamera()
        record(cam)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.NO_CAMERA_APP), outcomes)
        manager.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks, "the unlimited grace did not stay behind")
    }

    // ---- While it records and saves ---------------------------------------------------------

    @Test
    fun theIdleLockIsHeldAndTheScreenKeptOnOnlyWhileTheVideoIsSaved() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        cameraWrites(PhoneCameraFixtures.videoWithLocation())
        manager.onForeground()
        cam.onResult(ok = true)
        assertNull(manager.nextDeadlineMs(), "a long save is not cut off by the idle lock")
        assertEquals("screen kept on", events.last())
        drain()
        assertEquals("screen free", events.last())
        assertEquals(now + LockManager.DEFAULT_IDLE_TIMEOUT_MS, manager.nextDeadlineMs(), "the idle lock counts again")
    }

    @Test
    fun aSecondRequestIsRefusedWhileOneRecordsAndNoSecondGraceIsTaken() {
        val cam = phoneCamera()
        record(cam)
        record(cam)
        cam.take { outcomes += it }
        assertEquals(listOf(PhoneCameraOutcome.BUSY, PhoneCameraOutcome.BUSY), outcomes)
        assertEquals(1, launchedVideos.size)
        assertTrue(launchedPhotos.isEmpty())
    }

    @Test
    fun theGraceEndsWithTheCamerasReturnSoTheNextLeaveLocks() {
        val cam = phoneCamera()
        record(cam)
        manager.onBackground()
        manager.onForeground()
        cam.onResult(ok = false)
        drain()
        manager.onBackground()
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }

    // ---- The saver on its own -------------------------------------------------------------

    @Test
    fun theSaverRefusesAPhotoAndDeletesTheFile() {
        files.createDirectories(VaultPaths.CAPTURE)
        files.writeDurably("${VaultPaths.CAPTURE}/x.mp4", PhoneCameraFixtures.heicWithGps())
        assertFailsWith<NotAVideoException> { videoSaver.savePhoneCameraVideo(vault, "${VaultPaths.CAPTURE}/x.mp4") }
        assertFalse(files.exists("${VaultPaths.CAPTURE}/x.mp4"))
        assertTrue(vault.manifest.items.isEmpty())
    }

    @Test
    fun theSaverStoresAVideoItCannotParseAndDeletesTheFile() {
        files.createDirectories(VaultPaths.CAPTURE)
        files.writeDurably("${VaultPaths.CAPTURE}/y.mp4", PhoneCameraFixtures.video())
        videoSaver.savePhoneCameraVideo(vault, "${VaultPaths.CAPTURE}/y.mp4")
        assertFalse(files.exists("${VaultPaths.CAPTURE}/y.mp4"))
        assertEquals(1, vault.manifest.items.size, "P21.21: stored as received")
    }
}

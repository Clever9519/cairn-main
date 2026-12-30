package com.cairnlabs.core.camera

import com.cairnlabs.core.camera.PhoneCameraFixtures.find
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.Housekeeping
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * P8.6: a photo from the phone's own camera app. The camera app is faked: it
 * "writes" into the temp file the launcher was given, then the test delivers
 * the result the Activity would. A real vault in memory stores the photo.
 */
class PhoneCameraTest {

    private val files = MemoryFileSystem()
    private lateinit var vault: UnlockedVaultV2

    /** What happened, in order: grace taken and released, camera launched, access revoked. */
    private val events = mutableListOf<String>()
    private var granted = true
    private var pendingPermission: ((Boolean) -> Unit)? = null
    private var launchAnswer: () -> Boolean = { true }
    private val launched = mutableListOf<String>()
    private val askedLens = mutableListOf<Lens?>()
    private var takenWith: Lens? = null
    private var lockWhileSaving: () -> Unit = {}
    private val outcomes = mutableListOf<PhoneCameraOutcome>()
    private val work = ArrayDeque<() -> Unit>()
    private var handedToSave: ByteArray? = null

    private val saver = PhotoSaver(
        describe = { PhotoFacts(ByteArray(100) { 3 }, width = 4000, height = 3000) },
        now = { 1_762_000_000_000 },
    )

    private val permission = object : CameraPermission {
        override fun granted() = granted
        override fun request(onResult: (Boolean) -> Unit) { events += "permission prompt"; pendingPermission = onResult }
        override fun openSettings() {}
    }

    private val launcher = object : PhoneCameraLauncher {
        override fun launch(path: String, lens: Lens?): Boolean {
            askedLens += lens
            events += "launch"
            launched += path
            return launchAnswer()
        }

        override fun revokeAll() { events += "revoke" }
    }

    private fun phoneCamera() = PhoneCamera(
        files = files,
        permission = permission,
        launcher = launcher,
        beginGrace = {
            events += "grace taken"
            ({ events += "grace released" })
        },
        openVault = { vault.takeIf { !it.isLocked } },
        save = { v, photo ->
            handedToSave = photo
            saver.savePhoneCameraPhoto(v, photo).also { lockWhileSaving() }
        },
        worker = { work.addLast(it) },
        main = { it() },
        lensOf = { takenWith },
    )

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(files)
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    private fun drain() {
        while (work.isNotEmpty()) work.removeFirst()()
    }

    /** The phone's camera app writing its photo into the file it was handed. */
    private fun cameraWrites(bytes: ByteArray) = files.writeDurably(launched.last(), bytes)

    private fun captureFolder(): List<String> = files.list(VaultPaths.CAPTURE)

    private fun storedItems(): List<ItemV2> =
        if (vault.isLocked) AppVaults.open(files).use { it.manifest.items.toList() } else vault.manifest.items.toList()

    private fun read(item: ItemV2): ByteArray {
        val out = ArrayList<Byte>()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> for (i in o until o + n) out += b[i] }) }
        return out.toByteArray()
    }

    private fun graceBalanced() = assertEquals(
        events.count { it == "grace taken" },
        events.count { it == "grace released" },
        "every grace token taken is released: $events",
    )

    /** P36.20: the next photo opens on the side that took the last one, until a lock; an untold side changes nothing. */
    @Test
    fun theSideLastUsedIsAskedForUntilALock() {
        val cam = phoneCamera()
        fun shot(lens: Lens?) {
            takenWith = lens
            cam.take { outcomes += it }
            cameraWrites(PhoneCameraFixtures.jpegWithGps())
            cam.onResult(ok = true)
            drain()
        }
        shot(Lens.BACK)
        shot(null)
        shot(Lens.FRONT)
        shot(null)
        cam.onLock()
        shot(null)
        assertEquals(listOf(null, Lens.BACK, Lens.BACK, Lens.FRONT, null), askedLens)
        assertEquals(List(5) { PhoneCameraOutcome.SAVED }, outcomes)
    }

    /** A lock between reading the side and coming back to the main thread: the side is forgotten all the same. */
    @Test
    fun aLockWhileThePhotoIsSavedForgetsItsSide() {
        val cam = phoneCamera()
        takenWith = Lens.FRONT
        lockWhileSaving = { vault.close(); cam.onLock() }
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        drain()
        lockWhileSaving = {}
        vault = AppVaults.open(files)
        cam.take { outcomes += it }
        assertEquals(listOf<Lens?>(null, null), askedLens)
    }

    @Test
    fun aPhotosFocalLengthTellsItsSide() {
        val front = listOf(3.3f)
        val back = listOf(6.3f, 2.2f)
        assertEquals(Lens.FRONT, lensOfPhoto(3.3, front, back))
        assertEquals(Lens.FRONT, lensOfPhoto(3.34, front, back), "rounded")
        assertEquals(Lens.BACK, lensOfPhoto(6.3, front, back))
        assertEquals(Lens.BACK, lensOfPhoto(18.6, front, back), "a zoom lens the phone does not list")
        assertEquals(null, lensOfPhoto(3.3, front, listOf(3.3f)), "both sides have it")
        assertEquals(null, lensOfPhoto(0.0, front, back), "the photo does not say")
        assertEquals(null, lensOfPhoto(6.3, emptyList(), back), "no front camera is listed")
    }

    // ---- A photo taken -----------------------------------------------------------------

    @Test
    fun aPhotoTakenIsSavedWithoutItsLocationAndTheTempFileIsGone() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        assertEquals(listOf("grace taken", "launch"), events, "the grace token is taken just before the camera app starts")
        val path = launched.single()
        assertTrue(path.startsWith("${VaultPaths.CAPTURE}/") && path.endsWith(".jpg"), path)
        assertTrue(cam.busy)

        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        assertTrue(events.indexOf("revoke") in 0 until events.indexOf("grace released"), "access is taken back at once: $events")
        drain()

        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes)
        val item = storedItems().single()
        assertEquals("image/jpeg", item.mimeType)
        assertFalse(item.modifiedOnImport, "P21.21: stored as the camera wrote it")
        val stored = read(item)
        assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0, "P21.21: the latitude stays")
        assertTrue(stored.find(PhoneCameraFixtures.pixels) > 0, "the picture is untouched")
        assertFalse(files.exists(path), "the temp file is gone")
        assertTrue(captureFolder().isEmpty())
        assertTrue(handedToSave!!.all { it == 0.toByte() }, "the photo read into memory is wiped")
        assertFalse(cam.busy)
        graceBalanced()
    }

    @Test
    fun aHeicFromThePhonesCameraIsKeptAsHeicWithoutItsLocation() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        val heic = PhoneCameraFixtures.heicWithGps()
        cameraWrites(heic)
        cam.onResult(ok = true)
        drain()

        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes)
        val item = storedItems().single()
        assertEquals("image/heic", item.mimeType, "not re-encoded (spec §4)")
        assertFalse(item.modifiedOnImport)
        val stored = read(item)
        assertEquals(heic.size, stored.size, "cleaned in place")
        assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0)
        assertTrue(captureFolder().isEmpty())
        graceBalanced()
    }

    @Test
    fun aPhoneCameraPhotoIsStoredAsTheCameraWroteIt() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps(PhoneCameraFixtures.makerSegment))
        cam.onResult(ok = true)
        drain()
        val stored = read(storedItems().single())
        assertTrue(stored.find(PhoneCameraFixtures.makerSegment) >= 0, "P21.21: the maker data stays")
        assertTrue(stored.find(PhoneCameraFixtures.latitude) >= 0, "P21.21: and so does the location")
    }

    @Test
    fun eachPhotoGetsANewRandomName() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cam.onResult(ok = false)
        drain()
        cam.take { outcomes += it }
        val names = launched.map { it.substringAfterLast('/').removeSuffix(".jpg") }
        assertEquals(2, names.size)
        assertNotEquals(names[0], names[1])
        assertTrue(names.all { it.matches(Regex("[0-9a-f]{32}")) }, "no date or count in the name: $names")
    }

    @Test
    fun aWindowGoneForGoodEndsTheRequestSoTheNextOneOpensTheCamera() {
        // S25, P15.4 #12: the Activity was finished while the camera app was open; its result never came, and busy
        // stayed true for the rest of the process, so the phone camera never opened again.
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onHostGone()
        drain()
        assertEquals(listOf(PhoneCameraOutcome.CANCELLED), outcomes)
        assertFalse(cam.busy)
        assertTrue(captureFolder().isEmpty(), "the temp file is swept (rule 6)")
        assertTrue("revoke" in events)
        graceBalanced()

        cam.take { outcomes += it }
        assertEquals(2, launched.size, "the next photo starts the camera app")
        cam.onHostGone()
        cam.onHostGone()
        assertEquals(listOf(PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.CANCELLED), outcomes, "settled once")
    }

    // ---- Every other ending deletes it ---------------------------------------------------

    @Test
    fun cancellingSavesNothingAndDeletesWhatTheCameraWrote() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps()) // some camera apps leave a file behind on cancel
        cam.onResult(ok = false)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.CANCELLED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
        assertFalse(cam.busy)
        graceBalanced()
    }

    @Test
    fun anEmptyFileSavesNothing() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(ByteArray(0))
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.CANCELLED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
        graceBalanced()
    }

    @Test
    fun noFileAtAllSavesNothing() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.FAILED), outcomes)
        assertTrue(storedItems().isEmpty())
        graceBalanced()
    }

    @Test
    fun theVaultLockingWhileTheCameraWasOpenDeletesTheShot() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        vault.lock() // the minute ran out
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(captureFolder().isEmpty(), "deleted on return, not kept for the next unlock")
        assertTrue(storedItems().isEmpty())
        graceBalanced()
    }

    @Test
    fun aLockTakesBackTheCameraAppsAccessAtOnce() {
        val cam = phoneCamera()
        cam.onLock()
        assertFalse("revoke" in events, "nothing to take back when no camera app is open")
        cam.take { outcomes += it }
        vault.lock()
        cam.onLock()
        assertEquals("revoke", events.last(), "the camera app can no longer write into capture/: $events")
        assertTrue(outcomes.isEmpty(), "the outcome waits for the camera app to come back")
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        graceBalanced()
    }

    @Test
    fun aPhotoWrittenAfterTheLockSweepIsStillDeleted() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        vault.lock()
        Housekeeping(files, MemoryFileSystem()).onLock() // the lock sweep runs first...
        cameraWrites(PhoneCameraFixtures.jpegWithGps()) // ...then the camera app saves its photo
        assertTrue(captureFolder().isNotEmpty(), "precondition")
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(captureFolder().isEmpty())
    }

    @Test
    fun aLockWhileSavingKeepsNothing() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        vault.lock() // after the result, before the worker reads the file
        drain()
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(captureFolder().isEmpty())
        assertTrue(storedItems().isEmpty())
        assertTrue(handedToSave!!.all { it == 0.toByte() }, "wiped although it was never stored")
    }

    @Test
    fun somethingThatIsNotAPhotoIsRefusedAndDeleted() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.video())
        cam.onResult(ok = true)
        drain()
        assertEquals(listOf(PhoneCameraOutcome.FAILED), outcomes)
        assertTrue(storedItems().isEmpty())
        assertTrue(captureFolder().isEmpty())
        graceBalanced()
    }

    @Test
    fun aResultThisProcessNeverAskedForOnlyEmptiesTheFolder() {
        // The app was killed while the camera app was open; Android restarts it and delivers the result.
        files.createDirectories(VaultPaths.CAPTURE)
        files.writeDurably("${VaultPaths.CAPTURE}/0123456789abcdef0123456789abcdef.jpg", PhoneCameraFixtures.jpegWithGps())
        val restarted = phoneCamera()
        restarted.onResult(ok = true)
        drain()
        assertTrue(outcomes.isEmpty(), "nothing to report to")
        assertTrue(captureFolder().isEmpty())
        assertTrue(storedItems().isEmpty(), "never saved, not even into an unlocked vault")
        assertTrue("revoke" in events)
    }

    /**
     * P21.16, F7 on the S25: its camera writes the file only when the shot is confirmed, after Android had already
     * ended the app, so the launch sweep found nothing. The result that arrives in the new process is the sign.
     */
    @Test
    fun aResultAfterTheAppWasEndedIsToldOnce() {
        for (ok in listOf(true, false)) {
            val restarted = phoneCamera()
            assertFalse(restarted.takeResultLost(), "nothing yet")
            restarted.onResult(ok) // the capture folder is still empty, or not there at all
            drain()
            assertTrue(restarted.takeResultLost(), "ok=$ok")
            assertFalse(restarted.takeResultLost(), "said once")
        }
    }

    @Test
    fun aResultThisProcessAskedForIsNotALostOne() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        drain()
        cam.take { outcomes += it }
        cam.onResult(ok = false)
        drain()
        cam.take { outcomes += it }
        cam.onHostGone()
        drain()
        cam.take { outcomes += it }
        vault.lock()
        cam.onLock()
        cam.onResult(ok = true) // a lock has its own notice (P8.6)
        drain()
        assertEquals(
            listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.LOCKED),
            outcomes,
        )
        assertFalse(cam.takeResultLost())
    }

    @Test
    fun noCameraAppSaysSoAndReleasesTheGrace() {
        launchAnswer = { false }
        val cam = phoneCamera()
        cam.take { outcomes += it }
        drain()
        assertEquals(listOf(PhoneCameraOutcome.NO_CAMERA_APP), outcomes)
        assertFalse(cam.busy)
        assertTrue(captureFolder().isEmpty())
        graceBalanced()
    }

    @Test
    fun aLaunchThatThrowsFailsAndReleasesTheGrace() {
        launchAnswer = { throw IllegalStateException("refused") }
        val cam = phoneCamera()
        cam.take { outcomes += it }
        drain()
        assertEquals(listOf(PhoneCameraOutcome.FAILED), outcomes)
        assertFalse(cam.busy)
        graceBalanced()
    }

    // ---- One at a time, and permission first --------------------------------------------

    @Test
    fun aSecondRequestIsRefusedWhileOneIsOpenOrSaving() {
        val cam = phoneCamera()
        cam.take { outcomes += it }
        cam.take { outcomes += it }
        assertEquals(listOf(PhoneCameraOutcome.BUSY), outcomes, "refused while the camera app is open")
        assertEquals(1, launched.size)

        cameraWrites(PhoneCameraFixtures.jpegWithGps())
        cam.onResult(ok = true)
        cam.take { outcomes += it }
        assertEquals(listOf(PhoneCameraOutcome.BUSY, PhoneCameraOutcome.BUSY), outcomes, "and while it is being saved")
        drain()
        assertEquals(PhoneCameraOutcome.SAVED, outcomes.last())

        cam.take { outcomes += it }
        assertEquals(2, launched.size, "free again once it is settled")
        cam.onResult(ok = false)
        drain()
        graceBalanced()
    }

    @Test
    fun withoutCameraPermissionItAsksFirstAndARefusalLaunchesNothing() {
        granted = false
        val cam = phoneCamera()
        cam.take { outcomes += it }
        assertEquals(listOf("permission prompt"), events, "no grace and no camera app before the answer")
        cam.take { outcomes += it }
        assertEquals(listOf(PhoneCameraOutcome.BUSY), outcomes)
        pendingPermission!!.invoke(false)
        assertEquals(listOf(PhoneCameraOutcome.BUSY, PhoneCameraOutcome.NO_PERMISSION), outcomes)
        assertTrue(launched.isEmpty())
        assertFalse(cam.busy)
    }

    @Test
    fun withCameraPermissionGrantedAtThePromptItLaunches() {
        granted = false
        val cam = phoneCamera()
        cam.take { outcomes += it }
        granted = true
        pendingPermission!!.invoke(true)
        assertEquals(listOf("permission prompt", "grace taken", "launch"), events)
    }

    @Test
    fun aLockDuringThePermissionPromptLaunchesNothing() {
        granted = false
        val cam = phoneCamera()
        cam.take { outcomes += it }
        vault.lock()
        pendingPermission!!.invoke(true)
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        assertTrue(launched.isEmpty())
    }

    // ---- The saver on its own --------------------------------------------------------

    @Test
    fun theSaverRefusesAVideoAndWipesIt() {
        val video = PhoneCameraFixtures.video()
        assertFailsWith<NotAPhotoException> { saver.savePhoneCameraPhoto(vault, video) }
        assertTrue(video.all { it == 0.toByte() })
        assertTrue(vault.manifest.items.isEmpty())
    }

    @Test
    fun theSaverKeepsAPhotoWithoutLocationByteForByte() {
        val plain = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) +
            PhoneCameraFixtures.pixels + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val item = saver.savePhoneCameraPhoto(vault, plain.copyOf())
        assertContentEquals(plain, read(item))
        assertFalse(item.modifiedOnImport)
        assertEquals(ItemV2.SOURCE_PHONE_CAMERA, item.source, "spec §8.3 field 25: the phone camera (P18.8 fix round)")
    }

    /**
     * P18.8 fix round (review C1): a phone-camera JPEG whose location was removed records the phone camera as its
     * source, so it can never be mistaken for an item with no source recorded (source 0).
     */
    @Test
    fun aPhoneCameraJpegWhoseLocationWasRemovedIsSourceTwo() {
        val item = saver.savePhoneCameraPhoto(vault, PhoneCameraFixtures.jpegWithGps())
        assertFalse(item.modifiedOnImport, "P21.21: nothing removed")
        assertEquals(ItemV2.SOURCE_PHONE_CAMERA, item.source)
    }
}

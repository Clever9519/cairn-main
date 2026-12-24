package com.cairnlabs.core.camera

import com.cairnlabs.core.ui.modeTabs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.6: Scan, a mode of the open vault's camera that turns shots into pages and never into photos. */
class CameraScanModeTest {

    private class FakeEngine(val events: CameraEvents) : CameraEngine {
        val shots = ArrayDeque<(ByteArray) -> Unit>()
        val modes = mutableListOf<CaptureMode>()
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) { shots.addLast(onJpeg) }
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setMode(mode: CaptureMode) { modes += mode }
        override fun release() {}
        var zoomSet: Float? = null
        override fun setZoom(ratio: Float) { zoomSet = ratio }

        /** P33.23: the shape photos are taken in, and whether the camera rests under the scanner's pages. */
        var shape = PhotoRatio.FOUR_THREE
        var resting = false
        override fun setRatio(ratio: PhotoRatio) { shape = ratio }
        override fun setCovered(covered: Boolean) { resting = covered }

        /** P34.3: the frame listener the model set, and each focus on the page before a shot. */
        var frames: ((ScanFrame) -> Unit)? = null
        val focuses = mutableListOf<Pair<Float, Float>>()
        override fun setFrameListener(listener: ((ScanFrame) -> Unit)?) { frames = listener }
        override fun focusForShot(x: Float, y: Float, then: () -> Unit) {
            focuses += x to y
            if (holdFocus) focusing = then else then()
        }

        /** P34.6: the focus is held until the test lets it settle with [focusing]. */
        var holdFocus = false
        var focusing: (() -> Unit)? = null
    }

    private class FakeScan : ScanTarget {
        var pages = 0
        var full = false
        val jpegs = mutableListOf<ByteArray>()
        var accept = true
        override val pageCount: Int get() = pages
        override val isFull: Boolean get() = full
        override fun addJpeg(jpeg: ByteArray, done: (Boolean) -> Unit) {
            jpegs += jpeg
            if (accept) pages++
            done(accept)
        }

        // P34.3: what the camera told the scan.
        val opens = mutableListOf<Boolean>()
        var shot: (() -> Unit)? = null
        var auto: Boolean? = null
        val analysed = mutableListOf<ScanFrame>()
        override var track: com.cairnlabs.core.scan.TrackState? = null
        override fun docScanOpen(open: Boolean) { opens += open }
        override fun setAutoShot(shot: (() -> Unit)?) { this.shot = shot }
        override fun chooseAutoCapture(on: Boolean) { auto = on }
        override fun analyse(frame: ScanFrame) { analysed += frame }
    }

    private val engines = mutableListOf<FakeEngine>()
    private val saved = mutableListOf<ByteArray>()

    private val permission = object : CameraPermission {
        override fun granted() = true
        override fun request(onResult: (Boolean) -> Unit) {}
        override fun openSettings() {}
    }

    private val choicesSeen = mutableListOf<CameraChoices>()

    private val sounds = mutableListOf<String>()

    private fun model(scan: ScanTarget?, choices: CameraChoices = CameraChoices()) = CameraModel(
        permission,
        hasLens = { true },
        newEngine = { _, events -> FakeEngine(events).also { engines += it } },
        save = { jpeg, done -> saved += jpeg; done(null) },
        shutterSound = { sounds += "shutter" },
        requiredShutterSound = { sounds += "required" },
        scan = scan,
        choices = choices,
        onChoices = { choicesSeen += it },
    ).also {
        it.start()
        engines.last().events.onOpened()
    }

    @Test
    fun theScanTabIsOfferedOnlyWhereThereIsAScanToAddTo() {
        assertEquals(listOf("Video", "Photo", "Doc scan"), modeTabs(model(FakeScan())).map { it.label })
        // The locked camera (P17.2) has no scan: its strip is as before.
        assertEquals(listOf("Video", "Photo"), modeTabs(model(null)).map { it.label })
    }

    @Test
    fun scanModeIsPhotoForTheEngineAndAShotBecomesAPageNotAPhoto() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        assertTrue(m.scanning)
        assertEquals(CaptureMode.PHOTO, m.mode)
        assertTrue(modeTabs(m).first { it.label == "Doc scan" }.selected)
        assertFalse(modeTabs(m).first { it.label == "Photo" }.selected)
        m.shutter()
        engines.last().shots.removeFirst()(ByteArray(8) { 3 })
        assertEquals(1, scan.pages)
        assertEquals(1, scan.jpegs.size)
        assertTrue(saved.isEmpty(), "nothing went to the vault")
        assertEquals(0, m.saving)
        assertEquals(0, m.failed)
        assertContentEquals(ByteArray(8) { 3 }, scan.jpegs.single())
    }

    /** An engine that has opened and can zoom from 0.6 to 5. */
    private fun opened() = engines.last().events.run {
        onOpened()
        onZoomRange(0.6f, 5f)
    }

    @Test
    fun docScanUsesTheBackLensAtOneAndPhotoGetsItsOwnBack() {
        val scan = FakeScan()
        val m = model(scan)
        opened()
        m.switchLens()
        opened()
        m.zoomTo(2f)
        m.selectScan()
        assertEquals(Lens.BACK, m.lens)
        assertEquals(1f, m.zoom)
        opened()
        assertNotNull(engines.last().frames, "the new lens's engine reads the frames")
        m.zoomTo(3f) // a pinch still zooms
        m.selectMode(CaptureMode.PHOTO)
        assertEquals(Lens.FRONT, m.lens)
        opened()
        assertEquals(2f, m.zoom)
        assertEquals(2f, engines.last().zoomSet)
        assertNull(engines.last().frames)
    }

    @Test
    fun leavingDocScanForVideoOnTheSameLensPutsTheZoomBack() {
        val m = model(FakeScan())
        opened()
        m.zoomTo(0.6f)
        m.selectScan()
        assertEquals(1f, m.zoom)
        val engine = engines.last()
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(0.6f, m.zoom)
        assertEquals(0.6f, engine.zoomSet)
        assertEquals(1, engines.size, "nothing was reopened")
    }

    @Test
    fun aPhoneWithOnlyAFrontCameraStillScans() {
        val m = CameraModel(
            permission,
            hasLens = { it == Lens.FRONT },
            newEngine = { _, events -> FakeEngine(events).also { engines += it } },
            save = { _, done -> done(null) },
            scan = FakeScan(),
        )
        m.start()
        opened()
        m.selectScan()
        assertTrue(m.scanning)
        assertEquals(Lens.FRONT, m.lens)
        m.selectMode(CaptureMode.PHOTO)
        assertEquals(Lens.FRONT, m.lens)
    }

    @Test
    fun aPageTheScanRefusesCountsAsAFailure() {
        val scan = FakeScan().also { it.accept = false }
        val m = model(scan)
        m.selectScan()
        m.shutter()
        engines.last().shots.removeFirst()(ByteArray(4))
        assertEquals(1, m.failed)
        assertEquals(0, m.saving)
    }

    @Test
    fun aFullScanStopsTheShutter() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        assertTrue(m.canShoot)
        scan.full = true
        assertFalse(m.canShoot)
        m.shutter()
        assertTrue(engines.last().shots.isEmpty())
        // Photo mode is not affected by a full scan.
        m.selectMode(CaptureMode.PHOTO)
        assertFalse(m.scanning)
        assertTrue(m.canShoot)
    }

    @Test
    fun photoVideoAndMakerModesEndScanMode() {
        val m = model(FakeScan())
        m.selectScan()
        m.selectMode(CaptureMode.PHOTO)
        assertFalse(m.scanning, "Photo again leaves Scan")
        m.selectScan()
        m.selectMode(CaptureMode.VIDEO)
        assertFalse(m.scanning)
        assertEquals(CaptureMode.VIDEO, m.mode)
        // From Video, Scan goes through Photo.
        m.selectScan()
        assertTrue(m.scanning)
        assertEquals(CaptureMode.PHOTO, m.mode)
        assertEquals(CaptureMode.PHOTO, engines.last().modes.last())
    }

    @Test
    fun withoutAScanTargetSelectScanDoesNothingAndPhotosStillSave() {
        val m = model(null)
        m.selectScan()
        assertFalse(m.scanning)
        m.shutter()
        engines.last().shots.removeFirst()(ByteArray(4))
        assertEquals(1, saved.size)
    }

    @Test
    fun theFrontCameraShotIsNotMirroredForAScan() {
        // The mirror only flips the EXIF orientation of a photo; a page must read the right way round.
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        m.switchLens()
        engines.last().events.onOpened()
        m.shutter()
        // A 4-byte array is no JPEG: if the model tried to mirror it, it would throw or change it.
        val jpeg = byteArrayOf(1, 2, 3, 4)
        engines.last().shots.removeFirst()(jpeg)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), scan.jpegs.single())
    }

    // ---- P34.3: frames, Auto scan and the focus on the page ----

    private fun frame() = ScanFrame(IntArray(4), 2, 2, 0, false, 0)

    @Test
    fun framesFlowOnlyInDocScanAndStopOnLeavingAndOnRelease() {
        val scan = FakeScan()
        val m = model(scan)
        val e = engines.last()
        assertNull(e.frames, "Photo mode reads no frames")
        m.selectScan()
        assertEquals(listOf(true), scan.opens)
        e.frames!!(frame())
        assertEquals(1, scan.analysed.size)
        m.selectMode(CaptureMode.VIDEO)
        assertNull(e.frames, "leaving Doc scan stops them")
        assertEquals(listOf(true, false), scan.opens)
        assertNull(scan.shot)
        m.selectScan()
        assertNotNull(e.frames)
        m.release()
        assertNull(e.frames, "the camera ending (and so the vault locking) stops them")
        assertEquals(false, scan.opens.last())
    }

    @Test
    fun aNewLensGetsTheFramesAndTheOldOneLetsGo() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        val first = engines.last()
        m.switchLens()
        engines.last().events.onOpened()
        assertNull(first.frames)
        assertNotNull(engines.last().frames)
    }

    @Test
    fun autoScanTakesTheShotFocusedOnThePageAndFramesWaitMeanwhile() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        val e = engines.last()
        scan.track = com.cairnlabs.core.scan.TrackState(
            com.cairnlabs.core.scan.ScanQuad(
                com.cairnlabs.core.scan.ScanPoint(0.2f, 0.2f), com.cairnlabs.core.scan.ScanPoint(0.6f, 0.2f),
                com.cairnlabs.core.scan.ScanPoint(0.6f, 0.8f), com.cairnlabs.core.scan.ScanPoint(0.2f, 0.8f),
            ),
            steady = true,
            progress = 1f,
            fire = false,
        )
        scan.shot!!()
        assertEquals(1, e.focuses.size)
        assertEquals(0.4f, e.focuses.single().first, 0.001f)
        assertEquals(0.5f, e.focuses.single().second, 0.001f)
        assertEquals(1, e.shots.size)
        e.frames!!(frame())
        assertTrue(scan.analysed.isEmpty(), "no frame is read while the page is being shot")
        e.shots.removeFirst()(ByteArray(4))
        e.frames!!(frame())
        assertEquals(1, scan.analysed.size)
        assertEquals(1, scan.pages)
    }

    @Test
    fun autoScanDoesNothingOutsideDocScanOrWhenTheScanIsFull() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        val shot = scan.shot!!
        scan.full = true
        shot()
        assertTrue(engines.last().shots.isEmpty())
        scan.full = false
        m.selectMode(CaptureMode.PHOTO)
        shot()
        assertTrue(engines.last().shots.isEmpty())
    }

    @Test
    fun autoScanStartsOnIsRememberedWhenTurnedOffAndTheTorchIsNot() {
        val scan = FakeScan()
        val m = model(scan)
        assertTrue(m.autoScan)
        assertEquals(true, scan.auto)
        m.toggleAutoScan()
        assertFalse(m.autoScan)
        assertEquals(false, scan.auto)
        assertFalse(choicesSeen.last().autoScan, "kept with the camera's choices")
        val again = FakeScan()
        assertFalse(model(again, choicesSeen.last()).autoScan)
        assertEquals(false, again.auto)
    }

    @Test
    fun theTorchWorksInDocScanAndGoesOffOnLeaving() {
        val m = model(FakeScan())
        engines.last().events.onFlashAvailable(true)
        m.toggleTorch()
        assertFalse(m.torch, "Photo mode has no torch")
        m.selectScan()
        m.toggleTorch()
        assertTrue(m.torch, "Doc scan has one, for a page in a dim room")
        m.selectMode(CaptureMode.PHOTO)
        assertFalse(m.torch, "leaving Doc scan turns it off")
    }

    /** P34.6: Sealed Scan focuses on every shot; with no page seen, on the middle of the picture. */
    @Test
    fun everyDocScanShotFocusesFirstOnTheMiddleWhenNoPageIsSeen() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        val e = engines.last()
        m.shutter()
        assertEquals(listOf(0.5f to 0.5f), e.focuses)
        assertEquals(1, e.shots.size)
        e.shots.removeFirst()(ByteArray(4))
        assertEquals(1, scan.pages)
    }

    /**
     * P34.6, Owner on the S25 Ultra: the sound and the blink came at the press, before the focus and the photo, so the
     * phone moved too early. Now the press only holds; the sound comes when the photo is taken, the blink when it arrives.
     */
    @Test
    fun docScanSoundsWhenThePhotoIsTakenAndBlinksWhenItArrives() {
        val scan = FakeScan()
        val m = model(scan)
        m.selectScan()
        val e = engines.last().also { it.holdFocus = true }
        m.shutter()
        assertTrue(m.taking)
        assertEquals(0, m.shots, "no blink while the camera focuses")
        assertTrue(sounds.isEmpty(), "no shutter sound before the focus")
        assertTrue(e.shots.isEmpty())
        e.focusing!!()
        assertEquals(listOf("required"), sounds, "the shutter sounds as the photo is taken, where the law asks")
        assertEquals(0, m.shots)
        e.shots.removeFirst()(ByteArray(4))
        assertEquals(1, m.shots, "the blink once the photo is here")
        assertEquals(listOf("required"), sounds, "once")
        assertEquals(1, scan.pages)
    }

    @Test
    fun photoModeStillSoundsAndBlinksAtThePress() {
        val m = model(FakeScan())
        val e = engines.last()
        m.shutter()
        assertEquals(1, m.shots)
        assertEquals(listOf("required"), sounds)
        assertTrue(e.focuses.isEmpty(), "Photo takes the shot at once")
        assertEquals(1, e.shots.size)
    }

    // ---- P33.23: Photo's settings stay in Photo (Owner, build 19) ----

    @Test
    fun theSelfTimerDoesNotDelayAPage() {
        val scan = FakeScan()
        val waits = mutableListOf<Long>()
        val m = CameraModel(
            permission,
            hasLens = { true },
            newEngine = { _, events -> FakeEngine(events).also { engines += it } },
            schedule = { ms, _ -> waits += ms; {} },
            scan = scan,
            choices = CameraChoices(timer = SelfTimer.TEN),
        )
        m.start()
        opened()
        m.selectScan()
        m.shutter()
        assertNull(m.countdown)
        assertEquals(1, engines.last().shots.size, "taken at the press")
        engines.last().shots.removeFirst()(ByteArray(4))
        m.selectMode(CaptureMode.PHOTO)
        m.shutter()
        assertEquals(10, m.countdown, "Photo still counts down")
        assertEquals(listOf(1000L), waits)
    }

    @Test
    fun aPageIsAlwaysTheWholePictureAndPhotoGetsItsShapeBack() {
        val m = model(FakeScan(), CameraChoices(ratio = PhotoRatio.SIXTEEN_NINE))
        opened()
        assertEquals(PhotoRatio.SIXTEEN_NINE, engines.last().shape)
        m.selectScan()
        assertEquals(PhotoRatio.FOUR_THREE, engines.last().shape)
        assertEquals(PhotoRatio.SIXTEEN_NINE, m.ratio, "the choice itself is kept")
        m.selectMode(CaptureMode.PHOTO)
        assertEquals(PhotoRatio.SIXTEEN_NINE, engines.last().shape)
        // From the front camera, Doc scan opens the back one, already in its own shape.
        m.switchLens()
        opened()
        m.selectScan()
        assertEquals(PhotoRatio.FOUR_THREE, engines.last().shape)
        opened()
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(PhotoRatio.SIXTEEN_NINE, engines.last().shape)
    }

    @Test
    fun theLevelAndTheSelfLightStayInPhoto() {
        var sensors = 0
        val m = CameraModel(
            permission,
            // No back camera: Doc scan keeps the front one, where the self light would show.
            hasLens = { it == Lens.FRONT },
            newEngine = { _, events -> FakeEngine(events).also { engines += it } },
            gravity = { sensors++; { sensors-- } },
            scan = FakeScan(),
            choices = CameraChoices(level = true, selfLight = true),
        )
        m.start()
        opened()
        assertEquals(1, sensors)
        assertTrue(m.selfLighting)
        m.selectScan()
        assertEquals(0, sensors)
        assertFalse(m.selfLighting)
        m.selectMode(CaptureMode.PHOTO)
        assertEquals(1, sensors)
        assertTrue(m.selfLighting)
        m.release()
        assertEquals(0, sensors)
    }

    @Test
    fun theCameraRestsUnderTheScannersPagesButNotBeforeTheShotHasArrived() {
        val m = model(FakeScan())
        m.selectScan()
        m.shutter()
        m.cover(true)
        assertFalse(engines.last().resting, "a photo is on its way")
        engines.last().shots.removeFirst()(ByteArray(4))
        assertTrue(engines.last().resting)
        m.cover(false)
        assertFalse(engines.last().resting)
    }
}

package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.ui.exposureLabel
import com.cairnlabs.core.ui.zoomLabel
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P8.4: zoom, exposure, focus lock, grid, self-timer, shape, video options, pause, photos while recording, screen flash. */
class CameraControlsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Engine(val lens: Lens, val events: CameraEvents) : CameraEngine {
        val zooms = mutableListOf<Float>()
        val exposures = mutableListOf<Int>()
        val focus = mutableListOf<Pair<Float, Float>>()
        val locks = mutableListOf<Pair<Float, Float>>()
        val ratios = mutableListOf<PhotoRatio>()
        val videoOptions = mutableListOf<VideoOptions>()
        val flashModes = mutableListOf<FlashMode>()
        var shots = mutableListOf<Pair<(ByteArray) -> Unit, () -> Unit>>()
        var recordingEvents: RecordingEvents? = null
        var withAudio: Boolean? = null
        var pauses = 0
        var resumes = 0
        var torchOn = false
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) { shots += onJpeg to onFailed }
        override fun setFlash(mode: FlashMode) { flashModes += mode }
        override fun focusAt(x: Float, y: Float) { focus += x to y }
        override fun lockFocusAt(x: Float, y: Float) { locks += x to y }
        override fun setZoom(ratio: Float) { zooms += ratio }
        override fun setExposure(index: Int) { exposures += index }
        override fun setRatio(ratio: PhotoRatio) { ratios += ratio }
        override fun setVideoOptions(options: VideoOptions) { videoOptions += options }
        override fun setTorch(on: Boolean) { torchOn = on }
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
            this.withAudio = withAudio
            recordingEvents = events
            return true
        }
        override fun pauseRecording() { pauses++ }
        override fun resumeRecording() { resumes++ }
        override fun release() {}
    }

    private val engines = mutableListOf<Engine>()
    private val saved = mutableListOf<ByteArray>()
    private val choices = mutableListOf<CameraChoices>()
    private val brightness = mutableListOf<Boolean>()
    private var micGranted = true

    /** The self-timer's clock: blocks waiting to run, each with its delay. */
    private val pending = mutableListOf<Pair<Long, () -> Unit>>()
    private var cancels = 0

    private fun runNextTick() {
        val (_, block) = pending.removeAt(0)
        block()
    }

    private fun model(initial: CameraChoices = CameraChoices()): CameraModel {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { lens, events -> Engine(lens, events).also { engines += it } },
            save = { jpeg, done -> saved += jpeg; done(null) },
            microphone = object : CameraPermission {
                override fun granted() = micGranted
                override fun request(onResult: (Boolean) -> Unit) = onResult(micGranted)
                override fun openSettings() {}
            },
            choices = initial,
            onChoices = { choices += it },
            schedule = { delay, block ->
                val entry = delay to block
                pending += entry
                ({ cancels++; pending.remove(entry) })
            },
            fullBrightness = { brightness += it },
        )
        m.start()
        opened()
        return m
    }

    private fun opened() {
        val e = engines.last()
        e.events.onOpened()
        e.events.onFlashAvailable(true)
        e.events.onZoomRange(0.6f, 10f)
        e.events.onExposureRange(-12, 12, 1f / 6)
    }

    // --- zoom

    @Test
    fun zoomStaysInsideTheLensRangeAndPinchesMultiply() {
        val m = model()
        assertEquals(listOf(0.6f, 1f, 2f, 5f), m.zoomPresets)
        m.zoomTo(2f)
        m.zoomBy(1.5f)
        assertEquals(3f, m.zoom)
        m.zoomTo(50f)
        assertEquals(10f, m.zoom, "clamped to the top")
        m.zoomTo(0.1f)
        assertEquals(0.6f, m.zoom, "clamped to the ultrawide")
        assertEquals(listOf(2f, 3f, 10f, 0.6f), engines.last().zooms)
    }

    @Test
    fun aLensWithNoUltrawideOrZoomShowsOnlyOneButton() {
        val m = model()
        engines.last().events.onZoomRange(1f, 1f)
        assertEquals(listOf(1f), m.zoomPresets)
    }

    @Test
    fun switchingLensesStartsAgainAtOneTimes() {
        val m = model()
        m.zoomTo(4f)
        m.setExposureIndex(3)
        m.switchLens()
        assertEquals(1f, m.zoom)
        assertEquals(0, m.exposure)
        assertFalse(m.canExpose, "no range until the new lens reports one")
    }

    @Test
    fun zoomBeforeTheCameraIsOpenDoesNothing() {
        val m = model()
        m.release()
        m.zoomTo(2f)
        assertEquals(1f, m.zoom)
    }

    // --- exposure and focus

    @Test
    fun exposureStaysInsideItsRange() {
        val m = model()
        assertTrue(m.canExpose)
        m.setExposureIndex(4)
        m.setExposureIndex(99)
        m.setExposureIndex(-99)
        assertEquals(listOf(4, 12, -12), engines.last().exposures)
        assertEquals(-12, m.exposure)
    }

    @Test
    fun aCameraWithoutExposureCompensationIgnoresTheSlider() {
        val m = model()
        engines.last().events.onExposureRange(0, 0, 0f)
        assertFalse(m.canExpose)
        m.setExposureIndex(2)
        assertEquals(0, m.exposure)
    }

    @Test
    fun aLongPressLocksFocusAndTheNextTapLetsGo() {
        val m = model()
        m.lockFocusAt(0.2f, 0.3f)
        assertTrue(m.focusLocked)
        assertEquals(listOf(0.2f to 0.3f), engines.last().locks)
        m.focusAt(0.5f, 0.5f)
        assertFalse(m.focusLocked)
        assertEquals(listOf(0.5f to 0.5f), engines.last().focus)
    }

    // --- grid, timer, shape and remembered choices

    @Test
    fun choicesAreReportedAndAModelOpensWithThem() {
        val m = model()
        m.cycleGrid()
        m.cycleTimer()
        m.selectRatio(PhotoRatio.SIXTEEN_NINE)
        assertEquals(CameraChoices(grid = GridKind.THIRDS, timer = SelfTimer.THREE, ratio = PhotoRatio.SIXTEEN_NINE), choices.last())
        assertEquals(listOf(PhotoRatio.FOUR_THREE, PhotoRatio.SIXTEEN_NINE), engines.last().ratios, "the engine is told on open and on change")

        val again = model(choices.last())
        assertEquals(GridKind.THIRDS, again.grid)
        assertEquals(SelfTimer.THREE, again.timer)
        assertEquals(PhotoRatio.SIXTEEN_NINE, engines.last().ratios.single(), "a new engine opens in the chosen shape")
    }

    @Test
    fun theTimerCyclesOffThreeFiveEightTen() {
        val m = model()
        val seen = (1..5).map { m.cycleTimer(); m.timer }
        assertEquals(listOf(SelfTimer.THREE, SelfTimer.FIVE, SelfTimer.EIGHT, SelfTimer.TEN, SelfTimer.OFF), seen)
    }

    @Test
    fun theGridCyclesThroughItsKinds() {
        val m = model()
        val seen = (1..4).map { m.cycleGrid(); m.grid }
        assertEquals(listOf(GridKind.THIRDS, GridKind.QUARTERS, GridKind.GOLDEN, GridKind.OFF), seen)
        m.selectGrid(GridKind.GOLDEN)
        assertEquals(GridKind.GOLDEN, choices.last().grid)
    }

    @Test
    fun theSelfTimerCountsDownOncePerSecondThenTakesOnePhoto() {
        val m = model(CameraChoices(timer = SelfTimer.THREE))
        m.shutter()
        assertEquals(3, m.countdown)
        assertTrue(engines.last().shots.isEmpty(), "nothing is taken at the press")
        assertEquals(1000L, pending.single().first)
        runNextTick()
        assertEquals(2, m.countdown)
        runNextTick()
        assertEquals(1, m.countdown)
        runNextTick()
        assertNull(m.countdown)
        assertEquals(1, engines.last().shots.size)
        assertEquals(1, m.shots)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun aSecondPressStopsTheTimer() {
        val m = model(CameraChoices(timer = SelfTimer.TEN))
        m.shutter()
        runNextTick()
        m.shutter()
        assertNull(m.countdown)
        assertTrue(pending.isEmpty())
        assertEquals(1, cancels)
        assertTrue(engines.last().shots.isEmpty())
    }

    @Test
    fun closingOrSwitchingDuringTheCountdownTakesNothing() {
        val m = model(CameraChoices(timer = SelfTimer.THREE))
        m.shutter()
        m.switchLens()
        assertNull(m.countdown)
        assertTrue(pending.isEmpty())

        opened()
        m.shutter()
        val tick = pending.single().second
        m.release()
        tick()
        assertTrue(engines.all { it.shots.isEmpty() }, "a tick that fires after close takes nothing")
    }

    @Test
    fun theShapeCannotChangeWhileAPhotoIsBeingTaken() {
        val m = model()
        m.shutter()
        m.selectRatio(PhotoRatio.SIXTEEN_NINE)
        assertEquals(PhotoRatio.FOUR_THREE, m.ratio)
    }

    // --- video

    @Test
    fun videoOptionsGoToTheEngineButNotWhileRecording() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.toggleFps60()
        m.toggleStabilisation()
        assertEquals(VideoOptions(fps60 = true, stabilised = false), engines.last().videoOptions.last())
        m.record()
        m.toggleFps60()
        m.toggleSound()
        assertEquals(VideoOptions(fps60 = true, stabilised = false), m.videoOptions, "fixed while recording")
        assertTrue(m.sound)
    }

    @Test
    fun soundOffRecordsSilentlyEvenWithTheMicrophoneAllowed() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.toggleSound()
        m.record()
        assertEquals(false, engines.last().withAudio)
        assertFalse(m.withoutSound, "the microphone-refused notice is not shown")
    }

    @Test
    fun pauseAndResume() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.pauseOrResume()
        assertEquals(0, engines.last().pauses, "nothing to pause before recording")
        m.record()
        m.pauseOrResume()
        assertTrue(m.paused)
        m.pauseOrResume()
        assertFalse(m.paused)
        assertEquals(1, engines.last().pauses)
        assertEquals(1, engines.last().resumes)
        m.pauseOrResume()
        engines.last().recordingEvents!!.onFinished(null)
        assertFalse(m.paused, "a finished recording is not paused")
    }

    @Test
    fun aPhotoWhileRecordingOnlyWhereTheCameraCan() {
        val m = model()
        m.selectMode(CaptureMode.VIDEO)
        m.record()
        m.snapshot()
        assertTrue(engines.last().shots.isEmpty(), "this camera has not said it can")

        engines.last().events.onVideoAbilities(VideoAbilities(snapshot = true))
        assertTrue(m.canSnapshot)
        m.snapshot()
        assertEquals(1, engines.last().shots.size)
        engines.last().shots.single().first(byteArrayOf(-1, -40, 1, 2))
        assertEquals(1, saved.size, "it is saved like any photo")
    }

    // --- flash

    @Test
    fun theFrontCameraFlashIsTheScreenOffOrOn() {
        val m = model()
        m.cycleFlash()
        assertEquals(FlashMode.AUTO, m.flash)
        m.switchLens()
        opened()
        assertEquals(FlashMode.OFF, m.flash, "auto does not exist for the screen")
        assertFalse(m.torchAvailable, "no torch on the front")
        m.cycleFlash()
        assertEquals(FlashMode.ON, m.flash)
        m.cycleFlash()
        assertEquals(FlashMode.OFF, m.flash)
    }

    @Test
    fun theScreenFlashLightsTheWindowAndCloseTurnsItBackDown() {
        val m = model()
        engines.last().events.onScreenFlash(true)
        assertTrue(m.screenFlash)
        engines.last().events.onScreenFlash(false)
        assertFalse(m.screenFlash)
        engines.last().events.onScreenFlash(true)
        m.release()
        assertFalse(m.screenFlash)
        assertEquals(listOf(true, false, true, false), brightness)
        engines.last().events.onScreenFlash(true)
        assertEquals(4, brightness.size, "nothing after close")
    }

    // --- labels

    @Test
    fun zoomAndExposureLabels() {
        assertEquals("1×", zoomLabel(1f))
        assertEquals("0.6×", zoomLabel(0.6f))
        assertEquals("2.5×", zoomLabel(2.5f))
        assertEquals("10×", zoomLabel(9.98f))
        assertEquals("0", exposureLabel(0, 1f / 6))
        assertEquals("+0.7", exposureLabel(4, 1f / 6))
        assertEquals("−2.0", exposureLabel(-12, 1f / 6))
    }

    /** P22.11: the black over the preview goes with the lens's own first picture; a late one of the old lens is nothing. */
    @Test
    fun theFirstPictureIsTheOpenLenssOwn() {
        val m = model()
        assertFalse(m.frameShown, "open is not yet a picture")
        assertEquals(CameraStatus.PREVIEWING, m.status, "and the shutter does not wait for one")
        engines[0].events.onFirstFrame()
        assertTrue(m.frameShown)
        m.switchLens()
        assertFalse(m.frameShown)
        engines[0].events.onFirstFrame()
        assertFalse(m.frameShown, "the old lens's")
        engines[1].events.onFirstFrame()
        assertTrue(m.frameShown)
    }
}

package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.RecordingEvents
import com.cairnlabs.core.camera.RecordingStop
import com.cairnlabs.core.camera.VideoAbilities
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.scan.ScanSession
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P22.9: what the camera's gestures decide, and what its messages say. */
class CameraGesturesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- The mode track ----

    /** Middles of labels of different widths, as Night, Portrait, Photo and Video have. */
    private val centres = listOf(30f, 110f, 190f, 260f)

    @Test
    fun theChosenModesMiddleStandsOverTheShutter() {
        centres.forEachIndexed { index, centre -> assertEquals(centre, trackCentre(centres, index.toFloat())) }
        assertEquals(70f, trackCentre(centres, 0.5f), "halfway between two")
        assertEquals(30f, trackCentre(centres, -1f), "never before the first")
        assertEquals(260f, trackCentre(centres, 9f), "never past the last")
        assertEquals(0f, trackCentre(emptyList(), 1f))
        assertEquals(30f, trackCentre(listOf(30f), 0f))
    }

    @Test
    fun aDragIsReadBackToThePlaceBetweenModes() {
        for (at in listOf(0f, 0.25f, 1f, 1.5f, 2.75f, 3f)) {
            assertEquals(at, trackIndex(centres, trackCentre(centres, at)), 0.0001f)
        }
        assertEquals(0f, trackIndex(centres, -500f), "the track stops at its ends")
        assertEquals(3f, trackIndex(centres, 900f))
        assertEquals(0f, trackIndex(listOf(40f), 100f))
        assertEquals(0f, trackIndex(emptyList(), 100f))
    }

    @Test
    fun theReleaseChoosesTheNearestMode() {
        assertEquals(1, nearestMode(1.4f, 4))
        assertEquals(2, nearestMode(1.6f, 4))
        assertEquals(0, nearestMode(-2f, 4))
        assertEquals(3, nearestMode(7f, 4))
        assertEquals(0, nearestMode(1f, 0))
    }

    // ---- The one drag on the preview ----

    @Test
    fun withoutTheLineADragIsAlwaysASwipe() {
        assertEquals(PreviewDrag.SWIPE, previewDrag(0f, 40f, onLine = false, exposureShows = false))
        assertEquals(PreviewDrag.SWIPE, previewDrag(0f, 40f, onLine = true, exposureShows = false))
    }

    @Test
    fun withTheLineShowingMainlyUpOrDownIsTheExposure() {
        assertEquals(PreviewDrag.EXPOSURE, previewDrag(10f, -30f, onLine = false, exposureShows = true))
        assertEquals(PreviewDrag.EXPOSURE, previewDrag(-10f, 30f, onLine = false, exposureShows = true))
        assertEquals(PreviewDrag.SWIPE, previewDrag(30f, 10f, onLine = false, exposureShows = true))
        assertEquals(PreviewDrag.SWIPE, previewDrag(20f, 20f, onLine = false, exposureShows = true), "even is not mainly vertical")
        assertEquals(PreviewDrag.EXPOSURE, previewDrag(30f, 5f, onLine = true, exposureShows = true), "the knob itself")
    }

    @Test
    fun aSwipeMustBeLongAndFlat() {
        assertEquals(1, swipeStep(-100f, 10f, 64f), "to the left: the next mode to the right")
        assertEquals(-1, swipeStep(100f, -10f, 64f))
        assertEquals(0, swipeStep(60f, 0f, 64f), "too short")
        assertEquals(0, swipeStep(100f, 60f, 64f), "too steep")
    }

    @Test
    fun draggingUpBrightensWithinTheLensRange() {
        assertEquals(0, exposureFromDrag(0, 0f, 240f, -12, 12))
        assertEquals(6, exposureFromDrag(0, -60f, 240f, -12, 12))
        assertEquals(-6, exposureFromDrag(0, 60f, 240f, -12, 12))
        assertEquals(12, exposureFromDrag(6, -2000f, 240f, -12, 12))
        assertEquals(-12, exposureFromDrag(6, 2000f, 240f, -12, 12))
        assertEquals(3, exposureFromDrag(3, -50f, 0f, -12, 12), "no length yet")
        assertEquals(0, exposureFromDrag(0, -50f, 240f, 0, 0), "a lens with no range")
    }

    @Test
    fun theTickComesWhenZeroIsReachedOrPassed() {
        assertTrue(exposureTick(-1, 2), "a fast move over 0")
        assertTrue(exposureTick(2, -1))
        assertTrue(exposureTick(1, 0))
        assertFalse(exposureTick(0, 1), "leaving 0")
        assertFalse(exposureTick(1, 3))
        assertFalse(exposureTick(0, 0))
    }

    @Test
    fun aDragLetGoChoosesTheNearestModeButNeverDuringAShot() {
        var chosen = ""
        val tabs = listOf("Night", "Photo", "Video").map { name -> ModeTab(name, name == "Photo") { chosen = name } }
        releasedMode(tabs, 1.7f, taking = false)?.choose?.invoke()
        assertEquals("Video", chosen)
        assertNull(releasedMode(tabs, 1.7f, taking = true))
        assertNull(releasedMode(tabs, 1.2f, taking = false), "already in use")
        assertNull(releasedMode(emptyList(), 0f, taking = false))
    }

    @Test
    fun aScreenReaderIsOfferedEveryOtherMode() {
        val tabs = listOf("Night", "Photo", "Video").map { name -> ModeTab(name, name == "Video") {} }
        assertEquals(listOf("Night", "Photo"), otherModes(tabs, enabled = true).map { it.label })
        assertTrue(otherModes(tabs, enabled = false).isEmpty(), "not while a shot is being taken")
    }

    @Test
    fun theKnobSitsWhereTheValueIs() {
        assertEquals(0f, exposureFraction(12, -12, 12))
        assertEquals(0.5f, exposureFraction(0, -12, 12))
        assertEquals(1f, exposureFraction(-12, -12, 12))
        assertEquals(0.5f, exposureFraction(0, 0, 0))
    }

    // ---- The focus ring and the line ----

    private val sizes = FocusSizes(ring = 72f, gap = 56f, line = 88f, margin = 4f)

    @Test
    fun theLineStandsRightOfTheRingAndLeftOfItNearTheEdge() {
        val middle = focusPlace(Offset(150f, 300f), 390f, 0f, 600f, sizes)
        assertEquals(Offset(150f, 300f), middle.ring)
        assertEquals(206f, middle.lineX)
        assertEquals(256f, middle.lineTop)
        assertEquals(344f, middle.lineBottom)
        val edge = focusPlace(Offset(370f, 300f), 390f, 0f, 600f, sizes)
        assertEquals(350f, edge.ring.x, "the whole ring on the picture")
        assertEquals(294f, edge.lineX)
    }

    @Test
    fun theRingAndTheLineStayOutOfTheBars() {
        // 56 px under the top bar, 80 under the controls.
        val high = focusPlace(Offset(100f, 10f), 390f, 56f, 520f, sizes)
        assertEquals(56f + 48f, high.ring.y)
        assertTrue(high.lineTop >= 56f)
        val low = focusPlace(Offset(100f, 700f), 390f, 56f, 520f, sizes)
        assertEquals(520f - 48f, low.ring.y)
        assertTrue(low.lineBottom <= 520f)
        // No room at all: in the middle of what there is, not a crash.
        assertEquals(40f, focusPlace(Offset(5f, 5f), 390f, 20f, 60f, sizes).ring.y)
    }

    @Test
    fun aTouchNearTheLineIsOnIt() {
        val place = focusPlace(Offset(150f, 300f), 390f, 0f, 600f, sizes)
        assertTrue(place.onLine(Offset(206f, 300f), 24f))
        assertTrue(place.onLine(Offset(229f, 360f), 24f))
        assertFalse(place.onLine(Offset(150f, 300f), 24f), "the ring's middle is a tap on the picture")
        assertFalse(place.onLine(Offset(206f, 400f), 24f))
    }

    // ---- The messages ----

    private class Rig {
        var events: CameraEvents? = null
        var recording: RecordingEvents? = null
        var fail: () -> Unit = {}
        var microphone = true
        val model = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, e ->
                events = e
                object : CameraEngine {
                    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {
                        fail = onFailed
                    }
                    override fun setFlash(mode: FlashMode) {}
                    override fun focusAt(x: Float, y: Float) {}
                    override fun release() {}
                    override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
                        recording = events
                        return true
                    }
                }
            },
            microphone = object : CameraPermission {
                override fun granted() = microphone
                override fun request(onResult: (Boolean) -> Unit) = onResult(microphone)
                override fun openSettings() {}
            },
        )

        init {
            model.start()
            events!!.onOpened()
        }

        fun says(justSaved: Boolean = false, scanFull: Boolean = false, proof: Boolean = false) = cameraStatus(model, justSaved, scanFull, proof)
    }

    @Test
    fun nothingToSayWhenAllIsWell() {
        assertNull(Rig().says())
    }

    @Test
    fun aFailedPhotoIsCountedAndTheLockedSavedLineComesFirst() {
        val rig = Rig()
        rig.model.shutter()
        rig.fail()
        assertEquals("1 photo could not be saved.", rig.says())
        assertEquals(LockedCameraText.SAVED, rig.says(justSaved = true))
        rig.model.shutter()
        rig.fail()
        assertEquals("2 photos could not be saved.", rig.says())
    }

    /** P24.5 (plan F3.7): the first capture's proof line, the prototype's words, over a failure line but not a saving one. */
    @Test
    fun theFirstShotsProofLine() {
        assertEquals("Not in your gallery. Not in your cloud.", FirstShotText.PROOF)
        assertEquals("Tap to open Photos", FirstShotText.OPEN)
        val rig = Rig()
        assertEquals(FirstShotText.PROOF, rig.says(proof = true))
        rig.model.shutter()
        rig.fail()
        assertEquals(FirstShotText.PROOF, rig.says(proof = true))
        assertEquals("1 photo could not be saved.", rig.says())
    }

    @Test
    fun aRecordingWithoutTheMicrophoneSaysSoAndAnEarlyStopComesBeforeIt() {
        val rig = Rig()
        rig.microphone = false
        rig.model.selectMode(CaptureMode.VIDEO)
        rig.model.record()
        assertEquals("Recording without sound: the microphone is not allowed.", rig.says())
        rig.recording!!.onStoppedEarly(RecordingStop.STORAGE_FULL)
        assertEquals("Recording stopped: the phone is almost full. The video was kept.", rig.says())
    }

    @Test
    fun aSizeTheLensCannotRecordIsNamed() {
        val rig = Rig()
        rig.model.selectMode(CaptureMode.VIDEO)
        rig.events!!.onVideoAbilities(VideoAbilities(qualities = setOf(VideoQuality.HD)))
        assertEquals("This camera can't record 1080p; it records 720p.", rig.says())
    }

    @Test
    fun aFullScanSaysItsLimit() {
        val rig = Rig()
        assertNull(rig.says(scanFull = true), "only in Scan mode")
        assertTrue(ScanSession.LIMIT_TEXT.isNotEmpty())
    }
}

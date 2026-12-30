package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.VideoAbilities
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.math.roundToInt
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.9: where the camera's preview and controls go, and what the quick settings say. */
class CameraLayoutTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** A screen in dp, laid out at one pixel to the dp. */
    private class Screen(val width: Int, val height: Int, val insets: CameraInsets)

    private val screens = listOf(
        Screen(360, 780, CameraInsets(32, 48)),
        Screen(384, 832, CameraInsets(34, 24)),
        Screen(412, 915, CameraInsets(40, 24)),
    )

    /** The controls' height at each text size: the strip, the shutter row with its label, and the line under it. */
    private val controls = mapOf(1.0f to 168, 1.3f to 184, 2.0f to 236)

    private fun layout(screen: Screen, ratio: Float, text: Float) =
        cameraLayout(screen.width, screen.height, screen.insets, ratio, 56, controls.getValue(text))

    @Test
    fun nothingOverlapsWithoutAShadeAndNothingLeavesTheScreen() {
        for (screen in screens) for (ratio in listOf(3f / 4f, 9f / 16f)) for (text in controls.keys) {
            val at = layout(screen, ratio, text)
            val what = "${screen.width}x${screen.height} ratio $ratio text $text: $at"
            assertEquals(screen.width, at.width, "full width: $what")
            assertEquals((screen.width / ratio).roundToInt(), at.height, "the camera's shape: $what")
            assertEquals(0, at.left, what)
            assertTrue(at.top >= 0 && at.bottom <= screen.height, "on the screen: $what")
            assertTrue(at.top <= at.barBottom, "at the bar or above it: $what")
            // Controls over the preview have a shade under them, and only then.
            assertEquals(at.top < at.barBottom, at.topScrim, what)
            assertEquals(at.bottom > at.controlsTop, at.bottomScrim, what)
            // The zoom row (48 dp, 12 dp up) and the focus pill fit between the bars.
            assertTrue(at.clearBottom - at.clearTop >= 120, "room on the picture: $what")
            assertTrue(at.controlsTop >= at.barBottom, "the bar and the controls never meet: $what")
        }
    }

    @Test
    fun aFourByThreePreviewSitsUnderTheBarWhenThereIsRoom() {
        val at = layout(screens[2], 3f / 4f, 1.0f)
        assertEquals(96, at.top)
        assertFalse(at.topScrim)
        assertFalse(at.bottomScrim)
    }

    @Test
    fun itMovesUpBeforeItGoesUnderTheControls() {
        // 360 x 780 with three-button navigation: 480 dp of preview, controls from 548.
        val at = cameraLayout(360, 780, CameraInsets(32, 48), 3f / 4f, 56, 184)
        assertEquals(548 - 480, at.top)
        assertTrue(at.topScrim)
        assertFalse(at.bottomScrim)
    }

    @Test
    fun aTallPreviewStartsAtTheTopAndLiesUnderTheControls() {
        val at = layout(screens[0], 9f / 16f, 1.0f)
        assertEquals(0, at.top)
        assertEquals(640, at.bottom)
        assertTrue(at.topScrim)
        assertTrue(at.bottomScrim)
        assertEquals(at.barBottom, at.clearTop)
        assertEquals(at.controlsTop, at.clearBottom)
    }

    @Test
    fun aPreviewTallerThanTheScreenIsFittedByHeight() {
        val at = cameraLayout(800, 900, CameraInsets(24, 24), 3f / 4f, 56, 160)
        assertEquals(900, at.height)
        assertEquals(675, at.width)
        assertEquals((800 - 675) / 2, at.left)
        assertEquals(0, at.top)
    }

    @Test
    fun theZoomSitsUnderTheFourByThreePictureWhereThereIsRoom() {
        // The S25: 384 x 832 dp, gesture navigation, normal text. 55 dp of black for the 48 dp row.
        val s25 = cameraLayout(384, 832, CameraInsets(34, 15), 3f / 4f, 56, 160)
        assertTrue(zoomBelow(s25, 48), "$s25")
        val top = zoomTop(s25, 48, 11)
        assertTrue(top >= s25.bottom && top + 48 <= s25.controlsTop, "wholly off the picture: $top in $s25")
        assertEquals(s25.bottom + 3, top, "in the middle of the black")
        assertFalse(s25.topScrim, "the picture did not move for it")
    }

    @Test
    fun otherwiseTheZoomLiesOnThePictureAboveTheControls() {
        for (at in listOf(
            // 16:9, and a short screen with three-button navigation.
            cameraLayout(384, 832, CameraInsets(34, 15), 9f / 16f, 56, 160),
            cameraLayout(360, 780, CameraInsets(32, 48), 3f / 4f, 56, 184),
        )) {
            assertFalse(zoomBelow(at, 48), "$at")
            assertEquals(at.clearBottom - 11 - 48, zoomTop(at, 48, 11), "$at")
        }
    }

    private fun model(): Pair<CameraModel, CameraEvents> {
        var events: CameraEvents? = null
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { _, e ->
                events = e
                object : CameraEngine {
                    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
                    override fun setFlash(mode: FlashMode) {}
                    override fun focusAt(x: Float, y: Float) {}
                    override fun release() {}
                }
            },
        )
        m.start()
        events!!.onOpened()
        return m to events!!
    }

    @Test
    fun thePillSaysTheShapeAndTheTimerInPhoto() {
        val (m, _) = model()
        assertEquals("4:3 · Timer off", cameraSummary(m))
        assertEquals("4:3", cameraSummary(m, short = true))
        m.cycleTimer()
        quickTiles(m).first { it.label == "Ratio" }.tap()
        assertEquals("16:9 · Timer 3 s", cameraSummary(m))
    }

    @Test
    fun thePillSaysTheSizeAndRateInVideoAndWhenThereIsNoSound() {
        val (m, events) = model()
        m.selectMode(CaptureMode.VIDEO)
        assertEquals("1080p · 30", cameraSummary(m))
        events.onVideoAbilities(VideoAbilities(fps60 = true, qualities = setOf(VideoQuality.HD, VideoQuality.UHD)))
        m.toggleFps60()
        assertEquals("720p · 60", cameraSummary(m), "the size it records, not the one asked for")
        m.toggleSound()
        assertEquals("720p · 60 · No sound", cameraSummary(m))
        assertEquals("720p", cameraSummary(m, short = true))
    }

    @Test
    fun theTilesAreTheOldChipsWithTheirValues() {
        val (m, events) = model()
        fun tiles() = quickTiles(m).map { "${it.label} ${it.value} ${it.on}" }
        assertEquals(listOf("Ratio 4:3 false", "Grid Off false", "Timer Off false", "Level Off false"), tiles())
        m.switchLens()
        events.onOpened()
        assertTrue(quickTiles(m).any { it.label == "Self light" }, "only with the front camera")
        m.selectMode(CaptureMode.VIDEO)
        assertEquals(listOf("Sound On true"), tiles(), "nothing the lens has not reported")
    }

    @Test
    fun theOneShutterShapeIsPhotoCountingVideoOrRecording() {
        assertEquals(ShutterLook.PHOTO, shutterLook(CaptureMode.PHOTO, counting = false, recording = false))
        assertEquals(ShutterLook.COUNTING, shutterLook(CaptureMode.PHOTO, counting = true, recording = false))
        assertEquals(ShutterLook.VIDEO, shutterLook(CaptureMode.VIDEO, counting = false, recording = false))
        assertEquals(ShutterLook.RECORDING, shutterLook(CaptureMode.VIDEO, counting = false, recording = true))
        // The words for a screen reader, as before.
        assertEquals(
            listOf("Take photo", "Stop the timer", "Start recording", "Stop recording"),
            ShutterLook.entries.map { it.says },
        )
        assertEquals(30.dp, ShutterLook.RECORDING.across)
        assertEquals(66.dp, ShutterLook.PHOTO.across)
    }

    @Test
    fun theTilesTakeFewerToARowAsTheTextGrows() {
        assertEquals(listOf(4, 4, 3, 3, 2), listOf(1.0f, 1.15f, 1.3f, 1.5f, 2.0f).map(::quickColumns))
    }

    @Test
    fun backClosesTheQuickSettingsAndThatIsAll() {
        val panels = CameraPanels()
        assertFalse(panels.closeQuick(), "nothing to close: Back goes on")
        panels.quickOpen = true
        assertTrue(panels.closeQuick())
        assertFalse(panels.quickOpen)
    }
}

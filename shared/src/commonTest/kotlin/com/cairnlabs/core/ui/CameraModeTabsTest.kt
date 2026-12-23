package com.cairnlabs.core.ui

import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.MakerMode
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P8.15: the mode tabs in GrapheneOS Camera's order, and swiping along them. */
class CameraModeTabsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun model(makers: Set<MakerMode>): CameraModel {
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
        events!!.onMakerModes(makers)
        events!!.onOpened()
        return m
    }

    private fun labels(m: CameraModel) = modeTabs(m).map { it.label }
    private fun selected(m: CameraModel) = modeTabs(m).single { it.selected }.label

    @Test
    fun withoutMakerModesItIsPhotoAndVideo() {
        val m = model(emptySet())
        assertEquals(listOf("Video", "Photo"), labels(m))
        assertEquals("Photo", selected(m))
    }

    @Test
    fun makerModesComeFirstInGrapheneOsOrder() {
        val m = model(setOf(MakerMode.RETOUCH, MakerMode.NIGHT, MakerMode.PORTRAIT))
        // P26.5 (H6): the phone's own modes to the left, then Video, Photo.
        assertEquals(listOf("Night", "Portrait", "Retouch", "Video", "Photo"), labels(m))
    }

    @Test
    fun swipingStepsAlongAndStopsAtTheEnds() {
        val m = model(setOf(MakerMode.NIGHT, MakerMode.PORTRAIT))
        stepMode(m, 1)
        assertEquals("Photo", selected(m), "nothing past the right end")
        stepMode(m, -1)
        assertEquals(CaptureMode.VIDEO, m.mode)
        stepMode(m, -1)
        assertEquals(MakerMode.PORTRAIT, m.makerMode)
        stepMode(m, -1)
        assertEquals(MakerMode.NIGHT, m.makerMode)
        stepMode(m, -1)
        assertEquals(MakerMode.NIGHT, m.makerMode, "nothing past the left end")
        stepMode(m, 1)
        stepMode(m, 1)
        stepMode(m, 1)
        assertNull(m.makerMode)
        assertEquals(CaptureMode.PHOTO, m.mode)
    }

    @Test
    fun theGridLinesFallWhereEachKindPutsThem() {
        assertEquals(emptyList(), gridStops(GridKind.OFF))
        assertEquals(2, gridStops(GridKind.THIRDS).size)
        assertEquals(listOf(0.25f, 0.5f, 0.75f), gridStops(GridKind.QUARTERS))
        assertEquals(listOf(0.382f, 0.618f), gridStops(GridKind.GOLDEN))
    }
}

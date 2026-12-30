package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P8.11: the phone maker's modes, only where the lens offers them. */
class MakerModeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Engine(val lens: Lens, val events: CameraEvents) : CameraEngine {
        val makerModes = mutableListOf<MakerMode?>()
        val modes = mutableListOf<CaptureMode>()
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setMode(mode: CaptureMode) { modes += mode }
        override fun setMakerMode(mode: MakerMode?) { makerModes += mode }
        override fun release() {}
    }

    private val engines = mutableListOf<Engine>()
    private var offered = emptyMap<Lens, Set<MakerMode>>()

    /** The newest engine opens and reports its lens's modes, as the real one does after binding. */
    private fun opened() {
        val e = engines.last()
        e.events.onMakerModes(offered.getValue(e.lens))
        e.events.onOpened()
    }

    private fun model(back: Set<MakerMode>, front: Set<MakerMode> = back): CameraModel {
        offered = mapOf(Lens.BACK to back, Lens.FRONT to front)
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { lens, events -> Engine(lens, events).also { engines += it } },
        )
        m.start()
        opened()
        return m
    }

    @Test
    fun aPhoneWithNoMakerModesOffersNone() {
        val m = model(emptySet())
        assertTrue(m.makerModes.isEmpty())
        m.selectMakerMode(MakerMode.NIGHT)
        assertNull(m.makerMode)
        assertEquals(listOf<MakerMode?>(null), engines.last().makerModes, "only the open's own call")
    }

    @Test
    fun aModeTheLensOffersIsUsedAndPhotoGoesBackToTheCamerasOwn() {
        val m = model(setOf(MakerMode.NIGHT, MakerMode.PORTRAIT, MakerMode.RETOUCH))
        m.selectMakerMode(MakerMode.NIGHT)
        assertEquals(MakerMode.NIGHT, m.makerMode)
        assertEquals(MakerMode.NIGHT, engines.last().makerModes.last())
        m.selectMode(CaptureMode.PHOTO)
        assertNull(m.makerMode)
        assertNull(engines.last().makerModes.last())
        assertEquals(CaptureMode.PHOTO, m.mode)
    }

    @Test
    fun fromVideoAMakerModeGoesToPhotoFirst() {
        val m = model(setOf(MakerMode.NIGHT))
        m.selectMode(CaptureMode.VIDEO)
        m.selectMakerMode(MakerMode.NIGHT)
        assertEquals(CaptureMode.PHOTO, m.mode)
        assertEquals(MakerMode.NIGHT, m.makerMode)
        m.selectMode(CaptureMode.VIDEO)
        assertNull(m.makerMode, "video has no maker mode")
        assertNull(engines.last().makerModes.last())
    }

    @Test
    fun switchingToALensWithoutTheModeDropsIt() {
        val m = model(back = setOf(MakerMode.NIGHT, MakerMode.PORTRAIT), front = setOf(MakerMode.RETOUCH))
        m.selectMakerMode(MakerMode.PORTRAIT)
        m.switchLens()
        opened()
        assertNull(m.makerMode)
        assertEquals(setOf(MakerMode.RETOUCH), m.makerModes)
        assertEquals(listOf(MakerMode.PORTRAIT, null), engines.last().makerModes, "told the mode at open, then that it is gone")
    }

    @Test
    fun aModeTheLensKeepsSurvivesTheSwitch() {
        val m = model(setOf(MakerMode.NIGHT))
        m.selectMakerMode(MakerMode.NIGHT)
        m.switchLens()
        opened()
        assertEquals(MakerMode.NIGHT, m.makerMode)
        assertEquals(listOf<MakerMode?>(MakerMode.NIGHT), engines.last().makerModes)
    }

    @Test
    fun whenTheModeFailsTheCameraGoesBackToItsOwnAndSaysSo() {
        val m = model(setOf(MakerMode.NIGHT))
        m.selectMakerMode(MakerMode.NIGHT)
        engines.last().events.onMakerModeFailed()
        assertNull(m.makerMode)
        assertTrue(m.makerModeFailed)
        m.selectMakerMode(MakerMode.NIGHT)
        assertFalse(m.makerModeFailed, "a new choice clears the notice")
    }
}

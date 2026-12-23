package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P8.10: GrapheneOS Camera's settings in the vault's camera. */
class CameraSettingsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Engine(val lens: Lens, val events: CameraEvents) : CameraEngine {
        val photoOptions = mutableListOf<PhotoOptions>()
        val focusTimeouts = mutableListOf<FocusTimeout>()
        val flashModes = mutableListOf<FlashMode>()
        val shots = mutableListOf<(ByteArray) -> Unit>()
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) { shots += onJpeg }
        override fun setFlash(mode: FlashMode) { flashModes += mode }
        override fun focusAt(x: Float, y: Float) {}
        override fun setPhotoOptions(options: PhotoOptions) { photoOptions += options }
        override fun setFocusTimeout(timeout: FocusTimeout) { focusTimeouts += timeout }
        override fun release() {}
    }

    private val engines = mutableListOf<Engine>()
    private val saved = mutableListOf<ByteArray>()
    private val choices = mutableListOf<CameraChoices>()
    private val brightness = mutableListOf<Boolean>()
    private var sounds = 0
    private var requiredSounds = 0

    private fun model(initial: CameraChoices = CameraChoices()): CameraModel {
        val m = CameraModel(
            permission = object : CameraPermission {
                override fun granted() = true
                override fun request(onResult: (Boolean) -> Unit) = onResult(true)
                override fun openSettings() {}
            },
            hasLens = { true },
            newEngine = { lens, events -> Engine(lens, events).also { engines += it } },
            save = { jpeg, done -> saved += jpeg.copyOf(); done(null) },
            shutterSound = { sounds++ },
            requiredShutterSound = { requiredSounds++ },
            choices = initial,
            onChoices = { choices += it },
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
    }

    /** A JPEG whose EXIF orientation is [orientation] (big-endian TIFF), enough for [com.cairnlabs.core.media.JpegMirror]. */
    private fun jpeg(orientation: Int): ByteArray {
        val tiff = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, (exif.size + 2).toByte()) + exif +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte())
    }

    private fun orientation(b: ByteArray): Int {
        val (at, _) = com.cairnlabs.core.media.JpegMirror.orientationOffset(b)!!
        return b[at + 1].toInt()
    }

    @Test
    fun theEngineIsGivenThePhotoOptionsAndFocusTimeoutOnOpenAndOnChange() {
        val m = model(CameraChoices(photo = PhotoOptions(jpegQuality = 90), focusTimeout = FocusTimeout.TEN))
        val e = engines.last()
        assertEquals(listOf(PhotoOptions(jpegQuality = 90)), e.photoOptions)
        assertEquals(listOf(FocusTimeout.TEN), e.focusTimeouts)

        m.selectShutter(ShutterMode.FOCUSED)
        m.setHighestResolution(Lens.FRONT, true)
        m.setJpegQuality(200)
        m.selectFocusTimeout(FocusTimeout.OFF)
        val last = PhotoOptions(shutter = ShutterMode.FOCUSED, highestFront = true, jpegQuality = 100)
        assertEquals(last, e.photoOptions.last(), "quality is kept inside 50–100")
        assertEquals(FocusTimeout.OFF, e.focusTimeouts.last())
        assertEquals(last, choices.last().photo, "and saved")
        assertEquals(FocusTimeout.OFF, choices.last().focusTimeout)

        m.setJpegQuality(100)
        assertEquals(4, e.photoOptions.size, "no change, no rebind")
    }

    @Test
    fun aFrontPhotoIsMirroredAsThePreviewShowedIt() {
        val m = model()
        m.switchLens()
        opened()
        m.shutter()
        engines.last().shots.single()(jpeg(8))
        assertEquals(7, orientation(saved.single()), "portrait selfie: 8 becomes 7")
    }

    @Test
    fun notWithMirroringOffOrOnTheBackCamera() {
        val m = model(CameraChoices(photo = PhotoOptions(mirrorFront = false)))
        m.switchLens()
        opened()
        m.shutter()
        engines.last().shots.single()(jpeg(8))
        assertEquals(8, orientation(saved.last()))

        val back = model()
        back.shutter()
        engines.last().shots.single()(jpeg(6))
        assertEquals(6, orientation(saved.last()))
    }

    @Test
    fun cameraSoundsAreOffUntilTheOwnerTurnsThemOn() {
        val m = model()
        assertFalse(m.cameraSounds)
        m.shutter()
        engines.last().shots.removeAt(0)(jpeg(1))
        assertEquals(0 to 1, sounds to requiredSounds, "only the required sound")
    }

    @Test
    fun withCameraSoundsOffOnlyTheRequiredShutterSoundPlays() {
        val m = model(CameraChoices(cameraSounds = true))
        m.shutter()
        engines.last().shots.removeAt(0)(jpeg(1))
        assertEquals(1 to 0, sounds to requiredSounds)
        m.setCameraSoundsOn(false)
        m.shutter()
        assertEquals(1 to 1, sounds to requiredSounds)
        assertFalse(choices.last().cameraSounds)
    }

    @Test
    fun theSelfIlluminationLightsOnlyTheFrontCameraInPhotoWhilePreviewing() {
        val m = model()
        m.setSelfLightOn(true)
        assertFalse(m.selfLighting, "the back camera")
        assertTrue(brightness.isEmpty())

        m.switchLens()
        assertFalse(m.selfLighting, "still opening")
        opened()
        assertTrue(m.selfLighting)
        assertEquals(listOf(true), brightness)

        m.selectMode(CaptureMode.VIDEO)
        assertFalse(m.selfLighting)
        m.selectMode(CaptureMode.PHOTO)
        assertTrue(m.selfLighting)
        m.setSelfLightOn(false)
        m.setSelfLightOn(true)
        m.release()
        assertFalse(m.selfLighting)
        assertEquals(listOf(true, false, true, false, true, false), brightness, "asked only on a change, and off at the end")
    }

    @Test
    fun theScreenFlashDuringSelfIlluminationKeepsTheScreenBright() {
        val m = model(CameraChoices(selfLight = true))
        m.switchLens()
        opened()
        val e = engines.last()
        e.events.onScreenFlash(true)
        e.events.onScreenFlash(false)
        assertEquals(listOf(true), brightness, "the flash ending does not dim the self illumination")
        m.release()
        assertEquals(listOf(true, false), brightness)
    }

    @Test
    fun theFlashChoiceIsSavedAndAModelOpensWithIt() {
        val m = model()
        m.cycleFlash()
        assertEquals(FlashMode.AUTO, choices.last().flash)
        model(choices.last())
        assertEquals(FlashMode.AUTO, engines.last().flashModes.first())
    }

    @Test
    fun zeroShutterLagIsOfferedWhereTheLensHasIt() {
        val m = model()
        assertFalse(m.zeroShutterLagAvailable)
        engines.last().events.onPhotoAbilities(zeroShutterLag = true)
        assertTrue(m.zeroShutterLagAvailable)
        m.switchLens()
        assertFalse(m.zeroShutterLagAvailable, "the next lens reports its own")
    }

    @Test
    fun theLevelChoiceIsSaved() {
        val m = model()
        m.setLevelOn(true)
        assertTrue(choices.last().level)
    }
}

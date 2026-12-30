package com.cairnlabs.core.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P8.4 on a phone: the camera reports its zoom and exposure ranges and takes
 * them; a 16:9 photo is 16:9; video mode reports what it can do, pauses and
 * resumes, and takes a photo while recording where it says it can; the front
 * camera's screen flash lights and clears around a photo. Run with the test
 * APK installed with `-g`; without CAMERA (and RECORD_AUDIO for nothing here)
 * it skips.
 */
class CameraControlsDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val frames = HandlerThread("frames").apply { start() }
    private val rec = File(context.noBackupFilesDir, "rec-controls-test")
    private var reader: ImageReader? = null

    @BeforeTest
    fun setUp() {
        assumeTrue(
            "CAMERA is not granted: install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
        VaultCrypto.initialize()
    }

    @AfterTest
    fun tearDown() {
        reader?.close()
        frames.quitSafely()
        rec.deleteRecursively()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private class Events : CameraEvents {
        val opened = CountDownLatch(1)
        val abilities = CountDownLatch(1)
        val flashOn = CountDownLatch(1)
        val flashOff = CountDownLatch(1)
        @Volatile var zoom: Pair<Float, Float>? = null
        @Volatile var exposure: Triple<Int, Int, Float>? = null
        @Volatile var video: VideoAbilities? = null
        @Volatile var errors = 0
        override fun onOpened() = opened.countDown()
        override fun onPreviewSize(width: Int, height: Int) {}
        override fun onError() { errors++ }
        override fun onZoomRange(min: Float, max: Float) { zoom = min to max }
        override fun onExposureRange(min: Int, max: Int, stepEv: Float) { exposure = Triple(min, max, stepEv) }
        override fun onVideoAbilities(abilities: VideoAbilities) {
            video = abilities
            this.abilities.countDown()
        }
        override fun onScreenFlash(on: Boolean) = if (on) flashOn.countDown() else flashOff.countDown()
    }

    private fun open(lens: Lens, events: Events, setup: (CameraXEngine) -> Unit = {}): CameraXEngine {
        assumeTrue("no $lens camera", CameraXEngine.hasLens(context, lens))
        val engine = onMain {
            CameraXEngine(context, lens, events, rec).also { engine ->
                setup(engine)
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    reader?.close()
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
            }
        }
        assertTrue(events.opened.await(10, TimeUnit.SECONDS), "the $lens camera opened")
        return engine
    }

    private fun photo(engine: CameraXEngine): ByteArray {
        val got = CountDownLatch(1)
        var jpeg: ByteArray? = null
        onMain { engine.takePhoto(onJpeg = { jpeg = it; got.countDown() }, onFailed = { got.countDown() }) }
        assertTrue(got.await(15, TimeUnit.SECONDS), "the camera answered")
        return assertNotNull(jpeg, "a JPEG arrived")
    }

    @Test
    fun theBackCameraReportsZoomAndExposureAndTakesA169Photo() {
        val events = Events()
        val engine = open(Lens.BACK, events) { it.setRatio(PhotoRatio.SIXTEEN_NINE) }
        try {
            Thread.sleep(1_500)
            val (min, max) = assertNotNull(events.zoom, "a zoom range")
            println("P8.4 zoom range $min..$max, exposure ${events.exposure}")
            assertTrue(min <= 1f && max >= 1f, "the range holds 1×: $min..$max")
            events.exposure?.let { (lo, hi, step) -> assertTrue(lo < 0 && hi > 0 && step > 0f, "exposure $lo..$hi by $step") }
            onMain {
                engine.setZoom(minOf(2f, max))
                engine.setExposure(1)
                engine.lockFocusAt(0.5f, 0.5f)
            }
            Thread.sleep(800)
            val jpeg = photo(engine)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            val shape = maxOf(bounds.outWidth, bounds.outHeight).toFloat() / minOf(bounds.outWidth, bounds.outHeight)
            println("P8.4 16:9 photo ${bounds.outWidth} × ${bounds.outHeight}")
            assertTrue(abs(shape - 16f / 9) < 0.03f, "a 16:9 photo, not ${bounds.outWidth} × ${bounds.outHeight}")
            VaultCrypto.wipe(jpeg)
            assertEquals(0, events.errors)
        } finally {
            onMain { engine.release() }
        }
    }

    /**
     * P8.5: the shutter does not wait for the camera to lock focus and
     * exposure first. On the OnePlus that lock took about 1.3 s of a 1.6 s
     * shot; without it a photo arrives in about 0.35 s.
     */
    @Test
    fun aBackPhotoArrivesWithinASecondOfTheShutter() {
        val events = Events()
        val engine = open(Lens.BACK, events)
        try {
            Thread.sleep(2_500)
            val times = List(3) {
                val start = SystemClock.elapsedRealtime()
                VaultCrypto.wipe(photo(engine))
                (SystemClock.elapsedRealtime() - start).also { Thread.sleep(200) }
            }
            println("P8.5 shutter to JPEG, ms: $times")
            assertTrue(times.sorted()[1] < 1_000, "the usual shot takes under a second, not $times ms")
            assertEquals(0, events.errors)
        } finally {
            onMain { engine.release() }
        }
    }

    @Test
    fun videoReportsWhatItCanDoPausesAndTakesAPhotoWhileRecording() {
        val events = Events()
        val engine = open(Lens.BACK, events) {
            it.setVideoOptions(VideoOptions(fps60 = false, stabilised = true))
            it.setMode(CaptureMode.VIDEO)
        }
        val finished = CountDownLatch(1)
        var path: String? = null
        try {
            assertTrue(events.abilities.await(10, TimeUnit.SECONDS), "video abilities were reported")
            val can = events.video!!
            println("P8.4 video abilities $can")
            Thread.sleep(1_500)
            val started = CountDownLatch(1)
            assertTrue(
                onMain {
                    engine.startRecording(withAudio = false, events = object : RecordingEvents {
                        override fun onStarted() = started.countDown()
                        override fun onDuration(ms: Long) {}
                        override fun onFinished(path: String?) {
                            path?.let { p -> this@CameraControlsDeviceTest.recorded = p }
                            finished.countDown()
                        }
                    })
                },
                "recording started",
            )
            assertTrue(started.await(5, TimeUnit.SECONDS))
            Thread.sleep(1_500)
            if (can.snapshot) {
                val jpeg = photo(engine)
                assertEquals(0xFF.toByte(), jpeg[0])
                VaultCrypto.wipe(jpeg)
            }
            onMain { engine.pauseRecording() }
            Thread.sleep(1_000)
            onMain { engine.resumeRecording() }
            Thread.sleep(1_000)
            onMain { engine.stopRecording() }
            assertTrue(finished.await(10, TimeUnit.SECONDS), "recording finished")
            path = assertNotNull(recorded, "a usable file after a pause")
            assertTrue(File(context.noBackupFilesDir, path).length() > 0)
            assertEquals(0, events.errors)
        } finally {
            onMain { engine.release() }
        }
    }

    @Volatile private var recorded: String? = null

    @Test
    fun theFrontCamerasScreenFlashLightsAndClearsAroundAPhoto() {
        val events = Events()
        val engine = open(Lens.FRONT, events) { it.setFlash(FlashMode.ON) }
        try {
            Thread.sleep(1_000)
            val jpeg = photo(engine)
            assertTrue(events.flashOn.await(1, TimeUnit.SECONDS), "the screen was asked to light")
            assertTrue(events.flashOff.await(3, TimeUnit.SECONDS), "and to clear")
            VaultCrypto.wipe(jpeg)
        } finally {
            onMain { engine.release() }
        }
    }
}

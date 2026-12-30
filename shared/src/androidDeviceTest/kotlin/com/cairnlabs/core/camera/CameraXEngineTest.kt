package com.cairnlabs.core.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * P7.1 on a phone: CameraX opens the real back camera through
 * [CameraXEngine], preview frames arrive, and after [CameraXEngine.release]
 * Android reports the camera free again. Frames go to an `ImageReader` and
 * are dropped; nothing is kept or saved.
 */
class CameraXEngineTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val frames = HandlerThread("frames").apply { start() }

    @BeforeTest
    fun setUp() {
        // The OnePlus refuses shell grants ("permission monitoring"); the test APK is installed with -g instead.
        runCatching { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA) }
        assumeTrue(
            "CAMERA is not granted: install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }

    @AfterTest
    fun tearDown() {
        frames.quitSafely()
    }

    private class Recorder : CameraEvents {
        val opened = CountDownLatch(1)
        @Volatile var errors = 0
        @Volatile var width = 0
        @Volatile var height = 0
        override fun onOpened() = opened.countDown()
        override fun onPreviewSize(width: Int, height: Int) { this.width = width; this.height = height }
        override fun onError() { errors++ }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun theBackCameraOpensFramesArriveAndReleaseFreesIt() {
        val unavailable = Collections.synchronizedSet(mutableSetOf<String>())
        val freedAgain = CountDownLatch(1)
        val availability = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) { unavailable += cameraId }
            override fun onCameraAvailable(cameraId: String) { if (cameraId in unavailable) freedAgain.countDown() }
        }
        cameraManager.registerAvailabilityCallback(availability, Handler(Looper.getMainLooper()))

        val events = Recorder()
        val arrived = CountDownLatch(10)
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, Lens.BACK, events).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close(); arrived.countDown() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
            }
        }
        try {
            assertTrue(events.opened.await(10, TimeUnit.SECONDS), "the camera opened")
            assertTrue(arrived.await(10, TimeUnit.SECONDS), "preview frames arrived")
            assertTrue(unavailable.isNotEmpty(), "Android saw a camera in use")
            assertTrue(events.errors == 0)
        } finally {
            onMain { engine.release() }
        }
        assertTrue(freedAgain.await(10, TimeUnit.SECONDS), "released: the camera is free again")
        cameraManager.unregisterAvailabilityCallback(availability)
        reader?.close()
    }

    @Test
    fun releaseBeforeCameraXStartsOpensNothing() {
        val events = Recorder()
        onMain { CameraXEngine(context, Lens.BACK, events).release() }
        assertTrue(!events.opened.await(2, TimeUnit.SECONDS), "a released engine never opens the camera")
    }

    @Test
    fun theOnePlusHasBothLenses() {
        assertTrue(CameraXEngine.hasLens(context, Lens.BACK))
        assertTrue(CameraXEngine.hasLens(context, Lens.FRONT))
    }
}

package com.cairnlabs.core.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.media.AndroidThumbnails
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P7.2 on a phone: a real photo from each camera goes through
 * [CameraXEngine.takePhoto] and [PhotoSaver] into a vault (in memory here),
 * comes back as a JPEG of the size recorded, and **the app's folders gain
 * nothing**: no file is written on the way. Run with the test APK installed
 * with `-g` (the OnePlus refuses shell grants); without CAMERA it skips.
 */
class PhotoCaptureTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val frames = HandlerThread("frames").apply { start() }
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        assumeTrue(
            "CAMERA is not granted: install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() {
        frames.quitSafely()
        if (::vault.isInitialized && !vault.isLocked) vault.close()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** Every file under the app's own folders, with its size. */
    private fun appFiles(): Map<String, Long> {
        val roots = listOfNotNull(
            context.filesDir, context.cacheDir, context.noBackupFilesDir, context.codeCacheDir,
            context.externalCacheDir, context.getExternalFilesDir(null), File(context.applicationInfo.dataDir),
        )
        // androidx's profile installer drops an empty-ish marker on a fresh install's first run; it holds nothing of ours.
        return roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.name != "profileInstalled" }.map { it.absolutePath to it.length() } }.toMap()
    }

    /** The JPEG sizes the first camera facing [facing] cannot stream at full speed (long edge, short edge). */
    private fun slowJpegSizes(facing: Int): Set<Pair<Int, Int>> {
        val cameras = context.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.first { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing }
        val map = assertNotNull(cameras.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
        return (map.getHighResolutionOutputSizes(ImageFormat.JPEG) ?: emptyArray())
            .map { maxOf(it.width, it.height) to minOf(it.width, it.height) }.toSet()
    }

    private class Events : CameraEvents {
        val opened = CountDownLatch(1)
        @Volatile var makerModes: Set<MakerMode>? = null
        @Volatile var makerFailed = false
        @Volatile var zeroShutterLag: Boolean? = null
        override fun onPhotoAbilities(zeroShutterLag: Boolean) { this.zeroShutterLag = zeroShutterLag }
        override fun onMakerModes(available: Set<MakerMode>) { makerModes = available }
        override fun onMakerModeFailed() { makerFailed = true }
        override fun onOpened() = opened.countDown()
        override fun onPreviewSize(width: Int, height: Int) {}
        override fun onError() {}
    }

    private fun capture(lens: Lens) {
        assumeTrue("no $lens camera", CameraXEngine.hasLens(context, lens))
        val before = appFiles()
        val events = Events()
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, lens, events).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
            }
        }
        try {
            assertTrue(events.opened.await(10, TimeUnit.SECONDS), "the $lens camera opened")
            Thread.sleep(1_000) // let exposure settle
            val got = CountDownLatch(1)
            var jpeg: ByteArray? = null
            onMain { engine.takePhoto(onJpeg = { jpeg = it; got.countDown() }, onFailed = { got.countDown() }) }
            assertTrue(got.await(15, TimeUnit.SECONDS), "the camera answered")
            val photo = assertNotNull(jpeg, "a JPEG arrived")
            assertEquals(0xFF.toByte(), photo[0])
            assertEquals(0xD8.toByte(), photo[1])

            val saver = PhotoSaver(
                describe = { bytes ->
                    val made = AndroidThumbnails.imageFromBytes(bytes)
                    PhotoFacts(made.jpeg, made.details.width, made.details.height)
                },
                now = System::currentTimeMillis,
            )
            val item = saver.save(vault, photo)
            assertTrue(photo.all { it == 0.toByte() }, "the camera's JPEG was wiped once saved")

            val stored = ByteArrayOutputStream().also { out ->
                vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
            }.toByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(stored, 0, stored.size, bounds)
            val big = maxOf(bounds.outWidth, bounds.outHeight)
            val small = minOf(bounds.outWidth, bounds.outHeight)
            assertTrue(big >= 1600, "a full-size photo, not a preview frame: ${bounds.outWidth} × ${bounds.outHeight}")
            assertEquals(setOf(item.width.toInt(), item.height.toInt()), setOf(big, small), "the size recorded, rotation applied")
            assertTrue(item.thumbId != null, "with a thumbnail")
            assertTrue(!item.modifiedOnImport, "the camera added no location")
            if (lens == Lens.FRONT) {
                assertTrue(
                    (big to small) !in slowJpegSizes(CameraCharacteristics.LENS_FACING_FRONT),
                    "the front camera uses a full-speed size, not a slow one (P8.9): $big × $small",
                )
            }
        } finally {
            onMain { engine.release() }
            reader?.close()
        }
        val after = appFiles()
        assertEquals(before, after, "no file was written in the app's folders")
    }

    /** One JPEG from [lens], straight from the engine; with [maker], in that maker mode, skipped where the lens lacks it. */
    private fun shoot(lens: Lens, maker: MakerMode? = null): ByteArray {
        val events = Events()
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, lens, events).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
            }
        }
        try {
            assertTrue(events.opened.await(10, TimeUnit.SECONDS), "the $lens camera opened")
            Thread.sleep(1_000)
            if (maker != null) {
                assumeTrue("the $lens camera has no $maker", maker in (events.makerModes ?: emptySet()))
                onMain { engine.setMakerMode(maker) }
                Thread.sleep(4_000) // the extensions manager loads and the camera rebinds
                assertTrue(!events.makerFailed, "the $maker mode was usable")
            }
            val got = CountDownLatch(1)
            var jpeg: ByteArray? = null
            onMain { engine.takePhoto(onJpeg = { jpeg = it; got.countDown() }, onFailed = { got.countDown() }) }
            assertTrue(got.await(30, TimeUnit.SECONDS), "the camera answered")
            return assertNotNull(jpeg, "a JPEG arrived")
        } finally {
            onMain { engine.release() }
            reader?.close()
        }
    }

    /**
     * P8.10: the camera's JPEG has an EXIF orientation to flip, and the flipped
     * one decodes (as the viewer and thumbnails decode it) to the original
     * mirrored left to right.
     */
    @Test
    fun aMirroredFrontPhotoDecodesAsTheOriginalFlipped() {
        assumeTrue("no front camera", CameraXEngine.hasLens(context, Lens.FRONT))
        assumeTrue("ImageDecoder is API 28+", android.os.Build.VERSION.SDK_INT >= 28)
        val original = shoot(Lens.FRONT)
        val mirrored = original.copyOf()
        assertTrue(com.cairnlabs.core.media.JpegMirror.flipHorizontally(mirrored), "the camera's JPEG carries an orientation")
        fun decode(b: ByteArray) = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(b))) { d, info, _ ->
            d.setTargetSize(info.size.width / 16, info.size.height / 16)
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val a = decode(original)
        val b = decode(mirrored)
        assertEquals(a.width to a.height, b.width to b.height, "the same shape")
        var diff = 0L
        var n = 0
        for (y in 0 until a.height step 3) for (x in 0 until a.width step 3) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(a.width - 1 - x, y)
            diff += kotlin.math.abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)) + kotlin.math.abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)) + kotlin.math.abs((p and 0xFF) - (q and 0xFF))
            n++
        }
        assertTrue(diff / (3.0 * n) < 6.0, "pixel for pixel the mirror image: mean difference ${diff / (3.0 * n)}")
        java.util.Arrays.fill(original, 0)
        java.util.Arrays.fill(mirrored, 0)
    }

    /** P8.11: a photo in each maker mode the back camera offers arrives in memory, and no file is written. */
    @Test
    fun makerModePhotosArriveInMemoryAndWriteNoFile() {
        val before = appFiles()
        var taken = 0
        for (m in MakerMode.entries) {
            val jpeg = runCatching { shoot(Lens.BACK, m) }.getOrElse { e ->
                if (e is org.junit.AssumptionViolatedException) null else throw e
            } ?: continue
            assertEquals(0xFF.toByte(), jpeg[0], "$m: a JPEG")
            assertEquals(0xD8.toByte(), jpeg[1])
            java.util.Arrays.fill(jpeg, 0)
            taken++
        }
        assumeTrue("this phone offers no maker mode", taken > 0)
        assertEquals(before, appFiles(), "no file was written in the app's folders")
    }

    /**
     * P8.16: with Zero lag chosen, the camera uses zero shutter lag only while
     * the scene is bright; in the dark it shoots as Fast. Either way a photo
     * arrives. Which of the two this run saw is logged; a lens without zero
     * shutter lag skips. On the front camera zero shutter lag is never used
     * (the S25's cannot start with it), and the photo is taken as Fast.
     */
    private fun zeroLagFollowsTheLight(lens: Lens) {
        assumeTrue("no $lens camera", CameraXEngine.hasLens(context, lens))
        val events = Events()
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, lens, events).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
            }
        }
        try {
            assertTrue(events.opened.await(10, TimeUnit.SECONDS), "the $lens camera opened")
            if (lens == Lens.FRONT) {
                assertEquals(false, events.zeroShutterLag, "zero shutter lag is not offered on the front camera")
            } else {
                assumeTrue("the $lens camera has no zero shutter lag", events.zeroShutterLag == true)
            }
            onMain { engine.setPhotoOptions(PhotoOptions(shutter = ShutterMode.ZERO_LAG)) }
            Thread.sleep(4_000) // the rebind, half a second of frames, and the rebind for a dark scene
            val dark = onMain { engine.sceneIsDark }
            val zeroLag = onMain { engine.zeroLagNow }
            android.util.Log.i("P8.16", "$lens: dark=$dark zeroLagNow=$zeroLag")
            if (lens == Lens.FRONT) {
                assertTrue(!zeroLag, "the front camera never uses zero shutter lag")
            } else {
                assertEquals(!dark, zeroLag, "zero shutter lag is used exactly while the scene is bright (dark=$dark)")
            }
            val got = CountDownLatch(1)
            var jpeg: ByteArray? = null
            onMain { engine.takePhoto(onJpeg = { jpeg = it; got.countDown() }, onFailed = { got.countDown() }) }
            assertTrue(got.await(30, TimeUnit.SECONDS), "the camera answered")
            val photo = assertNotNull(jpeg, "a JPEG arrived (dark=$dark)")
            assertEquals(0xFF.toByte(), photo[0])
            assertEquals(0xD8.toByte(), photo[1])
            java.util.Arrays.fill(photo, 0)
        } finally {
            onMain { engine.release() }
            reader?.close()
        }
    }

    @Test
    fun zeroLagOnTheBackCameraFollowsTheLight() = zeroLagFollowsTheLight(Lens.BACK)

    @Test
    fun zeroLagChosenOnTheFrontCameraShootsAsFast() = zeroLagFollowsTheLight(Lens.FRONT)

    @Test
    fun aBackCameraPhotoGoesStraightIntoTheVault() = capture(Lens.BACK)

    @Test
    fun aFrontCameraPhotoToo() = capture(Lens.FRONT)
}

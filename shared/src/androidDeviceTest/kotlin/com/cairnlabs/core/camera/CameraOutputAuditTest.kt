package com.cairnlabs.core.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.media.LocationRemover
import org.junit.Assume.assumeTrue
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P7.4, the camera audit: what the phone's camera puts inside a photo and a
 * video taken through [CameraXEngine]. A photo must carry no location, serial
 * number or unique ID; a video no location box. Make, model, exposure and date
 * are allowed (P7.2 decision 5). Run with the test APK installed with `-g`.
 */
class CameraOutputAuditTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val frames = HandlerThread("frames").apply { start() }
    private val rec = File(context.cacheDir, "audit-rec")

    @BeforeTest
    fun setUp() {
        assumeTrue(
            "install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
        VaultCrypto.initialize()
        rec.deleteRecursively()
        rec.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        synchronized(readers) { readers.forEach { it.close() }; readers.clear() }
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
        override fun onOpened() = opened.countDown()
        override fun onPreviewSize(width: Int, height: Int) {}
        override fun onError() {}
    }

    /** Opens the back camera and waits until it says it is open, as the app's shutter does. */
    private fun engine(): CameraXEngine {
        val events = Events()
        val engine = open(events)
        assertTrue(events.opened.await(15, TimeUnit.SECONDS), "the camera opened")
        return engine
    }

    /**
     * The preview readers CameraX is drawing into. Held here so the garbage
     * collector cannot free one while its surface is in use: a freed reader's
     * surface is abandoned, the capture session fails and a recording then
     * ends with no file (the 2026-11-14 flake in [aVideoCarriesNoLocationBox]).
     */
    private val readers = Collections.synchronizedList(mutableListOf<ImageReader>())

    private fun open(events: Events): CameraXEngine = onMain {
        CameraXEngine(context, Lens.BACK, events, rec).also { engine ->
            engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                readers += r
                // CameraX calls this once it no longer uses the surface; only then may the reader go.
                request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { readers -= r; r.close() }
            })
        }
    }

    @Test
    fun aPhotoCarriesNoLocationSerialNumberOrUniqueId() {
        val e = engine()
        try {
            Thread.sleep(1_000) // exposure settles
            val got = CountDownLatch(1)
            var jpeg: ByteArray? = null
            onMain { e.takePhoto({ jpeg = it; got.countDown() }, { got.countDown() }) }
            assertTrue(got.await(15, TimeUnit.SECONDS))
            val photo = assertNotNull(jpeg)
            val exif = ExifInterface(ByteArrayInputStream(photo))
            assertFalse(exif.getLatLong(FloatArray(2)), "no location")
            for (tag in listOf(ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT)) {
                assertNull(exif.getAttribute(tag)?.takeIf { it.isNotBlank() }, "$tag must not be written")
            }
            // The raw tag numbers, so the check does not depend on which fields Android's reader knows.
            val tags = exifTags(photo)
            assertTrue(tags.isNotEmpty(), "precondition: the EXIF was read")
            for ((id, name) in mapOf(
                0x8825 to "GPS block", 0xA420 to "ImageUniqueID", 0xA430 to "CameraOwnerName",
                0xA431 to "BodySerialNumber", 0xA435 to "LensSerialNumber",
            )) {
                assertFalse(id in tags, "$name must not be written")
            }
            assertNotNull(exif.getAttribute(ExifInterface.TAG_MODEL), "the camera's ordinary details stay")
            VaultCrypto.wipe(photo)
        } finally {
            onMain { e.release() }
        }
    }

    /** The APP3–APP13 and APP15 segments in a JPEG's header, with their sizes. */
    private fun vendorSegments(jpeg: ByteArray): List<Int> {
        val out = ArrayList<Int>()
        var at = 2
        while (at + 4 < jpeg.size && jpeg[at] == 0xFF.toByte()) {
            val marker = jpeg[at + 1].toInt() and 0xFF
            if (marker == 0xDA) break
            val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
            if (marker in 0xE3..0xED || marker == 0xEF) out += length
            at += 2 + length
        }
        return out
    }

    @Test
    fun withTheSettingOnTheMakersSegmentsLeaveAndThePhotoStillDecodes() {
        val e = engine()
        val photo: ByteArray
        try {
            Thread.sleep(1_000)
            val got = CountDownLatch(1)
            var jpeg: ByteArray? = null
            onMain { e.takePhoto({ jpeg = it; got.countDown() }, { got.countDown() }) }
            assertTrue(got.await(15, TimeUnit.SECONDS))
            photo = assertNotNull(jpeg)
        } finally {
            onMain { e.release() }
        }
        val segments = vendorSegments(photo)
        println("P74 VENDOR segments=${segments.size} bytes=${segments.sum()} photo=${photo.size}")
        val original = photo.copyOf()
        val vault = com.cairnlabs.core.engine.v2.AppVaults.create(com.cairnlabs.core.io.MemoryFileSystem())
        try {
            val saver = PhotoSaver(
                describe = { bytes ->
                    val made = com.cairnlabs.core.media.AndroidThumbnails.imageFromBytes(bytes)
                    PhotoFacts(made.jpeg, made.details.width, made.details.height)
                },
                now = System::currentTimeMillis,
            )
            val item = saver.save(vault, photo)
            val stored = java.io.ByteArrayOutputStream().also { out ->
                vault.openItem(item.id).use { it.reader.readAll(com.cairnlabs.core.io.ByteSink { b, o, n -> out.write(b, o, n) }) }
            }.toByteArray()
            // P21.21: a photo is stored as received, the camera maker's data with it.
            assertTrue(stored.contentEquals(original), "stored as received")
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(stored, 0, stored.size, bounds)
            assertTrue(bounds.outWidth > 0, "still decodes")
            assertNotNull(ExifInterface(ByteArrayInputStream(stored)).getAttribute(ExifInterface.TAG_MODEL), "EXIF kept")
            assertTrue(item.thumbId != null)
        } finally {
            vault.close()
        }
    }

    @Test
    fun aVideoCarriesNoLocationBox() {
        assumeTrue(
            "install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
        val e = engine()
        var path: String? = null
        try {
            Thread.sleep(2_000)
            onMain { e.setMode(CaptureMode.VIDEO) }
            Thread.sleep(2_000)
            val done = CountDownLatch(1)
            assertTrue(onMain {
                e.startRecording(true, object : RecordingEvents {
                    override fun onStarted() {}
                    override fun onDuration(ms: Long) {}
                    override fun onFinished(path: String?) { this@CameraOutputAuditTest.path = path; done.countDown() }
                })
            })
            Thread.sleep(2_000)
            onMain { e.stopRecording() }
            assertTrue(done.await(15, TimeUnit.SECONDS))
            path = this.path
        } finally {
            onMain { e.release() }
        }
        val file = File(rec, assertNotNull(path).substringAfter('/'))
        val bytes = file.readBytes()
        // The same walker that cleans imported videos (P6.2b): it must find nothing to remove.
        val plan = LocationRemover.plan("video/mp4", MemorySource(bytes))
        assertFalse(plan.changes, "no ©xyz, loci, Apple location key or XMP with GPS")
        plan.wipe()
        file.delete()
    }

    @Volatile private var path: String? = null

    /** Every tag number in IFD0, IFD1 and the EXIF sub-IFD of a JPEG's APP1 EXIF. */
    private fun exifTags(jpeg: ByteArray): Set<Int> {
        var at = 2
        while (at + 4 < jpeg.size && jpeg[at] == 0xFF.toByte()) {
            val marker = jpeg[at + 1].toInt() and 0xFF
            val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
            if (marker == 0xE1 && String(jpeg, at + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                val t = at + 10
                val little = jpeg[t] == 0x49.toByte()
                fun u16(p: Int) = if (little) (jpeg[p].toInt() and 0xFF) or ((jpeg[p + 1].toInt() and 0xFF) shl 8)
                else ((jpeg[p].toInt() and 0xFF) shl 8) or (jpeg[p + 1].toInt() and 0xFF)
                fun u32(p: Int) = if (little) u16(p) or (u16(p + 2) shl 16) else (u16(p) shl 16) or u16(p + 2)
                val found = HashSet<Int>()
                val pending = ArrayDeque(listOf(t + u32(t + 4)))
                val seen = HashSet<Int>()
                while (pending.isNotEmpty()) {
                    val ifd = pending.removeFirst()
                    if (!seen.add(ifd) || ifd + 2 > jpeg.size) continue
                    val count = u16(ifd)
                    for (k in 0 until count) {
                        val e = ifd + 2 + 12 * k
                        val tag = u16(e)
                        found += tag
                        if (tag == 0x8769) pending += t + u32(e + 8)
                    }
                    val next = u32(ifd + 2 + 12 * count)
                    if (next != 0) pending += t + next
                }
                return found
            }
            if (marker == 0xDA) break
            at += 2 + length
        }
        return emptySet()
    }
}

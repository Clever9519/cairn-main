package com.cairnlabs.core.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.media.ImageReader
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.media.AndroidThumbnails
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P7.3 on a phone: a real recording with sound from the back camera goes to
 * a temp file, then through [VideoSaver] into a vault; it plays (length,
 * video and audio tracks), the temp file is gone, and the app's folders hold
 * nothing new. Also measures how fast a large recording is encrypted, for
 * decision 3's 60 s budget. Run with the test APK installed with `-g`.
 */
class RecordingCaptureTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val frames = HandlerThread("frames").apply { start() }
    private val noBackup = File(context.cacheDir, "recording-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        noBackup.deleteRecursively()
        noBackup.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        frames.quitSafely()
        if (::vault.isInitialized && !vault.isLocked) vault.close()
        noBackup.deleteRecursively()
    }

    private fun granted(name: String) = ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun appFiles(): Map<String, Long> {
        val roots = listOfNotNull(
            context.filesDir, context.cacheDir, context.noBackupFilesDir, context.codeCacheDir,
            context.externalCacheDir, context.getExternalFilesDir(null), File(context.applicationInfo.dataDir),
        )
        // androidx's profile installer drops an empty-ish marker on a fresh install's first run; it holds nothing of ours.
        return roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.name != "profileInstalled" }.map { it.absolutePath to it.length() } }.toMap()
    }

    private class Events : CameraEvents {
        val opened = CountDownLatch(1)
        override fun onOpened() = opened.countDown()
        override fun onPreviewSize(width: Int, height: Int) {}
        override fun onError() {}
    }

    @Test
    fun aRecordingWithSoundGoesIntoTheVaultAndNothingIsLeftBehind() {
        assumeTrue("install the test APK with -g", granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO))
        vault = AppVaults.create(MemoryFileSystem())
        val rec = File(noBackup, "rec")
        val before = appFiles()
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, Lens.BACK, Events(), rec).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
                engine.setMode(CaptureMode.VIDEO)
            }
        }
        var path: String? = null
        val finished = CountDownLatch(1)
        val started = CountDownLatch(1)
        try {
            Thread.sleep(2_000) // opened and rebound for video
            val ok = onMain {
                engine.startRecording(withAudio = true, events = object : RecordingEvents {
                    override fun onStarted() = started.countDown()
                    override fun onDuration(ms: Long) {}
                    override fun onFinished(path: String?) {
                        recorded = path
                        finished.countDown()
                    }
                })
            }
            assertTrue(ok, "recording started")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            Thread.sleep(3_000)
            onMain { engine.stopRecording() }
            assertTrue(finished.await(10, TimeUnit.SECONDS), "recording finished")
            path = assertNotNull(recorded, "a usable file")
        } finally {
            onMain { engine.release() }
            reader?.close()
        }

        val temp = JavaVaultFileSystem(noBackup, OsDirectorySync)
        val saver = VideoSaver(
            temp,
            describe = { p ->
                val made = AndroidThumbnails.videoFromFile(File(noBackup, p))
                VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
            },
            now = System::currentTimeMillis,
        )
        val item = saver.save(vault, path!!, startedAt = System.currentTimeMillis())
        assertFalse(File(noBackup, path!!).exists(), "the temp file is deleted")

        val bytes = ByteArrayOutputStream().also { out ->
            vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        }.toByteArray()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(BytesDataSource(bytes))
            val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertTrue(length in 2_000..6_000, "about 3 s: $length")
            assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO), "with sound")
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            assertEquals("video/mp4", mime)
            val longSide = maxOf(item.width, item.height)
            assertTrue(longSide >= 1280, "1080p, or 720p at worst: ${item.width} × ${item.height}")
            assertTrue(item.durationMs in 2_000..6_000)
            assertTrue(item.thumbId != null)
        } finally {
            retriever.release()
        }
        assertEquals(before, appFiles(), "nothing was left in the app's folders")
        assertTrue(rec.listFiles().isNullOrEmpty(), "rec/ is empty")
    }

    /** P8.12: 4K where the back camera has it, H.264 still, through the same encrypted path. */
    @Test
    fun a4kRecordingIsStoredAt4kInH264() {
        assumeTrue("install the test APK with -g", granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO))
        val info = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(context).get().getCameraInfo(androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA)
        val sizes = androidx.camera.video.Recorder.getVideoCapabilities(info).getSupportedQualities(androidx.camera.core.DynamicRange.SDR)
        assumeTrue("the back camera has no 4K", androidx.camera.video.Quality.UHD in sizes)
        vault = AppVaults.create(MemoryFileSystem())
        val rec = File(noBackup, "rec")
        val before = appFiles()
        var reader: ImageReader? = null
        val engine = onMain {
            CameraXEngine(context, Lens.BACK, Events(), rec).also { engine ->
                engine.setSurfaceProvider(Preview.SurfaceProvider { request ->
                    val r = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.PRIVATE, 4)
                    r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(frames.looper))
                    reader = r
                    request.provideSurface(r.surface, ContextCompat.getMainExecutor(context)) { }
                })
                engine.setVideoOptions(VideoOptions(quality = VideoQuality.UHD))
                engine.setMode(CaptureMode.VIDEO)
            }
        }
        var path: String? = null
        val finished = CountDownLatch(1)
        val started = CountDownLatch(1)
        try {
            Thread.sleep(2_000) // opened and rebound for video
            val ok = onMain {
                engine.startRecording(withAudio = true, events = object : RecordingEvents {
                    override fun onStarted() = started.countDown()
                    override fun onDuration(ms: Long) {}
                    override fun onFinished(path: String?) {
                        recorded = path
                        finished.countDown()
                    }
                })
            }
            assertTrue(ok, "recording started")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            Thread.sleep(3_000)
            onMain { engine.stopRecording() }
            assertTrue(finished.await(10, TimeUnit.SECONDS), "recording finished")
            path = assertNotNull(recorded, "a usable file")
        } finally {
            onMain { engine.release() }
            reader?.close()
        }

        val temp = JavaVaultFileSystem(noBackup, OsDirectorySync)
        val saver = VideoSaver(
            temp,
            describe = { p ->
                val made = AndroidThumbnails.videoFromFile(File(noBackup, p))
                VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
            },
            now = System::currentTimeMillis,
        )
        val item = saver.save(vault, path!!, startedAt = System.currentTimeMillis())
        assertFalse(File(noBackup, path!!).exists(), "the temp file is deleted")

        val bytes = ByteArrayOutputStream().also { out ->
            vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        }.toByteArray()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(BytesDataSource(bytes))
            val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertTrue(length in 2_000..6_000, "about 3 s: $length")
            assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO), "with sound")
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            assertEquals("video/mp4", mime)
            assertEquals(3840L to 2160L, maxOf(item.width, item.height) to minOf(item.width, item.height), "4K")
            val extractor = android.media.MediaExtractor()
            try {
                extractor.setDataSource(BytesDataSource(bytes))
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                assertTrue("video/avc" in tracks, "H.264, as spec §4 says: $tracks")
            } finally {
                extractor.release()
            }
            assertTrue(item.durationMs in 2_000..6_000)
            assertTrue(item.thumbId != null)
        } finally {
            retriever.release()
        }
        assertEquals(before, appFiles(), "nothing was left in the app's folders")
        assertTrue(rec.listFiles().isNullOrEmpty(), "rec/ is empty")
    }

    @Volatile private var recorded: String? = null

    /** Decision 3's budget: how fast a large recording is encrypted into a vault on this phone's storage. */
    @Test
    fun encryptingALargeRecordingIsFastEnoughForTheGrace() {
        val disk = File(context.cacheDir, "speed-vault").apply { deleteRecursively(); mkdirs() }
        try {
            val fs = JavaVaultFileSystem(disk, OsDirectorySync)
            vault = AppVaults.create(fs)
            File(noBackup, "rec").mkdirs()
            val size = 256 * 1024 * 1024
            File(noBackup, "rec/big.mp4").outputStream().use { out ->
                val block = ByteArray(1024 * 1024).also { Random(1).nextBytes(it) }
                repeat(size / block.size) { out.write(block) }
            }
            val saver = VideoSaver(JavaVaultFileSystem(noBackup, OsDirectorySync), describe = { null }, now = System::currentTimeMillis)
            val started = System.nanoTime()
            saver.save(vault, "rec/big.mp4", startedAt = 0)
            val seconds = (System.nanoTime() - started) / 1e9
            val mbPerSecond = size / 1024.0 / 1024.0 / seconds
            println("P73 SPEED: 256 MiB in %.1f s = %.0f MiB/s; 60 s covers about %.1f GiB".format(seconds, mbPerSecond, mbPerSecond * 60 / 1024))
            assertTrue(mbPerSecond > 20, "encrypting at $mbPerSecond MiB/s")
        } finally {
            if (::vault.isInitialized && !vault.isLocked) vault.close()
            disk.deleteRecursively()
        }
    }

    private class BytesDataSource(private val bytes: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(size.toLong(), bytes.size - position).toInt()
            System.arraycopy(bytes, position.toInt(), buffer, offset, n)
            return n
        }
        override fun getSize(): Long = bytes.size.toLong()
        override fun close() {}
    }
}

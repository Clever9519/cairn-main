package com.cairnlabs.core.camera

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.media.AndroidThumbnails
import org.junit.Assume.assumeTrue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P8.6 on a phone. The vendor camera's screen cannot be driven from a test, so
 * the camera app is simulated: the test takes the `content://` URI the
 * launcher would hand out, writes a real JPEG carrying GPS through
 * `ContentResolver.openOutputStream(uri)` as a camera app does, and delivers
 * the result. The real [CaptureFiles], [AndroidPhoneCameraLauncher],
 * [PhoneCamera] and [PhotoSaver] (with [AndroidThumbnails]) run against a
 * test vault on the phone's storage.
 */
class PhoneCameraDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val files = JavaVaultFileSystem(context.filesDir, OsDirectorySync)
    private val vaultDir = File(context.cacheDir, "phone-camera-test")
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val real = AndroidPhoneCameraLauncher(context) { null }
    private lateinit var vault: UnlockedVaultV2

    /** The URIs and intents the launcher handed out, in order. */
    private val handedOut = mutableListOf<Pair<Uri, Intent>>()
    private var revokes = 0

    /** Builds exactly what the app's launcher would start, and records it instead of starting it. */
    private val launcher = object : PhoneCameraLauncher {
        override fun launch(path: String, lens: Lens?): Boolean {
            val uri = AndroidPhoneCameraLauncher.uriFor(context, path)
            handedOut += uri to AndroidPhoneCameraLauncher.intentFor(uri)
            return true
        }

        override fun launchVideo(path: String, maxBytes: Long, lens: Lens?): Boolean {
            val uri = AndroidPhoneCameraLauncher.uriFor(context, path)
            handedOut += uri to AndroidPhoneCameraLauncher.videoIntentFor(uri, maxBytes)
            return true
        }

        override fun revokeAll() {
            revokes++
            real.revokeAll()
        }
    }

    private val saver = PhotoSaver(
        describe = { bytes ->
            val made = AndroidThumbnails.imageFromBytes(bytes)
            PhotoFacts(made.jpeg, made.details.width, made.details.height)
        },
        now = System::currentTimeMillis,
    )

    private val permission = object : CameraPermission {
        override fun granted() = true
        override fun request(onResult: (Boolean) -> Unit) = onResult(true)
        override fun openSettings() {}
    }

    private fun phoneCamera() = PhoneCamera(
        files = files,
        permission = permission,
        launcher = launcher,
        beginGrace = { {} },
        openVault = { vault.takeIf { !it.isLocked } },
        save = { v, photo -> saver.savePhoneCameraPhoto(v, photo) },
        worker = { task -> worker.execute(task) },
        main = { task -> mainHandler.post(task) },
        saveVideo = { v, path, progress -> videoSaver.savePhoneCameraVideo(v, path, progress) },
    )

    /** P8.7: as `AndroidAppHost` builds it, reading the temp file in `<filesDir>/capture/`. */
    private val videoSaver = VideoSaver(
        temp = files,
        describe = { path ->
            val made = AndroidThumbnails.videoFromFile(File(context.filesDir, path))
            VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
        },
        now = System::currentTimeMillis,
    )

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vaultDir.deleteRecursively()
        vaultDir.mkdirs()
        File(context.filesDir, VaultPaths.CAPTURE).deleteRecursively()
        vault = AppVaults.create(JavaVaultFileSystem(vaultDir, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        worker.shutdown()
        if (::vault.isInitialized && !vault.isLocked) vault.close()
        vaultDir.deleteRecursively()
        File(context.filesDir, VaultPaths.CAPTURE).deleteRecursively()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** A real 640 × 480 JPEG from the platform encoder, with GPS written into its EXIF by ExifInterface. */
    private fun jpegWithGps(): ByteArray {
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(40, 90, 160))
            drawCircle(320f, 240f, 150f, Paint().apply { color = Color.rgb(230, 180, 60) })
        }
        val file = File(context.cacheDir, "gps-fixture.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "51/1,30/1,2664/100")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,7/1,4008/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            setAttribute(ExifInterface.TAG_MAKE, "Test")
            saveAttributes()
        }
        val bytes = file.readBytes()
        file.delete()
        assertTrue(ExifInterface(ByteArrayInputStream(bytes)).getLatLong(FloatArray(2)), "precondition: the fixture carries GPS")
        return bytes
    }

    /** What a camera app does with EXTRA_OUTPUT. */
    private fun cameraWrites(uri: Uri, bytes: ByteArray) {
        assertNotNull(resolver.openOutputStream(uri), "the provider opens the URI for writing").use { it.write(bytes) }
    }

    private fun take(cam: PhoneCamera, outcomes: MutableList<PhoneCameraOutcome>, done: CountDownLatch) =
        onMain { cam.take { outcomes += it; done.countDown() } }

    @Test
    fun aPhotoFromThePhoneCameraIsStoredWithoutLocationAndTheTempFileIsGone() {
        val cam = phoneCamera()
        val outcomes = mutableListOf<PhoneCameraOutcome>()
        val done = CountDownLatch(1)
        take(cam, outcomes, done)

        val (uri, intent) = handedOut.single()
        assertEquals("content", uri.scheme)
        assertEquals(context.packageName + ".capture", uri.authority)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        @Suppress("DEPRECATION")
        assertEquals(uri, intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0, "write is granted")
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri, "ClipData carries the grant for older camera apps")

        val temp = File(context.filesDir, "${VaultPaths.CAPTURE}/${uri.lastPathSegment}")
        val name = temp.name.removeSuffix(".jpg")
        assertTrue(name.matches(Regex("[0-9a-f]{32}")), "a random name: $name")

        cameraWrites(uri, jpegWithGps())
        assertTrue(temp.length() > 0, "the photo landed in the private temp folder")

        onMain { cam.onResult(ok = true) }
        assertTrue(done.await(20, TimeUnit.SECONDS), "the save finished")
        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes)
        assertFalse(temp.exists(), "the temp file no longer exists")
        assertTrue(File(context.filesDir, VaultPaths.CAPTURE).list().isNullOrEmpty(), "and the folder is empty")

        val item = vault.manifest.items.single()
        assertEquals("image/jpeg", item.mimeType)
        assertTrue(item.modifiedOnImport, "location was removed")
        assertEquals(640, item.width)
        assertEquals(480, item.height)
        assertNotNull(item.thumbId, "a thumbnail was made")
        val out = ByteArrayOutputStream()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        val stored = out.toByteArray()
        val decoded = assertNotNull(BitmapFactory.decodeByteArray(stored, 0, stored.size), "the stored photo decodes")
        assertEquals(640, decoded.width)
        val exif = ExifInterface(ByteArrayInputStream(stored))
        assertFalse(exif.getLatLong(FloatArray(2)), "no location in the stored photo")
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals("Test", exif.getAttribute(ExifInterface.TAG_MAKE), "the rest of the EXIF is kept")
        assertTrue(revokes > 0, "the camera app's access was revoked")
    }

    // ---- P8.7: a video. Written overnight on 2026-11-13, not yet run on a phone. ----------

    /**
     * An MP4 with a location box, written through the provider's URI as a
     * camera app would, is stored without it, and its temp file is gone. The
     * MP4 is the hand-built one the JVM tests use (a real recording needs the
     * camera), so the platform cannot decode it: it is stored without a
     * thumbnail, which is the path a video the phone cannot describe takes.
     */
    @Test
    fun aVideoFromThePhoneCameraIsStoredWithoutLocationAndTheTempFileIsGone() {
        val cam = phoneCamera()
        val outcomes = mutableListOf<PhoneCameraOutcome>()
        val progress = java.util.Collections.synchronizedList(mutableListOf<Float>())
        val done = CountDownLatch(1)
        onMain { cam.record(onProgress = { progress += it }) { outcomes += it; done.countDown() } }

        val (uri, intent) = handedOut.single()
        assertEquals(context.packageName + ".capture", uri.authority)
        assertEquals(MediaStore.ACTION_VIDEO_CAPTURE, intent.action)
        @Suppress("DEPRECATION")
        assertEquals(uri, intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        assertTrue(intent.getLongExtra(MediaStore.EXTRA_SIZE_LIMIT, -1) >= PhoneCamera.MIN_VIDEO_BYTES, "a size limit is asked for")
        assertFalse(intent.hasExtra(MediaStore.EXTRA_DURATION_LIMIT), "no time limit (Owner, 2026-11-13)")
        assertEquals(1, intent.getIntExtra(MediaStore.EXTRA_VIDEO_QUALITY, -1), "the camera's high quality")
        assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0, "write is granted")
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)

        val temp = File(context.filesDir, "${VaultPaths.CAPTURE}/${uri.lastPathSegment}")
        assertTrue(temp.name.removeSuffix(".mp4").matches(Regex("[0-9a-f]{32}")), "a random name: ${temp.name}")

        val video = PhoneCameraFixtures.videoWithLocation()
        cameraWrites(uri, video)
        assertEquals(video.size.toLong(), temp.length(), "the video landed in the private temp folder")

        onMain { cam.onResult(ok = true) }
        assertTrue(done.await(30, TimeUnit.SECONDS), "the save finished")
        assertEquals(listOf(PhoneCameraOutcome.SAVED), outcomes)
        assertFalse(temp.exists(), "the temp file no longer exists")
        assertTrue(File(context.filesDir, VaultPaths.CAPTURE).list().isNullOrEmpty(), "and the folder is empty")

        val item = vault.manifest.items.single()
        assertEquals(ItemV2.MEDIA_VIDEO, item.mediaType)
        assertEquals("video/mp4", item.mimeType)
        assertTrue(item.modifiedOnImport, "location was removed")
        val out = ByteArrayOutputStream()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        val stored = out.toByteArray()
        assertEquals(video.size, stored.size, "nothing in the file moved")
        assertEquals(-1, with(PhoneCameraFixtures) { stored.find(coordinates) }, "no coordinates in the stored video")
        assertTrue(with(PhoneCameraFixtures) { stored.find(pixels) } > 0, "the recording itself is untouched")
        assertTrue(revokes > 0, "the camera app's access was revoked")
    }

    /** A video still in its temp file when the vault locks (the screen turned off) is deleted on return. */
    @Test
    fun aVideoArrivingAfterTheVaultLockedIsDeletedNotSaved() {
        val cam = phoneCamera()
        val outcomes = mutableListOf<PhoneCameraOutcome>()
        val done = CountDownLatch(1)
        onMain { cam.record(onProgress = {}) { outcomes += it; done.countDown() } }
        val uri = handedOut.single().first
        cameraWrites(uri, PhoneCameraFixtures.videoWithLocation())
        vault.lock()
        onMain { cam.onResult(ok = true) }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        val swept = CountDownLatch(1)
        worker.execute { swept.countDown() }
        assertTrue(swept.await(10, TimeUnit.SECONDS))
        assertTrue(File(context.filesDir, VaultPaths.CAPTURE).list().isNullOrEmpty(), "deleted, not kept for the next unlock")
    }

    @Test
    fun aPhotoArrivingAfterTheVaultLockedIsDeletedNotSaved() {
        val cam = phoneCamera()
        val outcomes = mutableListOf<PhoneCameraOutcome>()
        val done = CountDownLatch(1)
        take(cam, outcomes, done)
        val uri = handedOut.single().first
        cameraWrites(uri, jpegWithGps())
        vault.lock()
        onMain { cam.onResult(ok = true) }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals(listOf(PhoneCameraOutcome.LOCKED), outcomes)
        // The sweep is queued on the worker before the outcome is reported; wait for it.
        val swept = CountDownLatch(1)
        worker.execute { swept.countDown() }
        assertTrue(swept.await(10, TimeUnit.SECONDS))
        assertTrue(File(context.filesDir, VaultPaths.CAPTURE).list().isNullOrEmpty(), "the shot is gone")
        assertEquals(0, AppVaults.open(JavaVaultFileSystem(vaultDir, OsDirectorySync)).use { it.manifest.items.size })
    }

    @Test
    fun theCameraAppLosesAccessToTheUriWhenItComesBack() {
        File(context.filesDir, VaultPaths.CAPTURE).mkdirs()
        val path = "${VaultPaths.CAPTURE}/${PhoneCamera.randomName()}.jpg"
        val uri = AndroidPhoneCameraLauncher.uriFor(context, path)
        val intent = AndroidPhoneCameraLauncher.intentFor(uri)
        val camera = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        assumeTrue("no camera app handles ACTION_IMAGE_CAPTURE on this phone", camera != null)
        val uid = camera!!.applicationInfo.uid
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        // The grant Android makes when the intent starts the camera app, made directly here.
        context.grantUriPermission(camera.packageName, uri, AndroidPhoneCameraLauncher.GRANTS)
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkUriPermission(uri, -1, uid, write), "precondition: ${camera.packageName} may write")

        real.revokeAll()
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkUriPermission(uri, -1, uid, write), "write revoked")
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkUriPermission(uri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION), "read revoked")
    }

    @Test
    fun theProviderServesTheCaptureFolderAndNothingElse() {
        val outside = File(context.filesDir, "settings-like-file")
        outside.writeBytes(byteArrayOf(1))
        try {
            val refused = runCatching { androidx.core.content.FileProvider.getUriForFile(context, AndroidPhoneCameraLauncher.authority(context), outside) }
            assertTrue(refused.isFailure, "a file outside capture/ has no URI")
        } finally {
            outside.delete()
        }
    }
}

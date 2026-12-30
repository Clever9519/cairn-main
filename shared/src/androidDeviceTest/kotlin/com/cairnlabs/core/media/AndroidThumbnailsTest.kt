package com.cairnlabs.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P4.6 on a phone: thumbnails from real decoders. Every input is made here —
 * bitmaps drawn and encoded, and an MP4 encoded with MediaCodec — so nothing
 * is downloaded. Temp files are synthetic and live in the test's cache dir.
 * HEIC cannot be written without a library, so it is checked by hand once
 * with a real phone photo.
 */
class AndroidThumbnailsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "thumbnail-test")

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG, quality: Int = 90): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray().also { bitmap.recycle() }

    private fun halves(width: Int, height: Int, left: Int, right: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            val canvas = Canvas(this)
            canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = left })
            canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = right })
        }

    private fun decoded(jpeg: ByteArray?): Bitmap {
        assertNotNull(jpeg, "a thumbnail was made")
        assertTrue(jpeg.size <= ThumbnailFit.MAX_BYTES, "fits one chunk: ${jpeg.size} bytes")
        return assertNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
    }

    private fun Int.isReddish() = Color.red(this) > 180 && Color.blue(this) < 80
    private fun Int.isBluish() = Color.blue(this) > 180 && Color.red(this) < 80

    @Test
    fun aLargePhotoBecomesA384SquareThatFitsOneChunk() {
        val made = AndroidThumbnails.imageFromBytes(encode(halves(3000, 2000, Color.RED, Color.BLUE)))
        val thumb = decoded(made.jpeg)
        assertEquals(384, thumb.width)
        assertEquals(384, thumb.height)
        assertEquals(MediaDetails(3000, 2000, 0, 0), made.details)
        assertTrue(thumb.getPixel(20, 192).isReddish() && thumb.getPixel(363, 192).isBluish(), "the centre crop keeps both halves")
    }

    @Test
    fun aNoisyPhotoStillFitsByLoweringQualityOrSize() {
        val random = Random(1)
        val noise = Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(width * height) { random.nextInt() or (0xFF shl 24) }
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
        decoded(AndroidThumbnails.imageFromBytes(encode(noise, quality = 100)).jpeg)
    }

    @Test
    fun exifRotationIsAppliedAndTheDetailsSayPortrait() {
        // Landscape pixels, red left and blue right, marked "rotate 90° clockwise".
        val file = File(dir, "rotated.jpg")
        file.writeBytes(encode(halves(1200, 600, Color.RED, Color.BLUE)))
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:05:06 07:08:09")
            saveAttributes()
        }
        val made = AndroidThumbnails.imageFromBytes(file.readBytes())
        assertEquals(600, made.details.width)
        assertEquals(1200, made.details.height)
        val expected = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse("2024:05:06 07:08:09")!!.time
        assertEquals(expected, made.details.createdAt, "the capture time, in the phone's time zone")
        // Rotated, red is on top and blue below; the centre square shows both.
        val thumb = decoded(made.jpeg)
        assertTrue(thumb.getPixel(thumb.width / 2, 20).isReddish(), "top is red")
        assertTrue(thumb.getPixel(thumb.width / 2, thumb.height - 20).isBluish(), "bottom is blue")
    }

    @Test
    fun aSmallPngIsCroppedButNeverEnlarged() {
        val made = AndroidThumbnails.imageFromBytes(encode(halves(500, 300, Color.RED, Color.BLUE), Bitmap.CompressFormat.PNG, 100))
        val thumb = decoded(made.jpeg)
        assertEquals(300, thumb.width)
        assertEquals(300, thumb.height)
        assertEquals(500, made.details.width)
    }

    @Test
    fun somethingThatIsNotAPictureGivesNoThumbnail() {
        val made = AndroidThumbnails.imageFromBytes(ByteArray(1000) { 3 })
        assertNull(made.jpeg)
        assertEquals(MediaDetails(0, 0, 0, 0), made.details)
    }

    @Test
    fun aVideoGivesAFrameItsSizeAndItsLength() {
        val file = File(dir, "clip.mp4")
        encodeVideo(file, 640, 360, seconds = 2)
        val made = AndroidThumbnails.videoFromFile(file)
        assertEquals(640, made.details.width)
        assertEquals(360, made.details.height)
        assertTrue(made.details.durationMs in 1_000..3_000, "about 2 s: ${made.details.durationMs}")
        val thumb = decoded(made.jpeg)
        assertEquals(thumb.width, thumb.height)
        assertTrue(thumb.width in 300..384)
    }

    @Test
    fun theGridsBitmapsAreWipedWhenTheVaultLocks() {
        val fs = MemoryFileSystem()
        val jpeg = AndroidThumbnails.imageFromBytes(encode(halves(800, 800, Color.RED, Color.BLUE))).jpeg!!
        val vault = AppVaults.create(fs)
        val item = vault.addItem(AppVaults.photo(), AppVaults.source(ByteArray(10)), jpeg)
        val cache = BitmapThumbnails.cache(vault)
        var seen: Bitmap? = null
        cache.use(item.id) { seen = it }
        assertTrue(seen!!.isMutable, "mutable, so its pixels can be erased")
        assertTrue(seen!!.getPixel(10, 10) != 0, "precondition: a picture")
        vault.lock()
        // P6.1 decision 1: erased at once, not recycled (a tile may still be drawing it).
        assertTrue(!seen!!.isRecycled)
        assertTrue(allTransparent(seen!!), "the lock erased the decoded pixels")
    }

    @Test
    fun aLeasedThumbnailOnScreenIsErasedTheMomentTheVaultLocks() {
        val fs = MemoryFileSystem()
        val jpeg = AndroidThumbnails.imageFromBytes(encode(halves(800, 800, Color.RED, Color.BLUE))).jpeg!!
        val vault = AppVaults.create(fs)
        val item = vault.addItem(AppVaults.photo(), AppVaults.source(ByteArray(10)), jpeg)
        val cache = BitmapThumbnails.cache(vault)
        val lease = cache.lease(item.id)!!
        val bitmap = lease.value
        assertTrue(bitmap.getPixel(10, 10).isReddish())
        vault.lock() // must not wait for the lease
        assertTrue(allTransparent(bitmap), "erased while the tile still holds it")
        assertTrue(!bitmap.isRecycled, "still safe to draw for the last frame")
        lease.close()
    }

    private fun allTransparent(b: Bitmap): Boolean {
        for (y in 0 until b.height step 7) for (x in 0 until b.width step 7) if (b.getPixel(x, y) != 0) return false
        return true
    }

    @Test
    fun missingThumbnailsAreMadeFromTheDecryptedItemsAndUnknownFilesAreSkipped() {
        val fs = MemoryFileSystem()
        val clip = File(dir, "clip.mp4").also { encodeVideo(it, 640, 360, seconds = 2) }.readBytes()
        val vault = AppVaults.create(fs)
        val photo = vault.addItem(AppVaults.photo(), AppVaults.source(encode(halves(1200, 900, Color.RED, Color.BLUE))), null)
        val video = vault.addItem(
            com.cairnlabs.core.engine.v2.NewItemV2(
                com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO, "video/mp4", createdAt = 0, addedAt = 0, width = 640, height = 360,
            ),
            AppVaults.source(clip),
            null,
        )
        val unknown = vault.addItem(AppVaults.photo(), AppVaults.source(ByteArray(5_000) { 9 }), null)

        assertEquals(2, MissingThumbnails.regenerate(vault))
        val byId = vault.manifest.items.associateBy { it.id }
        decoded(vault.readThumbnail(photo.id))
        decoded(vault.readThumbnail(video.id))
        kotlin.test.assertFalse(vault.hasThumbnailPicture(byId.getValue(unknown.id).id), "a file that does not decode keeps its placeholder")
        assertEquals(0, MissingThumbnails.regenerate(vault, maxPhotoBytes = 1), "nothing left that can be made")
        vault.close()
    }

    private fun encodeVideo(file: File, width: Int, height: Int, seconds: Int) = TestVideos.encode(file, width, height, seconds)
}

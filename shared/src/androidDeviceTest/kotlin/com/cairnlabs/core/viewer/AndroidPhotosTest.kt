package com.cairnlabs.core.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * P6.3 on a phone: full photos decoded from the vault with Android's own
 * decoders, fitted to the requested size with their rotation applied, and
 * erased the moment the vault locks. Every photo is drawn here.
 */
class AndroidPhotosTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "photos-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        dir.deleteRecursively()
        dir.mkdirs()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
        dir.deleteRecursively()
    }

    /** Red on the left half, blue on the right. */
    private fun halves(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = Color.RED })
        canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.BLUE })
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(format, 95, it) }.toByteArray()

    private fun add(bytes: ByteArray, mime: String): ItemV2 =
        vault.addItem(com.cairnlabs.core.engine.v2.NewItemV2(ItemV2.MEDIA_PHOTO, mime, 0, 1), AppVaults.source(bytes), null)

    private fun shown(photos: AndroidPhotos, item: ItemV2): Pair<PhotoResult.Shown<androidx.compose.ui.graphics.ImageBitmap>, Bitmap> {
        val result = photos.load(item)
        assertIs<PhotoResult.Shown<androidx.compose.ui.graphics.ImageBitmap>>(result)
        return result to result.lease.value.asAndroidBitmap()
    }

    private fun Int.isRed() = Color.red(this) > 180 && Color.blue(this) < 80
    private fun Int.isBlue() = Color.blue(this) > 180 && Color.red(this) < 80

    @Test
    fun aLargeJpegIsFittedToTheLongEdgeAndNeverEnlarged() {
        val photos = AndroidPhotos(vault, longEdge = 1000)
        val (big, bigBitmap) = shown(photos, add(encode(halves(3000, 2000), Bitmap.CompressFormat.JPEG), "image/jpeg"))
        assertEquals(1000, bigBitmap.width)
        assertTrue(bigBitmap.height in 666..667, "aspect kept: ${bigBitmap.height}")
        assertTrue(bigBitmap.getPixel(100, 300).isRed() && bigBitmap.getPixel(900, 300).isBlue())
        big.lease.close()
        val (small, smallBitmap) = shown(photos, add(encode(halves(400, 300), Bitmap.CompressFormat.PNG), "image/png"))
        assertEquals(400, smallBitmap.width, "a small photo stays its size")
        small.lease.close()
        photos.close()
    }

    @Test
    fun exifRotationIsApplied() {
        val file = File(dir, "rotated.jpg")
        file.writeBytes(encode(halves(1200, 600), Bitmap.CompressFormat.JPEG))
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val photos = AndroidPhotos(vault, longEdge = 4096)
        val (result, bitmap) = shown(photos, add(file.readBytes(), "image/jpeg"))
        assertEquals(600, bitmap.width)
        assertEquals(1200, bitmap.height)
        assertTrue(bitmap.getPixel(300, 50).isRed(), "rotated clockwise: red on top")
        assertTrue(bitmap.getPixel(300, 1150).isBlue())
        result.lease.close()
        photos.close()
    }

    @Test
    fun aWebpDecodesToo() {
        val photos = AndroidPhotos(vault, longEdge = 4096)
        val (result, bitmap) = shown(photos, add(encode(halves(800, 600), Bitmap.CompressFormat.WEBP_LOSSLESS), "image/webp"))
        assertEquals(800, bitmap.width)
        result.lease.close()
        photos.close()
    }

    @Test
    fun theDecodedPhotoIsErasedTheMomentTheVaultLocks() {
        val photos = AndroidPhotos(vault, longEdge = 2000)
        val (result, bitmap) = shown(photos, add(encode(halves(1600, 1200), Bitmap.CompressFormat.JPEG), "image/jpeg"))
        assertTrue(bitmap.isMutable, "mutable, so it can be erased")
        assertTrue(bitmap.getPixel(100, 100).isRed())
        vault.lock() // must not wait for the viewer's lease
        assertTrue(!bitmap.isRecycled, "not recycled: the screen may still draw its last frame")
        for (y in 0 until bitmap.height step 37) for (x in 0 until bitmap.width step 37) {
            assertEquals(0, bitmap.getPixel(x, y), "erased at $x,$y")
        }
        result.lease.close()
    }

    @Test
    fun somethingThatIsNotAPhotoFails() {
        val photos = AndroidPhotos(vault, longEdge = 1000)
        assertEquals(PhotoResult.Failed, photos.load(add(ByteArray(5_000) { 7 }, "image/jpeg")))
        photos.close()
    }

    @Test
    fun theLongEdgeIsTwiceTheScreenUpToTheCap() {
        assertEquals(2400, AndroidPhotos.longEdgeFor(1080, 1200))
        assertEquals(AndroidPhotos.MAX_EDGE, AndroidPhotos.longEdgeFor(1440, 3120))
    }
}

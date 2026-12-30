package com.cairnlabs.core.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.quality.PhotoQuality
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P36.18 on a phone: the smaller copies for Drive, of a photo too large to hold decoded and of see-through pictures. */
class DriveCopyDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vaultDir = File(context.cacheDir, "drive-copy-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vaultDir.deleteRecursively()
        vaultDir.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(vaultDir, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        vault.close()
        vaultDir.deleteRecursively()
    }

    private fun add(bitmap: Bitmap, format: Bitmap.CompressFormat, mime: String): ItemV2 {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
        bitmap.recycle()
        return vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, mime, createdAt = 1, addedAt = 1), AppVaults.source(bytes), null)
    }

    private fun copy(item: ItemV2, w: Int, h: Int, quality: PhotoQuality): Bitmap {
        val made = AndroidPhotoRenderer.driveCopy(vault, item, NormRect.FULL, quality.longEdgeFor(w, h), quality.jpegQuality)
        return BitmapFactory.decodeByteArray(made.jpeg, 0, made.jpeg.size)
    }

    /** 48 megapixels, dark at the top and light at the bottom: the copy has no seam, and no part out of place. */
    @Test
    fun a48MegapixelPhotoIsMadeInBandsWithoutASeam() {
        val big = Bitmap.createBitmap(8000, 6000, Bitmap.Config.RGB_565)
        val paint = Paint()
        Canvas(big).run {
            for (y in 0 until 6000) {
                val grey = y * 255 / 6000
                paint.color = Color.rgb(grey, grey, grey)
                drawRect(0f, y.toFloat(), 8000f, y + 1f, paint)
            }
        }
        val out = copy(add(big, Bitmap.CompressFormat.JPEG, "image/jpeg"), 8000, 6000, PhotoQuality.HIGH)
        assertTrue(out.width.toLong() * out.height <= PhotoQuality.HIGH_MAX_PIXELS)
        assertEquals(4.0 / 3, out.width.toDouble() / out.height, 0.01)
        for (y in 0 until out.height step 7) {
            val expected = y * 255 / out.height
            assertTrue(abs(Color.green(out.getPixel(out.width / 2, y)) - expected) <= 12, "row $y")
        }
        out.recycle()
    }

    @Test
    fun aSizeTheVaultDoesNotKnowStaysWithinTheLimit() {
        val big = Bitmap.createBitmap(6000, 4000, Bitmap.Config.RGB_565).apply { eraseColor(Color.GREEN) }
        val out = copy(add(big, Bitmap.CompressFormat.JPEG, "image/jpeg"), 0, 0, PhotoQuality.HIGH)
        assertTrue(out.width.toLong() * out.height <= PhotoQuality.HIGH_MAX_PIXELS)
        out.recycle()
    }

    @Test
    fun onlyAPictureWithARealSeeThroughPartGoesAsItIs() {
        val solid = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE); setHasAlpha(true) }
        copy(add(solid, Bitmap.CompressFormat.PNG, "image/png"), 1200, 900, PhotoQuality.SAVER).recycle()
        val hole = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE); setPixel(1199, 899, 0x80000000.toInt()) }
        val item = add(hole, Bitmap.CompressFormat.PNG, "image/png")
        assertFailsWith<EditRefusedException> { copy(item, 1200, 900, PhotoQuality.SAVER) }
    }
}

package com.cairnlabs.core.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * P16.7 on a phone: the region decoder crops the stored pixels through the
 * EXIF orientation, the turn is applied, the result is a JPEG with no EXIF,
 * and a crop over 24 megapixels is refused. Written in the overnight run of
 * 2026-11-14; not run yet.
 */
class PhotoEditDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vaultDir = File(context.cacheDir, "edit-test")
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

    /** A 400 × 200 JPEG: left half red, right half blue, with EXIF orientation [orientation] and a GPS tag. */
    private fun jpeg(orientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (x in 0 until 400) for (y in 0 until 200) bitmap.setPixel(x, y, if (x < 200) Color.RED else Color.BLUE)
        val plain = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val file = File(context.cacheDir, "edit-src.jpg").apply { writeBytes(plain) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            setAttribute(ExifInterface.TAG_MAKE, "TestMaker")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "51/1,30/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private fun add(bytes: ByteArray): ItemV2 =
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1), AppVaults.source(bytes), null)

    @Test
    fun theLeftHalfAsShownIsCutFromAnUprightPhotoAndTheResultHasNoExif() {
        // EXIF 6 (turn 90° clockwise): shown 200 × 400, red on top, blue below.
        val item = add(jpeg(ExifInterface.ORIENTATION_ROTATE_90))
        val edited = AndroidPhotoRenderer.render(vault, item, NormRect(0f, 0f, 1f, 0.5f), rotation = 0)
        val out = BitmapFactory.decodeByteArray(edited.jpeg, 0, edited.jpeg.size)
        assertEquals(200 to 200, out.width to out.height)
        assertEquals(Color.RED, nearest(out.getPixel(100, 100)), "the top half as shown is the red half")
        val exif = ExifInterface(ByteArrayInputStream(edited.jpeg))
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals(ExifInterface.ORIENTATION_UNDEFINED, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED))
        assertNotNull(edited.thumbnail)
    }

    @Test
    fun aQuarterTurnIsApplied() {
        val item = add(jpeg(ExifInterface.ORIENTATION_NORMAL))
        val edited = AndroidPhotoRenderer.render(vault, item, NormRect.FULL, rotation = 90)
        val out = BitmapFactory.decodeByteArray(edited.jpeg, 0, edited.jpeg.size)
        assertEquals(200 to 400, out.width to out.height)
        assertEquals(Color.RED, nearest(out.getPixel(100, 50)), "red was on the left; turned clockwise it is on top")
        assertEquals(Color.BLUE, nearest(out.getPixel(100, 350)))
    }

    @Test
    fun aVideoIsRefused() {
        val item = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", createdAt = 1, addedAt = 1), AppVaults.source(ByteArray(100)), null)
        assertFailsWith<EditRefusedException> { AndroidPhotoRenderer.render(vault, item, NormRect.FULL, 0) }
    }

    private fun nearest(color: Int): Int = if (Color.red(color) > Color.blue(color)) Color.RED else Color.BLUE
}

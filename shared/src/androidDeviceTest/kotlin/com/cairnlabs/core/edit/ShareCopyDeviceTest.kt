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
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.share.ShareOptions
import com.cairnlabs.core.share.ShareSize
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * P9.3 on a phone: a smaller shared copy is 2048 on its longest side, carries
 * no EXIF (no location, no camera make), and a crop is applied. Written in the
 * overnight run of 2026-11-14; not run yet.
 */
class ShareCopyDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vaultDir = File(context.cacheDir, "share-copy-test")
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

    private fun photo(): ItemV2 {
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val plain = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        bitmap.recycle()
        val file = File(context.cacheDir, "share-copy-src.jpg").apply { writeBytes(plain) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_MAKE, "TestMaker")
            // android.media.ExifInterface has no setLatLong; the raw tags, as in PhoneCameraDeviceTest.
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "51/1,30/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,7/1,1200/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            saveAttributes()
        }
        val bytes = file.readBytes().also { file.delete() }
        return vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1), AppVaults.source(bytes), null)
    }

    private fun share(item: ItemV2, options: ShareOptions): ByteArray {
        val out = ByteArrayOutputStream()
        AndroidPhotoRenderer.shareCopy(vault, item, options, ByteSink { b, off, len -> out.write(b, off, len) })
        return out.toByteArray()
    }

    @Test
    fun aSmallerCopyIs2048AcrossWithNoExif() {
        val bytes = share(photo(), ShareOptions(size = ShareSize.SMALLER))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals(2048 to 1536, bounds.outWidth to bounds.outHeight)
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))
    }

    @Test
    fun aCropAndTheSmallestSize() {
        val bytes = share(photo(), ShareOptions(size = ShareSize.SMALLEST, crop = NormRect(0f, 0f, 0.5f, 1f)))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        // The left half is 2000 × 3000; fitted to 1280 on its longest side.
        assertEquals(853 to 1280, bounds.outWidth to bounds.outHeight)
    }
}

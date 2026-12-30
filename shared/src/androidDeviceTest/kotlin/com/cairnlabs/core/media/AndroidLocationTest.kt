package com.cairnlabs.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.AndroidMediaImporter
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import org.junit.Assume.assumeTrue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P6.2b on a phone: files tagged with a location by Android's own writers
 * (`MediaMuxer.setLocation` for video, `ExifInterface` for photos) are
 * imported with the real importer, decrypted, and read back with Android's
 * own readers: no location, and the picture or video still decodes. Every
 * file is made here, in the test's cache dir.
 */
class AndroidLocationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "location-test")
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
        vault.close()
        dir.deleteRecursively()
    }

    private fun picture(): Bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply {
        Canvas(this).drawColor(Color.rgb(200, 40, 40))
    }

    private fun photo(name: String, format: Bitmap.CompressFormat): File {
        val file = File(dir, name)
        file.outputStream().use { picture().compress(format, 90, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "51/1,30/1,252/100")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,7/1,2856/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertTrue(ExifInterface(file.path).getLatLong(FloatArray(2)), "precondition: Android wrote a location")
        return file
    }

    /** Imports [file] as the photo picker would hand it over, and returns its entry and decrypted bytes. */
    private fun import(file: File): Pair<ItemV2, ByteArray> {
        assertEquals(ImportItemResult.ADDED, AndroidMediaImporter(context).importOne(vault, Uri.fromFile(file)))
        val item = vault.manifest.items.last()
        val out = ByteArrayOutputStream()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        return item to out.toByteArray()
    }

    private fun assertPhotoClean(file: File, mime: String) {
        val (item, bytes) = import(file)
        assertEquals(mime, item.mimeType)
        assertTrue(item.modifiedOnImport)
        assertEquals(file.length(), bytes.size.toLong(), "cleaned in place")
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        assertTrue(!exif.getLatLong(FloatArray(2)), "no location left")
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE), "no latitude left")
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0), "orientation kept")
        assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size), "still decodes")
    }

    @Test
    fun aJpegFromExifInterface() = assertPhotoClean(photo("tagged.jpg", Bitmap.CompressFormat.JPEG), "image/jpeg")

    @Test
    fun aPngFromExifInterface() {
        assumeTrue("ExifInterface writes PNG from API 30", Build.VERSION.SDK_INT >= 30)
        assertPhotoClean(photo("tagged.png", Bitmap.CompressFormat.PNG), "image/png")
    }

    @Test
    fun aWebpFromExifInterface() {
        assumeTrue("ExifInterface writes WebP from API 30", Build.VERSION.SDK_INT >= 30)
        assertPhotoClean(photo("tagged.webp", Bitmap.CompressFormat.WEBP_LOSSY), "image/webp")
    }

    @Test
    fun aVideoFromMediaMuxer() {
        val file = File(dir, "tagged.mp4")
        TestVideos.encode(file, 640, 360, seconds = 2, location = 51.5007f to -0.1246f)
        val before = MediaMetadataRetriever().apply { setDataSource(file.path) }
        assertNotNull(before.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION), "precondition: the muxer wrote a location")
        before.release()

        val (item, bytes) = import(file)
        assertEquals(ItemV2.MEDIA_VIDEO, item.mediaType)
        assertTrue(item.modifiedOnImport)
        assertEquals(file.length(), bytes.size.toLong(), "cleaned in place")
        val after = MediaMetadataRetriever().apply { setDataSource(BytesDataSource(bytes)) }
        try {
            assertNull(after.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION), "no location left")
            val length = after.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertTrue(length in 1_000..3_000, "still about 2 s: $length")
            assertNotNull(after.getFrameAtTime(1_000_000), "still decodes a frame")
        } finally {
            after.release()
        }
    }

    @Test
    fun aVideoWithoutLocationIsStoredByteForByte() {
        val file = File(dir, "plain.mp4")
        TestVideos.encode(file, 320, 240, seconds = 1)
        val (item, bytes) = import(file)
        assertTrue(!item.modifiedOnImport)
        assertTrue(file.readBytes().contentEquals(bytes))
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

package com.cairnlabs.core.share

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import org.junit.Assume.assumeTrue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P9.1 on a phone: the share FileProvider serves `share/` and nothing else, the
 * share intent carries read grants, a copy can be read through its URI until
 * the grants are revoked, and the HEIC path (`ImageDecoder` → JPEG) applies
 * the orientation and writes no EXIF.
 */
class ShareDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = JavaVaultFileSystem(context.filesDir, OsDirectorySync)
    private val vaultDir = File(context.cacheDir, "share-test")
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
        files.deleteRecursively("${VaultPaths.SHARE}/device-test")
    }

    @Test
    fun theProviderServesShareOnlyAndTheIntentGrantsReadOnly() {
        files.createDirectories("${VaultPaths.SHARE}/device-test")
        files.writeDurably("${VaultPaths.SHARE}/device-test/photo-1.jpg", byteArrayOf(1, 2, 3))
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, AndroidShareLauncher.authority(context), File(context.filesDir, "${VaultPaths.SHARE}/device-test/photo-1.jpg"),
        )
        assertTrue(uri.toString().startsWith(AndroidShareLauncher.folderUri(context).toString() + "/"))
        // The vault's own files cannot be named through it.
        assertFailsWith<IllegalArgumentException> {
            androidx.core.content.FileProvider.getUriForFile(context, AndroidShareLauncher.authority(context), File(context.filesDir, "vault/manifest"))
        }
        val one = AndroidShareLauncher.intentFor(listOf(uri), listOf("image/jpeg"))
        assertEquals(Intent.ACTION_SEND, one.action)
        assertEquals("image/jpeg", one.type)
        assertTrue(one.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, one.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION, "never write")
        assertEquals(uri, one.clipData!!.getItemAt(0).uri)
        val many = AndroidShareLauncher.intentFor(listOf(uri, uri), listOf("image/jpeg", "video/mp4"))
        assertEquals(Intent.ACTION_SEND_MULTIPLE, many.action)
        assertEquals("*/*", many.type)
        assertEquals(2, many.clipData!!.itemCount)
        // The app itself reads it back through the provider, as a receiving app would.
        val read = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertEquals(listOf<Byte>(1, 2, 3), read.toList())
    }

    @Test
    fun aHeicIsSharedAsAnUprightJpegWithoutExif() {
        assumeTrue("ImageDecoder needs Android 9", Build.VERSION.SDK_INT >= 28)
        // A 40 × 20 JPEG marked "rotate 90°", stored as if it were a HEIC: ImageDecoder reads either.
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val plain = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val tagged = File(context.cacheDir, "share-test-rotated.jpg")
        tagged.writeBytes(plain)
        ExifInterface(tagged.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_MAKE, "samsung")
            saveAttributes()
        }
        val bytes = tagged.readBytes().also { tagged.delete() }
        val item = vault.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/heic", createdAt = 1, addedAt = 1, width = 40, height = 20),
            AppVaults.source(bytes),
            null,
        )
        val out = ByteArrayOutputStream()
        AndroidReencode.toJpeg(vault, item, ByteSink { b, off, len -> out.write(b, off, len) })
        val jpeg = out.toByteArray()
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(20, decoded.width, "the orientation was applied")
        assertEquals(40, decoded.height)
        val exif = ExifInterface(ByteArrayInputStream(jpeg))
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE), "no camera details")
        assertTrue(!String(jpeg, Charsets.ISO_8859_1).contains("samsung"))
    }

    @Test
    fun aVeryLargePictureIsDecodedSmallerToFit() {
        assertEquals(1, AndroidReencode.sampleFor(4000, 3000))
        assertEquals(2, AndroidReencode.sampleFor(8160, 6120)) // 50 MP
        assertEquals(4, AndroidReencode.sampleFor(16320, 12240)) // 200 MP
    }
}

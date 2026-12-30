package com.cairnlabs.core.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P16.5 on a phone: files handed over as the system file picker hands them
 * (content URIs from [TestDocumentsProvider]) are added with the real
 * importer into a real vault on disk, and read back.
 */
class AndroidFileImporterDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val authority = "${context.packageName}.testdocs"
    private val docsDir = File(context.cacheDir, "file-import-test-docs")
    private val vaultRoot = File(context.filesDir, "file-import-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        TestDocumentsProvider.docs.clear()
        docsDir.deleteRecursively()
        docsDir.mkdirs()
        vaultRoot.deleteRecursively()
        vaultRoot.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(vaultRoot, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        vault.close()
        TestDocumentsProvider.docs.clear()
        docsDir.deleteRecursively()
        vaultRoot.deleteRecursively()
    }

    private fun serve(
        id: String,
        bytes: ByteArray,
        name: String?,
        mimeType: String?,
        lastModified: Long? = null,
        flags: Int = 0,
    ): Uri {
        val file = File(docsDir, id).apply { writeBytes(bytes) }
        TestDocumentsProvider.docs[id] = TestDocumentsProvider.Doc(file, name, mimeType, lastModified, flags)
        return DocumentsContract.buildDocumentUri(authority, id)
    }

    private fun pdf(pages: Int): ByteArray {
        val document = PdfDocument()
        repeat(pages) { n ->
            val page = document.startPage(PdfDocument.PageInfo.Builder(300, 400, n + 1).create())
            page.canvas.drawColor(Color.WHITE)
            document.finishPage(page)
        }
        return ByteArrayOutputStream().also { document.writeTo(it); document.close() }.toByteArray()
    }

    private fun taggedJpeg(): ByteArray {
        val file = File(docsDir, "tagged-source.jpg")
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.rgb(40, 120, 200)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "51/1,30/1,252/100")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "0/1,7/1,2856/100")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            saveAttributes()
        }
        assertTrue(ExifInterface(file.path).getLatLong(FloatArray(2)), "precondition: Android wrote a location")
        return file.readBytes().also { file.delete() }
    }

    private fun import(uri: Uri): ItemV2 {
        assertEquals(ImportItemResult.ADDED, AndroidFileImporter(context, now = { 1_800_000_000_000 }).importOne(vault, uri))
        return vault.manifest.items.last()
    }

    private fun content(item: ItemV2): ByteArray {
        val out = ByteArrayOutputStream()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> out.write(b, o, n) }) }
        return out.toByteArray()
    }

    @Test
    fun aPdfIsAddedWithItsNameAndPageCount() {
        val bytes = pdf(pages = 2)
        val item = import(serve("report", bytes, "Report 2026.pdf", "application/pdf", lastModified = 1_700_000_000_000))
        assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
        assertEquals("application/pdf", item.mimeType)
        assertEquals(2L, item.pageCount)
        assertEquals("Report 2026.pdf", item.originalName)
        assertEquals(ItemV2.SOURCE_IMPORT, item.source)
        assertEquals(1_700_000_000_000, item.createdAt)
        assertEquals(1_800_000_000_000, item.addedAt)
        assertEquals(0, vault.readThumbnail(item.id).size, "a placeholder thumbnail")
        assertContentEquals(bytes, content(item))
    }

    @Test
    fun aBrokenPdfIsStillAddedWithNoPageCount() {
        val bytes = "%PDF-1.7\nthis is not a PDF after all\n".encodeToByteArray()
        val item = import(serve("broken", bytes, "broken.pdf", "application/pdf"))
        assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
        assertEquals("application/pdf", item.mimeType)
        assertEquals(0L, item.pageCount)
        assertContentEquals(bytes, content(item))
    }

    @Test
    fun aJpegGoesToPhotosWithLocationRemoved() {
        val bytes = taggedJpeg()
        val item = import(serve("photo", bytes, "holiday.jpg", "image/jpeg"))
        assertEquals(ItemV2.MEDIA_PHOTO, item.mediaType)
        assertEquals("image/jpeg", item.mimeType)
        assertTrue(item.modifiedOnImport)
        assertFalse(ExifInterface(ByteArrayInputStream(content(item))).getLatLong(FloatArray(2)), "no location left")
    }

    @Test
    fun anEmptyNamelessFileIsAddedAsFile() {
        val item = import(serve("empty", ByteArray(0), name = null, mimeType = null))
        assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
        assertEquals("File", item.originalName)
        assertEquals("application/octet-stream", item.mimeType)
        assertEquals(0L, item.plaintextSize)
        assertEquals(0L, item.createdAt, "no last-modified time")
        assertEquals(0, content(item).size)
    }

    @Test
    fun noPlaintextIsWritten() {
        val text = ByteArray(300_000) { ('a' + it % 26).code.toByte() }
        val uris = listOf(
            serve("notes", text, "notes.txt", "text/plain"),
            serve("report", pdf(pages = 3), "report.pdf", "application/pdf"),
        )
        val before = filesUnder(context.filesDir) + filesUnder(context.cacheDir)
        uris.forEach(::import)
        val vaultDir = File(vaultRoot, "vault").canonicalPath + File.separator
        val new = (filesUnder(context.filesDir) + filesUnder(context.cacheDir)) - before
        assertTrue(new.isNotEmpty(), "precondition: the vault wrote its containers")
        assertEquals(emptyList(), new.filterNot { it.startsWith(vaultDir) }, "no new file outside vault/")
    }

    @Test
    fun originalsAreDeletedOnlyWhereTheProviderAllows() {
        val deletable = serve("a", "one".encodeToByteArray(), "a.txt", "text/plain", flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE)
        val kept = serve("b", "two".encodeToByteArray(), "b.txt", "text/plain")
        val result = AndroidOriginals(context).delete(listOf(deletable, kept))
        assertEquals(OriginalsResult(deleted = 1, notDeleted = listOf("b.txt")), result)
        assertFalse(File(docsDir, "a").exists())
        assertTrue(File(docsDir, "b").exists())
    }

    private fun filesUnder(dir: File): Set<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.canonicalPath }.toSet()
}

package com.cairnlabs.core.files

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * P16.5 on a phone: a PDF item is decrypted into anonymous memory (a memfd)
 * and drawn by Android's PdfRenderer; nothing is written to a file, and the
 * vault's lock closes it.
 */
class AndroidPdfDocumentDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vaultRoot = File(context.filesDir, "pdf-reader-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        assumeTrue("memfd_create needs API 30", Build.VERSION.SDK_INT >= 30)
        VaultCrypto.initialize()
        vaultRoot.deleteRecursively()
        vaultRoot.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(vaultRoot, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        if (::vault.isInitialized) vault.close()
        vaultRoot.deleteRecursively()
    }

    private fun add(bytes: ByteArray): ItemV2 = vault.addItem(
        NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 0, addedAt = 1_800_000_000_000, originalName = "a.pdf"),
        AppVaults.source(bytes),
        thumbnail = null,
    )

    /** Page 1 portrait 300 × 400, page 2 landscape 400 × 300. */
    private fun twoPagePdf(): ByteArray {
        val document = PdfDocument()
        for ((n, size) in listOf(300 to 400, 400 to 300).withIndex()) {
            val page = document.startPage(PdfDocument.PageInfo.Builder(size.first, size.second, n + 1).create())
            page.canvas.drawColor(Color.rgb(200, 40, 40))
            document.finishPage(page)
        }
        return ByteArrayOutputStream().also { document.writeTo(it); document.close() }.toByteArray()
    }

    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { "missing test resource $name" }.use { it.readBytes() }

    private fun open(item: ItemV2): PdfOpen = AndroidPdfDocument.open(vault, item)

    @Test
    fun aPdfOpensWithItsPagesAndNoFileIsWritten() {
        val item = add(twoPagePdf())
        val dirs = listOf(context.filesDir, context.cacheDir, context.noBackupFilesDir)
        val before = dirs.flatMap(::filesUnder).toSet()

        val opened = assertIs<PdfOpen.Opened>(open(item))
        opened.doc.use { doc ->
            assertEquals(2, doc.pageCount)
            assertEquals(0.75f, doc.pageAspect(0), 0.01f)
            assertEquals(4f / 3f, doc.pageAspect(1), 0.01f)
            val first = doc.render(0, 400)
            assertEquals(400, first.width)
            assertEquals(533, first.height)
            assertEquals(Color.rgb(200, 40, 40), first.asAndroidBitmap().getPixel(200, 266), "the page is drawn")
            assertEquals(2, memfds(), "the memfd and the renderer's copy, and no file")
            val second = doc.render(1, 400)
            assertEquals(400, second.width)
            assertEquals(300, second.height)
            assertEquals(emptyList(), dirs.flatMap(::filesUnder).toSet().minus(before).toList(), "no new file")
        }
        assertEquals(emptyList(), dirs.flatMap(::filesUnder).toSet().minus(before).toList(), "no new file after close")
        assertEquals(0, memfds(), "both descriptors closed")
    }

    @Test
    fun anExtremelyTallPageIsRenderedWithinTheBudget() {
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(200, 8000, 1).create())
        page.canvas.drawColor(Color.rgb(200, 40, 40))
        document.finishPage(page)
        val bytes = ByteArrayOutputStream().also { document.writeTo(it); document.close() }.toByteArray()

        val opened = assertIs<PdfOpen.Opened>(open(add(bytes)))
        opened.doc.use { doc ->
            val bitmap = doc.render(0, 1080)
            assertTrue(bitmap.width.toLong() * bitmap.height <= 16_000_000, "${bitmap.width} x ${bitmap.height}")
            assertTrue(bitmap.height <= 8192, "height ${bitmap.height}")
            assertTrue(bitmap.width < 1080, "narrower than asked")
            assertEquals(0.025f, bitmap.width.toFloat() / bitmap.height, 0.001f, "the page's shape is kept")
            assertEquals(Color.rgb(200, 40, 40), bitmap.asAndroidBitmap().getPixel(bitmap.width / 2, bitmap.height / 2))
        }
    }

    @Test
    fun aPasswordPdfCannotBeRead() {
        val bytes = resource("password.pdf")
        // Precondition: the fixture really is one PdfRenderer refuses for its password.
        val file = File(context.cacheDir, "password-precondition.pdf").apply { writeBytes(bytes) }
        try {
            assertFailsWith<SecurityException> {
                PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).close()
            }
        } finally {
            file.delete()
        }
        assertEquals(PdfOpen.CannotRead, open(add(bytes)))
        assertEquals(0, memfds())
    }

    @Test
    fun garbageCannotBeRead() {
        assertEquals(PdfOpen.CannotRead, open(add("%PDF-1.7\nthis is not a PDF after all\n".encodeToByteArray())))
        assertEquals(PdfOpen.CannotRead, open(add(ByteArray(0))))
        assertEquals(0, memfds())
    }

    @Test
    fun lockingClosesIt() {
        val opened = assertIs<PdfOpen.Opened>(open(add(twoPagePdf())))
        opened.doc.render(0, 100)
        vault.lock()
        assertEquals(0, memfds(), "the lock closed the memory")
        assertFailsWith<IllegalStateException> { opened.doc.render(0, 100) }
        assertFailsWith<IllegalStateException> { opened.doc.pageAspect(0) }
        opened.doc.close() // still safe after the lock closed it
    }

    @Test
    fun aHugePdfIsTooLarge() {
        val item = add(twoPagePdf())
        val huge = ItemV2(item.id, item.thumbId, item.mediaType, item.mimeType, AndroidPdfDocument.MAX_PDF_BYTES + 1, item.createdAt, item.addedAt)
        // Locked, so any attempt to open or decrypt the item would throw.
        vault.lock()
        assertEquals(PdfOpen.TooLarge, open(huge))
    }

    @Test
    fun theCapIs100MiB() {
        assertEquals(100L * 1024 * 1024, AndroidPdfDocument.MAX_PDF_BYTES)
    }

    /** Open descriptors of this process that are the reader's memfd ("v"). */
    private fun memfds(): Int = File("/proc/self/fd").listFiles().orEmpty()
        .mapNotNull { runCatching { Os.readlink(it.path) }.getOrNull() }
        .count { it.startsWith("/memfd:v ") || it == "/memfd:v" }

    private fun filesUnder(dir: File): Set<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.canonicalPath }.toSet()
}

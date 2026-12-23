package com.cairnlabs.core.files

import androidx.compose.ui.graphics.ImageBitmap
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.5: what a tap, a long-press and a rename do on the Files tab. The screens' words are in VaultAppTest. */
class FilesTabModelTest {

    private lateinit var vault: UnlockedVaultV2
    private val now = 1_794_657_600_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun addFile(mime: String, name: String, bytes: ByteArray = AppVaults.content(100)): ItemV2 {
        val made = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = now, addedAt = now, originalName = name),
            AppVaults.source(bytes),
            null,
        )
        return vault.manifest.items.single { it.id == made.id }
    }

    private class FakePdf(override val pageCount: Int, private val aspects: List<Float> = List(pageCount) { 0.7f }) : PdfDocumentModel {
        var closed = false
        override fun pageAspect(index: Int): Float = aspects[index]
        override fun render(index: Int, widthPx: Int): ImageBitmap = error("not drawn in these tests")
        override fun close() {
            closed = true
        }
    }

    private val queued = ArrayList<() -> Unit>()

    private fun tab(
        hold: Boolean = false,
        readText: ((ItemV2) -> TextContent)? = null,
        pdf: (ItemV2) -> PdfOpen,
    ): FilesTabModel {
        val library = FilesLibrary(vault, { now })
        val import = ImportModel(vault, { _, _ -> ImportItemResult.ADDED }, { it() }, { it() }, holdIdle = { ({}) }, onAdded = library::refresh)
        val worker: (() -> Unit) -> Unit = { if (hold) queued += it else it() }
        return if (readText == null) {
            FilesTabModel(vault, library, import, pdf, { _, _ -> }, worker, { it() })
        } else {
            FilesTabModel(vault, library, import, pdf, { _, _ -> }, worker, { it() }, readText)
        }
    }

    private fun runQueued() {
        while (queued.isNotEmpty()) queued.removeAt(0)()
    }

    @Test
    fun aPdfThatOpensGoesToTheReaderWithItsPageShapesAndClosesWithIt() {
        val item = addFile("application/pdf", "a.pdf")
        val doc = FakePdf(2, listOf(0.5f, 2f))
        val tab = tab { PdfOpen.Opened(doc) }
        tab.open(item)
        val reader = assertIs<OpenFile.Pdf>(tab.reader)
        assertEquals(item.id, reader.item.id)
        assertContentEquals(floatArrayOf(0.5f, 2f), reader.aspects)
        assertEquals(2, reader.pages.pageCount)
        assertFalse(doc.closed)
        tab.closeReader()
        assertNull(tab.reader)
        assertTrue(doc.closed, "the memory file goes when the reader closes")
    }

    @Test
    fun aPdfTheVaultCannotReadIsOfferedElsewhereAndSaysWhy() {
        val item = addFile("application/pdf", "a.pdf")
        for (result in listOf(PdfOpen.TooLarge, PdfOpen.Unsupported, PdfOpen.CannotRead)) {
            val tab = tab { result }
            tab.open(item)
            assertNull(tab.reader, "$result")
            assertEquals(item.id, tab.elsewhere?.item?.id, "$result")
            assertEquals(result, tab.elsewhere?.reason, "$result")
        }
    }

    @Test
    fun aPdfWithNoPagesIsOfferedElsewhereAndClosed() {
        val item = addFile("application/pdf", "a.pdf")
        val doc = FakePdf(0)
        val tab = tab { PdfOpen.Opened(doc) }
        tab.open(item)
        assertNull(tab.reader)
        assertEquals(PdfOpen.CannotRead, tab.elsewhere?.reason)
        assertTrue(doc.closed)
    }

    @Test
    fun aLockWhileOpeningSaysNothingAndLeavesNothingOpen() {
        val item = addFile("application/pdf", "a.pdf")
        val tab = tab {
            vault.lock()
            throw VaultLockedException()
        }
        tab.open(item)
        assertNull(tab.reader)
        assertNull(tab.elsewhere)
        assertNull(tab.problem, "the lock ends the screen; there is nothing to say")
        assertNull(tab.opening)
    }

    @Test
    fun aFileThatCannotBeReadSaysSo() {
        val item = addFile("text/plain", "a.txt")
        val tab = tab(readText = { throw IllegalStateException("damaged") }) { PdfOpen.Unsupported }
        tab.open(item)
        assertNull(tab.reader)
        assertEquals(FileProblem.NOT_OPENED, tab.problem)
        tab.dismissProblem()
        assertNull(tab.problem)
    }

    @Test
    fun anErrorWhileOpeningStillEndsTheOpening() {
        val item = addFile("text/plain", "a.txt")
        val tab = tab(readText = { throw OutOfMemoryError("too big") }) { PdfOpen.Unsupported }
        tab.open(item)
        assertNull(tab.opening, "the row's spinner stops")
        assertEquals(FileProblem.NOT_OPENED, tab.problem)
    }

    @Test
    fun oneOpenAtATime() {
        val text = addFile("text/plain", "a.txt")
        val pdf = addFile("application/pdf", "a.pdf")
        var pdfAsked = 0
        val tab = tab(hold = true) {
            pdfAsked++
            PdfOpen.Unsupported
        }
        tab.open(text)
        assertEquals(text.id, tab.opening?.id)
        tab.open(pdf)
        runQueued()
        assertEquals(0, pdfAsked, "a second tap while one opens is ignored")
        assertIs<OpenFile.Text>(tab.reader)
        assertNull(tab.opening)
    }

    @Test
    fun aPdfThatOpensAfterTheTabIsGoneIsClosed() {
        val item = addFile("application/pdf", "a.pdf")
        val doc = FakePdf(1)
        val tab = tab(hold = true) { PdfOpen.Opened(doc) }
        tab.open(item)
        tab.dispose()
        runQueued()
        assertNull(tab.reader)
        assertTrue(doc.closed)
    }

    @Test
    fun disposeClosesTheOpenPdf() {
        val item = addFile("application/pdf", "a.pdf")
        val doc = FakePdf(1)
        val tab = tab { PdfOpen.Opened(doc) }
        tab.open(item)
        tab.dispose()
        assertTrue(doc.closed)
    }

    @Test
    fun renameChangesTheNameInTheListAndInTheOpenReader() {
        val item = addFile("text/plain", "old.txt", "x".encodeToByteArray())
        val tab = tab { PdfOpen.Unsupported }
        tab.open(item)
        tab.rename(item, "  new.txt ")
        assertEquals("new.txt", vault.manifest.items.single().originalName)
        assertEquals("new.txt", tab.library.rows.single().name)
        assertEquals("new.txt", assertNotNull(tab.reader).item.originalName)
    }

    @Test
    fun aBlankNameIsNotSaved() {
        val item = addFile("text/plain", "old.txt")
        val tab = tab { PdfOpen.Unsupported }
        tab.rename(item, "   ")
        assertEquals("old.txt", vault.manifest.items.single().originalName)
    }

    @Test
    fun longPressSelectsAndTapsToggle() {
        val a = addFile("text/plain", "a.txt")
        val b = addFile("text/plain", "b.txt")
        val tab = tab { PdfOpen.Unsupported }
        assertFalse(tab.selecting)
        tab.toggle(a.id)
        assertTrue(tab.selecting)
        tab.toggle(b.id)
        assertEquals(setOf(a.id, b.id), tab.selectedItems.map { it.id }.toSet())
        tab.toggle(a.id)
        assertEquals(listOf(b.id), tab.selectedItems.map { it.id })
        tab.clearSelection()
        assertFalse(tab.selecting)
        tab.selectAll()
        assertEquals(2, tab.selectedItems.size)
    }

    @Test
    fun aDeletedFileLeavesTheSelectionAndTheReader() {
        val a = addFile("text/plain", "a.txt", "x".encodeToByteArray())
        val tab = tab { PdfOpen.Unsupported }
        tab.open(a)
        tab.toggle(a.id)
        vault.deleteForGood(a.id)
        tab.refresh()
        assertFalse(tab.selecting)
        assertNull(tab.reader)
    }

    @Test
    fun aFileMovedToRecentlyDeletedLeavesTheSelectionAndTheReader() {
        val a = addFile("text/plain", "a.txt", "x".encodeToByteArray())
        val tab = tab { PdfOpen.Unsupported }
        tab.open(a)
        tab.toggle(a.id)
        vault.moveToRecentlyDeleted(listOf(a.id), 1_800_000_000_000L)
        tab.refresh()
        assertFalse(tab.selecting)
        assertNull(tab.reader)
        assertEquals(0, tab.library.total)
    }

    // ---- Favourites and notes (P16.3) ----------------------------------------------

    @Test
    fun tabStarsSelection() {
        val a = addFile("application/pdf", "a.pdf")
        val b = addFile("application/pdf", "b.pdf")
        val tab = tab { PdfOpen.CannotRead }
        tab.toggle(a.id); tab.toggle(b.id)
        tab.setFavourite(tab.selection, true)
        assertTrue(listOf(a, b).all { f -> vault.manifest.items.single { it.id == f.id }.favourite })
        assertTrue(tab.selection.isEmpty())
        assertEquals(setOf(a.id, b.id), tab.library.rows.filter { it.item.favourite }.map { it.item.id }.toSet())
    }

    @Test
    fun tabSetsNote() {
        val a = addFile("application/pdf", "a.pdf")
        val tab = tab { PdfOpen.CannotRead }
        tab.setNote(a, " receipt ")
        assertEquals("receipt", vault.manifest.items.single { it.id == a.id }.caption)
        assertEquals("receipt", tab.library.rows.single().item.caption)
    }

    @Test
    fun aFailedChangeIsSaid() {
        val a = addFile("application/pdf", "a.pdf")
        val tab = tab { PdfOpen.CannotRead }
        vault.deleteForGood(a.id)
        tab.setNote(a, "x")
        assertEquals(FileProblem.NOT_CHANGED, tab.problem)
    }
}

package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** P16.5: the Files list, its chips and its row lines. */
class FilesLibraryTest {

    private lateinit var vault: UnlockedVaultV2

    // 14 Nov 2026, 12:00 UTC.
    private val now = 1_794_657_600_000L
    private val day = 86_400_000L

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(
        type: Long, mime: String, name: String = "", addedAt: Long = now, source: Long = 0, pages: Long = 0, size: Int = 100,
    ) = vault.addItem(
        NewItemV2(type, mime, createdAt = addedAt, addedAt = addedAt, originalName = name, source = source, pageCount = pages),
        AppVaults.source(AppVaults.content(size)),
        null,
    )

    private fun library() = FilesLibrary(vault, { now })

    @Test
    fun onlyFilesAreListed() {
        add(ItemV2.MEDIA_PHOTO, "image/jpeg")
        add(ItemV2.MEDIA_AUDIO, "audio/mp4")
        add(ItemV2.MEDIA_NOTE, "application/octet-stream")
        val pdf = add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        assertEquals(listOf(pdf.id), library().rows.map { it.item.id })
    }

    @Test
    fun newestFirst() {
        val old = add(ItemV2.MEDIA_FILE, "application/pdf", "old.pdf", addedAt = now - 3 * day)
        val new = add(ItemV2.MEDIA_FILE, "application/pdf", "new.pdf", addedAt = now)
        val mid = add(ItemV2.MEDIA_FILE, "application/pdf", "mid.pdf", addedAt = now - day)
        assertEquals(listOf(new.id, mid.id, old.id), library().rows.map { it.item.id })
        assertEquals(listOf("new.pdf", "mid.pdf", "old.pdf"), library().rows.map { it.name })
    }

    @Test
    fun chipsFilter() {
        val scan = add(ItemV2.MEDIA_FILE, "application/pdf", "scan.pdf", source = ItemV2.SOURCE_SCANNER, pages = 2)
        val pdf = add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        val text = add(ItemV2.MEDIA_FILE, "text/plain", "a.txt")
        val docx = add(ItemV2.MEDIA_FILE, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "a.docx")
        val lib = library()
        assertEquals(FilesChip.ALL, lib.chip)
        assertEquals(setOf(scan.id, pdf.id, text.id, docx.id), lib.rows.map { it.item.id }.toSet())
        lib.select(FilesChip.SCANS)
        assertEquals(listOf(scan.id), lib.rows.map { it.item.id })
        lib.select(FilesChip.PDFS)
        assertEquals(listOf(pdf.id), lib.rows.map { it.item.id })
        lib.select(FilesChip.OTHER)
        assertEquals(setOf(text.id, docx.id), lib.rows.map { it.item.id }.toSet())
    }

    @Test
    fun refreshPicksUpNewFilesAndKeepsTheChip() {
        val lib = library()
        lib.select(FilesChip.PDFS)
        add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        lib.refresh()
        assertEquals(1, lib.rows.size)
        assertEquals(FilesChip.PDFS, lib.chip)
    }

    private fun item(mime: String, pages: Long = 0, size: Int = 100, addedAt: Long = now - 2 * day, source: Long = 0): ItemV2 {
        val made = add(ItemV2.MEDIA_FILE, mime, "n", addedAt = addedAt, source = source, pages = pages, size = size)
        return vault.manifest.items.single { it.id == made.id }
    }

    private fun line(i: ItemV2) = rowLine(i, fileKindOf(i), now)

    @Test
    fun rowLines() {
        assertEquals("PDF · 3 pages · 12 Nov", line(item("application/pdf", pages = 3)))
        assertEquals("PDF · 1 page · 12 Nov", line(item("application/pdf", pages = 1)))
        assertEquals("PDF · 12 Nov", line(item("application/pdf")))
        assertEquals("Doc scan · 2 pages · 12 Nov", line(item("application/pdf", pages = 2, source = ItemV2.SOURCE_SCANNER)))
        assertEquals("Text · 4 KB · 12 Nov", line(item("text/plain", size = 4096)))
        assertEquals("Opens in another app · 12 Nov", line(item("application/msword")))
    }

    @Test
    fun datesAreTodayYesterdayThenDayAndMonthWithTheYearWhenNotThisYear() {
        assertEquals("PDF · Today", line(item("application/pdf", addedAt = now - 3_600_000)))
        assertEquals("PDF · Yesterday", line(item("application/pdf", addedAt = now - day)))
        assertEquals("PDF · 12 Nov 2025", line(item("application/pdf", addedAt = now - 367 * day)))
    }

    @Test
    fun theTotalCountsEveryFileWhateverTheChip() {
        add(ItemV2.MEDIA_PHOTO, "image/jpeg")
        add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        add(ItemV2.MEDIA_FILE, "text/plain", "a.txt")
        val lib = library()
        lib.select(FilesChip.SCANS)
        assertEquals(0, lib.rows.size)
        assertEquals(2, lib.total)
    }

    @Test
    fun detailsSayWhatTheIndexKnows() {
        // 12 Nov 2026, 09:05 UTC.
        val at = now - 2 * day - (2 * 60 + 55) * 60_000L
        val pdf = item("application/pdf", pages = 3, size = 2_621_440, addedAt = at, source = ItemV2.SOURCE_IMPORT)
        assertEquals(
            listOf("Name" to "n", "Kind" to "PDF", "Size" to "2.5 MB", "Pages" to "3", "Added" to "12 Nov, 09:05", "From" to "Added from this phone"),
            fileDetails(pdf, fileKindOf(pdf), now),
        )
        val docx = item("application/vnd.openxmlformats-officedocument.wordprocessingml.document", size = 10, addedAt = at, source = ItemV2.SOURCE_SHARE_IN)
        assertEquals(
            listOf("Name" to "n", "Kind" to "DOCX file", "Size" to "10 B", "Added" to "12 Nov, 09:05", "From" to "Shared from another app"),
            fileDetails(docx, fileKindOf(docx), now),
        )
        val unknown = item("application/x-thing", size = 10, addedAt = at)
        assertEquals("File", fileDetails(unknown, fileKindOf(unknown), now).toMap()["Kind"])
        assertEquals(null, fileDetails(unknown, fileKindOf(unknown), now).toMap()["From"], "not recorded: not said")
        // In the phone's time zone: two hours ahead of UTC.
        assertEquals("12 Nov, 11:05", fileDetails(unknown, fileKindOf(unknown), now) { 7_200_000 }.toMap()["Added"])
    }

    @Test
    fun sizes() {
        assertEquals("0 B", fileSize(0))
        assertEquals("999 B", fileSize(999))
        assertEquals("1 KB", fileSize(1024))
        assertEquals("1.5 KB", fileSize(1536))
        assertEquals("12 KB", fileSize(12 * 1024 + 300))
        assertEquals("2.5 MB", fileSize(2_621_440))
        assertEquals("1.2 GB", fileSize(1_288_490_189))
    }

    // ---- Favourites, notes and search (P16.3) ---------------------------------------

    @Test
    fun favouritesChipCombinesWithKind() {
        val pdf = add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        val text = add(ItemV2.MEDIA_FILE, "text/plain", "a.txt")
        add(ItemV2.MEDIA_FILE, "application/pdf", "b.pdf")
        vault.setFavourite(listOf(pdf.id, text.id), true)
        val lib = library()
        lib.setFavouritesOnly(true)
        assertEquals(setOf(pdf.id, text.id), lib.rows.map { it.item.id }.toSet())
        lib.select(FilesChip.PDFS)
        assertEquals(listOf(pdf.id), lib.rows.map { it.item.id })
        assertEquals(3, lib.total)
    }

    @Test
    fun searchByFileName() {
        val taxPdf = add(ItemV2.MEDIA_FILE, "application/pdf", "Tax-2024.pdf")
        add(ItemV2.MEDIA_FILE, "application/pdf", "lease.pdf")
        add(ItemV2.MEDIA_FILE, "text/plain", "todo.txt")
        val lib = library()
        lib.setSearch(ItemSearch.terms("tax"))
        assertEquals(listOf(taxPdf.id), lib.rows.map { it.item.id })
        assertEquals(3, lib.total)
    }

    @Test
    fun searchByNote() {
        add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        val other = add(ItemV2.MEDIA_FILE, "application/pdf", "b.pdf")
        vault.setCaption(other.id, "for the accountant")
        val lib = library()
        lib.setSearch(ItemSearch.terms("accountant"))
        assertEquals(listOf(other.id), lib.rows.map { it.item.id })
    }

    @Test
    fun blankSearchIsNoSearch() {
        add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        val lib = library()
        lib.setSearch(ItemSearch.terms("   "))
        assertEquals(1, lib.rows.size)
    }

    @Test
    fun detailsShowNoteFirst() {
        val made = add(ItemV2.MEDIA_FILE, "application/pdf", "a.pdf")
        vault.setCaption(made.id, "x")
        val item = vault.manifest.items.single { it.id == made.id }
        assertEquals("Note" to "x", fileDetails(item, FileKind.PDF, now).first())
        assertEquals("Name", fileDetails(made, FileKind.PDF, now).first().first, "no note, no row")
    }
}

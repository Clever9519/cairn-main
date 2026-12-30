package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.pro.ProGate
import com.cairnlabs.core.pro.ProStatus
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34.4: reading our own PDFs, combine and split on saved scans, and the sheets' model (plan §3.10, spec S9, S10). */
class ScanPdfToolsTest {

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        store = MemoryFileSystem().also { vault = AppVaults.create(it) }
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    // ---- Helpers -----------------------------------------------------------------------

    private class Collect : ByteSink {
        private val out = ArrayList<Byte>()
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            for (i in offset until offset + length) out += bytes[i]
        }
        fun bytes() = out.toByteArray()
    }

    /** A JPEG-looking picture whose width ([tag]) says which page it is, with [extra] bytes of body. */
    private fun jpeg(tag: Int, extra: Int = 5) = ScanPdfImage(
        ScanPdfImage.Kind.JPEG_RGB, 100 + tag, 200,
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(extra) { ((it * 13 + tag) % 251).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte()),
    )

    private fun gray1(tag: Int) = ScanPdfImage(ScanPdfImage.Kind.GRAY1_FLATE, 300 + tag, 4, byteArrayOf(0x78, 1, tag.toByte(), 9))

    /** An 8-bit grey PNG as [ScanPng] lays it out (the CRCs are not checked), with its rows in two IDAT chunks. */
    private fun png(tag: Int): Pair<ScanPdfImage, ByteArray> {
        val width = 500 + tag
        val rowsA = byteArrayOf(0x78, 0x9C.toByte(), tag.toByte())
        val rowsB = byteArrayOf(4, 5, 6, 7)
        fun be(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        fun chunk(type: String, body: ByteArray) = be(body.size) + type.encodeToByteArray() + body + ByteArray(4)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", be(width) + be(3) + byteArrayOf(8, 0, 0, 0, 0)) + chunk("IDAT", rowsA) + chunk("IDAT", rowsB) +
            chunk("IEND", ByteArray(0))
        return ScanPdfImage(ScanPdfImage.Kind.GRAY8_PNG, width, 3, png) to (rowsA + rowsB)
    }

    private fun pdf(images: List<ScanPdfImage>, watermark: String? = null): ByteArray {
        val sink = Collect()
        ScanPdfWriter(sink, images.size, watermark).apply {
            begin()
            images.forEachIndexed { i, image -> addPage(image, 595 + i, 842) }
            finish()
        }
        return sink.bytes()
    }

    /** The bytes of [image] as the PDF stores them: the whole JPEG, or a PNG's rows. */
    private fun stored(image: ScanPdfImage): ByteArray = when (image.kind) {
        ScanPdfImage.Kind.GRAY8_PNG -> {
            val rows = ScanPngRows.find(image.data)!!
            rows.offsets.indices.fold(ByteArray(0)) { all, i -> all + image.data.copyOfRange(rows.offsets[i], rows.offsets[i] + rows.lengths[i]) }
        }
        else -> image.data.copyOfRange(image.offset, image.offset + image.length)
    }

    private fun imageOf(bytes: ScanPdfBytes, page: ScanPdfPage): ByteArray = Collect().also { bytes.copyTo(it, page.imageAt, page.imageLength) }.bytes()

    /** A scan saved as the scanner saves one (`source` 5, `page_count`), from [bytes]. */
    private fun saveScan(bytes: ByteArray, pages: Int, name: String, now: Long = 1_000L): ItemV2 {
        val sink = WipingByteSink()
        sink.write(bytes, 0, bytes.size)
        return ScanSaver.save(vault, sink, pages, name, now).also { sink.wipe() }
    }

    private fun scanOf(vararg tags: Int, name: String = "Scan ${tags.first()}.pdf", watermark: String? = null, now: Long = 1_000L): ItemV2 =
        saveScan(pdf(tags.map { jpeg(it) }, watermark), tags.size, name, now)

    private fun contentOf(item: ItemV2): ByteArray = Collect().also { vault.readItem(item.id, it) }.bytes()

    /** The picture widths of [item]'s pages, which say which page each one was. */
    private fun tagsOf(item: ItemV2): List<Int> {
        val doc = assertNotNull(ScanPdfReader.read(ScanPdfArrayBytes(contentOf(item))))
        return doc.pages.map { it.width - 100 }
    }

    /** What an older scan (Android's `PdfDocument`, before P32.1) starts like. */
    private val oldPdf = ("%PDF-1.4\n%âãÏÓ\n1 0 obj\n<</Type /Catalog /Pages 2 0 R>>\nendobj\n2 0 obj\n" +
        "<</Type /Pages /Kids [3 0 R] /Count 1>>\nendobj\ntrailer\n<</Root 1 0 R>>\n%%EOF\n").map { it.code.toByte() }.toByteArray()

    // ---- The reader --------------------------------------------------------------------

    @Test
    fun theReaderFindsEveryKindOfPageTheWriterMakes() {
        val (grey, rows) = png(3)
        val images = listOf(jpeg(1), gray1(2), grey)
        val bytes = ScanPdfArrayBytes(pdf(images))
        val doc = assertNotNull(ScanPdfReader.read(bytes))
        assertEquals(listOf(ScanPdfImage.Kind.JPEG_RGB, ScanPdfImage.Kind.GRAY1_FLATE, ScanPdfImage.Kind.GRAY8_PNG), doc.pages.map { it.kind })
        assertEquals(images.map { it.width }, doc.pages.map { it.width })
        assertEquals(images.map { it.height }, doc.pages.map { it.height })
        assertEquals(listOf(595, 596, 597), doc.pages.map { it.widthPt })
        assertEquals(listOf(842, 842, 842), doc.pages.map { it.heightPt })
        assertContentEquals(stored(images[0]), imageOf(bytes, doc.pages[0]))
        assertContentEquals(stored(images[1]), imageOf(bytes, doc.pages[1]))
        assertContentEquals(rows, imageOf(bytes, doc.pages[2]), "a PNG page's rows, as the PDF holds them")
        assertTrue(doc.pages.none { it.marked })
        assertEquals(3, ScanPdfReader.pageCount(bytes))
    }

    @Test
    fun aWatermarkedPdfIsReadAndItsPagesAreMarked() {
        val doc = assertNotNull(ScanPdfReader.read(ScanPdfArrayBytes(pdf(listOf(jpeg(1), png(2).first), watermark = "Copy for KYC only"))))
        assertEquals(2, doc.pages.size)
        assertTrue(doc.pages.all { it.marked })
        assertTrue(doc.pages.all { it.drawingLength > "q 595 0 0 842 0 0 cm /Im0 Do Q".length })
    }

    @Test
    fun copyingEveryPageGivesTheSameFileByteForByte() {
        for (watermark in listOf(null, "Copy for KYC only")) {
            val original = pdf(listOf(jpeg(1), gray1(2), png(3).first, jpeg(4)), watermark)
            val bytes = ScanPdfArrayBytes(original)
            val doc = assertNotNull(ScanPdfReader.read(bytes))
            val copy = Collect()
            ScanPdfTools.write(listOf(ScanPdfTools.Part(bytes, doc, doc.pages.indices.toList())), copy)
            assertContentEquals(original, copy.bytes(), "watermark $watermark")
        }
    }

    @Test
    fun anythingButOurOwnPdfIsRefused() {
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(oldPdf)), "a scan from before P32.1")
        assertNull(ScanPdfReader.pageCount(ScanPdfArrayBytes(oldPdf)))
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(ByteArray(0))))
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes("not a pdf".encodeToByteArray())))
        val good = pdf(listOf(jpeg(1), jpeg(2)))
        assertNotNull(ScanPdfReader.read(ScanPdfArrayBytes(good)))
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(good + byteArrayOf(10))), "bytes after %%EOF")
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(good.copyOf(good.size - 1))), "cut short")
        // One cross-reference entry pointing one byte off.
        val text = good.map { (it.toInt() and 0xFF).toChar() }.joinToString("")
        val entry = text.indexOf(" 00000 n \n") - 1
        val moved = good.copyOf().also { it[entry] = (it[entry] + 1).toByte() }
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(moved)), "a wrong cross-reference")
        // A page list that does not count up in threes.
        val kids = text.replace("[3 0 R 6 0 R]", "[3 0 R 7 0 R]").map { it.code.toByte() }.toByteArray()
        assertNull(ScanPdfReader.pageCount(ScanPdfArrayBytes(kids)))
        // An extra drawing command added to a page (with its length and the cross-references put right, it is still not ours).
        val drawn = text.replace("<< /Length 30 >>\nstream\nq 595 0 0 842 0 0 cm /Im0 Do Q", "<< /Length 30 >>\nstream\nq 595 0 0 842 0 0 cm /Im1 Do Q")
        assertNull(ScanPdfReader.read(ScanPdfArrayBytes(drawn.map { it.code.toByte() }.toByteArray())))
    }

    @Test
    fun aScanInTheVaultIsReadAChunkAtATimeAcrossChunkEdges() {
        // Pictures larger than a sealed chunk, so objects and pictures straddle chunk edges.
        val images = listOf(jpeg(1, extra = 70_000), jpeg(2, extra = 150_000), png(3).first)
        val bytes = pdf(images)
        assertTrue(bytes.size > 3 * ContainerV2.CHUNK_SIZE)
        val item = saveScan(bytes, 3, "Big.pdf")
        ScanPdfItemBytes(vault.openItem(item.id)).use { read ->
            assertEquals(bytes.size.toLong(), read.size)
            val doc = assertNotNull(ScanPdfReader.read(read))
            assertContentEquals(stored(images[1]), imageOf(read, doc.pages[1]))
            val copy = Collect()
            ScanPdfTools.write(listOf(ScanPdfTools.Part(read, doc, doc.pages.indices.toList())), copy)
            assertContentEquals(bytes, copy.bytes())
        }
    }

    // ---- Combine -----------------------------------------------------------------------

    @Test
    fun combineMakesOnePdfWithThisOnesPagesThenTheOthersAndMovesBothToRecentlyDeleted() {
        val folder = vault.createAlbum("Bills", 1L, forFiles = true)
        val first = scanOf(1, 2, name = "Gas bill.pdf")
        vault.addToAlbum(folder.id, listOf(first.id))
        val second = scanOf(7, 8, 9, watermark = "Copy")
        val result = ScanPdfTools.combine(vault, first, second, now = 5_000L)
        assertEquals(ScanPdfTools.Outcome.DONE, result.outcome)
        val made = result.made.single()
        assertEquals(listOf(1, 2, 7, 8, 9), tagsOf(made))
        assertEquals("Gas bill.pdf", made.originalName)
        assertEquals(ItemV2.SOURCE_SCANNER, made.source)
        assertEquals(5L, made.pageCount)
        assertEquals("application/pdf", made.mimeType)
        assertEquals(listOf(folder.id), made.albumIds, "in this scan's folder")
        assertEquals(listOf(made.id), vault.items.map { it.id })
        assertEquals(setOf(first.id, second.id), vault.recentlyDeleted.map { it.id }.toSet())
        assertTrue(vault.recentlyDeleted.all { it.deletedAt == 5_000L })
        // The other's watermarked pages keep their watermark; this one's stay without.
        val doc = assertNotNull(ScanPdfReader.read(ScanPdfArrayBytes(contentOf(made))))
        assertEquals(listOf(false, false, true, true, true), doc.pages.map { it.marked })
        // Restorable: both come back from Recently deleted as they were.
        vault.restore(listOf(first.id, second.id))
        assertEquals(listOf(1, 2), tagsOf(vault.items.first { it.id == first.id }))
    }

    @Test
    fun combineCopiesThePicturesByteForByte() {
        val (grey, rows) = png(4)
        val first = saveScan(pdf(listOf(jpeg(1, extra = 90_000), gray1(2))), 2, "A.pdf")
        val second = saveScan(pdf(listOf(grey)), 1, "B.pdf")
        val made = ScanPdfTools.combine(vault, first, second, 2L).made.single()
        val bytes = ScanPdfArrayBytes(contentOf(made))
        val doc = assertNotNull(ScanPdfReader.read(bytes))
        assertContentEquals(stored(jpeg(1, extra = 90_000)), imageOf(bytes, doc.pages[0]))
        assertContentEquals(stored(gray1(2)), imageOf(bytes, doc.pages[1]))
        assertContentEquals(rows, imageOf(bytes, doc.pages[2]))
    }

    @Test
    fun combineRefusesAPdfOurWriterDidNotMakeAndChangesNothing() {
        val ours = scanOf(1)
        val old = saveScan(oldPdf, 1, "Old scan.pdf")
        assertEquals(ScanPdfTools.Outcome.NOT_OURS, ScanPdfTools.combine(vault, ours, old, 2L).outcome)
        assertEquals(ScanPdfTools.Outcome.NOT_OURS, ScanPdfTools.combine(vault, old, ours, 2L).outcome)
        assertNull(ScanPdfTools.pageCount(vault, old))
        assertEquals(1, ScanPdfTools.pageCount(vault, ours))
        assertEquals(setOf(ours.id, old.id), vault.items.map { it.id }.toSet())
        assertTrue(vault.recentlyDeleted.isEmpty())
    }

    @Test
    fun onlyTheScannersPdfsCanBeUsed() {
        val ours = scanOf(1)
        val bytes = pdf(listOf(jpeg(2)))
        // The same bytes imported as a file are not a scan.
        val imported = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = 1, originalName = "In.pdf", pageCount = 1),
            AppVaults.source(bytes),
            null,
        )
        assertFalse(ScanPdfTools.isScan(imported))
        assertTrue(ScanPdfTools.isScan(ours))
        assertEquals(ScanPdfTools.Outcome.FAILED, ScanPdfTools.combine(vault, ours, imported, 2L).outcome)
        assertEquals(ScanPdfTools.Outcome.FAILED, ScanPdfTools.combine(vault, ours, ours, 2L).outcome, "not with itself")
        assertEquals(2, vault.items.size)
    }

    @Test
    fun combineRefusesMoreThan120PagesTogether() {
        val big = scanOf(*IntArray(100) { it })
        val thirty = scanOf(*IntArray(30) { it })
        val twenty = scanOf(*IntArray(20) { it })
        assertEquals(ScanPdfTools.Outcome.TOO_MANY, ScanPdfTools.combine(vault, big, thirty, 2L).outcome)
        assertEquals(3, vault.items.size)
        val result = ScanPdfTools.combine(vault, big, twenty, 2L)
        assertEquals(ScanPdfTools.Outcome.DONE, result.outcome, "exactly 120 is allowed")
        assertEquals(120L, result.made.single().pageCount)
    }

    @Test
    fun aLockBeforeTheNewPdfIsStoredWritesNothing() {
        val first = scanOf(1)
        val second = scanOf(2)
        val disk = vault
        val result = ScanPdfTools.combine(vault, first, second, 2L) { disk.close(); true }
        assertEquals(ScanPdfTools.Outcome.STOPPED, result.outcome)
        assertTrue(vault.isLocked)
        // Unlocked again: the two scans are as they were, nothing new.
        vault = reopen()
        assertEquals(setOf(first.id, second.id), vault.items.map { it.id }.toSet())
        assertTrue(vault.recentlyDeleted.isEmpty())
    }

    private var store: MemoryFileSystem? = null

    private fun reopen(): UnlockedVaultV2 = AppVaults.open(store!!)

    @Test
    fun aStopAfterTheNewPdfIsStoredUndoesItAndLeavesTheOriginals() {
        val first = scanOf(1)
        val second = scanOf(2)
        var asks = 0
        // Asked once before storing (no), then before the move to Recently deleted (yes).
        val result = ScanPdfTools.combine(vault, first, second, 2L) { ++asks >= 2 }
        assertEquals(ScanPdfTools.Outcome.STOPPED, result.outcome)
        assertEquals(setOf(first.id, second.id), vault.items.map { it.id }.toSet())
        assertTrue(vault.recentlyDeleted.isEmpty())
        assertEquals(2, vault.manifest.items.size, "the new PDF is gone for good")
    }

    // ---- Split -------------------------------------------------------------------------

    @Test
    fun splitMakesTwoPdfsInOrderAndMovesTheOriginalToRecentlyDeleted() {
        val folder = vault.createAlbum("Forms", 1L, forFiles = true)
        val original = scanOf(1, 2, 3, 4, 5, name = "Lease.pdf")
        vault.addToAlbum(folder.id, listOf(original.id))
        val result = ScanPdfTools.split(vault, original, setOf(3, 1), now = 9_000L)
        assertEquals(ScanPdfTools.Outcome.DONE, result.outcome)
        val (kept, moved) = result.made
        assertEquals(listOf(1, 3, 5), tagsOf(kept))
        assertEquals(listOf(2, 4), tagsOf(moved), "the moved pages keep their order")
        assertEquals("Lease.pdf", kept.originalName)
        assertEquals("Lease (2).pdf", moved.originalName)
        assertEquals(3L, kept.pageCount)
        assertEquals(2L, moved.pageCount)
        assertTrue(result.made.all { it.source == ItemV2.SOURCE_SCANNER && it.albumIds == listOf(folder.id) })
        assertEquals(setOf(kept.id, moved.id), vault.items.map { it.id }.toSet())
        assertEquals(listOf(original.id), vault.recentlyDeleted.map { it.id })
    }

    @Test
    fun splitNeedsOnePageToStayAndOneToMove() {
        val original = scanOf(1, 2, 3)
        for (bad in listOf(emptySet(), setOf(0, 1, 2), setOf(3), setOf(-1))) {
            assertEquals(ScanPdfTools.Outcome.FAILED, ScanPdfTools.split(vault, original, bad, 2L).outcome, "$bad")
        }
        assertEquals(listOf(original.id), vault.items.map { it.id })
        assertTrue(vault.recentlyDeleted.isEmpty())
        val result = ScanPdfTools.split(vault, original, setOf(1, 2), 2L)
        assertEquals(listOf(listOf(1), listOf(2, 3)), result.made.map(::tagsOf), "the second half")
    }

    @Test
    fun splitRefusesAnOlderScan() {
        val old = saveScan(oldPdf, 2, "Old.pdf")
        assertEquals(ScanPdfTools.Outcome.NOT_OURS, ScanPdfTools.split(vault, old, setOf(1), 2L).outcome)
        assertEquals(listOf(old.id), vault.items.map { it.id })
    }

    @Test
    fun aStopBetweenTheTwoNewPdfsKeepsNeither() {
        val original = scanOf(1, 2, 3, 4)
        var asks = 0
        val result = ScanPdfTools.split(vault, original, setOf(3), 2L) { ++asks >= 2 }
        assertEquals(ScanPdfTools.Outcome.STOPPED, result.outcome)
        assertEquals(listOf(original.id), vault.items.map { it.id })
        assertEquals(1, vault.manifest.items.size)
    }

    // ---- What the new PDFs keep, all or nothing (P34.5 fix round) ------------------------

    private fun noteLinking(vararg ids: ObjectId): ItemV2 = vault.addItem(
        NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", 1, 1, title = "t", preview = "p", noteKind = 1, linkedIds = ids.toList()),
        AppVaults.source(ByteArray(10) { 1 }),
        null,
    )

    private fun fresh(item: ItemV2): ItemV2 = vault.manifest.items.first { it.id == item.id }

    /** No container on disk that the index does not name: nothing was left half done. */
    private fun assertNoOrphans() {
        assertEquals(vault.manifest.items.map { "${it.id.toHex()}.blob" }.sorted(), store!!.list("vault/files").sorted(), "files/")
        assertEquals(vault.manifest.items.map { "${it.thumbId.toHex()}.thumb" }.sorted(), store!!.list("vault/thumbs").sorted(), "thumbs/")
    }

    @Test
    fun splitGivesBothPdfsTheNoteStarTimerAndFoldersAndTheFirstItsLinksReferrersAndCover() {
        val folder = vault.createAlbum("Forms", 1L, forFiles = true)
        val tax = vault.createAlbum("Tax", 1L, forFiles = true)
        val original = scanOf(1, 2, 3, name = "Lease.pdf")
        val target = noteLinking()
        vault.addToAlbum(folder.id, listOf(original.id))
        vault.addToAlbum(tax.id, listOf(original.id))
        vault.setAlbumCover(folder.id, original.id)
        vault.setCaption(original.id, "Signed copy")
        vault.setFavourite(original.id, true)
        vault.setDeleteAfter(listOf(original.id), 50_000L)
        vault.setLinks(original.id, listOf(target.id))
        val referrer = noteLinking(original.id)

        val result = ScanPdfTools.split(vault, original, setOf(2), now = 9_000L)
        assertEquals(ScanPdfTools.Outcome.DONE, result.outcome)
        val (kept, moved) = result.made
        for (made in result.made) {
            assertEquals("Signed copy", made.caption)
            assertTrue(made.favourite)
            assertEquals(50_000L, made.deleteAfter, "the auto-delete timer is kept")
            assertEquals(listOf(folder.id, tax.id), made.albumIds)
        }
        assertEquals(listOf(target.id), kept.linkedIds, "its attachments go to the first")
        assertTrue(moved.linkedIds.isEmpty())
        assertEquals(listOf(kept.id), fresh(referrer).linkedIds, "what attached it now attaches the first")
        assertEquals(kept.id, vault.manifest.albums.first { it.id == folder.id }.coverItemId, "the folder cover follows")
        assertEquals(0L, fresh(original).deleteAfter, "the original's own timer ends with its hand delete")
        assertNoOrphans()
    }

    @Test
    fun combineKeepsBothNotesTheEarliestTimerEitherStarBothFoldersAndEveryLink() {
        val gas = vault.createAlbum("Gas", 1L, forFiles = true)
        val paid = vault.createAlbum("Paid", 1L, forFiles = true)
        val first = scanOf(1, name = "A.pdf")
        val second = scanOf(2, name = "B.pdf")
        val target = noteLinking()
        vault.addToAlbum(gas.id, listOf(first.id))
        vault.addToAlbum(paid.id, listOf(second.id))
        vault.setAlbumCover(paid.id, second.id)
        vault.setCaption(first.id, "Gas bill")
        vault.setCaption(second.id, "Paid in full")
        vault.setFavourite(second.id, true)
        vault.setDeleteAfter(listOf(first.id), 80_000L)
        vault.setDeleteAfter(listOf(second.id), 60_000L)
        vault.setLinks(first.id, listOf(target.id))
        val toFirst = noteLinking(first.id)
        val toSecond = noteLinking(second.id)
        val toBoth = noteLinking(first.id, target.id, second.id)

        val made = ScanPdfTools.combine(vault, first, second, now = 5_000L).made.single()
        assertEquals("Gas bill\n\nPaid in full", made.caption)
        assertEquals(60_000L, made.deleteAfter, "the earlier of the two timers")
        assertTrue(made.favourite, "starred if either was")
        assertEquals(listOf(gas.id, paid.id), made.albumIds)
        assertEquals(listOf(target.id), made.linkedIds)
        assertEquals(listOf(made.id), fresh(toFirst).linkedIds)
        assertEquals(listOf(made.id), fresh(toSecond).linkedIds)
        assertEquals(listOf(made.id, target.id), fresh(toBoth).linkedIds, "once, in the first one's place")
        assertEquals(made.id, vault.manifest.albums.first { it.id == paid.id }.coverItemId, "a cover showing either follows")
        assertNoOrphans()
    }

    @Test
    fun combineKeepsOneNoteWhenOnlyOneHasOneOrBothAreTheSameAndNeverDropsATimer() {
        for ((captions, expected) in listOf(("Paid" to "Paid") to "Paid", ("" to "Paid") to "Paid", ("Gas " to "  ") to "Gas ")) {
            val first = scanOf(1)
            val second = scanOf(2)
            vault.setCaption(first.id, captions.first)
            vault.setCaption(second.id, captions.second)
            vault.setDeleteAfter(listOf(second.id), 70_000L)
            val made = ScanPdfTools.combine(vault, first, second, now = 5_000L).made.single()
            assertEquals(expected, made.caption, "$captions")
            assertEquals(70_000L, made.deleteAfter, "a timer on either one is kept")
            assertFalse(made.favourite)
        }
    }

    @Test
    fun aLockAfterTheNewPdfsAreWrittenButBeforeTheCommitKeepsNothing() {
        val original = scanOf(1, 2, 3)
        val open = vault
        var asks = 0
        // Asked before each new PDF is sealed, then once more just before the commit: the vault locks there.
        val result = ScanPdfTools.split(vault, original, setOf(2), 2L) { if (++asks == 3) open.close(); false }
        assertEquals(3, asks)
        assertEquals(ScanPdfTools.Outcome.STOPPED, result.outcome)
        assertTrue(result.made.isEmpty())
        vault = reopen()
        assertEquals(listOf(original.id), vault.items.map { it.id }, "the original is where it was")
        assertTrue(vault.recentlyDeleted.isEmpty())
        assertEquals(1, vault.manifest.items.size, "no new PDF after the unlock")
        assertNoOrphans()
    }

    @Test
    fun aFolderGoneBeforeTheCommitFailsAndKeepsNothing() {
        val folder = vault.createAlbum("Bills", 1L, forFiles = true)
        val first = scanOf(1)
        val second = scanOf(2)
        vault.addToAlbum(folder.id, listOf(first.id))
        var asks = 0
        val result = ScanPdfTools.combine(vault, first, second, 2L) { if (++asks == 2) vault.deleteAlbum(folder.id); false }
        assertEquals(ScanPdfTools.Outcome.FAILED, result.outcome)
        assertTrue(result.made.isEmpty(), "nothing was made, so nothing to announce")
        assertEquals(setOf(first.id, second.id), vault.items.map { it.id }.toSet())
        assertTrue(vault.recentlyDeleted.isEmpty())
        assertEquals(2, vault.manifest.items.size)
        assertNoOrphans()
    }

    @Test
    fun theMovedPagesNameAddsTwo() {
        assertEquals("Scan 12 Dec (2).pdf", ScanPdfTools.movedName("Scan 12 Dec.pdf"))
        assertEquals("Notes (2).pdf", ScanPdfTools.movedName("Notes"))
        assertEquals("Scan (2).pdf", ScanPdfTools.movedName(".PDF"))
    }

    // ---- The sheets' model -------------------------------------------------------------

    private val ioQueue = ArrayDeque<() -> Unit>()
    private val changed = mutableListOf<List<ItemV2>>()

    private fun model(allowance: ItemAllowance? = null) = ScanToolsModel(
        vault,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { 10 * 86_400_000L },
        allowance = allowance,
        onChanged = { changed += it },
    )

    private fun runWork() {
        while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
    }

    @Test
    fun theCombineSheetListsTheOtherScansNewestFirstWithTheirState() {
        val here = scanOf(1, 2, name = "Here.pdf", now = 1L)
        val older = scanOf(3, name = "Older.pdf", now = 2L)
        val old = saveScan(oldPdf, 1, "Old.pdf", now = 3L)
        val tooMany = scanOf(*IntArray(119) { it }, name = "Long.pdf", now = 4L)
        val newest = scanOf(5, 6, 7, name = "Scan 12 Dec.pdf", now = 5L)
        val tools = model()
        assertTrue(tools.offersCombine(here))
        tools.openCombine(here)
        assertEquals(here, tools.checking)
        runWork()
        val sheet = assertNotNull(tools.combine)
        assertEquals(2, sheet.pages)
        assertEquals(listOf(newest.id, tooMany.id, old.id, older.id), sheet.rows.map { it.item.id })
        assertEquals(listOf("Scan 12 Dec", "Long", "Old", "Older"), sheet.rows.map { it.name })
        assertEquals(
            listOf(ScanToolsModel.RowState.READY, ScanToolsModel.RowState.TOO_MANY, ScanToolsModel.RowState.TOO_OLD, ScanToolsModel.RowState.READY),
            sheet.rows.map { it.state },
        )
        assertEquals("3 pages · 1 Jan", sheet.rows[0].detail)
        assertEquals("Too many pages together (most is 120)", sheet.rows[1].detail)
        assertEquals("Made by an older version · can't be combined", sheet.rows[2].detail)

        tools.combineWith(sheet.rows[1])
        assertNull(tools.working, "a row that is off does nothing")
        tools.combineWith(sheet.rows[0])
        assertEquals("Combining…", tools.working)
        runWork()
        assertNull(tools.working)
        assertNull(tools.combine)
        assertEquals("“Scan 12 Dec” added at the end", tools.notice)
        assertEquals(listOf(1, 2, 5, 6, 7), tagsOf(changed.single().single()))
    }

    @Test
    fun anOlderScanSaysSoInsteadOfOpeningASheet() {
        val old = saveScan(oldPdf, 3, "Old.pdf")
        val tools = model()
        tools.openCombine(old)
        runWork()
        assertNull(tools.combine)
        assertEquals(ScanToolsModel.TOO_OLD, tools.notice)
        tools.dismissNotice()
        tools.openSplit(old)
        runWork()
        assertNull(tools.split)
        assertEquals("This scan was made by an older version of Cairn and can't be changed.", tools.notice)
    }

    @Test
    fun theSplitSheetPicksPagesAndSaysWhatItWillDo() {
        val original = scanOf(1, 2, 3, 4, 5, name = "Scan 12 Dec.pdf")
        val tools = model()
        assertFalse(tools.offersSplit(scanOf(9)), "one page has nothing to move")
        assertTrue(tools.offersSplit(original))
        tools.openSplit(original)
        runWork()
        assertEquals(5, tools.split?.pages)
        assertEquals("Pick pages to move", tools.moveLabel)
        assertFalse(tools.canMove)
        tools.secondHalf()
        assertEquals(setOf(3, 4), tools.picked, "the middle page stays")
        assertEquals("Move 2 pages", tools.moveLabel)
        tools.clearPicked()
        (0 until 5).forEach(tools::toggle)
        assertEquals("Leave at least one page", tools.moveLabel)
        assertFalse(tools.canMove)
        tools.toggle(0)
        tools.toggle(2)
        tools.toggle(3)
        tools.toggle(4)
        assertEquals("Move 1 page", tools.moveLabel)
        assertTrue(tools.canMove)
        tools.move()
        assertEquals("Moving the pages…", tools.working)
        runWork()
        assertNull(tools.split)
        assertEquals("1 page moved to “Scan 12 Dec (2)”", tools.notice)
        assertEquals(listOf(listOf(1, 3, 4, 5), listOf(2)), changed.single().map(::tagsOf))
    }

    @Test
    fun splitAsksTheFreeLimitForOneMoreFile() {
        val original = scanOf(1, 2)
        // 20 files is the free limit; the scan is one of them.
        repeat(19) { scanOf(100 + it) }
        val allowance = ItemAllowance(ProGate { ProStatus.Free }) { if (vault.isLocked) emptyList() else vault.items }
        val tools = model(allowance)
        tools.openSplit(original)
        runWork()
        tools.toggle(1)
        tools.move()
        assertNull(tools.working, "refused before any work")
        assertEquals(LimitKind.FILES, allowance.refused)
        assertNotNull(tools.split, "the sheet stays for the limit's own sheet")
        assertEquals(20, vault.items.size)
    }

    @Test
    fun endingClosesEverythingAndWorkUnderWayKeepsNothing() {
        val original = scanOf(1, 2, 3)
        val tools = model()
        tools.openSplit(original)
        runWork()
        tools.toggle(2)
        tools.move()
        tools.end()
        assertNull(tools.split)
        assertNull(tools.working)
        runWork()
        assertNull(tools.notice)
        assertTrue(changed.isEmpty())
        assertEquals(listOf(original.id), vault.items.map { it.id })
        assertEquals(1, vault.manifest.items.size)
        tools.openCombine(original)
        assertNull(tools.checking, "nothing opens once ended")
    }
}

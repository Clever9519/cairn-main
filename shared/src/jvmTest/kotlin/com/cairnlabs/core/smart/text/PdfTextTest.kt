package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.smartFile
import com.cairnlabs.core.ui.VaultTab
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** PDF text (Owner 2026-12-25): the text layer, pages read as pictures, the shard's limits, search and Show text. */
class PdfTextTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun reset() {
        ItemSearch.pictureWords = null
    }

    // ---- Making PDFs ------------------------------------------------------------------------------------------------

    /** Writes `n 0 obj` objects in the order given, a cross-reference-free file (as readers recover them) and a trailer. */
    private class Pdf {
        private val objects = ArrayList<Pair<Int, ByteArray>>()

        fun obj(n: Int, body: String) = apply { objects += n to body.toByteArray(Charsets.ISO_8859_1) }

        fun stream(n: Int, content: ByteArray, flate: Boolean = false, extra: String = "") = apply {
            val data = if (flate) deflate(content) else content
            val head = "<< /Length ${data.size}${if (flate) " /Filter /FlateDecode" else ""} $extra>>\nstream\n".toByteArray(Charsets.ISO_8859_1)
            objects += n to (head + data + "\nendstream".toByteArray(Charsets.ISO_8859_1))
        }

        fun bytes(root: Int = 1): ByteArray = ByteArrayOutputStream().apply {
            write("%PDF-1.7\n%\u00e2\u00e3\n".toByteArray(Charsets.ISO_8859_1))
            for ((n, body) in objects) {
                write("$n 0 obj\n".toByteArray(Charsets.ISO_8859_1))
                write(body)
                write("\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            }
            write("trailer\n<< /Root $root 0 R >>\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()
    }

    private fun latin(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** A catalogue, one /Pages node over [pages] page objects (numbers 10, 11, …), each drawing its content (100000, 100001, …). */
    private fun simple(vararg pages: String, flate: Boolean = false): ByteArray {
        val pdf = Pdf()
        val kids = pages.indices.joinToString(" ") { "${10 + it} 0 R" }
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [$kids] /Count ${pages.size} /Resources << /Font << /F1 3 0 R >> >> >>")
        pdf.obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        pages.forEachIndexed { i, content ->
            pdf.obj(10 + i, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents ${100_000 + i} 0 R >>")
            pdf.stream(100_000 + i, latin(content), flate)
        }
        return pdf.bytes()
    }

    private fun text(pdf: ByteArray, maxPages: Int = PdfLines.MAX_PAGES): List<List<String>> {
        val layer = PdfText.read(pdf, maxPages = maxPages)
        return try { layer.pages.map { p -> p.map { it.decodeToString() } } } finally { layer.wipe() }
    }

    // ---- The text layer ---------------------------------------------------------------------------------------------

    @Test
    fun aPlainPdfGivesEachPagesLinesInOrder() {
        val pdf = simple(
            "BT /F1 12 Tf 72 700 Td (Invoice 2316) Tj 0 -14 Td (Total: 500) Tj ET",
            "BT /F1 12 Tf 72 700 Td [(Thank)-300(you)] TJ ET BT /F1 12 Tf 1 0 0 1 72 680 Tm (Second line) Tj ET",
        )
        assertTrue(PdfText.isPdf(pdf))
        assertEquals(listOf(listOf("Invoice 2316", "Total: 500"), listOf("Thank you", "Second line")), text(pdf))
        assertEquals(2, PdfText.read(pdf).pageCount)
    }

    @Test
    fun flateStreamsAreInflated() {
        val pdf = simple("BT /F1 10 Tf 50 50 Td (Boarding pass) Tj ET", flate = true)
        assertEquals(listOf(listOf("Boarding pass")), text(pdf))
    }

    @Test
    fun wordsPlacedOneByOneOnALineJoinWithSpaces() {
        // Each word moved right by its own Td on the same line, as many PDF makers do.
        val pdf = simple("BT /F1 10 Tf 72 700 Td (Gate) Tj 40 0 Td (14) Tj 30 0 Td (Seat) Tj 0 -20 Td (Next) Tj ET")
        assertEquals(listOf(listOf("Gate 14 Seat", "Next")), text(pdf))
    }

    @Test
    fun pagesFollowTheTreeNotTheObjectNumbers() {
        val pdf = Pdf()
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [11 0 R 5 0 R] /Count 3 >>")
        pdf.obj(5, "<< /Type /Pages /Kids [10 0 R] /Count 1 >>")
        pdf.obj(10, "<< /Type /Page /Contents 20 0 R >>")
        pdf.obj(11, "<< /Type /Page /Contents [21 0 R 22 0 R] >>")
        pdf.stream(20, latin("BT 1 0 0 1 10 10 Tm (last) Tj ET"))
        pdf.stream(21, latin("BT 1 0 0 1 10 10 Tm (first) Tj ET"))
        pdf.stream(22, latin("BT 1 0 0 1 10 30 Tm (also first) Tj ET"))
        assertEquals(listOf(listOf("first", "also first"), listOf("last")), text(pdf.bytes()))
    }

    @Test
    fun aToUnicodeMapReadsTwoByteFonts() {
        // Identity-H glyph numbers, as Chrome and Word write: 0x0001 to 0x0003 are H, i and !.
        val cmap = """
            /CIDInit /ProcSet findresource begin 12 dict begin begincmap
            1 begincodespacerange <0000> <FFFF> endcodespacerange
            2 beginbfchar <0001> <0048> <0003> <0021> endbfchar
            1 beginbfrange <0002> <0002> <0069> endbfrange
            endcmap end end
        """.trimIndent()
        val pdf = Pdf()
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [10 0 R] /Count 1 >>")
        pdf.obj(10, "<< /Type /Page /Resources << /Font << /F2 3 0 R >> >> /Contents 20 0 R >>")
        pdf.obj(3, "<< /Type /Font /Subtype /Type0 /BaseFont /X /Encoding /Identity-H /ToUnicode 4 0 R /DescendantFonts [5 0 R] >>")
        pdf.obj(5, "<< /Type /Font /Subtype /CIDFontType2 /DW 600 >>")
        pdf.stream(4, latin(cmap), flate = true)
        pdf.stream(20, latin("BT /F2 12 Tf 72 700 Td <000100020003> Tj ET"))
        assertEquals(listOf(listOf("Hi!")), text(pdf.bytes()))
    }

    @Test
    fun pagesInsideAnObjectStreamAreFound() {
        // PDF 1.5: the catalogue and page objects compressed together, the content stream written plainly.
        val objs = listOf(
            1 to "<< /Type /Catalog /Pages 2 0 R >>",
            2 to "<< /Type /Pages /Kids [10 0 R] /Count 1 /Resources << /Font << /F1 3 0 R >> >> >>",
            10 to "<< /Type /Page /Parent 2 0 R /Contents 20 0 R >>",
        )
        var offset = 0
        val header = StringBuilder()
        val body = StringBuilder()
        for ((n, o) in objs) {
            header.append("$n $offset ")
            body.append(o).append('\n')
            offset += o.length + 1
        }
        val first = header.length
        val pdf = Pdf()
            .stream(7, latin(header.toString() + body), flate = true, extra = "/Type /ObjStm /N ${objs.size} /First $first ")
            .obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
            .stream(20, latin("BT /F1 9 Tf 10 10 Td (Packed away) Tj ET"), flate = true)
        assertEquals(listOf(listOf("Packed away")), text(pdf.bytes()))
    }

    @Test
    fun escapesHexStringsAndWinAnsiPunctuation() {
        val pdf = simple("BT /F1 12 Tf 72 700 Td (Caf\\351 \\(1\\) \\223ok\\224) Tj 0 -14 Td <48656C6C6F> Tj ET")
        assertEquals(listOf(listOf("Café (1) “ok”", "Hello")), text(pdf))
    }

    @Test
    fun anImageOnlyPageHasNoTextAndInlineImagesAreSkipped() {
        val pdf = simple(
            "q 612 0 0 792 0 0 cm /Im1 Do Q",
            "BI /W 2 /H 2 /BPC 8 /CS /G ID \u0000(\u00ff) EI\nBT 10 10 Td (after) Tj ET",
        )
        assertEquals(listOf(emptyList(), listOf("after")), text(pdf))
        assertTrue(!PdfText.enough(emptyList()) && PdfText.enough(listOf("Twenty letters or more here".encodeToByteArray())))
    }

    @Test
    fun aLongLineIsCutToWholeCharactersAtTheLimit() {
        val pdf = simple("BT 10 10 Td (${"é".repeat(800)}) Tj ET".let { it.replace("é", "\\351") })
        val line = PdfText.read(pdf).pages.single().single()
        assertTrue(line.size <= TextData.MAX_LINE_BYTES, "${line.size}")
        assertEquals("é".repeat(line.size / 2), line.decodeToString())
    }

    @Test
    fun junkEncryptedAndBrokenFilesGiveNoTextAndNeverThrow() {
        assertEquals(0, PdfText.read("not a pdf at all".encodeToByteArray()).pages.size)
        val encrypted = simple("BT 10 10 Td (secret) Tj ET") + latin("trailer << /Encrypt 9 0 R >>")
        assertTrue(text(encrypted).all { it.isEmpty() })
        val good = simple("BT /F1 12 Tf 72 700 Td (Invoice) Tj ET", flate = true)
        val random = Random(7)
        repeat(200) {
            val cut = good.copyOf(random.nextInt(good.size))
            val noisy = good.copyOf().also { b -> repeat(5) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() } }
            PdfText.read(cut).wipe()
            PdfText.read(noisy).wipe()
        }
    }

    // ---- Limits against hostile files --------------------------------------------------------------------------------

    @Test
    fun aFlateStreamSharedByManyPagesIsInflatedOnce() {
        // 1 MB inflated, used by 20 pages: inflated each time it would pass MAX_INFLATED by page 17.
        val content = latin("BT /F1 10 Tf 50 50 Td (Shared words) Tj ET\n" + " ".repeat(1 shl 20))
        val pdf = Pdf()
        val kids = (0 until 20).joinToString(" ") { "${10 + it} 0 R" }
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [$kids] /Count 20 >>")
        repeat(20) { pdf.obj(10 + it, "<< /Type /Page /Contents 5 0 R >>") }
        pdf.stream(5, content, flate = true)
        assertEquals(List(20) { listOf("Shared words") }, text(pdf.bytes()))
    }

    /** One page tree of [pages] pages, each drawing [parts] references to one plain stream of [size] bytes. */
    private fun reused(pages: Int, parts: Int, size: Int): ByteArray {
        val pdf = Pdf()
        val kids = (0 until pages).joinToString(" ") { "${10 + it} 0 R" }
        val contents = List(parts) { "5 0 R" }.joinToString(" ")
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [$kids] /Count $pages >>")
        repeat(pages) { pdf.obj(10 + it, "<< /Type /Page /Contents [$contents] >>") }
        pdf.stream(5, latin("BT 1 0 0 1 10 10 Tm (Again) Tj ET\n" + "%".repeat(size)))
        return pdf.bytes()
    }

    @Test
    fun aPlainStreamUsedOverAndOverIsReadInPlaceAndTheWorkBudgetStopsIt() {
        // 256 pages × 64 uses of a 1 MB stream: 16 GB to read. The budget ends it within a few pages.
        val pdf = reused(256, 64, 1 shl 20)
        val started = System.nanoTime()
        val layer = PdfText.read(pdf, maxWork = 16L shl 20)
        val ms = (System.nanoTime() - started) / 1_000_000
        try {
            assertTrue(ms < 10_000, "$ms ms")
            assertEquals(256, layer.pageCount)
            assertTrue(layer.pages.size in 1..4, "${layer.pages.size}")
            assertEquals("Again", layer.pages.first().first().decodeToString())
        } finally {
            layer.wipe()
        }
        // Without the budget's limit, the default one ends it too.
        val started2 = System.nanoTime()
        PdfText.read(pdf).wipe()
        assertTrue((System.nanoTime() - started2) / 1_000_000 < 30_000)
    }

    @Test
    fun keepGoingIsAskedWhileTheFileIsIndexedAndRead() {
        // 4 MB of small objects after the page: index alone asks many times.
        val pdf = Pdf()
        pdf.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.obj(2, "<< /Type /Pages /Kids [10 0 R] /Count 1 >>")
        pdf.obj(10, "<< /Type /Page /Contents 20 0 R >>")
        pdf.stream(20, latin("BT 10 10 Td (Asked) Tj ET"))
        for (n in 100 until 100 + 150_000) pdf.obj(n, "null")
        val bytes = pdf.bytes()
        var asked = 0
        PdfText.read(bytes, keepGoing = { asked++; true }).wipe()
        assertTrue(asked > 20, "$asked")
        // A no while indexing: nothing is read.
        var calls = 0
        val stopped = PdfText.read(bytes, keepGoing = { ++calls < 3 })
        assertTrue(stopped.pages.isEmpty())
        // A small budget ends the index itself.
        assertTrue(PdfText.read(bytes, maxWork = 1L shl 20).pages.isEmpty())
    }

    @Test
    fun theWalkStopsAtMaxPages() {
        val pdf = simple(*Array(3_000) { "BT 10 10 Td (Page $it) Tj ET" })
        val layer = PdfText.read(pdf, maxPages = 3)
        try {
            assertEquals(3, layer.pageCount)
            assertEquals(listOf(listOf("Page 0"), listOf("Page 1"), listOf("Page 2")), layer.pages.map { p -> p.map { it.decodeToString() } })
        } finally {
            layer.wipe()
        }
    }

    @Test
    fun atMostMaxObjectsAreIndexedPlainOrCompressed() {
        val plain = Pdf()
        for (n in 1..PdfText.MAX_OBJECTS + 10_000) plain.obj(n, "null")
        assertEquals(PdfText.MAX_OBJECTS, PdfText.indexedObjects(plain.bytes()))

        // Three object streams of 100,000 objects each: 300,000 compressed objects, cut at the same limit.
        val packed = Pdf()
        for (s in 0 until 3) {
            val header = StringBuilder()
            val body = StringBuilder()
            for (k in 0 until 100_000) {
                header.append("${1_000 + s * 100_000 + k} ${k * 5} ")
                body.append("null\n")
            }
            packed.stream(10 + s, latin(header.toString() + body), flate = true, extra = "/Type /ObjStm /N 100000 /First ${header.length} ")
        }
        assertEquals(PdfText.MAX_OBJECTS, PdfText.indexedObjects(packed.bytes()))
    }

    @Test
    fun linesAndBytesAreLimitedInsideOnePage() {
        val page = "BT /F1 10 Tf 50 780 Td " + (0 until 5_000).joinToString(" ") { "0 -12 Td (Line $it) Tj" } + " ET"
        val pdf = simple(page)
        val few = PdfText.read(pdf, maxLines = 10)
        assertEquals(List(10) { "Line $it" }, few.pages.single().map { it.decodeToString() })
        few.wipe()
        val small = PdfText.read(pdf, maxBytes = 50)
        assertTrue(small.pages.single().sumOf { it.size } in 50..60, "${small.pages.single().sumOf { it.size }}")
        small.wipe()
        // One line that never ends holds no more than a line keeps.
        val endless = simple("BT 10 10 Td " + "(word ) Tj ".repeat(200_000) + "ET")
        val line = PdfText.read(endless).pages.single().single()
        assertTrue(line.size <= TextData.MAX_LINE_BYTES)
    }

    // ---- Indexing ----------------------------------------------------------------------------------------------------

    private fun addPdf(v: UnlockedVaultV2, pdf: ByteArray, at: Long = 1_000): ItemV2 =
        v.addItem(NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = at, originalName = "a.pdf"), AppVaults.source(pdf), null)

    /** A detector that sees one line across the middle, and a reader that reads "ab" there. */
    private class FakeModels : OcrModels {
        override val characters = listOf("a", "b")
        override fun detect(input: FloatArray, height: Int, width: Int) = FloatArray(height * width) { i ->
            val y = i / width; val x = i % width
            if (y in height / 3 until 2 * height / 3 && x in width / 8 until 7 * width / 8) 0.9f else 0f
        }
        override fun recognize(input: FloatArray, count: Int, width: Int) =
            RecOutput(steps = 4, index = IntArray(count * 4) { intArrayOf(1, 0, 2, 0)[it % 4] }, prob = FloatArray(count * 4) { 0.9f })
    }

    /** Pages as white pictures; [drawn] records which were asked for; [fails] draws none. */
    private class Pictures(override val pageCount: Int, val fails: Boolean = false) : PdfPictures {
        val drawn = ArrayList<Int>()
        var closed = false
        override fun page(index: Int, longSide: Int): ScanArgb? {
            drawn += index
            return if (fails) null else ScanArgb(IntArray(400 * 200) { -1 }, 400, 200)
        }
        override fun close() { closed = true }
    }

    private fun model(pictures: Pictures?) = TextModel(TEXT_MODEL_ID, { FakeModels() }, { _ -> null }, pictures?.let { p -> { _: ByteArray -> p } })

    @Test
    fun theTextModelReadsPdfsTextLayerFirstThenPicturesOfPagesWithout() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val pdf = simple(
                "BT /F1 12 Tf 72 700 Td (Boarding pass for flight 214) Tj 0 -14 Td (Gate 14) Tj ET",
                "q 612 0 0 792 0 0 cm /Im1 Do Q",
            )
            val item = addPdf(v, pdf)
            val pictures = Pictures(2)
            val m = model(pictures)
            assertTrue(m.wants(item))
            assertTrue(m.wants(ItemV2(item.id, item.thumbId, ItemV2.MEDIA_PHOTO, "image/jpeg", 5, 6, 7)), "photos as before")
            assertTrue(!m.wants(ItemV2(item.id, item.thumbId, ItemV2.MEDIA_FILE, "text/plain", 5, 6, 7)))
            val data = assertIs<SmartLook.Found>(m.look(v.smartFile(item)!!) { true }).data
            assertEquals(listOf(1), pictures.drawn, "only the page with no text layer is drawn")
            assertTrue(pictures.closed)
            val lines = TextData.decode(data)
            assertEquals(listOf("Boarding pass for flight 214", "Gate 14", "ab"), lines.map { it.text.decodeToString() })
            assertEquals(listOf(0, 0, 1), lines.map(PdfLines::pageOf))
            assertTrue(lines.all { l -> l.corners.all { it in 0..65535 } })
        }
    }

    @Test
    fun theModelIdChangesOnlyWithTheReader() {
        // The id names the networks and the photo preparation. r2: pages on their side; what r1 read is read again once.
        assertEquals("ppocrv6s-det-d1de8192-rec-63265309-r2", TEXT_MODEL_ID)
    }

    @Test
    fun atMostFiftyPagesOfOnePdfAreDrawn() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple(*Array(60) { "q /Im1 Do Q" }))
            val pictures = Pictures(60)
            val data = assertIs<SmartLook.Found>(model(pictures).look(v.smartFile(item)!!) { true }).data
            assertEquals(PdfLines.MAX_PICTURE_PAGES, pictures.drawn.size)
            assertEquals(50, TextData.decode(data).size)
        }
    }

    @Test
    fun aPdfWhosePagesCouldNotBeDrawnIsTriedAgainLater() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple("q /Im1 Do Q"))
            val file = v.smartFile(item)!!
            assertEquals(SmartLook.Unreadable, model(Pictures(1, fails = true)).look(file) { true }, "tried again after the next unlock")
            assertEquals(0, assertIs<SmartLook.Found>(model(null).look(file) { true }).data.size, "no way to draw: looked, nothing found")
            assertEquals(SmartLook.Stopped, model(Pictures(1)).look(file) { false }, "a lock stops it")
        }
    }

    @Test
    fun aScannedPageWhoseReaderWouldNotLoadIsTriedAgainLater() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple("BT /F1 12 Tf 72 700 Td (Enough words on this first page) Tj ET", "q /Im1 Do Q"))
            val pictures = Pictures(2)
            val noModels = TextModel(TEXT_MODEL_ID, { null }, { _ -> null }, { _: ByteArray -> pictures })
            assertEquals(SmartLook.NoModel, noModels.look(v.smartFile(item)!!) { true }, "the page that needs reading is read after the next unlock")
            assertTrue(pictures.drawn.isEmpty())
            // A build with no reading models: text layers only, looked at once.
            val none = TextModel(TEXT_MODEL_ID, { null }, { _ -> null }, { _: ByteArray -> pictures }, modelsInBuild = false)
            val data = assertIs<SmartLook.Found>(none.look(v.smartFile(item)!!) { true }).data
            assertEquals(listOf("Enough words on this first page"), TextData.decode(data).map { it.text.decodeToString() })
        }
    }

    @Test
    fun aPdfReadToItsEndIsKeptAlsoWhenAPauseComesRightAfter() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple("BT /F1 12 Tf 72 700 Td (Enough words on this first page) Tj ET", "q /Im1 Do Q"))
            val file = v.smartFile(item)!!
            var asked = 0
            assertIs<SmartLook.Found>(model(Pictures(2)).look(file) { asked++; true })
            // The answer changes only after the last question: everything was read.
            var n = 0
            assertIs<SmartLook.Found>(model(Pictures(2)).look(file) { n++ < asked })
            // One question earlier and it may be cut short.
            n = 0
            assertEquals(SmartLook.Stopped, model(Pictures(2)).look(file) { n++ < asked - 1 })
        }
    }

    @Test
    fun theReadingModelsRestAndComeBackAndAFailedLoadIsForgottenAtTheLock() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val file = v.smartFile(addPdf(v, simple("q /Im1 Do Q")))!!
            var loads = 0
            var bad = false
            val m = TextModel(TEXT_MODEL_ID, { loads++; if (bad) null else FakeModels() }, { _ -> null }, { _: ByteArray -> Pictures(1) })
            m.look(file) { true }
            m.look(file) { true }
            assertEquals(1, loads)
            m.rest()
            assertIs<SmartLook.Found>(m.look(file) { true })
            assertEquals(2, loads, "loaded again after a rest")
            m.rest()
            bad = true
            assertEquals(SmartLook.NoModel, m.look(file) { true })
            assertEquals(SmartLook.NoModel, m.look(file) { true })
            assertEquals(3, loads, "one failed load, not one for each file")
            bad = false
            m.close()
            assertIs<SmartLook.Found>(m.look(file) { true })
        }
    }

    /** Every drawing fails because of the PDF (too slow, or it ended the drawing process). */
    private class BadPictures(override val pageCount: Int) : PdfPictures {
        val drawn = ArrayList<Int>()
        override var badPages = 0
        override fun page(index: Int, longSide: Int): ScanArgb? {
            drawn += index
            badPages++
            return null
        }
        override fun close() {}
    }

    @Test
    fun aPdfThatBreaksTheDrawingIsMarkedDoneAfterTwoBadPages() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple(*Array(5) { "q /Im1 Do Q" }))
            val pictures = BadPictures(5)
            val data = assertIs<SmartLook.Found>(TextModel(TEXT_MODEL_ID, { FakeModels() }, { _ -> null }, { _: ByteArray -> pictures }).look(v.smartFile(item)!!) { true }).data
            assertEquals(0, data.size, "looked: nothing found, not tried again")
            assertEquals(listOf(0, 1), pictures.drawn, "no page drawn after the second bad one")
        }
    }

    @Test
    fun aLongPdfKeepsWholeLinesInOrderWithinTheEntryLimits() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val page = (0 until 300).joinToString(" ") { "0 -12 Td (Line number $it of a long statement page) Tj" }
            val item = addPdf(v, simple(*Array(20) { "BT /F1 10 Tf 50 780 Td $page ET" }, flate = true))
            val data = assertIs<SmartLook.Found>(model(null).look(v.smartFile(item)!!) { true }).data
            assertTrue(data.size <= SmartShardCodec.MAX_ENTRY_BYTES, "${data.size}")
            val lines = TextData.decode(data)
            assertTrue(lines.size in 1..TextData.MAX_LINES, "${lines.size}")
            assertEquals(lines.indices.map { "Line number ${it % 300} of a long statement page" }, lines.map { it.text.decodeToString() })
            assertEquals(lines.map(PdfLines::pageOf).sorted(), lines.map(PdfLines::pageOf), "pages in order")
        }
    }

    @Test
    fun bandsKeepEachPagesLinesInsideIt() {
        val text = PdfLines.fromText(3, List(5) { "l$it".encodeToByteArray() })
        assertEquals(List(5) { 3 }, text.map(PdfLines::pageOf))
        val seen = PdfLines.fromPicture(PdfLines.MAX_PAGES - 1, listOf(ReadLine("x".encodeToByteArray(), intArrayOf(0, 0, 65535, 0, 65535, 65535, 0, 65535), 90)))
        assertEquals(PdfLines.MAX_PAGES - 1, PdfLines.pageOf(seen.single()))
        assertTrue(seen.single().corners.all { it in 0..65535 })
    }

    // ---- Search and Show text ----------------------------------------------------------------------------------------

    @Test
    fun searchFindsAPdfByItsWordsInFiles() {
        val pdf = ItemV2(ObjectId.of(ByteArray(16) { 9 }), ObjectId.of(ByteArray(16) { 8 }), ItemV2.MEDIA_FILE, "application/pdf", 5, 6, 7)
        val words = PictureWords()
        words.load(mapOf(pdf.id to TextData.encode(PdfLines.fromText(0, listOf("Lease agreement 2026".encodeToByteArray())))))
        ItemSearch.pictureWords = words
        assertTrue(ItemSearch.matches(pdf, ItemSearch.terms("lease 2026")))
        assertEquals(1, ItemSearch.counts(listOf(pdf), ItemSearch.terms("agreement")) { "" }[VaultTab.FILES])
        assertTrue(!ItemSearch.matches(pdf, ItemSearch.terms("mortgage")))
    }

    @Test
    fun copyAllStopsAtAboutTwoHundredFiftySixKilobytesOnWholeLines() {
        val pages = List(40) { p -> PdfPageText(p, List(100) { "Line $it of page $p, long enough to add up quickly." }) }
        val all = PdfShownText.all(pages)
        assertTrue(all.cut)
        assertTrue(all.text.length <= PdfShownText.MAX_COPY_CHARS, "${all.text.length}")
        assertTrue(all.text.length > PdfShownText.MAX_COPY_CHARS - 100)
        assertTrue(all.text.endsWith("quickly."), "whole lines")
        // One line longer than the limit: its start, never half a character.
        val huge = PdfShownText.all(listOf(PdfPageText(0, listOf("a" + "\uD83D\uDE00".repeat(10)))), maxChars = 4)
        assertEquals("a\uD83D\uDE00", huge.text)
        assertTrue(huge.cut)
    }

    @Test
    fun showTextMarksWhatSearchFindsThroughTheSameFolding() {
        val line = "Invoice 2,316 for CAFÉ Ölmez \uD83D\uDE00 Ünal"
        val r = com.cairnlabs.core.ui.markedRanges(line, listOf("2316", "café", "ölmez", "\uD83D\uDE00"))
        assertEquals(listOf("2,316", "CAFÉ", "Ölmez", "\uD83D\uDE00"), r.map { line.substring(it.first, it.last + 1) })
        // The folding is TextFold's, character for character.
        for (s in listOf(line, "İstanbul 1,000,000", "ΣΊΣΥΦΟΣ")) {
            assertEquals(TextFold.fold(s.encodeToByteArray()).decodeToString(), com.cairnlabs.core.ui.foldWithPlaces(s).first)
        }
        assertTrue(com.cairnlabs.core.ui.markedRanges(line, listOf("mortgage")).isEmpty())
    }

    @Test
    fun showTextUsesTheSavedLinesElseTheTextLayer() {
        AppVaults.create(MemoryFileSystem()).use { v ->
            val item = addPdf(v, simple("BT 10 10 Td (From the layer) Tj ET", "BT 10 10 Td (Page two) Tj ET"))
            val now = 5_000L
            val fromLayer = PdfShownText.load(v, item, now)
            assertEquals(listOf(0 to listOf("From the layer"), 1 to listOf("Page two")), fromLayer.map { it.page to it.lines })
            assertEquals("From the layer\n\nPage two", PdfShownText.all(fromLayer).text)
            assertTrue(!PdfShownText.all(fromLayer).cut)

            val saved = TextData.encode(PdfLines.fromText(2, listOf("Read by the model".encodeToByteArray())))
            v.setTextReadingOn(true)
            v.addSmartEntries(SmartShard.KIND_TEXT, TEXT_MODEL_ID, listOf(SmartEntry(item.id, saved)))
            assertEquals(listOf(2 to listOf("Read by the model")), PdfShownText.load(v, item, now).map { it.page to it.lines })
        }
    }
}

private fun deflate(b: ByteArray): ByteArray = Deflater().run {
    setInput(b); finish()
    val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
    while (!finished()) out.write(buf, 0, deflate(buf))
    end()
    out.toByteArray()
}

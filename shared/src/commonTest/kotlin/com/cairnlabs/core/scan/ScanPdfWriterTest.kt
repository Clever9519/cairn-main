package com.cairnlabs.core.scan

import com.cairnlabs.core.io.ByteSink
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P32.1: the scanner's own PDF writer. */
class ScanPdfWriterTest {

    private class Collect : ByteSink {
        val bytes = ArrayList<Byte>()
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            for (i in offset until offset + length) this.bytes += bytes[i]
        }
        fun array() = bytes.toByteArray()
    }

    /** Latin-1 view, so the binary picture bytes keep their positions. */
    private fun text(bytes: ByteArray) = bytes.map { (it.toInt() and 0xFF).toChar() }.joinToString("")

    private fun write(vararg images: Pair<ScanPdfImage, Pair<Int, Int>>, watermark: String? = null): ByteArray {
        val sink = Collect()
        val writer = ScanPdfWriter(sink, images.size, watermark)
        writer.begin()
        for ((image, size) in images) writer.addPage(image, size.first, size.second)
        writer.finish()
        return sink.array()
    }

    private val jpegA = ScanPdfImage(ScanPdfImage.Kind.JPEG_RGB, 1654, 2339, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte()))
    private val grayB = ScanPdfImage(ScanPdfImage.Kind.GRAY1_FLATE, 9, 2, byteArrayOf(9, 8, 7, 6, 5), offset = 1, length = 3)

    @Test
    fun theFileHasAHeaderTheObjectsAndATrailer() {
        val pdf = text(write(jpegA to (595 to 842), grayB to (842 to 187)))
        assertTrue(pdf.startsWith("%PDF-1.4\n%"))
        assertTrue(pdf.endsWith("%%EOF\n"))
        assertTrue("<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>" in pdf)
        assertTrue("/MediaBox [0 0 595 842]" in pdf)
        assertTrue("/MediaBox [0 0 842 187]" in pdf)
        assertTrue("/Width 1654 /Height 2339 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length 7" in pdf)
        assertTrue("/Width 9 /Height 2 /ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /FlateDecode /Length 3" in pdf)
        assertTrue("q 595 0 0 842 0 0 cm /Im0 Do Q" in pdf)
        assertTrue("trailer\n<< /Size 9 /Root 1 0 R >>" in pdf)
    }

    @Test
    fun everyCrossReferencePointsAtItsObject() {
        val pdf = text(write(jpegA to (595 to 842), grayB to (842 to 187), jpegA to (595 to 842)))
        val startxref = pdf.substringAfterLast("startxref\n").substringBefore('\n').toInt()
        assertTrue(pdf.startsWith("xref\n", startxref))
        val lines = pdf.substring(startxref).lines()
        val count = lines[1].substringAfter("0 ").toInt()
        assertEquals(1 + 2 + 3 * 3, count)
        assertEquals("0000000000 65535 f ", lines[2])
        for (n in 1 until count) {
            val entry = lines[2 + n]
            assertEquals(19, entry.length, "each entry is 20 bytes with its line feed")
            val offset = entry.substring(0, 10).toInt()
            assertTrue(pdf.startsWith("$n 0 obj\n", offset), "object $n at $offset")
        }
    }

    @Test
    fun thePictureBytesAreCopiedExactlyAndOnlyTheGivenRange() {
        val bytes = write(grayB to (10 to 10))
        val pdf = text(bytes)
        val start = pdf.indexOf("stream\n", pdf.indexOf("/Subtype /Image")) + "stream\n".length
        assertContentEquals(byteArrayOf(8, 7, 6), bytes.copyOfRange(start, start + 3))
        assertTrue(pdf.startsWith("\nendstream", start + 3))
    }

    @Test
    fun noProducerNoDateNoTitle() {
        val pdf = text(write(jpegA to (595 to 842)))
        for (word in listOf("/Info", "/Producer", "/Creator", "/CreationDate", "/ModDate", "/Title", "/Author", "Skia", "Android")) {
            assertFalse(word in pdf, word)
        }
    }

    @Test
    fun theOrderOfCallsIsEnforced() {
        val writer = ScanPdfWriter(Collect(), 1)
        assertFailsWith<IllegalStateException> { writer.addPage(jpegA, 1, 1) }
        writer.begin()
        assertFailsWith<IllegalStateException> { writer.finish() }
        writer.addPage(jpegA, 1, 1)
        assertFailsWith<IllegalStateException> { writer.addPage(jpegA, 1, 1) }
        writer.finish()
        assertFailsWith<IllegalArgumentException> { ScanPdfWriter(Collect(), 0) }
    }

    @Test
    fun blackAndWhitePacksOneBitAPixelWhiteIsOne() {
        val b = 0xFF000000.toInt()
        val w = 0xFFFFFFFF.toInt()
        // 10 x 2: rows padded to 2 bytes.
        val pixels = intArrayOf(
            w, b, w, b, w, b, w, b, w, w,
            b, b, b, b, b, b, b, b, b, w,
        )
        val packed = ScanPdfWriter.packBlackWhite(pixels, 10, 2)
        assertEquals(2, ScanPdfWriter.rowBytes(10))
        assertContentEquals(
            byteArrayOf(0b10101010.toByte(), 0b11000000.toByte(), 0, 0b01000000),
            packed,
        )
    }

    // ---------------------------------------------------------------- P34: grey PNG pages and the watermark

    /** A PNG as [ScanPng] writes it, but with made-up rows: the writer copies them and never inflates them. */
    private fun png(width: Int, height: Int, vararg idats: ByteArray, colourType: Int = 0, depth: Int = 8): ByteArray {
        val out = ArrayList<Byte>()
        fun int(v: Int) = listOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        fun chunk(type: String, body: ByteArray) {
            out += int(body.size)
            out += type.encodeToByteArray().toList()
            out += body.toList()
            out += int(0) // the CRC: not read by the writer
        }
        out += byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).toList()
        chunk("IHDR", (int(width) + int(height) + listOf(depth.toByte(), colourType.toByte(), 0, 0, 0)).toByteArray())
        for (idat in idats) chunk("IDAT", idat)
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun aGreyPngPageGoesInWithThePngPredictorAndItsRowsAsTheyAre() {
        val image = ScanPdfImage(ScanPdfImage.Kind.GRAY8_PNG, 9, 2, png(9, 2, byteArrayOf(1, 2, 3), byteArrayOf(4, 5)))
        val bytes = write(image to (10 to 10))
        val pdf = text(bytes)
        assertTrue(
            "/Width 9 /Height 2 /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode " +
                "/DecodeParms << /Predictor 15 /Colors 1 /BitsPerComponent 8 /Columns 9 >> /Length 5" in pdf,
        )
        val start = pdf.indexOf("stream\n", pdf.indexOf("/Subtype /Image")) + "stream\n".length
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), bytes.copyOfRange(start, start + 5), "both IDATs' rows, in order, untouched")
        assertTrue(pdf.startsWith("\nendstream", start + 5))
        assertFalse("IHDR" in pdf || "IEND" in pdf, "only the rows go in")
        assertTrue(pdf.startsWith("%PDF-1.4\n"))
    }

    @Test
    fun aPngTheScannerDidNotWriteIsRefusedBeforeAnythingIsWritten() {
        val bad = listOf(
            png(9, 2, byteArrayOf(1), colourType = 2) to "colour",
            png(9, 2, byteArrayOf(1), depth = 1) to "one bit",
            png(8, 2, byteArrayOf(1)) to "another size",
            png(9, 2) to "no rows",
            byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9) to "not a PNG",
            png(9, 2, byteArrayOf(1)).let { it.copyOf(it.size - 6) } to "cut short",
        )
        for ((data, why) in bad) {
            val sink = Collect()
            val writer = ScanPdfWriter(sink, 1)
            writer.begin()
            val before = sink.bytes.size
            assertFailsWith<IllegalArgumentException>(why) { writer.addPage(ScanPdfImage(ScanPdfImage.Kind.GRAY8_PNG, 9, 2, data), 10, 10) }
            assertEquals(before, sink.bytes.size, "$why: nothing written")
        }
        assertNull(ScanPngRows.find(byteArrayOf()))
        assertNotNull(ScanPngRows.find(png(9, 2, byteArrayOf(1))))
    }

    @Test
    fun theWatermarksTwoObjectsComeAfterThePagesSoEveryPageKeepsItsNumbers() {
        val pdf = text(write(jpegA to (595 to 842), grayB to (842 to 187), watermark = "  Copy for\nKYC only "))
        assertTrue("<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>" in pdf, "pages are still 3 + 3i")
        assertTrue("9 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>" in pdf)
        assertTrue("10 0 obj\n<< /Type /ExtGState /ca 0.25 /CA 0.25 >>" in pdf)
        assertTrue(pdf.indexOf("9 0 obj") > pdf.indexOf("8 0 obj"), "after the last page")
        assertEquals(2, Regex("/Font << /F1 9 0 R >> /ExtGState << /GS1 10 0 R >>").findAll(pdf).count(), "every page uses them")
        assertTrue("(Copy for KYC only) Tj" in pdf, "the words, tidied")
        assertTrue("/GS1 gs" in pdf && "/F1 " in pdf)
        assertTrue("trailer\n<< /Size 11 /Root 1 0 R >>" in pdf)
        // Each page's drawing says its own length truly.
        for (page in listOf(5, 8)) {
            val obj = pdf.substringAfter("\n$page 0 obj\n")
            val length = obj.substringAfter("/Length ").substringBefore(' ').toInt()
            val body = obj.substringAfter("stream\n")
            assertTrue(body.startsWith("q "), "page $page draws its picture first")
            assertEquals("\nendstream", body.substring(length, length + 10), "page $page's /Length")
        }
    }

    @Test
    fun withAWatermarkEveryCrossReferenceStillPointsAtItsObject() {
        val pdf = text(write(jpegA to (595 to 842), grayB to (842 to 187), jpegA to (595 to 842), watermark = "Copy"))
        val startxref = pdf.substringAfterLast("startxref\n").substringBefore('\n').toInt()
        val lines = pdf.substring(startxref).lines()
        val count = lines[1].substringAfter("0 ").toInt()
        assertEquals(1 + 2 + 3 * 3 + 2, count)
        for (n in 1 until count) {
            val offset = lines[2 + n].substring(0, 10).toInt()
            assertTrue(pdf.startsWith("$n 0 obj\n", offset), "object $n at $offset")
        }
    }

    @Test
    fun noWatermarkMeansNoFontAndBlankWordsAreNone() {
        for (none in listOf(null, "", "   \n\t ")) {
            val pdf = text(write(jpegA to (595 to 842), watermark = none))
            assertFalse("/Font" in pdf || "/ExtGState" in pdf || " Tj" in pdf, "watermark '$none'")
            assertTrue("trailer\n<< /Size 6 /Root 1 0 R >>" in pdf)
        }
    }

    @Test
    fun watermarkWordsAreTidied() {
        assertEquals("Copy for KYC only", ScanWatermark.clean("  Copy   for\nKYC only "))
        assertEquals(null, ScanWatermark.clean("   "))
        assertEquals(null, ScanWatermark.clean(null))
        assertEquals(ScanWatermark.MAX, ScanWatermark.clean("x".repeat(200))!!.length)
        assertEquals(48, ScanWatermark.MAX)
        // PDF's WinAnsi text: accents, the euro and dashes stay; anything else is shown as "?".
        assertEquals("Caf\u00E9 \u2013 50\u20AC", ScanWatermark.clean("Caf\u00E9 \u2013 50\u20AC"))
        assertEquals("Hi ? ??", ScanWatermark.clean("Hi \uD83D\uDE00 \u0416\u4E2D"), "an emoji is one \"?\", as is each letter WinAnsi lacks")
        assertContentEquals(byteArrayOf(0x43, 0xE9.toByte(), 0x80.toByte(), 0x96.toByte()), ScanWatermark.winAnsi("C\u00E9\u20AC\u2013"))
    }

    @Test
    fun bracketsInTheWordsAreEscapedInTheDrawing() {
        val pdf = text(write(jpegA to (595 to 842), watermark = "Copy (draft) \\ 2"))
        assertTrue("(Copy \\(draft\\) \\\\ 2) Tj" in pdf)
    }
}

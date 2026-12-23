package com.cairnlabs.core.scan

import com.cairnlabs.core.io.ByteSink
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * One page picture as the PDF stores it (P32.1): [data] from [offset], [length] bytes, already encoded. The caller
 * owns [data] and wipes it once [ScanPdfWriter.addPage] returns.
 */
class ScanPdfImage(
    val kind: Kind,
    val width: Int,
    val height: Int,
    val data: ByteArray,
    val offset: Int = 0,
    val length: Int = data.size,
) {
    enum class Kind {
        /** A baseline JPEG with three channels (`/DCTDecode`, `/DeviceRGB`). */
        JPEG_RGB,

        /**
         * One bit a pixel, rows padded to a whole byte, 1 is white, deflated (`/FlateDecode`, `/DeviceGray`). Kept for
         * pages made before P34 (combine copies them, plan §3.10).
         */
        GRAY1_FLATE,

        /**
         * P34: a whole 8-bit grey PNG as [ScanPng] writes it (B&W pages, whose soft edges need grey). Its IDAT rows go
         * into the PDF as they are, with the PNG predictor (`/Predictor 15`): lossless and never re-encoded.
         */
        GRAY8_PNG,
    }
}

/**
 * The scanner's own small PDF writer (P32.1, decided by Owner 2026-12-09, replacing Android's `PdfDocument`, which
 * stored every page without loss: two colour pages came to 6.3 MB). Each page is one picture filling the page: a
 * JPEG for most looks; since P34 a B&W page is an 8-bit grey PNG's rows ([ScanPdfImage.Kind.GRAY8_PNG]).
 *
 * It writes as it goes, one page at a time, so only the page being written is held: [begin], [addPage] once for each
 * of the `pageCount` pages, then [finish]. The objects are numbered up front (page i is objects 3 + 3i, its picture
 * 4 + 3i and its drawing 5 + 3i), so the page list can be written first. No `/Info`: no producer, no date, no
 * title. Plain PDF 1.4, read by any reader.
 *
 * P34: with a [watermark], every page also draws tiled rows of its words over the picture, at 30 degrees rising to the
 * right, a quarter opaque, in Helvetica (one of PDF's 14 built-in fonts, so nothing is embedded). The font and the
 * opacity are two shared objects numbered after every page (3 + 3n and 4 + 3n), so page i keeps its numbers.
 *
 * P34.4: [copyPage] copies a page of another PDF this writer made, as it is (combine and split, [ScanPdfTools]).
 * [keepsMarks] writes the two shared objects even without a [watermark], for copied pages that carry one.
 */
class ScanPdfWriter(
    private val sink: ByteSink,
    private val pageCount: Int,
    watermark: String? = null,
    keepsMarks: Boolean = false,
) {
    /** The watermark's words as WinAnsi bytes, tidied by [ScanWatermark.clean]; null for none. */
    private val mark: ByteArray? = ScanWatermark.clean(watermark)?.let(ScanWatermark::winAnsi)

    /** Whether the font and opacity objects are written after the pages. */
    private val shared = mark != null || keepsMarks
    private val offsets = LongArray(2 + 3 * pageCount + (if (shared) 2 else 0))
    private var position = 0L
    private var pagesAdded = 0
    private var state = State.NEW

    private enum class State { NEW, PAGES, DONE }

    init {
        require(pageCount >= 1) { "A PDF has at least one page" }
    }

    fun begin() {
        check(state == State.NEW)
        state = State.PAGES
        text("%PDF-1.4\n")
        // A comment of four high bytes: tells tools the file is binary.
        raw(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
        startObject(1)
        text("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        startObject(2)
        val kids = (0 until pageCount).joinToString(" ") { "${pageObject(it)} 0 R" }
        text("<< /Type /Pages /Kids [$kids] /Count $pageCount >>\nendobj\n")
    }

    /** The next page, [widthPt] x [heightPt] points, with [image] stretched over it. */
    fun addPage(image: ScanPdfImage, widthPt: Int, heightPt: Int) {
        check(state == State.PAGES && pagesAdded < pageCount)
        require(widthPt > 0 && heightPt > 0 && image.width > 0 && image.height > 0)
        require(image.offset >= 0 && image.length >= 0 && image.offset + image.length <= image.data.size)
        // A PNG page's rows are found before anything is written, so a bad one writes nothing.
        val rows = if (image.kind == ScanPdfImage.Kind.GRAY8_PNG) {
            requireNotNull(ScanPngRows.find(image.data, image.offset, image.length)) { "not a PNG the scanner wrote" }
                .also { require(it.width == image.width && it.height == image.height) { "the PNG's size differs" } }
        } else {
            null
        }
        val page = startPage(widthPt, heightPt, marked = mark != null)
        val length = rows?.length ?: image.length.toLong()
        startImage(page, image.kind, image.width, image.height, length)
        if (rows == null) {
            sink.write(image.data, image.offset, image.length)
        } else {
            for (i in rows.offsets.indices) sink.write(image.data, rows.offsets[i], rows.lengths[i])
        }
        position += length
        val drawing = "q $widthPt 0 0 $heightPt 0 0 cm /Im0 Do Q".encodeToByteArray() +
            (mark?.let { ScanWatermark.drawing(it, widthPt, heightPt) } ?: ByteArray(0))
        endPage(page, drawing)
    }

    /**
     * P34.4: page [page] of [from], a PDF this writer made ([ScanPdfReader]), copied as it is: its picture's bytes are
     * not decoded or re-encoded, and its drawing (with any watermark) is kept. A page with a watermark needs
     * [keepsMarks] or a watermark of this writer's own.
     */
    fun copyPage(page: ScanPdfPage, from: ScanPdfBytes) {
        check(state == State.PAGES && pagesAdded < pageCount)
        require(!page.marked || shared) { "a page with a watermark needs the shared objects" }
        val drawing = ByteArray(page.drawingLength)
        from.copyInto(drawing, page.drawingAt)
        val number = startPage(page.widthPt, page.heightPt, page.marked)
        startImage(number, page.kind, page.width, page.height, page.imageLength)
        from.copyTo(sink, page.imageAt, page.imageLength)
        position += page.imageLength
        endPage(number, drawing)
    }

    /** The page object of the next page; its number. */
    private fun startPage(widthPt: Int, heightPt: Int, marked: Boolean): Int {
        val page = pageObject(pagesAdded)
        startObject(page)
        val resources = if (marked) " /Font << /F1 ${fontObject()} 0 R >> /ExtGState << /GS1 ${fontObject() + 1} 0 R >>" else ""
        text(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $widthPt $heightPt] " +
                "/Resources << /XObject << /Im0 ${page + 1} 0 R >>$resources >> /Contents ${page + 2} 0 R >>\nendobj\n",
        )
        return page
    }

    /** Page [page]'s picture, up to where its [length] bytes go. */
    private fun startImage(page: Int, kind: ScanPdfImage.Kind, width: Int, height: Int, length: Long) {
        startObject(page + 1)
        text("<< /Type /XObject /Subtype /Image /Width $width /Height $height ${imageFormat(kind, width)} /Length $length >>\nstream\n")
    }

    /** The end of page [page]'s picture, then its [drawing]. */
    private fun endPage(page: Int, drawing: ByteArray) {
        text("\nendstream\nendobj\n")
        startObject(page + 2)
        text("<< /Length ${drawing.size} >>\nstream\n")
        raw(drawing)
        text("\nendstream\nendobj\n")
        pagesAdded++
    }

    /** The cross-reference table and the trailer; every page must have been added. */
    fun finish() {
        check(state == State.PAGES && pagesAdded == pageCount)
        state = State.DONE
        if (shared) {
            startObject(fontObject())
            text("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")
            startObject(fontObject() + 1)
            text("<< /Type /ExtGState /ca ${ScanWatermark.OPACITY} /CA ${ScanWatermark.OPACITY} >>\nendobj\n")
        }
        val xref = position
        val size = offsets.size + 1
        val table = StringBuilder()
        table.append("xref\n0 ").append(size).append('\n')
        table.append("0000000000 65535 f \n")
        for (offset in offsets) table.append(offset.toString().padStart(10, '0')).append(" 00000 n \n")
        table.append("trailer\n<< /Size ").append(size).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n")
        text(table.toString())
    }

    private fun pageObject(index: Int) = 3 + 3 * index

    /** The watermark's font, after every page; its opacity is the next object. */
    private fun fontObject() = 3 + 3 * pageCount

    private fun startObject(number: Int) {
        offsets[number - 1] = position
        text("$number 0 obj\n")
    }

    private fun text(value: String) = raw(value.encodeToByteArray())

    private fun raw(bytes: ByteArray) {
        sink.write(bytes, 0, bytes.size)
        position += bytes.size
    }

    companion object {
        /** A picture's colour space and filter in the PDF, as [ScanPdfReader] expects them back. */
        internal fun imageFormat(kind: ScanPdfImage.Kind, width: Int): String = when (kind) {
            ScanPdfImage.Kind.JPEG_RGB -> "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode"
            ScanPdfImage.Kind.GRAY1_FLATE -> "/ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /FlateDecode"
            ScanPdfImage.Kind.GRAY8_PNG -> "/ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode " +
                "/DecodeParms << /Predictor 15 /Colors 1 /BitsPerComponent 8 /Columns $width >>"
        }

        /** JPEG quality for colour and grey pages: small files, text still sharp at 200 dpi. */
        const val JPEG_QUALITY = 80

        /** The bytes a 1-bit row of [width] pixels takes. */
        fun rowBytes(width: Int): Int = (width + 7) / 8

        /**
         * A Black and white page's ARGB [pixels] ([width] x [height]) packed one bit a pixel, rows padded to a byte,
         * 1 for white (a pixel whose blue is 128 or more; the clean-up gives only black and white). The caller wipes
         * the result.
         */
        fun packBlackWhite(pixels: IntArray, width: Int, height: Int): ByteArray {
            require(width > 0 && height > 0 && pixels.size >= width * height)
            val row = rowBytes(width)
            val packed = ByteArray(row * height)
            for (y in 0 until height) {
                val base = y * width
                val out = y * row
                for (x in 0 until width) {
                    if (pixels[base + x] and 0xFF >= 128) {
                        val at = out + (x ushr 3)
                        packed[at] = (packed[at].toInt() or (0x80 ushr (x and 7))).toByte()
                    }
                }
            }
            return packed
        }
    }
}

/**
 * Where the compressed rows are in a PNG [ScanPng] wrote (P34): the IDAT chunks' bodies, in order, for the PDF writer
 * to copy as they are. Plain parsing, so it lives here in common code; the encoder, which needs zlib, does not.
 */
class ScanPngRows private constructor(val width: Int, val height: Int, val offsets: IntArray, val lengths: IntArray) {
    /** The rows' bytes in all. */
    val length: Long get() = lengths.fold(0L) { sum, n -> sum + n }

    companion object {
        private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /**
         * The rows of the PNG in [data] from [offset], [length] bytes; null unless it is an 8-bit grey, not interlaced
         * PNG with an IHDR before its IDATs and an IEND, every chunk inside the range.
         */
        fun find(data: ByteArray, offset: Int = 0, length: Int = data.size): ScanPngRows? {
            if (offset < 0 || length < 8 || offset + length > data.size) return null
            for (i in 0 until 8) if (data[offset + i] != SIGNATURE[i]) return null
            val end = offset + length
            var at = offset + 8
            var width = 0
            var height = 0
            val starts = ArrayList<Int>()
            val sizes = ArrayList<Int>()
            while (at + 12 <= end) {
                val size = get32(data, at)
                val body = at + 8
                if (size < 0 || size > end - body - 4) return null
                val type = CharArray(4) { (data[at + 4 + it].toInt() and 0xFF).toChar() }.concatToString()
                when (type) {
                    "IHDR" -> {
                        if (width != 0 || size != 13) return null
                        width = get32(data, body)
                        height = get32(data, body + 4)
                        val depth = data[body + 8].toInt() and 0xFF
                        val kind = data[body + 9].toInt() and 0xFF
                        val method = data[body + 10].toInt() and 0xFF
                        val filter = data[body + 11].toInt() and 0xFF
                        val interlace = data[body + 12].toInt() and 0xFF
                        if (width <= 0 || height <= 0 || depth != 8 || kind != 0 || method != 0 || filter != 0 || interlace != 0) return null
                    }
                    "IDAT" -> {
                        if (width == 0) return null
                        starts += body
                        sizes += size
                    }
                    "IEND" -> {
                        if (width == 0 || starts.isEmpty()) return null
                        return ScanPngRows(width, height, starts.toIntArray(), sizes.toIntArray())
                    }
                }
                at = body + size + 4
            }
            return null
        }

        private fun get32(b: ByteArray, o: Int): Int =
            ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
                ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
    }
}

/**
 * The words printed across every page of a PDF (P34, from Sealed Scan's `Watermark`), such as "Copy for KYC only".
 * PDF only: a watermark on Photos would need the phone's own text drawing.
 */
object ScanWatermark {
    /** The most characters kept. */
    const val MAX = 48

    const val DEFAULT = "Copy for KYC only"

    /** How opaque the words are. */
    const val OPACITY = "0.25"

    /** The words' angle on the page: rising to the right, as Sealed drew them. */
    private const val ANGLE_DEGREES = 30.0

    /**
     * The words tidied: one line, control characters and runs of spaces made one space, trimmed, at most [MAX]
     * characters, anything PDF's WinAnsi text cannot show made "?". Null when nothing is left.
     */
    fun clean(text: String?): String? {
        if (text == null) return null
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> { out.append('?'); i++ }
                c.code < 0x20 || c.code in 0x7F..0x9F || c.isWhitespace() -> if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                winAnsi(c) == null -> out.append('?')
                else -> out.append(c)
            }
            i++
        }
        return out.toString().trim().take(MAX).trim().ifEmpty { null }
    }

    /** [text] (already [clean]) as WinAnsi bytes; anything else becomes "?". */
    fun winAnsi(text: String): ByteArray = ByteArray(text.length) { (winAnsi(text[it]) ?: '?'.code).toByte() }

    private fun winAnsi(c: Char): Int? {
        val code = c.code
        return when {
            code in 0x20..0x7E || code in 0xA0..0xFF -> code
            else -> WIN_ANSI_EXTRA[c]
        }
    }

    /** The characters WinAnsi puts in 0x80..0x9F, where Latin-1 has control codes. */
    private val WIN_ANSI_EXTRA = mapOf(
        '\u20AC' to 0x80, '\u201A' to 0x82, '\u0192' to 0x83, '\u201E' to 0x84, '\u2026' to 0x85, '\u2020' to 0x86,
        '\u2021' to 0x87, '\u02C6' to 0x88, '\u2030' to 0x89, '\u0160' to 0x8A, '\u2039' to 0x8B, '\u0152' to 0x8C,
        '\u017D' to 0x8E, '\u2018' to 0x91, '\u2019' to 0x92, '\u201C' to 0x93, '\u201D' to 0x94, '\u2022' to 0x95,
        '\u2013' to 0x96, '\u2014' to 0x97, '\u02DC' to 0x98, '\u2122' to 0x99, '\u0161' to 0x9A, '\u203A' to 0x9B,
        '\u0153' to 0x9C, '\u017E' to 0x9E, '\u0178' to 0x9F,
    )

    /**
     * The drawing that tiles [words] (WinAnsi bytes) over a [widthPt] x [heightPt] page, after the picture: rows of the
     * words turned about the page's middle, every other row shifted by half a step, sized from the page's short side
     * as Sealed did. Text that falls off the page is cut by the page's edge.
     */
    internal fun drawing(words: ByteArray, widthPt: Int, heightPt: Int): ByteArray {
        val w = widthPt.toDouble()
        val h = heightPt.toDouble()
        val short = minOf(w, h)
        val size = (short * 0.052).coerceAtLeast(4.0)
        // Helvetica's letters average a little over half their size across; the gap is Sealed's.
        val stepX = words.size * size * 0.56 + short * 0.14
        val stepY = size * 3.4
        val reach = hypot(w, h) / 2 + stepX
        val a = ANGLE_DEGREES * PI / 180
        val cosA = cos(a)
        val sinA = sin(a)
        val escaped = StringBuilder()
        for (b in words) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c == '(' || c == ')' || c == '\\') escaped.append('\\')
            escaped.append(c)
        }
        val shown = escaped.toString()
        val out = StringBuilder()
        out.append("\nq /GS1 gs 0.118 0.125 0.173 rg BT /F1 ").append(number(size)).append(" Tf\n")
        var v = -reach
        var row = 0
        while (v <= reach) {
            var u = -reach - (if (row % 2 == 0) 0.0 else stepX / 2)
            while (u <= reach) {
                val x = w / 2 + u * cosA - v * sinA
                val y = h / 2 + u * sinA + v * cosA
                out.append(number(cosA)).append(' ').append(number(sinA)).append(' ').append(number(-sinA)).append(' ')
                    .append(number(cosA)).append(' ').append(number(x)).append(' ').append(number(y)).append(" Tm (")
                    .append(shown).append(") Tj\n")
                u += stepX
            }
            v += stepY
            row++
        }
        out.append("ET Q")
        // One byte a character: the words are WinAnsi, everything else is ASCII.
        val text = out.toString()
        return ByteArray(text.length) { text[it].code.toByte() }
    }

    /** [value] with at most two decimals, as PDF wants numbers (no exponent). */
    private fun number(value: Double): String {
        val hundredths = (value * 100).roundToLong()
        val sign = if (hundredths < 0) "-" else ""
        val abs = if (hundredths < 0) -hundredths else hundredths
        val whole = abs / 100
        val part = abs % 100
        return when {
            part == 0L -> "$sign$whole"
            part % 10 == 0L -> "$sign$whole.${part / 10}"
            else -> "$sign$whole.${part.toString().padStart(2, '0')}"
        }
    }
}

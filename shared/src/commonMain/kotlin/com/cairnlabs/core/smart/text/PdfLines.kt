package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.smartEntry
import com.cairnlabs.core.files.normalizedMime
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec
import com.cairnlabs.core.media.DecryptingReader
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.smartFile

/**
 * A PDF's lines in a text shard (§27.2.1, unchanged): the "picture" a PDF's corners are measured across is its pages
 * stacked top to bottom, each [PAGE_BAND] units tall, so page p holds y from p × 256 to p × 256 + 255 and a line's page
 * is its top corner's y / 256. Lines read from a page's picture keep their place on it, scaled into the page's band; a
 * text-layer line, whose place is not read, gets the page's full width and a slice of its band in reading order. Only
 * the first [MAX_PAGES] pages can be kept, far more than 2,000 lines and 65,536 bytes usually leave room for.
 */
object PdfLines {
    const val PAGE_BAND = 256
    const val MAX_PAGES = 65_536 / PAGE_BAND

    /** At most this many pages of one PDF are drawn and read as pictures (pages with no text layer). */
    const val MAX_PICTURE_PAGES = 50

    /** After this many drawings that failed because of the PDF itself ([PdfPictures.badPages]), no more of its pages are drawn. */
    const val MAX_BAD_PAGES = 2

    /** A PDF larger than this is not read: the whole file is held in memory while its text is found. */
    const val MAX_PDF_BYTES = 32 shl 20

    fun isPdf(item: ItemV2): Boolean = isPdf(item.mediaType, item.mimeType)

    fun isPdf(file: SmartFile): Boolean = isPdf(file.mediaType, file.mimeType)

    private fun isPdf(mediaType: Long, mimeType: String) = mediaType == ItemV2.MEDIA_FILE && normalizedMime(mimeType) == "application/pdf"

    /** [lines] of page [page] from its text layer, each taking a slice of the page's band. The arrays move into the result. */
    fun fromText(page: Int, lines: List<ByteArray>): List<ReadLine> {
        val top = page * PAGE_BAND
        val k = lines.size
        return lines.mapIndexed { i, text ->
            val y0 = top + i * PAGE_BAND / k
            val y1 = maxOf(y0, top + (i + 1) * PAGE_BAND / k - 1)
            ReadLine(text, intArrayOf(0, y0, 65_535, y0, 65_535, y1, 0, y1), 100)
        }
    }

    /** [lines] read from page [page]'s picture, their corners moved into its band. The text arrays move into the result. */
    fun fromPicture(page: Int, lines: List<ReadLine>): List<ReadLine> {
        val top = page * PAGE_BAND
        return lines.map { line ->
            ReadLine(line.text, IntArray(8) { i -> if (i % 2 == 0) line.corners[i] else top + (line.corners[i] shr 8) }, line.confidence)
        }
    }

    /** The page [line] is on (from 0). */
    fun pageOf(line: ReadLine): Int = minOf(line.corners[1], line.corners[3]) / PAGE_BAND

    /** True when [lines] already fill what one entry keeps (as [TextData.encode] counts). */
    fun full(lines: List<ReadLine>): Boolean =
        lines.size >= TextData.MAX_LINES || lines.sumOf { it.text.size + 8 * 3 + 2 + 12 } >= SmartShardCodec.MAX_ENTRY_BYTES
}

/** A PDF's pages as pictures, for reading the pages with no text layer. Android draws them in the decoding sandbox. */
interface PdfPictures : AutoCloseable {
    /** How many pages it has; 0 when it cannot be read. */
    val pageCount: Int

    /** Page [index] (from 0) on white, its longest side [longSide]; null when it cannot be drawn. The caller wipes it. */
    fun page(index: Int, longSide: Int): ScanArgb?

    /**
     * How many of its drawings failed because of this PDF itself (it took too long, or ended the drawing process), not
     * because pages cannot be drawn now. Text reading does not try such a PDF again ([TextModel]).
     */
    val badPages: Int get() = 0

    /** Wipes the copy of the PDF it holds. Never throws. */
    override fun close()
}

/** A PDF read whole into memory, for its text. */
object PdfBytes {
    /** [file]'s bytes, or null when it is larger than [max]. The caller wipes them. A lock mid-read throws. Worker thread. */
    fun read(file: SmartFile, max: Int = PdfLines.MAX_PDF_BYTES): ByteArray? {
        if (file.size <= 0 || file.size > max) return null
        DecryptingReader(file.open()).use { reader ->
            if (reader.size > max) return null
            val buffer = ByteArray(reader.size.toInt())
            try {
                var at = 0
                while (at < buffer.size) {
                    val n = reader.readAt(at.toLong(), buffer, at, buffer.size - at)
                    check(n > 0) { "the file ended early" }
                    at += n
                }
            } catch (e: Throwable) {
                VaultCrypto.wipe(buffer)
                throw e
            }
            return buffer
        }
    }
}

/** One page's text in "Show text", as shown on screen. */
class PdfPageText(val page: Int, val lines: List<String>)

/**
 * The text "Show text" shows for a PDF: what text reading saved for it, or, when there is none (reading is off, or this
 * PDF is not read yet), its text layer read now, in memory, with no picture reading. Strings, since a screen and the
 * clipboard take only those: they live while "Show text" is open, and are made only while the vault is open. Worker
 * thread; a lock mid-read throws.
 */
object PdfShownText {
    /** At most this much of a text layer is shown. */
    const val MAX_SHOWN_BYTES = 1 shl 20

    /** The work reading a text layer for Show text may do ([PdfText.read]): it runs on the vault's own thread. */
    const val SHOWN_WORK = 96L shl 20

    /** "Copy all" copies at most this many characters, about 256 KB as the clipboard sends them: more may not arrive. */
    const val MAX_COPY_CHARS = 128 * 1024

    /** Whether text reading has saved its result for this PDF (also when it found nothing). */
    fun isRead(vault: UnlockedVaultV2, item: ItemV2, now: Long): Boolean {
        val saved = vault.smartEntry(SmartShard.KIND_TEXT, TEXT_MODEL_ID, item.id, now) ?: return false
        VaultCrypto.wipe(saved)
        return true
    }

    fun load(vault: UnlockedVaultV2, item: ItemV2, now: Long): List<PdfPageText> {
        val saved = vault.smartEntry(SmartShard.KIND_TEXT, TEXT_MODEL_ID, item.id, now)
        if (saved != null) {
            val lines = try { TextData.decode(saved) } finally { VaultCrypto.wipe(saved) }
            try {
                if (lines.isNotEmpty()) {
                    check(!vault.isLocked) { "locked" }
                    return lines.groupBy(PdfLines::pageOf).entries.sortedBy { it.key }.map { (page, ls) -> PdfPageText(page, ls.map { it.text.decodeToString() }) }
                }
            } finally {
                lines.forEach { it.wipe() }
            }
        }
        // Not on this phone: a failure, as an unreadable file is, never "no text".
        val file = vault.smartFile(item) ?: error("the file is not on this phone")
        val pdf = PdfBytes.read(file) ?: return emptyList()
        try {
            val layer = PdfText.read(
                pdf,
                maxPages = PdfText.MAX_PAGE_COUNT,
                maxBytes = MAX_SHOWN_BYTES,
                maxLines = Int.MAX_VALUE,
                keepGoing = { !vault.isLocked },
                maxWork = SHOWN_WORK,
            )
            try {
                check(!vault.isLocked) { "locked" }
                return layer.pages.mapIndexedNotNull { i, ls -> if (ls.isEmpty()) null else PdfPageText(i, ls.map { it.decodeToString() }) }
            } finally {
                layer.wipe()
            }
        } finally {
            VaultCrypto.wipe(pdf)
        }
    }

    /** What "Copy all" copies, and whether it had to stop short at [MAX_COPY_CHARS]. */
    class CopyAll(val text: String, val cut: Boolean)

    /** Every line, a blank line between pages, at most [maxChars] characters (whole lines where it can): "Copy all". */
    fun all(pages: List<PdfPageText>, maxChars: Int = MAX_COPY_CHARS): CopyAll {
        val out = StringBuilder()
        for ((p, page) in pages.withIndex()) {
            for ((i, line) in page.lines.withIndex()) {
                val sep = if (i > 0) "\n" else if (p > 0) "\n\n" else ""
                if (out.length + sep.length + line.length > maxChars) {
                    if (out.isEmpty()) {
                        // One line longer than everything allowed: its start, never half a character.
                        var end = maxChars.coerceAtMost(line.length)
                        if (end in 1 until line.length && line[end - 1].isHighSurrogate()) end--
                        out.append(line, 0, end)
                    }
                    return CopyAll(out.toString(), cut = true)
                }
                out.append(sep).append(line)
            }
        }
        return CopyAll(out.toString(), cut = false)
    }
}

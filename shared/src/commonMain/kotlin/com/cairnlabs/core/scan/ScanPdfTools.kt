package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemPartV2
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.OpenedItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.normalizedMime
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource

/**
 * The bytes of a PDF that [ScanPdfReader] reads and [ScanPdfWriter.copyPage] copies from (P34.4): in memory
 * ([ScanPdfArrayBytes]) or a vault item read one sealed chunk at a time ([ScanPdfItemBytes]), never a file.
 */
interface ScanPdfBytes {
    val size: Long

    /** The byte at [at], 0 to 255. */
    fun get(at: Long): Int

    /** [length] bytes from [from] into [sink]. */
    fun copyTo(sink: ByteSink, from: Long, length: Long)

    /** [into].size bytes from [from] into [into]. */
    fun copyInto(into: ByteArray, from: Long) {
        for (i in into.indices) into[i] = get(from + i).toByte()
    }
}

/** A PDF held in memory; the caller owns and wipes [data]. */
class ScanPdfArrayBytes(private val data: ByteArray) : ScanPdfBytes {
    override val size: Long get() = data.size.toLong()

    override fun get(at: Long): Int = data[at.toInt()].toInt() and 0xFF

    override fun copyTo(sink: ByteSink, from: Long, length: Long) {
        require(from >= 0 && length >= 0 && from + length <= size)
        sink.write(data, from.toInt(), length.toInt())
    }
}

/**
 * A scan in the vault, read through the engine's own item read (`readChunk`): one 64 KiB chunk is decrypted at a time
 * and wiped when the next is read or on [close], so a whole PDF is never held. Closing also closes [opened]; a lock
 * closes it too, and the next read then throws. Not thread-safe: one worker at a time.
 */
class ScanPdfItemBytes(private val opened: OpenedItemV2) : ScanPdfBytes, AutoCloseable {
    override val size: Long = opened.reader.trueLength
    private var index = -1
    private var chunk: ByteArray? = null

    private fun chunk(at: Long): ByteArray {
        require(at in 0 until size) { "outside the file" }
        val wanted = (at / ContainerV2.CHUNK_SIZE).toInt()
        val held = chunk
        if (wanted == index && held != null) return held
        held?.let(VaultCrypto::wipe)
        chunk = null
        index = -1
        val read = opened.reader.readChunk(wanted)
        chunk = read
        index = wanted
        return read
    }

    override fun get(at: Long): Int = chunk(at)[(at % ContainerV2.CHUNK_SIZE).toInt()].toInt() and 0xFF

    override fun copyTo(sink: ByteSink, from: Long, length: Long) {
        require(from >= 0 && length >= 0 && from + length <= size)
        var at = from
        val end = from + length
        while (at < end) {
            val inChunk = (at % ContainerV2.CHUNK_SIZE).toInt()
            val bytes = chunk(at)
            val n = minOf((bytes.size - inChunk).toLong(), end - at).toInt()
            sink.write(bytes, inChunk, n)
            at += n
        }
    }

    override fun close() {
        chunk?.let(VaultCrypto::wipe)
        chunk = null
        index = -1
        opened.close()
    }
}

/**
 * One page of a PDF [ScanPdfWriter] made, where it lies in its file (P34.4): its picture ([kind], [width] x [height]
 * pixels, [imageLength] bytes at [imageAt]) on a [widthPt] x [heightPt] page, and its drawing ([drawingLength] bytes at
 * [drawingAt]), which also draws a watermark when [marked].
 */
class ScanPdfPage(
    val kind: ScanPdfImage.Kind,
    val width: Int,
    val height: Int,
    val widthPt: Int,
    val heightPt: Int,
    val imageAt: Long,
    val imageLength: Long,
    val drawingAt: Long,
    val drawingLength: Int,
    val marked: Boolean,
)

/** A PDF [ScanPdfWriter] made, read by [ScanPdfReader]: its pages, in order. */
class ScanPdfDocument(val pages: List<ScanPdfPage>)

/**
 * Reads **only the PDFs our own [ScanPdfWriter] made** (P32.1 and later; P34.4, plan §3.10): the exact header, the
 * catalogue and page list, page i at objects 3 + 3i with one picture and one drawing, the watermark's font and opacity
 * after the pages when any page has one, and a cross-reference table that points at every object. It walks the file
 * forward, skipping the pictures' bytes, and says where each page's picture and drawing are. Anything else (a scan
 * made before P32.1 by Android's `PdfDocument`, an imported PDF, a changed file) is refused, never guessed at. Pure
 * Kotlin; the reads never leave [ScanPdfBytes].
 */
object ScanPdfReader {
    /** The most pages a PDF of ours may have: four scans' worth (Sealed Scan's `MAX_COMBINED_PAGES`). */
    const val MAX_PAGES = ScanSession.MAX_PAGES * 4

    /** The longest drawing a page may have: the picture and a tiled watermark take a few KB. */
    private const val MAX_DRAWING = 1 shl 20

    /** The PDF's pages; null if [bytes] is not a PDF our writer made. A failed read (a lock) throws. */
    fun read(bytes: ScanPdfBytes): ScanPdfDocument? = try {
        Parser(bytes).document()
    } catch (_: NotOurs) {
        null
    }

    /**
     * How many pages the PDF says it has, from its first lines alone (one chunk): null if they are not our writer's.
     * Quick, for listing scans; [read] checks the whole file.
     */
    fun pageCount(bytes: ScanPdfBytes): Int? = try {
        Parser(bytes).head()
    } catch (_: NotOurs) {
        null
    }

    private class NotOurs : RuntimeException()

    private class Parser(private val b: ScanPdfBytes) {
        private var at = 0L

        /** Where object n starts, at index n - 1. */
        private val offsets = ArrayList<Long>()

        /** The header, the catalogue and the page list; the page count. */
        fun head(): Int {
            expect("%PDF-1.4\n%")
            for (c in intArrayOf(0xE2, 0xE3, 0xCF, 0xD3, 0x0A)) {
                if (at >= b.size || b.get(at) != c) fail()
                at++
            }
            startObject(1)
            expect("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            startObject(2)
            expect("<< /Type /Pages /Kids [")
            var n = 0
            do {
                if (n >= MAX_PAGES || number() != 3L + 3L * n) fail()
                expect(" 0 R")
                n++
            } while (accept(" "))
            expect("] /Count ")
            if (number() != n.toLong()) fail()
            expect(" >>\nendobj\n")
            return n
        }

        fun document(): ScanPdfDocument {
            val n = head()
            val shared = 3 + 3 * n
            val pages = List(n) { page(3 + 3 * it, shared) }
            if (pages.any { it.marked }) {
                startObject(shared)
                expect("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")
                startObject(shared + 1)
                expect("<< /Type /ExtGState /ca ${ScanWatermark.OPACITY} /CA ${ScanWatermark.OPACITY} >>\nendobj\n")
            }
            val xref = at
            val size = offsets.size + 1
            expect("xref\n0 $size\n0000000000 65535 f \n")
            for (offset in offsets) expect(offset.toString().padStart(10, '0') + " 00000 n \n")
            expect("trailer\n<< /Size $size /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
            if (at != b.size) fail()
            return ScanPdfDocument(pages)
        }

        private fun page(number: Int, shared: Int): ScanPdfPage {
            startObject(number)
            expect("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ")
            val widthPt = side()
            expect(" ")
            val heightPt = side()
            expect("] /Resources << /XObject << /Im0 ${number + 1} 0 R >>")
            val marked = accept(" /Font << /F1 $shared 0 R >> /ExtGState << /GS1 ${shared + 1} 0 R >>")
            expect(" >> /Contents ${number + 2} 0 R >>\nendobj\n")

            startObject(number + 1)
            expect("<< /Type /XObject /Subtype /Image /Width ")
            val width = side()
            expect(" /Height ")
            val height = side()
            expect(" ")
            val kind = ScanPdfImage.Kind.entries.firstOrNull { accept(ScanPdfWriter.imageFormat(it, width)) } ?: fail()
            expect(" /Length ")
            val imageLength = number()
            if (imageLength <= 0) fail()
            expect(" >>\nstream\n")
            val imageAt = at
            skip(imageLength)
            expect("\nendstream\nendobj\n")

            startObject(number + 2)
            expect("<< /Length ")
            val drawingLength = number()
            if (drawingLength > MAX_DRAWING) fail()
            expect(" >>\nstream\n")
            val drawingAt = at
            skip(drawingLength)
            expect("\nendstream\nendobj\n")
            // The drawing is the picture over the page and, with a watermark, the watermark's text after it.
            val picture = "q $widthPt 0 0 $heightPt 0 0 cm /Im0 Do Q"
            if (!matches(drawingAt, picture)) fail()
            if (marked) {
                val tail = drawingAt + drawingLength - "ET Q".length
                if (!matches(drawingAt + picture.length, "\nq /GS1 gs ") || tail < drawingAt + picture.length || !matches(tail, "ET Q")) fail()
            } else if (drawingLength != picture.length.toLong()) {
                fail()
            }
            return ScanPdfPage(kind, width, height, widthPt, heightPt, imageAt, imageLength, drawingAt, drawingLength.toInt(), marked)
        }

        private fun startObject(n: Int) {
            if (offsets.size != n - 1) fail()
            offsets += at
            expect("$n 0 obj\n")
        }

        /** A page side or picture size: 1 to 65,535. */
        private fun side(): Int = number().takeIf { it in 1..65_535 }?.toInt() ?: fail()

        /** A whole number as the writer prints it: digits, no sign, no leading zero. */
        private fun number(): Long {
            val start = at
            var value = 0L
            while (at < b.size && at - start < 15) {
                val c = b.get(at)
                if (c !in '0'.code..'9'.code) break
                value = value * 10 + (c - '0'.code)
                at++
            }
            val digits = at - start
            if (digits == 0L || (digits > 1 && b.get(start) == '0'.code)) fail()
            return value
        }

        private fun skip(length: Long) {
            if (length < 0 || length > b.size - at) fail()
            at += length
        }

        private fun matches(from: Long, text: String): Boolean {
            if (from < 0 || from + text.length > b.size) return false
            for (i in text.indices) if (b.get(from + i) != text[i].code) return false
            return true
        }

        private fun accept(text: String): Boolean {
            if (!matches(at, text)) return false
            at += text.length
            return true
        }

        private fun expect(text: String) {
            if (!accept(text)) fail()
        }

        private fun fail(): Nothing = throw NotOurs()
    }
}

/**
 * Combine and split on saved scans (P34.4, plan §3.10; Q7 approved by Owner 2026-12-17). Both make new PDFs, copying
 * the pages' pictures and drawings as they are ([ScanPdfWriter.copyPage], never decoded), saved as a new scan is
 * ([ScanSaver.pdfItem], `source` 5, `page_count`), and move the original(s) to Recently deleted, where they can be
 * restored. **Only PDFs our own writer made** ([ScanPdfReader]); anything else is refused.
 *
 * P34.5 fix round: the new PDFs and the move are **one engine call** ([UnlockedVaultV2.addReplacing], one index
 * commit), so a lock, a failure or a crash keeps all or nothing: never a new PDF beside originals still in place. The
 * new PDFs keep what the owner set on the original(s) ([splitParts], [combinePart]): the note, the star, the
 * auto-delete timer, the folders, and the items that attach it and the folder cover that shows it.
 *
 * Memory (rule 6: plaintext only in memory): a scan is read through the engine's own item read one 64 KiB chunk at a
 * time ([ScanPdfItemBytes]), so no whole input is held; only the PDF being made is, in a [WipingByteSink] (1 MB
 * chunks, wiped once the engine has sealed it). Combine refuses when the two files come to more than [MAX_BYTES] (the
 * scanner's 90 MB refusal, so the output never passes it) or [MAX_PAGES] pages; split makes its two PDFs one after the
 * other. So the most held at once is about 90 MB plus a chunk, the same ceiling as a scan's save.
 *
 * Every call is on the vault's worker. [stopped] is asked before each new PDF is sealed and once more just before the
 * commit (the owner left, or the vault is locking); a lock meanwhile makes the engine throw. Either way nothing new is
 * kept and the originals stay where they were.
 */
object ScanPdfTools {
    /** The most pages a combined scan may have (spec S9: "most is 120"). */
    const val MAX_PAGES = ScanPdfReader.MAX_PAGES

    /** The most bytes the scans being combined may come to: the scanner's own refusal (P18.6). */
    const val MAX_BYTES = ScanEstimate.REFUSE_BYTES

    enum class Outcome {
        DONE,

        /** Not a PDF our writer made: older than P32.1, or not the scanner's. */
        NOT_OURS,

        /** More than [MAX_PAGES] pages together. */
        TOO_MANY,

        /** More than [MAX_BYTES] together. */
        TOO_LARGE,

        /** The owner left or the vault locked: nothing was kept. */
        STOPPED,

        /** Something else went wrong: nothing was kept. */
        FAILED,
    }

    /** What a combine or split did; [made] are the new PDFs (empty unless [Outcome.DONE]). */
    class Result(val outcome: Outcome, val made: List<ItemV2> = emptyList())

    /** Some pages of one read PDF, in the order they go into the new one. */
    class Part(val bytes: ScanPdfBytes, val document: ScanPdfDocument, val pages: List<Int>)

    /** Whether [item] is a PDF made by the scanner (`source` 5); only these offer combine and split. */
    fun isScan(item: ItemV2): Boolean =
        item.source == ItemV2.SOURCE_SCANNER && item.mediaType == ItemV2.MEDIA_FILE &&
            normalizedMime(item.mimeType) == "application/pdf"

    /** [parts]' pages, in order, as one new PDF into [sink]; the number of pages. */
    fun write(parts: List<Part>, sink: ByteSink): Int {
        val count = parts.sumOf { it.pages.size }
        require(count in 1..MAX_PAGES)
        val marked = parts.any { part -> part.pages.any { part.document.pages[it].marked } }
        val writer = ScanPdfWriter(sink, count, keepsMarks = marked)
        writer.begin()
        for (part in parts) for (i in part.pages) writer.copyPage(part.document.pages[i], part.bytes)
        writer.finish()
        return count
    }

    /**
     * How many pages [item] has if it is a PDF our writer made, from its first chunk alone; null if it is not one (or
     * cannot be read). Vault worker.
     */
    fun pageCount(vault: UnlockedVaultV2, item: ItemV2): Int? {
        if (!isScan(item)) return null
        return runCatching { ScanPdfItemBytes(vault.openItem(item.id)).use(ScanPdfReader::pageCount) }.getOrNull()
    }

    /**
     * [first]'s pages then [second]'s, as one new PDF named as [first]; both originals then go to Recently deleted
     * (Sealed Scan moves, not copies). What it keeps of the two: [combinePart].
     */
    fun combine(vault: UnlockedVaultV2, first: ItemV2, second: ItemV2, now: Long, stopped: () -> Boolean = { false }): Result {
        val a = current(vault, first) ?: return Result(Outcome.FAILED)
        val b = current(vault, second) ?: return Result(Outcome.FAILED)
        if (a.id == b.id || !isScan(a) || !isScan(b)) return Result(Outcome.FAILED)
        if (a.plaintextSize + b.plaintextSize > MAX_BYTES) return Result(Outcome.TOO_LARGE)
        val made = try {
            ScanPdfItemBytes(vault.openItem(a.id)).use { aBytes ->
                ScanPdfItemBytes(vault.openItem(b.id)).use { bBytes ->
                    val aDoc = ScanPdfReader.read(aBytes) ?: return Result(Outcome.NOT_OURS)
                    val bDoc = ScanPdfReader.read(bBytes) ?: return Result(Outcome.NOT_OURS)
                    if (aDoc.pages.size + bDoc.pages.size > MAX_PAGES) return Result(Outcome.TOO_MANY)
                    val parts = listOf(Part(aBytes, aDoc, aDoc.pages.indices.toList()), Part(bBytes, bDoc, bDoc.pages.indices.toList()))
                    val part = combinePart(vault, a, b, pdf(parts, a.originalName, now, stopped))
                    vault.addReplacing(listOf(part), listOf(a.id, b.id), now) { if (stopped()) throw StoppedException() }
                }
            }
        } catch (_: Throwable) {
            return stoppedOrFailed(vault, stopped)
        }
        return Result(Outcome.DONE, made)
    }

    /**
     * Moves the pages at [moved] (from 0) out of [item] into a new PDF named as it with " (2)": two new PDFs, the pages
     * left (same name) and the pages moved, each keeping its order; the original then goes to Recently deleted. At
     * least one page must stay and one move. What they keep of the original: [splitParts].
     */
    fun split(vault: UnlockedVaultV2, item: ItemV2, moved: Set<Int>, now: Long, stopped: () -> Boolean = { false }): Result {
        val original = current(vault, item)?.takeIf(::isScan) ?: return Result(Outcome.FAILED)
        if (original.plaintextSize > MAX_BYTES) return Result(Outcome.TOO_LARGE)
        val made = try {
            ScanPdfItemBytes(vault.openItem(original.id)).use { bytes ->
                val doc = ScanPdfReader.read(bytes) ?: return Result(Outcome.NOT_OURS)
                val all = doc.pages.indices
                if (moved.isEmpty() || moved.size >= doc.pages.size || moved.any { it !in all }) return Result(Outcome.FAILED)
                // Made one after the other inside the engine call, so only one new PDF is held at a time.
                val parts = splitParts(
                    vault, original,
                    kept = pdf(listOf(Part(bytes, doc, all.filter { it !in moved })), original.originalName, now, stopped),
                    moved = pdf(listOf(Part(bytes, doc, moved.sorted())), movedName(original.originalName), now, stopped),
                )
                vault.addReplacing(parts, listOf(original.id), now) { if (stopped()) throw StoppedException() }
            }
        } catch (_: Throwable) {
            return stoppedOrFailed(vault, stopped)
        }
        return Result(Outcome.DONE, made)
    }

    /** "Scan 12 Dec.pdf" becomes "Scan 12 Dec (2).pdf": the name of the PDF the moved pages go to. */
    fun movedName(name: String): String {
        val stem = (if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(4) else name).trim()
        return stem.ifEmpty { "Scan" } + " (2).pdf"
    }

    /** A new PDF's record and its content, not yet given anything of an original: [splitParts] and [combinePart] do. */
    class NewPdf internal constructor(val item: NewItemV2, internal val content: ((ByteSource) -> Unit) -> Unit)

    /**
     * Split's two new PDFs (rule decided 2026-12-17): **both** keep [original]'s note, star, auto-delete timer and
     * folders; the items that attach it, its own attachments and a folder cover showing it go to the first, [kept].
     */
    fun splitParts(vault: UnlockedVaultV2, original: ItemV2, kept: NewPdf, moved: NewPdf): List<NewItemPartV2> {
        val folders = foldersOf(vault, listOf(original))
        fun shared(pdf: NewPdf, first: Boolean) = NewItemPartV2(
            item = pdf.item.copy(
                caption = original.caption,
                deleteAfter = original.deleteAfter,
                linkedIds = if (first) original.linkedIds else emptyList(),
            ),
            content = pdf.content,
            albumIds = folders,
            favourite = original.favourite,
            takesOver = if (first) setOf(original.id) else emptySet(),
        )
        return listOf(shared(kept, first = true), shared(moved, first = false))
    }

    /**
     * Combine's new PDF (rule decided 2026-12-17): the **earliest** auto-delete timer of the two (a timer is never
     * dropped), both notes joined by a blank line (one if only one has a note or both are the same), starred if either
     * was, the folders of both, and the attachments, the items that attach either and a folder cover showing either.
     */
    fun combinePart(vault: UnlockedVaultV2, first: ItemV2, second: ItemV2, pdf: NewPdf): NewItemPartV2 {
        val both = listOf(first, second)
        return NewItemPartV2(
            item = pdf.item.copy(
                caption = both.map { it.caption }.filter { it.isNotBlank() }.distinctBy { it.trim() }.joinToString("\n\n"),
                deleteAfter = both.map { it.deleteAfter }.filter { it > 0L }.minOrNull() ?: 0L,
                linkedIds = first.linkedIds + second.linkedIds,
            ),
            content = pdf.content,
            albumIds = foldersOf(vault, both),
            favourite = both.any { it.favourite },
            takesOver = setOf(first.id, second.id),
        )
    }

    /** [parts] as a new scan named [name]: written into a wiping buffer when the engine asks, wiped once it is sealed. */
    private fun pdf(parts: List<Part>, name: String, now: Long, stopped: () -> Boolean): NewPdf =
        NewPdf(ScanSaver.pdfItem(parts.sumOf { it.pages.size }, name, now)) { seal ->
            val sink = WipingByteSink()
            try {
                write(parts, sink)
                if (stopped()) throw StoppedException()
                seal(sink.source())
            } finally {
                sink.wipe()
            }
        }

    /** The folders (never an album: a scan is a file) any of [items] is in, in the vault's order. */
    private fun foldersOf(vault: UnlockedVaultV2, items: List<ItemV2>): List<ObjectId> {
        val wanted = items.flatMapTo(HashSet()) { it.albumIds }
        return vault.manifest.albums.filter { it.forFiles && it.id in wanted }.map { it.id }
    }

    /** [item] as the vault has it now, unless it has gone or is in Recently deleted. */
    private fun current(vault: UnlockedVaultV2, item: ItemV2): ItemV2? = vault.items.firstOrNull { it.id == item.id }

    /** Nothing was kept (the engine call is all or nothing): stopped if the vault locked or the owner left. */
    private fun stoppedOrFailed(vault: UnlockedVaultV2, stopped: () -> Boolean): Result =
        Result(if (vault.isLocked || runCatching(stopped).getOrDefault(true)) Outcome.STOPPED else Outcome.FAILED)

    private class StoppedException : RuntimeException()
}

package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * zlib's inflate (PDF's FlateDecode) of [data] from [from] to [to]: at most [maxOut] bytes, or what came out before the
 * stream broke off; null when nothing did. The result is plaintext the caller wipes; the platform's own buffers are freed,
 * not wiped. JVM and Android: `java.util.zip.Inflater`.
 */
internal expect fun pdfInflate(data: ByteArray, from: Int, to: Int, maxOut: Int): ByteArray?

/**
 * A PDF's text layer, page by page ([PdfText.read]). Each line is UTF-8 in its own array, at most
 * [TextData.MAX_LINE_BYTES]; [wipe] zero-fills them all. [pageCount] is how many pages were found in the PDF's page list, at
 * most the `maxPages` asked for, 0 when it could not be found; [pages] holds the first of them, one list of lines each
 * (empty: no text on that page).
 */
class PdfTextLayer(val pageCount: Int, val pages: List<List<ByteArray>>) {
    fun wipe() = pages.forEach { page -> page.forEach(VaultCrypto::wipe) }
}

/**
 * The words a PDF draws as text (Cairn's port of Marble Scan's `PdfText`, extended): the page list from the catalogue
 * (object streams included), each page's content streams (plain or Flate), the strings shown by Tj, TJ, ' and ", decoded
 * by the font's ToUnicode map where it has one, else as single-byte WinAnsi text. A new line starts where the text moves
 * to another line; a space where it jumps right. Form XObjects, other filters and encryption are not read: such a page has
 * no text here, and indexing reads it as a picture.
 *
 * Plaintext stays in byte arrays, never a `String` (§27.3): what it shows and what it inflates is wiped before [read]
 * returns, except the lines it hands back. Never throws on a bad file: what it cannot read is no text. Pure Kotlin.
 *
 * A hostile file cannot make it run long or hold much: at most [MAX_OBJECTS] objects are indexed (object streams' included),
 * each object is parsed once and kept while the cache has room, each stream is inflated once and kept (all of them
 * together at most [MAX_INFLATED]), a plain stream is read where it lies and never copied, and every step is paid from a
 * work budget (`maxWork`, about one unit a byte looked at), which also asks `keepGoing` as it goes.
 */
object PdfText {
    /** The most one stream inflates to, and all of a PDF's streams together. */
    const val MAX_STREAM = 8 shl 20
    const val MAX_INFLATED = 16 shl 20

    /** The most pages counted in a page list. */
    const val MAX_PAGE_COUNT = 10_000

    /** The most objects indexed in one PDF, those inside object streams included (about 100 bytes each while it reads). */
    const val MAX_OBJECTS = 250_000

    /** The work one [read] may do by default: a few seconds on a phone, several times what a normal 32 MB PDF needs. */
    const val MAX_WORK = 256L shl 20

    /** Parsed objects kept for reuse: at most this many, from at most this many bytes of the file. */
    private const val MAX_CACHED = 50_000
    private const val MAX_CACHED_BYTES = 4 shl 20

    /** How often, in work units, `keepGoing` is asked. */
    private const val CHECK_EVERY = 1L shl 16

    /** A page with fewer letters and digits than this is read as a picture too (a scan with a stamp of text). */
    const val ENOUGH_CHARACTERS = 20

    fun isPdf(bytes: ByteArray): Boolean = indexOf(bytes, PDF_MARK, 0, min(bytes.size, 1024)) >= 0

    /**
     * The text of the first [maxPages] pages, stopping once [maxBytes] of text or [maxLines] lines are out, [maxWork] is
     * spent, or [keepGoing] says no (then what was read so far). Leaves [pdf] to the caller.
     */
    fun read(
        pdf: ByteArray,
        maxPages: Int = PdfLines.MAX_PAGES,
        maxBytes: Int = 1 shl 20,
        maxLines: Int = TextData.MAX_LINES,
        keepGoing: () -> Boolean = { true },
        maxWork: Long = MAX_WORK,
    ): PdfTextLayer {
        val doc = Doc(pdf, Budget(maxWork, keepGoing))
        val out = ArrayList<List<ByteArray>>()
        try {
            if (!isPdf(pdf) || maxPages <= 0) return PdfTextLayer(0, emptyList())
            doc.index()
            val pages = doc.pages(min(maxPages, MAX_PAGE_COUNT))
            var bytes = 0
            var lines = 0
            for (page in pages) {
                if (out.size >= maxPages || bytes >= maxBytes || lines >= maxLines || doc.stopped || !keepGoing()) break
                val text = doc.pageText(page, maxLines - lines, maxBytes - bytes)
                out += text
                bytes += text.sumOf { it.size }
                lines += text.size
            }
            return PdfTextLayer(pages.size, out)
        } catch (e: Exception) {
            return PdfTextLayer(out.size, out)
        } finally {
            doc.wipe()
        }
    }

    /** How many objects [pdf]'s index holds (tests of [MAX_OBJECTS]). */
    internal fun indexedObjects(pdf: ByteArray): Int {
        val doc = Doc(pdf, Budget(MAX_WORK) { true })
        return try {
            doc.index()
            doc.objects.size
        } catch (e: Exception) {
            doc.objects.size
        } finally {
            doc.wipe()
        }
    }

    /** True when [lines] hold at least [ENOUGH_CHARACTERS] letters and digits (each non-ASCII character counts as one). */
    fun enough(lines: List<ByteArray>): Boolean {
        var n = 0
        for (line in lines) for (b in line) {
            val c = b.toInt() and 0xFF
            if (c in 0x30..0x39 || c in 0x41..0x5A || c in 0x61..0x7A || c >= 0xC0) n++
            if (n >= ENOUGH_CHARACTERS) return true
        }
        return false
    }

    // ---- The objects -----------------------------------------------------------------------------------------------

    private val PDF_MARK = "%PDF-".encodeToByteArray()
    private val OBJ = "obj".encodeToByteArray()
    private val ENDOBJ = "endobj".encodeToByteArray()
    private val STREAM = "stream".encodeToByteArray()
    private val ENDSTREAM = "endstream".encodeToByteArray()
    private val ROOT = "/Root".encodeToByteArray()

    private val TYPE = name("Type")
    private val PAGE = name("Page")
    private val PAGES = name("Pages")
    private val KIDS = name("Kids")
    private val CONTENTS = name("Contents")
    private val RESOURCES = name("Resources")
    private val FONT = name("Font")
    private val FILTER = name("Filter")
    private val FLATE = name("FlateDecode")
    private val FL = name("Fl")
    private val LENGTH = name("Length")
    private val OBJSTM = name("ObjStm")
    private val N = name("N")
    private val FIRST = name("First")
    private val SUBTYPE = name("Subtype")
    private val TYPE0 = name("Type0")
    private val TO_UNICODE = name("ToUnicode")
    private val FIRST_CHAR = name("FirstChar")
    private val WIDTHS = name("Widths")
    private val DESCENDANTS = name("DescendantFonts")
    private val W = name("W")
    private val DW = name("DW")
    private val ENCRYPT = "/Encrypt".encodeToByteArray()

    private fun name(s: String) = Key(s.encodeToByteArray())

    /** A PDF name, compared by its bytes. Names are the file's structure (/Type, /F1), never text it shows. */
    private class Key(val b: ByteArray) {
        override fun equals(other: Any?) = other is Key && other.b.contentEquals(b)
        override fun hashCode() = b.contentHashCode()
    }

    private sealed interface Obj
    private class Num(val v: Double) : Obj
    private class Name(val key: Key) : Obj
    private class Str(val b: ByteArray) : Obj
    private class Arr(val items: List<Obj>) : Obj
    private class Dict(val map: Map<Key, Obj>) : Obj {
        operator fun get(k: Key) = map[k]
    }
    private class Ref(val num: Int) : Obj
    private class Word(val b: ByteArray) : Obj

    /** Where an object's body is: [start] to [end] of [buf]; a stream's data from [dataStart] to [dataEnd]. */
    private class Loc(val buf: ByteArray, val start: Int, val end: Int, val dataStart: Int = -1, val dataEnd: Int = -1) {
        /** The bytes its dictionary or value can take: up to a stream's data, never the data itself. */
        val headSize: Int get() = (if (dataStart >= 0) dataStart else end) - start
    }

    /** Bytes [from] to [to] of [buf]: a stream's data, read where it lies. */
    private class Span(val buf: ByteArray, val from: Int, val to: Int)

    private class Page(val dict: Dict, val resources: Dict?)

    private class Font(val twoByte: Boolean, val unicode: Map<Int, IntArray>?, val codeBytes: Int, val width: (Int) -> Double)

    /** Thrown when the work budget is spent or `keepGoing` says no. Carries nothing. */
    private class Stop : Exception()

    /** The work one read may do; asks [keepGoing] every [CHECK_EVERY] units. */
    private class Budget(private var left: Long, private val keepGoing: () -> Boolean) {
        private var sinceCheck = 0L

        fun spend(n: Long) {
            val cost = max(n, 0L) + 1
            left -= cost
            sinceCheck += cost
            if (left < 0) throw Stop()
            if (sinceCheck >= CHECK_EVERY) {
                sinceCheck = 0
                if (!keepGoing()) throw Stop()
            }
        }
    }

    private class Doc(val pdf: ByteArray, val budget: Budget) {
        val objects = HashMap<Int, Loc>()
        private val made = ArrayList<ByteArray>()
        private var inflated = 0
        private val parsed = HashMap<Int, Obj?>()
        private var cachedBytes = 0
        private val streams = HashMap<Int, Span?>()
        private val cmaps = HashMap<Int, Pair<Map<Int, IntArray>, Int>?>()

        /** Fonts by object number, or by the dictionary itself when it is written inside another object. */
        private val fonts = HashMap<Any, Font?>()

        /** The budget ran out, or `keepGoing` said no, while a page was read. */
        var stopped = false
            private set

        fun wipe() {
            made.forEach(VaultCrypto::wipe)
            made.clear()
            streams.clear()
        }

        /**
         * Every `n g obj` in the file, walked forward over stream data; a later one replaces an earlier. Then object streams.
         * At most [MAX_OBJECTS] in all.
         */
        fun index() {
            var i = 0
            while (true) {
                val at = indexOf(pdf, OBJ, i, pdf.size)
                if (at < 0) break
                budget.spend((at + 3 - i).toLong())
                i = at + 3
                val num = objectNumber(pdf, at) ?: continue
                if (at + 3 < pdf.size && !isDelimiter(pdf[at + 3])) continue
                if (objects.size >= MAX_OBJECTS && num !in objects) break
                val lex = Lexer(pdf, at + 3, pdf.size, keepStrings = false)
                val head = lex.value(0)
                lex.skipSpace()
                var dataStart = -1
                var dataEnd = -1
                var endSearch = lex.pos
                if (head is Dict && lex.startsWith(STREAM) && !lex.startsWith(ENDSTREAM)) {
                    var d = lex.pos + STREAM.size
                    if (d < pdf.size && pdf[d] == '\r'.code.toByte()) d++
                    if (d < pdf.size && pdf[d] == '\n'.code.toByte()) d++
                    val declared = (head[LENGTH] as? Num)?.v?.toLong()
                    val byLength = declared?.takeIf { it in 0..(pdf.size - d).toLong() }?.let { d + it.toInt() }
                    val end = if (byLength != null && startsAfterSpace(pdf, byLength, ENDSTREAM)) byLength else {
                        val e = indexOf(pdf, ENDSTREAM, d, pdf.size)
                        if (e < 0) pdf.size else trimEol(pdf, d, e)
                    }
                    dataStart = d
                    dataEnd = end
                    endSearch = end
                }
                val close = indexOf(pdf, ENDOBJ, endSearch, pdf.size)
                val end = if (close < 0) pdf.size else close
                objects[num] = Loc(pdf, at + 3, end, dataStart, dataEnd)
                val next = max(i, if (close < 0) end else close + ENDOBJ.size)
                budget.spend((next - i).toLong())
                i = next
            }
            // Compressed objects (PDF 1.5): an object written plainly comes first.
            for ((streamNum, loc) in objects.entries.toList()) {
                if (loc.dataStart < 0) continue
                if (objects.size >= MAX_OBJECTS) break
                val dict = value(streamNum) as? Dict ?: continue
                if ((dict[TYPE] as? Name)?.key != OBJSTM) continue
                val data = stream(streamNum, loc, dict) ?: continue
                val size = data.to - data.from
                val count = (dict[N] as? Num)?.v?.toInt() ?: continue
                val first = (dict[FIRST] as? Num)?.v?.toInt() ?: continue
                if (count !in 1..100_000 || first !in 0..size) continue
                budget.spend(first.toLong())
                val head = Lexer(data.buf, data.from, data.from + first, false)
                val pairs = ArrayList<Pair<Int, Int>>()
                while (pairs.size < count) {
                    val n = (head.value(0) as? Num)?.v?.toInt() ?: break
                    val off = (head.value(0) as? Num)?.v?.toInt() ?: break
                    pairs += n to off
                }
                for ((k, pair) in pairs.withIndex()) {
                    if (objects.size >= MAX_OBJECTS) break
                    val s = first + pair.second
                    val e = if (k + 1 < pairs.size) first + pairs[k + 1].second else size
                    if (s in 0..size && e in s..size && pair.first !in objects) objects[pair.first] = Loc(data.buf, data.from + s, data.from + e)
                }
            }
        }

        /** Object [num]'s value, parsed once and kept while the cache has room. */
        fun value(num: Int): Obj? {
            if (num in parsed) return parsed[num]
            val loc = objects[num] ?: return null
            budget.spend(loc.headSize.toLong())
            val v = Lexer(loc.buf, loc.start, loc.end, false).value(0)
            if (parsed.size < MAX_CACHED && cachedBytes + loc.headSize <= MAX_CACHED_BYTES) {
                parsed[num] = v
                cachedBytes += loc.headSize
            }
            return v
        }

        fun resolve(o: Obj?): Obj? {
            var cur = o
            var hops = 0
            while (cur is Ref && hops++ < 16) cur = value(cur.num)
            return if (cur is Ref) null else cur
        }

        /** The first [limit] pages in order: from the catalogue's tree, else every /Type /Page by object number. */
        fun pages(limit: Int): List<Page> {
            val out = ArrayList<Page>()
            // An encrypted PDF's strings and streams are ciphertext: no text layer.
            budget.spend(pdf.size.toLong())
            if (lastIndexOf(pdf, ENCRYPT) >= 0) return out
            budget.spend(pdf.size.toLong())
            val root = lastIndexOf(pdf, ROOT).takeIf { it >= 0 }?.let { Lexer(pdf, it + ROOT.size, pdf.size, false).value(0) }
            val catalog = resolve(root) as? Dict
            val tree = catalog?.get(PAGES)
            if (tree != null) walk(tree, null, 0, HashSet(), out, limit)
            if (out.isEmpty()) {
                for (n in objects.keys.sorted()) {
                    if (out.size >= limit) break
                    val d = value(n) as? Dict ?: continue
                    if ((d[TYPE] as? Name)?.key == PAGE) out += Page(d, resolve(d[RESOURCES]) as? Dict)
                }
            }
            return out
        }

        private fun walk(node: Obj, inherited: Dict?, depth: Int, seen: HashSet<Int>, out: ArrayList<Page>, limit: Int) {
            if (depth > 32 || out.size >= limit) return
            budget.spend(1)
            if (node is Ref && !seen.add(node.num)) return
            val d = resolve(node) as? Dict ?: return
            val resources = (resolve(d[RESOURCES]) as? Dict) ?: inherited
            val kids = resolve(d[KIDS]) as? Arr
            val type = (d[TYPE] as? Name)?.key
            if (type == PAGES || (type != PAGE && kids != null)) {
                for (kid in kids?.items.orEmpty()) {
                    if (out.size >= limit) return
                    walk(kid, resources, depth + 1, seen, out, limit)
                }
            } else {
                out += Page(d, resources)
            }
        }

        /**
         * Stream [num]'s data: where it lies when it has no filter, inflated (once, then kept) when it is Flate; null for
         * any other filter, or when the PDF's streams have already inflated to [MAX_INFLATED].
         */
        private fun stream(num: Int, loc: Loc, dict: Dict): Span? {
            if (num in streams) return streams[num]
            val made = streamData(loc, dict)
            streams[num] = made
            return made
        }

        private fun streamData(loc: Loc, dict: Dict): Span? {
            if (loc.dataStart < 0 || loc.dataEnd < loc.dataStart) return null
            val declared = resolve(dict[FILTER])
            val filter = if (declared is Arr) {
                if (declared.items.size > 1) return null
                declared.items.firstOrNull()?.let(::resolve)
            } else {
                declared
            }
            return when {
                filter == null -> Span(loc.buf, loc.dataStart, loc.dataEnd)
                filter is Name && (filter.key == FLATE || filter.key == FL) -> {
                    if (inflated >= MAX_INFLATED) return null
                    val room = min(MAX_STREAM, MAX_INFLATED - inflated)
                    budget.spend((loc.dataEnd - loc.dataStart).toLong())
                    val out = pdfInflate(loc.buf, loc.dataStart, loc.dataEnd, room) ?: return null
                    made += out
                    inflated += out.size
                    budget.spend(out.size.toLong())
                    Span(out, 0, out.size)
                }
                else -> null
            }
        }

        fun streamOf(o: Obj?): Span? {
            val num = (o as? Ref)?.num ?: return null
            if (num in streams) return streams[num]
            val loc = objects[num] ?: return null
            val dict = value(num) as? Dict ?: return null
            return stream(num, loc, dict)
        }

        /**
         * Page [page]'s lines, at most [maxLines] lines and about [maxBytes] bytes. When the budget runs out midway: what was
         * read so far, and [stopped].
         */
        fun pageText(page: Page, maxLines: Int, maxBytes: Int): List<ByteArray> {
            // Each font name is looked up once a page, however often the page switches to it.
            var fontDict: Dict? = null
            var fontDictRead = false
            val pageFonts = HashMap<Key, Font?>()
            val reader = ContentReader(maxLines, maxBytes) { key ->
                if (key in pageFonts) {
                    pageFonts[key]
                } else {
                    if (!fontDictRead) {
                        fontDictRead = true
                        fontDict = resolve(page.resources?.get(FONT)) as? Dict
                    }
                    fontDict?.get(key)?.let(::font).also { pageFonts[key] = it }
                }
            }
            try {
                val contents = page.dict[CONTENTS]
                val parts: List<Obj> = when (val c = if (contents is Ref) contents else resolve(contents)) {
                    is Arr -> c.items
                    is Ref -> (value(c.num) as? Arr)?.items ?: listOf(c)
                    else -> emptyList()
                }
                for (part in parts.take(64)) {
                    if (reader.full) break
                    val data = streamOf(part) ?: continue
                    budget.spend((data.to - data.from).toLong())
                    reader.read(data)
                }
            } catch (e: Stop) {
                stopped = true
            } catch (e: Exception) {
                // What it read before the fault stays.
            }
            return reader.finish()
        }

        private fun font(o: Obj): Font? {
            val id: Any = (o as? Ref)?.num ?: o
            if (id in fonts) return fonts[id]
            val built = try {
                buildFont(resolve(o) as? Dict)
            } catch (e: Stop) {
                throw e
            } catch (e: Exception) {
                null
            }
            fonts[id] = built
            return built
        }

        private fun buildFont(d: Dict?): Font? {
            d ?: return null
            val type0 = (d[SUBTYPE] as? Name)?.key == TYPE0
            val unicode = cmapOf(d[TO_UNICODE])
            if (type0) {
                val desc = (resolve(d[DESCENDANTS]) as? Arr)?.items?.firstOrNull()?.let(::resolve) as? Dict
                val dw = (resolve(desc?.get(DW)) as? Num)?.v ?: 1000.0
                val widths = HashMap<Int, Double>()
                (resolve(desc?.get(W)) as? Arr)?.items?.let { cidWidths(it, widths) }
                return Font(true, unicode?.first, unicode?.second ?: 2) { code -> widths[code] ?: dw }
            }
            val first = (resolve(d[FIRST_CHAR]) as? Num)?.v?.toInt() ?: 0
            val list = (resolve(d[WIDTHS]) as? Arr)?.items?.also { budget.spend(it.size.toLong()) }?.map { (resolve(it) as? Num)?.v ?: 0.0 } ?: emptyList()
            return Font(false, unicode?.first, unicode?.second ?: 1) { code -> list.getOrNull(code - first)?.takeIf { it > 0 } ?: 500.0 }
        }

        /** A ToUnicode map, parsed once for each stream however many fonts share it. */
        private fun cmapOf(o: Obj?): Pair<Map<Int, IntArray>, Int>? {
            val num = (o as? Ref)?.num ?: return null
            if (num in cmaps) return cmaps[num]
            val data = streamOf(o)
            val map = data?.let {
                budget.spend((it.to - it.from).toLong())
                CMap.parse(it)
            }
            cmaps[num] = map
            return map
        }

        /** A CID font's /W: `c [w1 w2 …]` or `c1 c2 w`. */
        private fun cidWidths(items: List<Obj>, out: HashMap<Int, Double>) {
            var i = 0
            while (i < items.size && out.size < 70_000) {
                budget.spend(1)
                val c = (resolve(items[i]) as? Num)?.v?.toInt() ?: return
                val next = resolve(items.getOrNull(i + 1))
                if (next is Arr) {
                    budget.spend(next.items.size.toLong())
                    next.items.forEachIndexed { k, w -> (resolve(w) as? Num)?.v?.let { out[c + k] = it } }
                    i += 2
                } else {
                    val last = (next as? Num)?.v?.toInt() ?: return
                    val w = (resolve(items.getOrNull(i + 2)) as? Num)?.v ?: return
                    if (last - c in 0..65_535) {
                        budget.spend((last - c).toLong())
                        for (k in c..last) out[k] = w
                    }
                    i += 3
                }
            }
        }
    }

    // ---- Content streams -------------------------------------------------------------------------------------------

    /**
     * Shown text, line by line. Text space is followed through Tm, Td, TD, T*, cm, q and Q, as far as line breaks need.
     * Stops reading ([full]) once [maxLines] lines or [maxBytes] bytes of text are out.
     */
    private class ContentReader(private val maxLines: Int, private val maxBytes: Int, private val fontOf: (Key) -> Font?) {
        private val lines = ArrayList<ByteArray>()
        private var bytes = 0

        /** As many lines or bytes as it may give: the rest of the page is not read. */
        var full = maxLines <= 0 || maxBytes <= 0
            private set
        private val line = Bytes()
        private var ctm = identity()
        private val stack = ArrayList<DoubleArray>()
        private var tm = identity()
        private var tlm = identity()
        private var font: Font? = null
        private var size = 1.0
        private var charSpace = 0.0
        private var wordSpace = 0.0
        private var scale = 1.0
        private var leading = 0.0
        private var moved = true
        private var lastY = Double.NaN
        private var endX = 0.0

        fun read(data: Span) {
            val lex = Lexer(data.buf, data.from, data.to, keepStrings = true)
            val ops = ArrayList<Obj>()
            try {
                while (!full) {
                    lex.skipSpace()
                    if (lex.pos >= lex.end) break
                    val v = lex.value(0) ?: continue
                    if (v !is Word) {
                        if (ops.size < 64) ops += v else wipeObj(v)
                        continue
                    }
                    operator(v.b, ops, lex)
                    ops.forEach(::wipeObj)
                    ops.clear()
                }
            } finally {
                ops.forEach(::wipeObj)
            }
        }

        fun finish(): List<ByteArray> {
            if (!full) endLine()
            line.wipe()
            return lines
        }

        private fun num(ops: List<Obj>, fromEnd: Int): Double = (ops.getOrNull(ops.size - fromEnd) as? Num)?.v ?: 0.0

        private fun operator(op: ByteArray, ops: List<Obj>, lex: Lexer) {
            when (opCode(op)) {
                Op.BT -> { tm = identity(); tlm = identity(); moved = true }
                Op.ET -> Unit
                Op.LQ -> if (stack.size < 64) stack += ctm.copyOf()
                Op.UQ -> if (stack.isNotEmpty()) ctm = stack.removeAt(stack.size - 1)
                Op.CM -> if (ops.size >= 6) ctm = times(DoubleArray(6) { num(ops, 6 - it) }, ctm)
                Op.TM -> if (ops.size >= 6) { tlm = DoubleArray(6) { num(ops, 6 - it) }; tm = tlm.copyOf(); moved = true }
                Op.TD -> moveBy(num(ops, 2), num(ops, 1))
                Op.TDL -> { leading = -num(ops, 1); moveBy(num(ops, 2), num(ops, 1)) }
                Op.TSTAR -> nextLine()
                Op.TL -> leading = num(ops, 1)
                Op.TC -> charSpace = num(ops, 1)
                Op.TW -> wordSpace = num(ops, 1)
                Op.TZ -> scale = num(ops, 1) / 100.0
                Op.TF -> {
                    size = num(ops, 1).takeIf { it != 0.0 } ?: 1.0
                    font = (ops.getOrNull(ops.size - 2) as? Name)?.key?.let(fontOf)
                }
                Op.TJ -> (ops.lastOrNull() as? Str)?.let { show(listOf(it)) }
                Op.TJA -> (ops.lastOrNull() as? Arr)?.let { show(it.items) }
                Op.QUOTE -> { nextLine(); (ops.lastOrNull() as? Str)?.let { show(listOf(it)) } }
                Op.DQUOTE -> {
                    wordSpace = num(ops, 3); charSpace = num(ops, 2)
                    nextLine(); (ops.lastOrNull() as? Str)?.let { show(listOf(it)) }
                }
                Op.ID -> lex.skipInlineImage()
            }
        }

        private fun moveBy(tx: Double, ty: Double) {
            tlm = times(doubleArrayOf(1.0, 0.0, 0.0, 1.0, tx, ty), tlm)
            tm = tlm.copyOf()
            moved = true
        }

        private fun nextLine() {
            moveBy(0.0, -leading)
            endLine()
        }

        /** Where text space's origin is on the page now. */
        private fun at(): Pair<Double, Double> {
            val x = tm[4]; val y = tm[5]
            return (ctm[0] * x + ctm[2] * y + ctm[4]) to (ctm[1] * x + ctm[3] * y + ctm[5])
        }

        private fun em(): Double = abs(size * tm[3] * ctm[3]).takeIf { it > 0.01 } ?: abs(size * tm[0] * ctm[0]).coerceAtLeast(1.0)

        private fun show(items: List<Obj>) {
            val (x, y) = at()
            val em = em()
            if (moved) {
                if (!lastY.isNaN() && abs(y - lastY) > max(0.3 * em, 0.5)) endLine()
                else if (!lastY.isNaN() && x < endX - 2 * em) endLine()
                else if (!lastY.isNaN() && x - endX > 0.15 * em) line.space()
                moved = false
            }
            for (item in items) {
                when (item) {
                    is Str -> advance(decode(item.b))
                    is Num -> {
                        // A shift back of more than a fifth of an em is a space between words.
                        if (-item.v / 1000.0 > 0.2) line.space()
                        tmAdvance(-item.v / 1000.0 * size * scale)
                    }
                    else -> Unit
                }
            }
            lastY = y
            endX = at().first
        }

        private fun advance(width: Double) = tmAdvance(width)

        private fun tmAdvance(tx: Double) {
            tm[4] += tx * tm[0]
            tm[5] += tx * tm[1]
        }

        /** Appends [b]'s characters to the line; the width it takes, in text space. */
        private fun decode(b: ByteArray): Double {
            val f = font
            var width = 0.0
            val step = if (f?.twoByte == true) 2 else f?.codeBytes ?: 1
            var i = 0
            while (i + step <= b.size) {
                var code = 0
                for (k in 0 until step) code = (code shl 8) or (b[i + k].toInt() and 0xFF)
                i += step
                val mapped = f?.unicode?.get(code)
                when {
                    mapped != null -> mapped.forEach { line.codePoint(it) }
                    f?.twoByte == true -> Unit
                    else -> singleByte(code)?.let { line.codePoint(it) }
                }
                width += ((f?.width?.invoke(code) ?: 500.0) / 1000.0 * size + charSpace + if (step == 1 && code == 32) wordSpace else 0.0) * scale
            }
            return width
        }

        private fun endLine() {
            if (full) {
                line.take()?.let(VaultCrypto::wipe)
                return
            }
            line.take()?.let {
                lines += it
                bytes += it.size
                if (lines.size >= maxLines || bytes >= maxBytes) full = true
            }
        }
    }

    /** WinAnsi: ASCII, Latin-1 above 0xA0, and the common punctuation between; nothing for control codes. */
    private fun singleByte(c: Int): Int? = when (c) {
        in 0x20..0x7E -> c
        in 0xA0..0xFF -> c
        0x80 -> 0x20AC
        0x85 -> 0x2026
        0x91 -> 0x2018
        0x92 -> 0x2019
        0x93 -> 0x201C
        0x94 -> 0x201D
        0x95 -> 0x2022
        0x96 -> 0x2013
        0x97 -> 0x2014
        0x99 -> 0x2122
        else -> null
    }

    private fun wipeObj(o: Obj) {
        when (o) {
            is Str -> VaultCrypto.wipe(o.b)
            is Arr -> o.items.forEach(::wipeObj)
            is Dict -> o.map.values.forEach(::wipeObj)
            else -> Unit
        }
    }

    private fun identity() = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

    /** [m] × [n], PDF's row-vector order. */
    private fun times(m: DoubleArray, n: DoubleArray) = doubleArrayOf(
        m[0] * n[0] + m[1] * n[2], m[0] * n[1] + m[1] * n[3],
        m[2] * n[0] + m[3] * n[2], m[2] * n[1] + m[3] * n[3],
        m[4] * n[0] + m[5] * n[2] + n[4], m[4] * n[1] + m[5] * n[3] + n[5],
    )

    /** An operator of one or two letters as a number (never text from the page); -1 for a longer one. */
    private fun opCode(b: ByteArray): Int = if (b.size > 2) -1 else b.fold(0) { a, x -> (a shl 8) or (x.toInt() and 0xFF) }

    private fun opCode(s: kotlin.String): Int = s.fold(0) { a, c -> (a shl 8) or c.code }

    private object Op {
        val BT = opCode("BT")
        val ET = opCode("ET")
        val LQ = opCode("q")
        val UQ = opCode("Q")
        val CM = opCode("cm")
        val TM = opCode("Tm")
        val TD = opCode("Td")
        val TDL = opCode("TD")
        val TSTAR = opCode("T*")
        val TL = opCode("TL")
        val TC = opCode("Tc")
        val TW = opCode("Tw")
        val TZ = opCode("Tz")
        val TF = opCode("Tf")
        val TJ = opCode("Tj")
        val TJA = opCode("TJ")
        val QUOTE = opCode("'")
        val DQUOTE = opCode("\"")
        val ID = opCode("ID")
    }

    /** A line being built as UTF-8; growing copies are wiped. */
    private class Bytes {
        private var b = ByteArray(128)
        private var n = 0

        fun space() {
            if (n > 0 && b[n - 1] != ' '.code.toByte()) put(' '.code)
        }

        fun codePoint(cp: Int) {
            when {
                cp == 0x09 || cp == 0x0A || cp == 0x0D -> space()
                cp < 0x20 || cp == 0x7F || cp in 0xD800..0xDFFF || cp > 0x10FFFF -> Unit
                cp < 0x80 -> put(cp)
                cp < 0x800 -> { put(0xC0 or (cp shr 6)); put(0x80 or (cp and 0x3F)) }
                cp < 0x10000 -> { put(0xE0 or (cp shr 12)); put(0x80 or ((cp shr 6) and 0x3F)); put(0x80 or (cp and 0x3F)) }
                else -> {
                    put(0xF0 or (cp shr 18)); put(0x80 or ((cp shr 12) and 0x3F)); put(0x80 or ((cp shr 6) and 0x3F)); put(0x80 or (cp and 0x3F))
                }
            }
        }

        private fun put(v: Int) {
            // A line never keeps more than this ([take] cuts it), so a page that never ends a line holds no more.
            if (n >= TextData.MAX_LINE_BYTES + 8) return
            if (n == b.size) {
                val bigger = b.copyOf(b.size * 2)
                VaultCrypto.wipe(b)
                b = bigger
            }
            b[n++] = v.toByte()
        }

        /** The line, trimmed and cut into whole UTF-8 pieces of at most [TextData.MAX_LINE_BYTES]; null when blank. */
        fun take(): ByteArray? {
            var s = 0
            var e = n
            while (s < e && b[s] == ' '.code.toByte()) s++
            while (e > s && b[e - 1] == ' '.code.toByte()) e--
            val out = if (e > s) b.copyOfRange(s, min(e, s + TextData.MAX_LINE_BYTES)) else null
            b.fill(0, 0, n)
            n = 0
            if (out == null) return null
            if (e - s <= TextData.MAX_LINE_BYTES) return out
            // Over the limit: keep the first piece up to a character's start, drop the rest (rare: a line of 1 KB).
            var cut = out.size
            while (cut > 0 && (out[cut - 1].toInt() and 0xC0) == 0x80) cut--
            if (cut > 0 && (out[cut - 1].toInt() and 0xFF) >= 0xC0) cut--
            return out.copyOf(cut).also { VaultCrypto.wipe(out) }
        }

        fun wipe() = VaultCrypto.wipe(b)
    }

    // ---- ToUnicode ---------------------------------------------------------------------------------------------------

    private object CMap {
        private val BEGIN_CHAR = "beginbfchar".encodeToByteArray()
        private val BEGIN_RANGE = "beginbfrange".encodeToByteArray()
        private val END_CHAR = "endbfchar".encodeToByteArray()
        private val END_RANGE = "endbfrange".encodeToByteArray()

        /** Each code to its characters, and the code's length in bytes (from its entries); null when none. */
        fun parse(data: Span): Pair<Map<Int, IntArray>, Int>? {
            val map = HashMap<Int, IntArray>()
            var codeBytes = 0
            val lex = Lexer(data.buf, data.from, data.to, keepStrings = true)
            val ops = ArrayList<Obj>()
            var mode = 0
            while (map.size < 100_000) {
                lex.skipSpace()
                if (lex.pos >= lex.end) break
                val v = lex.value(0) ?: continue
                if (v is Word) {
                    when {
                        v.b.contentEquals(BEGIN_CHAR) -> mode = 1
                        v.b.contentEquals(BEGIN_RANGE) -> mode = 2
                        v.b.contentEquals(END_CHAR) || v.b.contentEquals(END_RANGE) -> mode = 0
                    }
                    ops.clear()
                    continue
                }
                ops += v
                if (mode == 1 && ops.size == 2) {
                    val src = ops[0] as? Str
                    val dst = ops[1] as? Str
                    if (src != null && dst != null && src.b.size in 1..2) {
                        codeBytes = max(codeBytes, src.b.size)
                        map[code(src.b)] = utf16(dst.b)
                    }
                    ops.clear()
                } else if (mode == 2 && ops.size == 3) {
                    val lo = ops[0] as? Str
                    val hi = ops[1] as? Str
                    if (lo != null && hi != null && lo.b.size in 1..2) {
                        codeBytes = max(codeBytes, lo.b.size)
                        val a = code(lo.b)
                        val z = min(code(hi.b), a + 65_535)
                        when (val dst = ops[2]) {
                            is Str -> {
                                val base = utf16(dst.b)
                                if (base.isNotEmpty()) for (c in a..z) map[c] = base.copyOf().also { it[it.size - 1] += c - a }
                            }
                            is Arr -> dst.items.forEachIndexed { k, d -> if (a + k <= z) (d as? Str)?.let { map[a + k] = utf16(it.b) } }
                            else -> Unit
                        }
                    }
                    ops.clear()
                }
            }
            return if (map.isEmpty()) null else map to max(codeBytes, 1)
        }

        private fun code(b: ByteArray): Int = b.fold(0) { acc, x -> (acc shl 8) or (x.toInt() and 0xFF) }

        /** UTF-16BE to code points. */
        private fun utf16(b: ByteArray): IntArray {
            val out = ArrayList<Int>()
            var i = 0
            while (i + 1 < b.size) {
                val u = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                i += 2
                if (u in 0xD800..0xDBFF && i + 1 < b.size) {
                    val l = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                    if (l in 0xDC00..0xDFFF) {
                        out += 0x10000 + ((u - 0xD800) shl 10) + (l - 0xDC00)
                        i += 2
                        continue
                    }
                }
                out += u
            }
            if (b.size == 1) out += b[0].toInt() and 0xFF
            return out.toIntArray()
        }
    }

    // ---- Tokens ------------------------------------------------------------------------------------------------------

    private class Lexer(val b: ByteArray, var pos: Int, val end: Int, val keepStrings: Boolean) {
        fun skipSpace() {
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                if (c == '%'.code) {
                    while (pos < end && b[pos] != '\n'.code.toByte() && b[pos] != '\r'.code.toByte()) pos++
                } else if (isSpace(c)) pos++ else return
            }
        }

        fun startsWith(word: ByteArray): Boolean = pos + word.size <= end && (word.indices).all { b[pos + it] == word[it] }

        /** One object, or an operator as a [Word]; null at the end or on a closing bracket. */
        fun value(depth: Int): Obj? {
            skipSpace()
            if (pos >= end) return null
            val c = b[pos].toInt() and 0xFF
            return when {
                c == '/'.code -> Name(Key(nameBytes()))
                c == '('.code -> Str(literal())
                c == '<'.code && pos + 1 < end && b[pos + 1] == '<'.code.toByte() -> { pos += 2; dict(depth) }
                c == '<'.code -> Str(hex())
                c == '['.code -> { pos++; array(depth) }
                c == ']'.code || c == '>'.code || c == '}'.code || c == '{'.code || c == ')'.code -> { pos++; if (c == '{'.code || c == '}'.code) Word(byteArrayOf(c.toByte())) else null }
                c == '+'.code || c == '-'.code || c == '.'.code || c in '0'.code..'9'.code -> number()
                else -> Word(word())
            }
        }

        private fun array(depth: Int): Obj {
            val items = ArrayList<Obj>()
            while (true) {
                skipSpace()
                if (pos >= end) break
                if (b[pos] == ']'.code.toByte()) { pos++; break }
                if (depth > 32 || items.size > 100_000) { pos++; continue }
                val v = value(depth + 1) ?: continue
                items += v
            }
            return Arr(items)
        }

        private fun dict(depth: Int): Obj {
            val map = HashMap<Key, Obj>()
            while (true) {
                skipSpace()
                if (pos >= end) break
                if (b[pos] == '>'.code.toByte()) { pos += if (pos + 1 < end && b[pos + 1] == '>'.code.toByte()) 2 else 1; break }
                if (depth > 32) { pos++; continue }
                val k = value(depth + 1) ?: continue
                if (k !is Name) continue
                val v = value(depth + 1) ?: continue
                map[k.key] = v
            }
            return Dict(map)
        }

        private fun number(): Obj {
            val start = pos
            var v = 0.0
            var neg = false
            var frac = 0.0
            var div = 1.0
            var dot = false
            var digits = 0
            if (b[pos] == '-'.code.toByte()) { neg = true; pos++ } else if (b[pos] == '+'.code.toByte()) pos++
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                if (c in '0'.code..'9'.code) {
                    digits++
                    if (dot) { div *= 10; frac = frac * 10 + (c - '0'.code) } else if (v < 1e15) v = v * 10 + (c - '0'.code)
                } else if (c == '.'.code && !dot) dot = true else break
                pos++
            }
            if (digits == 0) { if (pos == start) pos++; return Num(0.0) }
            val n = (v + frac / div).let { if (neg) -it else it }
            // `n g R`: a reference.
            if (!dot && !neg && n <= Int.MAX_VALUE) {
                val save = pos
                skipSpace()
                val genStart = pos
                while (pos < end && b[pos].toInt() in '0'.code..'9'.code) pos++
                if (pos > genStart) {
                    skipSpace()
                    if (pos < end && b[pos] == 'R'.code.toByte() && (pos + 1 >= end || isDelimiter(b[pos + 1]))) {
                        pos++
                        return Ref(n.toInt())
                    }
                }
                pos = save
            }
            return Num(n)
        }

        private fun nameBytes(): ByteArray {
            pos++
            val out = ArrayList<Byte>()
            while (pos < end && !isDelimiter(b[pos]) && out.size < 127) {
                val c = b[pos]
                if (c == '#'.code.toByte() && pos + 2 < end) {
                    val h = hexValue(b[pos + 1]) * 16 + hexValue(b[pos + 2])
                    if (h >= 0) { out += h.toByte(); pos += 3; continue }
                }
                out += c
                pos++
            }
            while (pos < end && !isDelimiter(b[pos])) pos++
            return out.toByteArray()
        }

        private fun word(): ByteArray {
            val start = pos
            while (pos < end && !isDelimiter(b[pos])) pos++
            if (pos == start) pos++
            return b.copyOfRange(start, min(pos, start + 16))
        }

        private fun literal(): ByteArray {
            pos++
            val out = Growing(keepStrings)
            var depth = 1
            while (pos < end) {
                val c = b[pos].toInt() and 0xFF
                pos++
                when (c) {
                    '\\'.code -> {
                        if (pos >= end) break
                        val e = b[pos].toInt() and 0xFF
                        pos++
                        when (e) {
                            'n'.code -> out.put(0x0A); 'r'.code -> out.put(0x0D); 't'.code -> out.put(0x09)
                            'b'.code -> out.put(0x08); 'f'.code -> out.put(0x0C)
                            '\r'.code -> if (pos < end && b[pos] == '\n'.code.toByte()) pos++
                            '\n'.code -> Unit
                            in '0'.code..'7'.code -> {
                                var v = e - '0'.code
                                var k = 0
                                while (k < 2 && pos < end && (b[pos].toInt() and 0xFF) in '0'.code..'7'.code) { v = v * 8 + (b[pos] - '0'.code.toByte()); pos++; k++ }
                                out.put(v and 0xFF)
                            }
                            else -> out.put(e)
                        }
                    }
                    '('.code -> { depth++; out.put(c) }
                    ')'.code -> { depth--; if (depth == 0) return out.done(); out.put(c) }
                    else -> out.put(c)
                }
            }
            return out.done()
        }

        private fun hex(): ByteArray {
            pos++
            val out = Growing(keepStrings)
            var high = -1
            while (pos < end) {
                val c = b[pos]
                pos++
                if (c == '>'.code.toByte()) break
                val v = hexValue(c)
                if (v < 0) continue
                if (high < 0) high = v else { out.put(high * 16 + v); high = -1 }
            }
            if (high >= 0) out.put(high * 16)
            return out.done()
        }

        /** After `ID`: past an inline image's bytes to its `EI`. */
        fun skipInlineImage() {
            pos++
            while (pos + 2 <= end) {
                if (b[pos] == 'E'.code.toByte() && b[pos + 1] == 'I'.code.toByte() && isSpace(b[pos - 1].toInt() and 0xFF) &&
                    (pos + 2 == end || isDelimiter(b[pos + 2]))
                ) {
                    pos += 2
                    return
                }
                pos++
            }
            pos = end
        }
    }

    /** A string's bytes; in a dictionary (keepStrings false) dropped, since nothing there is needed. */
    private class Growing(private val keep: Boolean) {
        private var b = ByteArray(if (keep) 32 else 0)
        private var n = 0

        fun put(v: Int) {
            if (!keep || n >= 65_536) return
            if (n == b.size) {
                val bigger = b.copyOf(b.size * 2)
                VaultCrypto.wipe(b)
                b = bigger
            }
            b[n++] = v.toByte()
        }

        fun done(): ByteArray = if (n == b.size) b else b.copyOf(n).also { VaultCrypto.wipe(b) }
    }

    private fun hexValue(c: Byte): Int = when (val v = c.toInt() and 0xFF) {
        in '0'.code..'9'.code -> v - '0'.code
        in 'a'.code..'f'.code -> v - 'a'.code + 10
        in 'A'.code..'F'.code -> v - 'A'.code + 10
        else -> -1
    }

    private fun isSpace(c: Int) = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32

    private fun isDelimiter(c: Byte): Boolean {
        val v = c.toInt() and 0xFF
        return isSpace(v) || v == '('.code || v == ')'.code || v == '<'.code || v == '>'.code || v == '['.code ||
            v == ']'.code || v == '{'.code || v == '}'.code || v == '/'.code || v == '%'.code
    }

    /** The object number before `n g obj` ending at [at], or null if the bytes before it are not two numbers. */
    private fun objectNumber(b: ByteArray, at: Int): Int? {
        var p = at - 1
        if (p < 0 || !isSpace(b[p].toInt() and 0xFF)) return null
        while (p >= 0 && isSpace(b[p].toInt() and 0xFF)) p--
        val genEnd = p
        while (p >= 0 && b[p].toInt() in '0'.code..'9'.code) p--
        if (p == genEnd || p < 0 || !isSpace(b[p].toInt() and 0xFF)) return null
        while (p >= 0 && isSpace(b[p].toInt() and 0xFF)) p--
        val numEnd = p
        while (p >= 0 && b[p].toInt() in '0'.code..'9'.code) p--
        if (p == numEnd || numEnd - p > 9) return null
        if (p >= 0 && !isDelimiter(b[p])) return null
        var n = 0
        for (k in p + 1..numEnd) n = n * 10 + (b[k] - '0'.code.toByte())
        return n
    }

    private fun startsAfterSpace(b: ByteArray, from: Int, word: ByteArray): Boolean {
        var p = from
        while (p < b.size && isSpace(b[p].toInt() and 0xFF)) p++
        return p + word.size <= b.size && word.indices.all { b[p + it] == word[it] }
    }

    private fun trimEol(b: ByteArray, start: Int, end: Int): Int {
        var e = end
        if (e > start && b[e - 1] == '\n'.code.toByte()) e--
        if (e > start && b[e - 1] == '\r'.code.toByte()) e--
        return e
    }

    internal fun indexOf(hay: ByteArray, needle: ByteArray, from: Int, to: Int): Int {
        if (needle.isEmpty()) return from
        val first = needle[0]
        var i = max(from, 0)
        val last = to - needle.size
        outer@ while (i <= last) {
            if (hay[i] != first) { i++; continue }
            for (k in 1 until needle.size) if (hay[i + k] != needle[k]) { i++; continue@outer }
            return i
        }
        return -1
    }

    private fun lastIndexOf(hay: ByteArray, needle: ByteArray): Int {
        var i = hay.size - needle.size
        outer@ while (i >= 0) {
            for (k in needle.indices) if (hay[i + k] != needle[k]) { i--; continue@outer }
            return i
        }
        return -1
    }
}

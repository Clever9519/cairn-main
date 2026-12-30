package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.scan.ScanArgb
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PP-OCR's two networks (a text finder and a line reader), adapted from Marble Scan's `OcrModels` (P34's source). The
 * Android side runs them with ONNX Runtime; everything around them is plain Kotlin, tested on the JVM with a fake.
 */
interface OcrModels {
    /** What the reader can output, in its own order, without the CTC blank. Model vocabulary, not private. */
    val characters: List<String>

    /** Text probability (0 to 1) for each pixel of a [1, 3, height, width] input. */
    fun detect(input: FloatArray, height: Int, width: Int): FloatArray

    /** Reads [count] lines from a [count, 3, 48, width] input. */
    fun recognize(input: FloatArray, count: Int, width: Int): RecOutput

    fun close() {}
}

/** For each line and time step, the best class and its probability: [count * steps] values. */
class RecOutput(val steps: Int, val index: IntArray, val prob: FloatArray)

/**
 * One line read from a picture. [text] is UTF-8 and never a `String`, so a lock can zero it (§27.3). [corners] are the
 * line's four corners, clockwise from its top left, as x, y pairs from 0 to 65535 across the picture (after its EXIF turn).
 */
class ReadLine(val text: ByteArray, val corners: IntArray, val confidence: Int) {
    fun wipe() = VaultCrypto.wipe(text)
}

/**
 * Reads every line of text in a picture: find the lines, cut each out straight, read it, keep the lines the reader is
 * sure about. Marble Scan's `PageOcr` with two changes: what is read goes into byte arrays, never a `String`, and a
 * sideways page is read the right way round.
 *
 * A line that stands up in the picture says nothing of which end it starts at, so the [turned] lines are read both ways,
 * down the picture and up it, and the way the reader is surer of over all of them together is kept for them all. A
 * picture without such lines is read once, as it is.
 */
class PageReader(
    private val models: OcrModels,
    private val finder: TextFinder = TextFinder(maxSide = READ_SIDE),
    private val minScore: Float = MIN_SCORE,
    /**
     * The first look, at [QUICK_SIDE]: a picture where it finds no line is taken as having none, and the full look is
     * skipped. Most photos have no text, and this look costs about a quarter of the full one. Null: always the full look.
     */
    private val quick: TextFinder? = TextFinder(maxSide = QUICK_SIDE),
) {
    /** CTC classes: 0 is the blank, then the model's characters, then a space; each as its UTF-8 bytes. */
    private val classes: Array<ByteArray> =
        (listOf("") + models.characters + " ").map { it.encodeToByteArray() }.toTypedArray()

    /** Lines in reading order. [keepGoing] is asked between batches; a false ends the read with what it has wiped. */
    fun read(img: ScanArgb, keepGoing: () -> Boolean = { true }): List<ReadLine> {
        if (img.width < 16 || img.height < 16) return emptyList()
        if (quick != null && max(img.width, img.height) > QUICK_SIDE && !hasLines(quick, img)) return emptyList()
        if (!keepGoing()) return emptyList()
        val input = finder.prepare(img)
        val prob = try {
            models.detect(input.data, input.height, input.width)
        } finally {
            input.data.fill(0f)
        }
        val boxes = finder.boxes(prob, input)
        prob.fill(0f)
        if (boxes.isEmpty() || !keepGoing()) return emptyList()

        // Each box is cut out once; a turned one twice, first as read down the picture, then (from boxes.size on) up it.
        val turned = turned(boxes)
        val again = boxes.indices.filter { turned[it] }
        val cuts = boxes.mapIndexed { i, b -> if (turned[i] && !goesDown(b.corners)) otherWay(b.corners) else b.corners } +
            again.map { i -> boxes[i].corners.let { if (goesDown(it)) otherWay(it) else it } }

        // Similar widths go together, so little of each batch is padding.
        val ratios = cuts.map(::ratio)
        val order = cuts.indices.sortedBy { ratios[it] }
        val batch = if (classes.size > 2000) 1 else 6
        val read = arrayOfNulls<Pair<ByteArray, Float>>(cuts.size)
        try {
            for (start in order.indices step batch) {
                if (!keepGoing()) {
                    read.forEach { it?.first?.let(VaultCrypto::wipe) }
                    return emptyList()
                }
                val ids = order.subList(start, min(order.size, start + batch))
                // PaddleOCR pads every line to at least 320 x 48, as the reader was trained.
                val maxRatio = max(REC_MIN_WIDTH.toFloat() / REC_HEIGHT, ids.maxOf { ratios[it] })
                val width = min(REC_MAX_WIDTH, ceil(REC_HEIGHT * maxRatio).toInt())
                val lines = FloatArray(ids.size * 3 * REC_HEIGHT * width)
                ids.forEachIndexed { n, id -> cutLine(img, cuts[id], ratios[id], width, lines, n) }
                val out = models.recognize(lines, ids.size, width)
                lines.fill(0f)
                ids.forEachIndexed { n, id -> read[id] = decode(out, n) }
                out.index.fill(0)
            }
        } catch (e: Throwable) {
            read.forEach { it?.first?.let(VaultCrypto::wipe) }
            throw e
        }

        // One way for all turned lines: a line alone can be surer of itself upside down. Longer lines count for more.
        fun sure(cut: Int) = (read[cut]?.second ?: 0f) * ratios[cut]
        val up = again.indices.sumOf { sure(boxes.size + it).toDouble() } > again.sumOf { sure(it).toDouble() }
        val chosen = IntArray(boxes.size) { it }
        again.forEachIndexed { n, i ->
            val second = boxes.size + n
            if (up) chosen[i] = second
            read[if (up) i else second]?.first?.let(VaultCrypto::wipe)
        }

        val kept = ArrayList<Kept>()
        boxes.indices.forEach { i ->
            val (text, score) = read[chosen[i]] ?: return@forEach
            val clean = trim(text)
            if (clean !== text) VaultCrypto.wipe(text)
            if (clean.isEmpty() || score < minScore) {
                VaultCrypto.wipe(clean)
                return@forEach
            }
            val c = cuts[chosen[i]]
            val corners = IntArray(8) { k -> unit(if (k % 2 == 0) c[k] / img.width else c[k] / img.height) }
            kept += Kept(ReadLine(clean, corners, (score * 100).roundToInt().coerceIn(0, 100)), turned[i], length(c))
        }
        // The page stands as most of what was read on it does, so noise the reader dropped has no say.
        val sideways = kept.filter { it.turned }.sumOf { it.length.toDouble() } > kept.filter { !it.turned }.sumOf { it.length.toDouble() }
        val own = kept.filter { it.turned == sideways }.mapTo(HashSet()) { it.line }
        return readingOrder(kept.map { it.line }, if (!sideways) PageTurn.UPRIGHT else if (up) PageTurn.UP else PageTurn.DOWN) { it in own }
    }

    private class Kept(val line: ReadLine, val turned: Boolean, val length: Float)

    /** True when [f] finds any line in [img]. */
    private fun hasLines(f: TextFinder, img: ScanArgb): Boolean {
        val input = f.prepare(img)
        val prob = try {
            models.detect(input.data, input.height, input.width)
        } finally {
            input.data.fill(0f)
        }
        return try {
            f.boxes(prob, input).isNotEmpty()
        } finally {
            prob.fill(0f)
        }
    }

    /** Writes one line, 48 pixels high, into slot [n] of the batch, then zero padding. */
    private fun cutLine(img: ScanArgb, c: FloatArray, ratio: Float, width: Int, out: FloatArray, n: Int) {
        val w = min(width, max(1, ceil(REC_HEIGHT * ratio).toInt()))
        val plane = REC_HEIGHT * width
        val base = n * 3 * plane
        Resample.quad(img, c, w, REC_HEIGHT) { x, y, r, g, b ->
            val i = y * width + x
            out[base + i] = b / 127.5f - 1f
            out[base + plane + i] = g / 127.5f - 1f
            out[base + 2 * plane + i] = r / 127.5f - 1f
        }
    }

    /** Greedy CTC: merge repeats, drop blanks; the score is the mean of the kept characters. Straight into bytes. */
    internal fun decode(out: RecOutput, n: Int): Pair<ByteArray, Float> {
        var size = 0
        var prev = -1
        for (t in 0 until out.steps) {
            val k = out.index[n * out.steps + t]
            if (k != prev && k != 0 && k < classes.size) size += classes[k].size
            prev = k
        }
        val text = ByteArray(size)
        var at = 0
        var sum = 0f
        var kept = 0
        prev = -1
        for (t in 0 until out.steps) {
            val k = out.index[n * out.steps + t]
            if (k != prev && k != 0 && k < classes.size) {
                classes[k].copyInto(text, at)
                at += classes[k].size
                sum += out.prob[n * out.steps + t]
                kept++
            }
            prev = k
        }
        return text to if (kept == 0) 0f else sum / kept
    }

    /** How the lines of a page run in the picture: to the right, or down or up it when the page lies on its side. */
    internal enum class PageTurn { UPRIGHT, DOWN, UP }

    companion object {
        /** On a page of level lines, how much longer than high a standing box is before it counts as a line: not a lone "1" or "l". */
        private const val TURNED_RATIO = 3f

        private fun length(c: FloatArray) = hypot(c[2] - c[0], c[3] - c[1])

        /** The box stands up more than it lies. */
        private fun standing(c: FloatArray) = kotlin.math.abs(c[3] - c[1]) > kotlin.math.abs(c[2] - c[0])

        private fun goesDown(c: FloatArray) = c[3] > c[1]

        /** The same box, read from its other end. */
        private fun otherWay(c: FloatArray) = FloatArray(8) { c[(it + 4) % 8] }

        /** Which of [boxes] are read both ways: the standing ones where most of the text stands, else only clear lines. */
        private fun turned(boxes: List<FoundBox>): BooleanArray {
            val standing = BooleanArray(boxes.size) { standing(boxes[it].corners) }
            val most = boxes.indices.sumOf { i -> length(boxes[i].corners).toDouble() * if (standing[i]) 1 else -1 } > 0
            return BooleanArray(boxes.size) { standing[it] && (most || ratio(boxes[it].corners) >= TURNED_RATIO) }
        }

        /** Width to height of the line's box. */
        private fun ratio(c: FloatArray): Float {
            val h = hypot(c[6] - c[0], c[7] - c[1])
            return if (h <= 0f) 1f else length(c) / h
        }

        /** Pictures are read with the text finder at this size: small print on a whole page needs it. */
        const val READ_SIDE = 1920

        /** The first look's longest side (see `quick`). On a PC its finder takes 0.37 s here against 1.5 s at [READ_SIDE]. */
        const val QUICK_SIDE = 960
        const val REC_HEIGHT = 48
        const val REC_MIN_WIDTH = 320
        const val REC_MAX_WIDTH = 3200
        const val MIN_SCORE = 0.5f

        /** [text] without spaces at either end: the same array when there are none, else a new one. */
        internal fun trim(text: ByteArray): ByteArray {
            var a = 0
            var b = text.size
            while (a < b && text[a] == SPACE) a++
            while (b > a && text[b - 1] == SPACE) b--
            return if (a == 0 && b == text.size) text else text.copyOfRange(a, b)
        }

        private const val SPACE = ' '.code.toByte()

        /** A fraction of the picture as 0 to 65535. */
        internal fun unit(f: Float): Int = (f * 65535f).roundToInt().coerceIn(0, 65535)

        /**
         * Top to bottom, then left to right inside a row (Marble Scan's `OcrLayout.rows`). A crooked photo slopes every
         * row the same way, so rows are found after taking that common slope out.
         *
         * On a page on its side ([turn]) top, bottom, left and right are the page's own, not the picture's. [own]: the lines
         * that run as the page does; only they say how it slopes.
         */
        internal fun readingOrder(lines: List<ReadLine>, turn: PageTurn = PageTurn.UPRIGHT, own: (ReadLine) -> Boolean = { true }): List<ReadLine> {
            if (lines.size < 2) return lines
            // Each line's corners as they are once the page is turned upright.
            val places = lines.associateWith { onPage(it.corners, turn) }
            fun at(l: ReadLine) = places.getValue(l)
            fun cx(l: ReadLine) = at(l).let { (it[0] + it[2] + it[4] + it[6]) / 4f }
            fun cy(l: ReadLine) = at(l).let { (it[1] + it[3] + it[5] + it[7]) / 4f }
            fun height(l: ReadLine) = at(l).let { hypot((it[6] - it[0]).toFloat(), (it[7] - it[1]).toFloat()) }
            fun left(l: ReadLine) = at(l).let { min(it[0], it[6]) }
            val slopes = lines.filter(own).mapNotNull { l ->
                val c = at(l)
                val dx = (c[2] - c[0]).toFloat()
                if (dx > 6f) (c[3] - c[1]) / dx else null
            }.sorted()
            val slope = if (slopes.isEmpty()) 0f else slopes[slopes.size / 2].coerceIn(-0.6f, 0.6f)
            fun level(l: ReadLine) = cy(l) - slope * cx(l)
            val rows = ArrayList<MutableList<ReadLine>>()
            for (l in lines.sortedBy { level(it) }) {
                val row = rows.lastOrNull()
                if (row != null) {
                    val rowY = row.sumOf { level(it).toDouble() }.toFloat() / row.size
                    val h = min(height(l), row.minOf { height(it) })
                    if (kotlin.math.abs(level(l) - rowY) < h * 0.5f) { row += l; continue }
                }
                rows += mutableListOf(l)
            }
            return rows.flatMap { r -> r.sortedBy { left(it) } }
        }

        private fun onPage(c: IntArray, turn: PageTurn): IntArray = when (turn) {
            PageTurn.UPRIGHT -> c
            // The page's top is at the picture's right.
            PageTurn.DOWN -> IntArray(8) { k -> if (k % 2 == 0) c[k + 1] else 65535 - c[k - 1] }
            // The page's top is at the picture's left.
            PageTurn.UP -> IntArray(8) { k -> if (k % 2 == 0) 65535 - c[k + 1] else c[k - 1] }
        }
    }
}

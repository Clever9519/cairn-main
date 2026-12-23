package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A box on a page, as shares of its width and height (0 to 1), left, top, right, bottom. */
data class MarkBox(val l: Float, val t: Float, val r: Float, val b: Float) {
    val width get() = r - l
    val height get() = b - t

    /** Inside the page, with left before right and top before bottom. */
    fun normalised(): MarkBox {
        val a = min(l, r).coerceIn(0f, 1f); val c = max(l, r).coerceIn(0f, 1f)
        val d = min(t, b).coerceIn(0f, 1f); val e = max(t, b).coerceIn(0f, 1f)
        return MarkBox(a, d, c, e)
    }

    fun moved(dx: Float, dy: Float): MarkBox {
        val x = dx.coerceIn(-l, 1f - r)
        val y = dy.coerceIn(-t, 1f - b)
        return MarkBox(l + x, t + y, r + x, b + y)
    }

    fun contains(x: Float, y: Float) = x in l..r && y in t..b

    /** The same box after the page turns a quarter clockwise. */
    fun turnedCw() = MarkBox(1f - b, l, 1f - t, r)

    /** The same box after the page turns a quarter anticlockwise. */
    fun turnedCcw() = MarkBox(t, 1f - r, b, 1f - l)
}

/**
 * Something drawn onto a finished page: a black box over what should not be seen, or the
 * person's signature. Marks are burned into the page's pixels when it is saved, so what is
 * under a black box is gone from the saved page. From Sealed Scan (P34).
 */
sealed interface PageMark {
    val box: MarkBox

    fun withBox(box: MarkBox): PageMark

    /** The same mark after the page turns a quarter clockwise. */
    fun turnedCw(): PageMark

    fun turnedCcw(): PageMark

    data class Hide(override val box: MarkBox) : PageMark {
        override fun withBox(box: MarkBox) = copy(box = box)
        override fun turnedCw() = Hide(box.turnedCw())
        override fun turnedCcw() = Hide(box.turnedCcw())
    }

    /** [quarter] is how many quarter turns clockwise the signature is drawn at inside its box. */
    data class Sign(val signature: Signature, override val box: MarkBox, val quarter: Int = 0, val ink: Int = INK) : PageMark {
        override fun withBox(box: MarkBox) = copy(box = box)
        override fun turnedCw() = copy(box = box.turnedCw(), quarter = (quarter + 1) and 3)
        override fun turnedCcw() = copy(box = box.turnedCcw(), quarter = (quarter + 3) and 3)
    }

    companion object {
        /** Dark blue-black, like a pen. */
        const val INK = 0xFF1B2440.toInt()
    }
}

/**
 * A signature drawn with a finger: strokes of points, each point as shares (0 to 1) of the
 * signature's own box, whose width over height is [aspect]. Unlike Sealed Scan it is never stored (P34 plan §3.2,
 * Q5): no text form.
 */
class Signature(val strokes: List<FloatArray>, val aspect: Float) {
    init { require(aspect > 0f) }

    val isEmpty get() = strokes.none { it.size >= 2 }

    /** Zeroes every point (P34: a signature lives in memory for one scan only and is wiped when it ends). */
    fun wipe() {
        for (stroke in strokes) stroke.fill(0f)
    }

    override fun equals(other: Any?): Boolean =
        other is Signature && other.aspect == aspect && other.strokes.size == strokes.size &&
            strokes.indices.all { strokes[it].contentEquals(other.strokes[it]) }

    override fun hashCode(): Int = strokes.fold(aspect.hashCode()) { h, s -> 31 * h + s.contentHashCode() }

    companion object {
        /** Most points kept per stroke, so a long squiggle stays small. */
        private const val MAX_POINTS = 600

        /**
         * Makes a signature from strokes drawn on a pad, in the pad's own pixels (x, y, x, y...). The box
         * is the drawing's bounds with a little room for the pen. Null when nothing was drawn.
         */
        fun fromDrawing(strokes: List<FloatArray>, pen: Float): Signature? {
            val used = strokes.filter { it.size >= 2 }
            if (used.isEmpty()) return null
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (s in used) {
                var i = 0
                while (i + 1 < s.size) { x0 = min(x0, s[i]); x1 = max(x1, s[i]); y0 = min(y0, s[i + 1]); y1 = max(y1, s[i + 1]); i += 2 }
            }
            val pad = pen.coerceAtLeast(1f)
            x0 -= pad; y0 -= pad; x1 += pad; y1 += pad
            val w = max(x1 - x0, 1f); val h = max(y1 - y0, 1f)
            val out = used.map { s ->
                val n = s.size / 2
                val step = max(1, (n + MAX_POINTS - 1) / MAX_POINTS)
                val keep = (0 until n step step).toMutableList()
                if (keep.last() != n - 1) keep += n - 1
                val pts = FloatArray(keep.size * 2)
                keep.forEachIndexed { j, k -> pts[2 * j] = (s[2 * k] - x0) / w; pts[2 * j + 1] = (s[2 * k + 1] - y0) / h }
                pts
            }
            return Signature(out, w / h)
        }
    }
}

/** Burns marks into a page and keeps them in place when the page turns. */
object PageMarks {
    /** Pen width as a share of the signature's upright height. */
    const val PEN = 0.045f

    /** The marks as they sit on the page before [turns] quarter turns clockwise were made. */
    fun unturn(marks: List<PageMark>, turns: Int): List<PageMark> {
        var m = marks
        repeat(turns and 3) { m = m.map { it.turnedCcw() } }
        return m
    }

    /** Draws [marks] onto [img] in place. */
    fun draw(img: ScanArgb, marks: List<PageMark>) {
        for (m in marks) when (m) {
            is PageMark.Hide -> hide(img, m.box)
            is PageMark.Sign -> sign(img, m)
        }
    }

    /** Solid black over the box, out to whole pixels so no edge of what is under it shows. */
    fun hide(img: ScanArgb, box: MarkBox) {
        val b = box.normalised()
        val x0 = floor(b.l * img.width).toInt().coerceIn(0, img.width)
        val x1 = ceil(b.r * img.width).toInt().coerceIn(0, img.width)
        val y0 = floor(b.t * img.height).toInt().coerceIn(0, img.height)
        val y1 = ceil(b.b * img.height).toInt().coerceIn(0, img.height)
        for (y in y0 until y1) img.px.fill(BLACK, y * img.width + x0, y * img.width + x1)
    }

    private const val BLACK = 0xFF000000.toInt()

    /** Where a point of the upright signature lands inside the box, as shares of the box. */
    internal fun place(sx: Float, sy: Float, quarter: Int): Pair<Float, Float> = when (quarter and 3) {
        1 -> (1f - sy) to sx
        2 -> (1f - sx) to (1f - sy)
        3 -> sy to (1f - sx)
        else -> sx to sy
    }

    /** Draws the signature's strokes, smooth-edged, in its ink. */
    fun sign(img: ScanArgb, m: PageMark.Sign) {
        val b = m.box.normalised()
        val bx = b.l * img.width; val by = b.t * img.height
        val bw = b.width * img.width; val bh = b.height * img.height
        if (bw < 2f || bh < 2f) return
        val upright = if (m.quarter and 1 == 0) bh else bw
        val r = max(0.8f, upright * PEN / 2f)
        val x0 = floor(bx - r - 1).toInt().coerceIn(0, img.width)
        val y0 = floor(by - r - 1).toInt().coerceIn(0, img.height)
        val x1 = ceil(bx + bw + r + 1).toInt().coerceIn(0, img.width)
        val y1 = ceil(by + bh + r + 1).toInt().coerceIn(0, img.height)
        val cw = x1 - x0; val ch = y1 - y0
        if (cw <= 0 || ch <= 0) return
        val cover = FloatArray(cw * ch)
        fun point(s: FloatArray, i: Int): Pair<Float, Float> {
            val (u, v) = place(s[i], s[i + 1], m.quarter)
            return (bx + u * bw - x0) to (by + v * bh - y0)
        }
        for (s in m.signature.strokes) {
            if (s.size < 2) continue
            var (px, py) = point(s, 0)
            if (s.size == 2) { capsule(cover, cw, ch, px, py, px, py, r); continue }
            var i = 2
            while (i + 1 < s.size) {
                val (qx, qy) = point(s, i)
                capsule(cover, cw, ch, px, py, qx, qy, r)
                px = qx; py = qy
                i += 2
            }
        }
        val ir = (m.ink shr 16) and 0xFF; val ig = (m.ink shr 8) and 0xFF; val ib = m.ink and 0xFF
        for (y in 0 until ch) for (x in 0 until cw) {
            val a = cover[y * cw + x]
            if (a <= 0f) continue
            val i = (y0 + y) * img.width + x0 + x
            val c = img.px[i]
            val k = a.coerceAtMost(1f)
            val nr = (((c shr 16) and 0xFF) * (1 - k) + ir * k).roundToInt()
            val ng = (((c shr 8) and 0xFF) * (1 - k) + ig * k).roundToInt()
            val nb = ((c and 0xFF) * (1 - k) + ib * k).roundToInt()
            img.px[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        cover.fill(0f)
    }

    /** Coverage of a round-ended line of radius [r], kept as the most each pixel is covered. */
    private fun capsule(cover: FloatArray, w: Int, h: Int, ax: Float, ay: Float, bx: Float, by: Float, r: Float) {
        val minX = max(0, floor(min(ax, bx) - r - 1).toInt()); val maxX = min(w - 1, ceil(max(ax, bx) + r + 1).toInt())
        val minY = max(0, floor(min(ay, by) - r - 1).toInt()); val maxY = min(h - 1, ceil(max(ay, by) + r + 1).toInt())
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        for (y in minY..maxY) for (x in minX..maxX) {
            val cx = x + 0.5f; val cy = y + 0.5f
            val t = if (len2 < 1e-6f) 0f else (((cx - ax) * dx + (cy - ay) * dy) / len2).coerceIn(0f, 1f)
            val ex = ax + t * dx - cx; val ey = ay + t * dy - cy
            val d = sqrt(ex * ex + ey * ey)
            val a = r + 0.5f - d
            if (a > 0f) { val i = y * w + x; if (a > cover[i]) cover[i] = a }
        }
    }

    /** True when the two boxes overlap by any amount. */
    fun overlaps(a: MarkBox, b: MarkBox) = a.l < b.r && b.l < a.r && a.t < b.b && b.t < a.b

    internal fun near(a: Float, b: Float) = abs(a - b) < 1e-4f
}

/**
 * Puts two pages on one white A4 page, one above the other: an ID card's front and back. The sheet is Cairn's High
 * size (1,654 x 2,339), not Sealed's 300 dpi A4 (2,480 x 3,508, 35 MB): P34 plan §4.
 */
object CardSheet {
    const val WIDTH = ScanMath.MAX_SIDE
    const val HEIGHT = ScanMath.HIGH_SIDE

    fun combine(top: ScanArgb, bottom: ScanArgb, width: Int = WIDTH, height: Int = HEIGHT): ScanArgb {
        val px = IntArray(width * height) { WHITE }
        val out = ScanArgb(px, width, height)
        val slotW = (width * 0.7f).roundToInt()
        val slotH = (height * 0.4f).roundToInt()
        val gap = (height * 0.04f).roundToInt()
        val a = fit(top, slotW, slotH)
        val b = fit(bottom, slotW, slotH)
        val total = a.height + gap + b.height
        val y0 = (height - total) / 2
        paste(out, a, (width - a.width) / 2, y0)
        paste(out, b, (width - b.width) / 2, y0 + a.height + gap)
        // The two shrunk sides are plaintext copies; [top] and [bottom] are the caller's to wipe.
        a.wipe()
        b.wipe()
        return out
    }

    private const val WHITE = 0xFFFFFFFF.toInt()

    /** The picture scaled to fit inside w by h, keeping its shape, as a new picture (the caller wipes it). */
    fun fit(img: ScanArgb, w: Int, h: Int): ScanArgb {
        val s = min(w.toFloat() / img.width, h.toFloat() / img.height)
        val ow = max(1, (img.width * s).roundToInt()); val oh = max(1, (img.height * s).roundToInt())
        return resize(img, ow, oh)
    }

    /** Area-averaged when shrinking, bilinear when growing. */
    fun resize(img: ScanArgb, ow: Int, oh: Int): ScanArgb {
        if (ow == img.width && oh == img.height) return ScanArgb(img.px.copyOf(), ow, oh)
        val out = IntArray(ow * oh)
        val sx = img.width.toFloat() / ow; val sy = img.height.toFloat() / oh
        if (sx >= 1f && sy >= 1f) {
            for (y in 0 until oh) {
                val ya = (y * sy).toInt(); val yb = max(ya + 1, min(img.height, ((y + 1) * sy).toInt()))
                for (x in 0 until ow) {
                    val xa = (x * sx).toInt(); val xb = max(xa + 1, min(img.width, ((x + 1) * sx).toInt()))
                    var r = 0L; var g = 0L; var bl = 0L; var n = 0
                    for (yy in ya until yb) { val o = yy * img.width; for (xx in xa until xb) { val c = img.px[o + xx]; r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF; n++ } }
                    out[y * ow + x] = (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (bl / n).toInt()
                }
            }
        } else {
            for (y in 0 until oh) {
                val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, img.height - 1f)
                val y0 = fy.toInt(); val y1 = min(y0 + 1, img.height - 1); val ty = fy - y0
                for (x in 0 until ow) {
                    val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, img.width - 1f)
                    val x0 = fx.toInt(); val x1 = min(x0 + 1, img.width - 1); val tx = fx - x0
                    val c00 = img.px[y0 * img.width + x0]; val c10 = img.px[y0 * img.width + x1]
                    val c01 = img.px[y1 * img.width + x0]; val c11 = img.px[y1 * img.width + x1]
                    var c = 0xFF shl 24
                    for (sh in intArrayOf(16, 8, 0)) {
                        val v = ((c00 shr sh) and 0xFF) * (1 - tx) * (1 - ty) + ((c10 shr sh) and 0xFF) * tx * (1 - ty) +
                            ((c01 shr sh) and 0xFF) * (1 - tx) * ty + ((c11 shr sh) and 0xFF) * tx * ty
                        c = c or (v.roundToInt().coerceIn(0, 255) shl sh)
                    }
                    out[y * ow + x] = c
                }
            }
        }
        return ScanArgb(out, ow, oh)
    }

    private fun paste(dst: ScanArgb, src: ScanArgb, x0: Int, y0: Int) {
        for (y in 0 until src.height) {
            val dy = y0 + y
            if (dy !in 0 until dst.height) continue
            for (x in 0 until src.width) {
                val dx = x0 + x
                if (dx in 0 until dst.width) dst.px[dy * dst.width + dx] = src.px[y * src.width + x]
            }
        }
        // A thin grey line round each side, as on a photocopy, so the card's edge shows on white.
        val line = 0xFFBDBDBD.toInt()
        val t = max(1, dst.width / 1000)
        for (k in 0 until t) {
            for (x in x0 - t until x0 + src.width + t) {
                setPx(dst, x, y0 - 1 - k, line); setPx(dst, x, y0 + src.height + k, line)
            }
            for (y in y0 - t until y0 + src.height + t) {
                setPx(dst, x0 - 1 - k, y, line); setPx(dst, x0 + src.width + k, y, line)
            }
        }
    }

    private fun setPx(img: ScanArgb, x: Int, y: Int, c: Int) {
        if (x in 0 until img.width && y in 0 until img.height) img.px[y * img.width + x] = c
    }
}

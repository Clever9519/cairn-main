package com.cairnlabs.core.smart.text

import com.cairnlabs.core.scan.ScanArgb
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A text line found on the page: its 4 corners in page pixels, clockwise from top-left. */
class FoundBox(val corners: FloatArray, val score: Float)

/**
 * Finds text lines with PP-OCR's detector (a DB network). Input preparation and the box
 * finding mirror PaddleOCR's DBPostProcess, with one change: boxes come from each blob's
 * principal axis instead of OpenCV's minAreaRect, which is the same for a straight line of
 * text and needs no OpenCV.
 */
class TextFinder(
    private val maxSide: Int = 1280,
    private val thresh: Float = 0.3f,
    private val boxThresh: Float = 0.5f,
    private val unclipRatio: Float = 1.6f,
    private val maxBoxes: Int = 1000,
) {
    class Input(val data: FloatArray, val width: Int, val height: Int, val scaleX: Float, val scaleY: Float)

    /** Scales the page so its longest side is at most [maxSide] (a multiple of 32) and normalises it, BGR, CHW. */
    fun prepare(img: ScanArgb): Input {
        val ratio = min(1f, maxSide.toFloat() / max(img.width, img.height))
        val w = max(32, (img.width * ratio / 32f).roundToInt() * 32)
        val h = max(32, (img.height * ratio / 32f).roundToInt() * 32)
        val plane = w * h
        val data = FloatArray(3 * plane)
        Resample.area(img, w, h) { i, r, g, b ->
            // (v / 255 - 0.5) / 0.5, channels in OpenCV's B, G, R order
            data[i] = b / 127.5f - 1f
            data[plane + i] = g / 127.5f - 1f
            data[2 * plane + i] = r / 127.5f - 1f
        }
        return Input(data, w, h, img.width.toFloat() / w, img.height.toFloat() / h)
    }

    /** Text boxes from the probability map, in the page's own pixels. */
    fun boxes(prob: FloatArray, input: Input): List<FoundBox> {
        val w = input.width; val h = input.height
        // Binary map, then a 2x2 dilation (as PaddleOCR's use_dilation).
        val bin = BooleanArray(w * h) { prob[it] > thresh }
        val mask = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            mask[y * w + x] = bin[y * w + x] || (x > 0 && bin[y * w + x - 1]) ||
                (y > 0 && (bin[(y - 1) * w + x] || (x > 0 && bin[(y - 1) * w + x - 1])))
        }
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        val pts = IntArray(w * h)
        val out = ArrayList<FoundBox>()
        var next = 0
        for (start in 0 until w * h) {
            if (!mask[start] || label[start] != 0) continue
            next++
            // flood fill, 8-connected
            var sp = 0; var n = 0
            stack[sp++] = start; label[start] = next
            while (sp > 0) {
                val p = stack[--sp]
                pts[n++] = p
                val px = p % w; val py = p / w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = px + dx; val ny = py + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (mask[q] && label[q] == 0) { label[q] = next; stack[sp++] = q }
                }
            }
            if (n < 6) continue
            val box = rotatedBox(pts, n, w) ?: continue
            if (box.short < 3f) continue
            val score = meanInside(prob, w, h, box)
            if (score < boxThresh) continue
            // unclip: grow every side by area * ratio / perimeter
            val d = box.long * box.short * unclipRatio / (2f * (box.long + box.short))
            val grown = box.grow(d)
            if (grown.short < 5f) continue
            val c = grown.corners()
            for (i in 0 until 4) {
                c[2 * i] = (c[2 * i] * input.scaleX).coerceIn(0f, w * input.scaleX)
                c[2 * i + 1] = (c[2 * i + 1] * input.scaleY).coerceIn(0f, h * input.scaleY)
            }
            out += FoundBox(c, score)
            if (out.size >= maxBoxes) break
        }
        return out
    }

    /**
     * A box along the blob's main direction, reading left to right. For a line that stands up in the picture that is only a
     * guess, made by its smallest tilt: [PageReader] reads such a line both ways.
     */
    internal class RBox(val cx: Float, val cy: Float, val ux: Float, val uy: Float, val a0: Float, val a1: Float, val b0: Float, val b1: Float) {
        val long get() = a1 - a0
        val short get() = b1 - b0
        fun grow(d: Float) = RBox(cx, cy, ux, uy, a0 - d, a1 + d, b0 - d, b1 + d)
        fun corners(): FloatArray {
            val vx = -uy; val vy = ux
            fun px(a: Float, b: Float) = cx + ux * a + vx * b
            fun py(a: Float, b: Float) = cy + uy * a + vy * b
            return floatArrayOf(px(a0, b0), py(a0, b0), px(a1, b0), py(a1, b0), px(a1, b1), py(a1, b1), px(a0, b1), py(a0, b1))
        }
        fun contains(x: Float, y: Float): Boolean {
            val dx = x - cx; val dy = y - cy
            val a = dx * ux + dy * uy
            val b = -dx * uy + dy * ux
            return a in a0..a1 && b in b0..b1
        }
    }

    internal fun rotatedBox(pts: IntArray, n: Int, w: Int): RBox? {
        var sx = 0.0; var sy = 0.0
        for (i in 0 until n) { sx += pts[i] % w; sy += pts[i] / w }
        val mx = sx / n; val my = sy / n
        var cxx = 0.0; var cyy = 0.0; var cxy = 0.0
        for (i in 0 until n) {
            val dx = pts[i] % w - mx; val dy = pts[i] / w - my
            cxx += dx * dx; cyy += dy * dy; cxy += dx * dy
        }
        var theta = 0.5 * atan2(2 * cxy, cxx - cyy)
        // Snap almost-level lines to level: crisper crops for the usual flattened page.
        if (kotlin.math.abs(theta) < 0.012) theta = 0.0
        var ux = cos(theta).toFloat(); var uy = sin(theta).toFloat()
        if (ux < 0f) { ux = -ux; uy = -uy }
        var a0 = Float.MAX_VALUE; var a1 = -Float.MAX_VALUE; var b0 = Float.MAX_VALUE; var b1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            // pixel centres, so a blob 1 pixel wide is 1 wide
            val dx = (pts[i] % w - mx).toFloat(); val dy = (pts[i] / w - my).toFloat()
            val a = dx * ux + dy * uy
            val b = -dx * uy + dy * ux
            if (a < a0) a0 = a; if (a > a1) a1 = a
            if (b < b0) b0 = b; if (b > b1) b1 = b
        }
        if (a0 > a1) return null
        val cx = mx.toFloat() + 0.5f; val cy = my.toFloat() + 0.5f
        return RBox(cx, cy, ux, uy, a0 - 0.5f, a1 + 0.5f, b0 - 0.5f, b1 + 0.5f)
    }

    /** Mean probability inside the box, as PaddleOCR's box_score_fast. */
    private fun meanInside(prob: FloatArray, w: Int, h: Int, box: RBox): Float {
        val c = box.corners()
        val x0 = max(0, c.filterIndexed { i, _ -> i % 2 == 0 }.min().toInt())
        val x1 = min(w - 1, c.filterIndexed { i, _ -> i % 2 == 0 }.max().toInt())
        val y0 = max(0, c.filterIndexed { i, _ -> i % 2 == 1 }.min().toInt())
        val y1 = min(h - 1, c.filterIndexed { i, _ -> i % 2 == 1 }.max().toInt())
        var sum = 0.0; var count = 0
        for (y in y0..y1) for (x in x0..x1) {
            if (box.contains(x + 0.5f, y + 0.5f)) { sum += prob[y * w + x]; count++ }
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }
}

/** Image sampling for the networks. */
internal object Resample {

    /** Box-filtered resize of [img] to [w] x [h]; calls [put] with each output pixel's R, G, B. */
    inline fun area(img: ScanArgb, w: Int, h: Int, put: (index: Int, r: Int, g: Int, b: Int) -> Unit) {
        val sx = img.width.toFloat() / w; val sy = img.height.toFloat() / h
        for (y in 0 until h) {
            val y0 = (y * sy).toInt().coerceIn(0, img.height - 1)
            val y1 = max(y0 + 1, ((y + 1) * sy).toInt()).coerceAtMost(img.height)
            for (x in 0 until w) {
                val x0 = (x * sx).toInt().coerceIn(0, img.width - 1)
                val x1 = max(x0 + 1, ((x + 1) * sx).toInt()).coerceAtMost(img.width)
                var r = 0; var g = 0; var b = 0; var n = 0
                for (yy in y0 until y1) {
                    val row = yy * img.width
                    for (xx in x0 until x1) {
                        val c = img.px[row + xx]
                        r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255; n++
                    }
                }
                put(y * w + x, r / n, g / n, b / n)
            }
        }
    }

    /**
     * Samples the quad [c] (page pixels, clockwise from top-left) into an [ow] x [oh] grid,
     * averaging k x k bilinear taps per pixel so big headings shrink without jagged edges.
     */
    inline fun quad(img: ScanArgb, c: FloatArray, ow: Int, oh: Int, put: (x: Int, y: Int, r: Float, g: Float, b: Float) -> Unit) {
        val ax = (c[2] - c[0]) / ow; val ay = (c[3] - c[1]) / ow // along the line, per output pixel
        val bx = (c[6] - c[0]) / oh; val by = (c[7] - c[1]) / oh // down the line, per output pixel
        val step = max(kotlin.math.hypot(ax, ay), kotlin.math.hypot(bx, by))
        val k = step.toInt().coerceIn(1, 4)
        val inv = 1f / (k * k)
        val rgb = FloatArray(3)
        for (y in 0 until oh) for (x in 0 until ow) {
            var r = 0f; var g = 0f; var b = 0f
            for (j in 0 until k) for (i in 0 until k) {
                val fx = x + (i + 0.5f) / k; val fy = y + (j + 0.5f) / k
                bilinear(img, c[0] + ax * fx + bx * fy - 0.5f, c[1] + ay * fx + by * fy - 0.5f, rgb)
                r += rgb[0]; g += rgb[1]; b += rgb[2]
            }
            put(x, y, r * inv, g * inv, b * inv)
        }
    }

    fun bilinear(img: ScanArgb, fx: Float, fy: Float, out: FloatArray) {
        val w = img.width; val h = img.height
        val x = fx.coerceIn(0f, (w - 1).toFloat()); val y = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = x - x0; val ty = y - y0
        val c00 = img.px[y0 * w + x0]; val c10 = img.px[y0 * w + x1]
        val c01 = img.px[y1 * w + x0]; val c11 = img.px[y1 * w + x1]
        for (ch in 0 until 3) {
            val s = 16 - ch * 8
            val v00 = (c00 shr s) and 255; val v10 = (c10 shr s) and 255
            val v01 = (c01 shr s) and 255; val v11 = (c11 shr s) and 255
            val top = v00 + (v10 - v00) * tx
            val bot = v01 + (v11 - v01) * tx
            out[ch] = top + (bot - top) * ty
        }
    }
}

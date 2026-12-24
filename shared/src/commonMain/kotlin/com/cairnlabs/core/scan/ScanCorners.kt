package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One run of the page-corner model: [CornerModel.SIDE] x [CornerModel.SIDE] x 3 floats in
 * (row by row, RGB, already normalised), 9 floats out: the four corners as fractions
 * (x0, y0 ... x3, y3; top-left, top-right, bottom-right, bottom-left) and a score logit.
 * Returns null when the model can't run (missing file, out of memory, or closed).
 *
 * From Sealed Scan (P34). On Android it is ONNX Runtime with the vendored `assets/scan/corners.onnx`; the JVM tests
 * use a fake. On iPhone it is the same network, made into a Core ML model (`CoreMlCorners`, P33.23); where that cannot
 * be used, Apple's Vision finds the page instead: it overrides [guess] and never runs the model.
 */
fun interface CornerNet {
    fun run(input: FloatArray): FloatArray?

    /**
     * P33.11: the page's corners on [img] (in its pixels, reading order) and how sure the finder is (0..1), or null when
     * no page is seen. By default the corner model through [run]; Apple's Vision on iPhone looks at the picture itself.
     * [mirror] asks for the steadier, slower look used on photos.
     */
    fun guess(img: ScanArgb, mirror: Boolean): CornerModel.Guess? = CornerModel.guess(this, img, mirror)

    /**
     * P33.23, iPhone: "no page" from this finder is the answer, and nothing else is asked. Otherwise the brightness-based
     * [ScanEdges] looks as well, which draws an outline on a wall with a shadow on it (Owner, build 19).
     */
    val noPageIsFinal: Boolean get() = false

    /** Of the four sides found, how many must lie on a real edge for it to be a page; for a finder that is easily fooled. */
    val sidesNeeded: Int get() = 0

    /** Lets the model go (P34): later runs give null. The scanner closes its net when it ends. */
    fun close() {}
}

/**
 * The model's guess at the page: corners in the image's own pixels and how sure it is (0..1).
 * The model is DocCornerNet (MobileNetV2 + SimCC head, MIT), in the 456K-parameter "lean"
 * version from the scanic project (MIT). It sees the whole photo at 224 px, so its corners
 * are good to a few pixels at that size; [ScanEdgeSnap] then puts each side on the real edge. Its licences and the
 * credits for its training data are in `docs/licenses/` and the app's `assets/licenses/`.
 */
object CornerModel {
    const val SIDE = 224
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    class Guess(val corners: FloatArray, val confidence: Float)

    /**
     * Runs [net] on the whole of [img]. With [mirror] the photo is also shown to the model
     * flipped left to right and the two answers are averaged, which steadies the corners.
     */
    fun guess(net: CornerNet, img: ScanArgb, mirror: Boolean): Guess? {
        // The picture's colours are plaintext (a camera frame or a photo): zeroed once the model has seen them.
        val rgb = Resample.rgb(img, 0f, 0f, img.width.toFloat(), img.height.toFloat(), SIDE, SIDE)
        try {
            return guessFrom(net, rgb, img, mirror)
        } finally {
            rgb.fill(0f)
        }
    }

    private fun guessFrom(net: CornerNet, rgb: FloatArray, img: ScanArgb, mirror: Boolean): Guess? {
        val a = runOnce(net, rgb, flip = false) ?: return null
        val corners = FloatArray(8) { a[it] }
        var logit = a[8]
        if (mirror) {
            val b = runOnce(net, rgb, flip = true)
            if (b != null) {
                // Flipped: its top-left is our top-right, and x runs the other way.
                val order = intArrayOf(1, 0, 3, 2)
                for (i in 0 until 4) {
                    val j = order[i]
                    corners[2 * i] = (corners[2 * i] + (1f - b[2 * j])) / 2f
                    corners[2 * i + 1] = (corners[2 * i + 1] + b[2 * j + 1]) / 2f
                }
                logit = (logit + b[8]) / 2f
            }
        }
        for (i in 0 until 4) {
            corners[2 * i] *= img.width.toFloat()
            corners[2 * i + 1] *= img.height.toFloat()
        }
        if (corners.any { it.isNaN() }) return null
        return Guess(corners, (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat())
    }

    private fun runOnce(net: CornerNet, rgb: FloatArray, flip: Boolean): FloatArray? {
        val n = SIDE
        val input = FloatArray(n * n * 3)
        for (y in 0 until n) for (x in 0 until n) {
            val sx = if (flip) n - 1 - x else x
            val s = (y * n + sx) * 3
            val d = (y * n + x) * 3
            for (c in 0 until 3) input[d + c] = (rgb[s + c] / 255f - MEAN[c]) / STD[c]
        }
        val out = try {
            runCatching { net.run(input) }.getOrNull()
        } finally {
            input.fill(0f)
        } ?: return null
        return if (out.size >= 9) out else null
    }
}

/**
 * Shrinking that matches PIL's antialiased bilinear filter, which is what the corner model
 * was trained on. Plain point sampling throws the model off badly on large photos.
 */
object Resample {
    private class Taps(val start: IntArray, val n: Int, val w: FloatArray)

    private fun taps(from: Float, to: Float, outSize: Int): Taps {
        val scale = (to - from) / outSize
        val ss = max(scale, 1f)
        val n = ceil(ss).toInt() * 2 + 2
        val start = IntArray(outSize)
        val w = FloatArray(outSize * n)
        for (o in 0 until outSize) {
            val c = from + (o + 0.5f) * scale
            val lo = floor(c - ss + 0.5f).toInt()
            start[o] = lo
            var sum = 0f
            for (k in 0 until n) {
                val t = abs((lo + k + 0.5f - c) / ss)
                val v = if (t < 1f) 1f - t else 0f
                w[o * n + k] = v
                sum += v
            }
            if (sum > 0f) for (k in 0 until n) w[o * n + k] /= sum
        }
        return Taps(start, n, w)
    }

    /**
     * The box (x0, y0)-(x1, y1) of [src], in pixels, shrunk or stretched to [ow] x [oh].
     * Out-of-image parts repeat the edge pixels. Returns RGB floats 0..255, row by row.
     */
    fun rgb(src: ScanArgb, x0: Float, y0: Float, x1: Float, y1: Float, ow: Int, oh: Int): FloatArray {
        val sw = src.width
        val sh = src.height
        val tx = taps(x0, x1, ow)
        val ty = taps(y0, y1, oh)
        var rMin = Int.MAX_VALUE
        var rMax = Int.MIN_VALUE
        for (o in 0 until oh) {
            rMin = min(rMin, (ty.start[o]).coerceIn(0, sh - 1))
            rMax = max(rMax, (ty.start[o] + ty.n - 1).coerceIn(0, sh - 1))
        }
        val rows = rMax - rMin + 1
        val tmp = FloatArray(rows * ow * 3)
        for (r in 0 until rows) {
            val row = (rMin + r) * sw
            for (o in 0 until ow) {
                var cr = 0f; var cg = 0f; var cb = 0f
                val base = o * tx.n
                for (k in 0 until tx.n) {
                    val wt = tx.w[base + k]
                    if (wt == 0f) continue
                    val c = src.px[row + (tx.start[o] + k).coerceIn(0, sw - 1)]
                    cr += wt * ((c shr 16) and 255)
                    cg += wt * ((c shr 8) and 255)
                    cb += wt * (c and 255)
                }
                val d = (r * ow + o) * 3
                tmp[d] = cr; tmp[d + 1] = cg; tmp[d + 2] = cb
            }
        }
        val out = FloatArray(ow * oh * 3)
        for (o in 0 until oh) {
            val base = o * ty.n
            for (k in 0 until ty.n) {
                val wt = ty.w[base + k]
                if (wt == 0f) continue
                val r = (ty.start[o] + k).coerceIn(0, sh - 1) - rMin
                val s = r * ow * 3
                val d = o * ow * 3
                for (i in 0 until ow * 3) out[d + i] += wt * tmp[s + i]
            }
        }
        tmp.fill(0f)
        return out
    }

    /**
     * [src] with its long side at most [side] pixels (the same image when it is already small enough: the caller
     * zeroes a new one, never [src] itself).
     */
    fun fit(src: ScanArgb, side: Int): ScanArgb {
        val long = max(src.width, src.height)
        if (long <= side) return src
        val s = side.toFloat() / long
        val w = max(1, (src.width * s).roundToInt())
        val h = max(1, (src.height * s).roundToInt())
        val f = rgb(src, 0f, 0f, src.width.toFloat(), src.height.toFloat(), w, h)
        try {
            val px = IntArray(w * h) {
                val r = f[it * 3].roundToInt().coerceIn(0, 255)
                val g = f[it * 3 + 1].roundToInt().coerceIn(0, 255)
                val b = f[it * 3 + 2].roundToInt().coerceIn(0, 255)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return ScanArgb(px, w, h)
        } finally {
            f.fill(0f)
        }
    }
}

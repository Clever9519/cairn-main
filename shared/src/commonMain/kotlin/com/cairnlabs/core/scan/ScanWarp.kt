package com.cairnlabs.core.scan

import kotlin.math.floor
import kotlin.math.min

/**
 * Perspective flattening in pure Kotlin (bilinear). The phone uses its GPU-backed canvas for this;
 * this version backs the tests and the iPhone. From Sealed Scan (P34).
 */
object ScanWarp {
    /** The sheet [quad] (normalised) of an [sw] x [sh] image, flattened to [ow] x [oh]. */
    fun perspective(src: IntArray, sw: Int, sh: Int, quad: ScanQuad, ow: Int, oh: Int): IntArray {
        val q = quad.scaled(sw.toFloat(), sh.toFloat())
        // Map output pixels back into the photo.
        val hm = ScanMath.homography(ScanMath.rectPoints(ow, oh), q.toArray())
            ?: return IntArray(ow * oh) { 0xFFFFFFFF.toInt() }
        val out = IntArray(ow * oh)
        ScanParallel.rows(oh, ow * oh) { from, to ->
            // [ScanMath.map] written out: a point made for each of a page's millions of pixels cost more than the drawing.
            for (y in from until to) for (x in 0 until ow) {
                val px = x + 0.5f
                val py = y + 0.5f
                val d = hm[6] * px + hm[7] * py + hm[8]
                val fx = ((hm[0] * px + hm[1] * py + hm[2]) / d).toFloat()
                val fy = ((hm[3] * px + hm[4] * py + hm[5]) / d).toFloat()
                out[y * ow + x] = sample(src, sw, sh, fx - 0.5f, fy - 0.5f)
            }
        }
        return out
    }

    private fun sample(src: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val x = fx.coerceIn(0f, (w - 1).toFloat()); val y = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(x).toInt(); val y0 = floor(y).toInt()
        val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
        val tx = x - x0; val ty = y - y0
        val a = src[y0 * w + x0]; val b = src[y0 * w + x1]; val c = src[y1 * w + x0]; val d = src[y1 * w + x1]
        return (0xFF shl 24) or (channel(a, b, c, d, 16, tx, ty) shl 16) or (channel(a, b, c, d, 8, tx, ty) shl 8) or channel(a, b, c, d, 0, tx, ty)
    }

    /** One colour ([s] bits up) of the point between the four pixels round it. */
    private fun channel(a: Int, b: Int, c: Int, d: Int, s: Int, tx: Float, ty: Float): Int {
        val top = ((a shr s) and 0xFF) * (1 - tx) + ((b shr s) and 0xFF) * tx
        val bot = ((c shr s) and 0xFF) * (1 - tx) + ((d shr s) and 0xFF) * tx
        return (top * (1 - ty) + bot * ty + 0.5f).toInt()
    }
}

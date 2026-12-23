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
            for (y in from until to) for (x in 0 until ow) {
                val p = ScanMath.map(hm, x + 0.5f, y + 0.5f)
                out[y * ow + x] = sample(src, sw, sh, p.x - 0.5f, p.y - 0.5f)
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
        fun ch(s: Int): Int {
            val top = ((a shr s) and 0xFF) * (1 - tx) + ((b shr s) and 0xFF) * tx
            val bot = ((c shr s) and 0xFF) * (1 - tx) + ((d shr s) and 0xFF) * tx
            return (top * (1 - ty) + bot * ty + 0.5f).toInt()
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

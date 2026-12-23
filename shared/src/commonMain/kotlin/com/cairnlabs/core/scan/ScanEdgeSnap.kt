package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Puts each side of a rough page outline onto the paper's real edge.
 *
 * The rough outline (from the corner model, or the older edge finder) is good to a few
 * pixels at 224 px, which is 15 to 30 px on a photo. Here every side is checked on a sharper
 * copy, in colour as well as brightness, because white paper on a white or light table
 * differs from it mostly by a faint tint and a thin contact shadow, not by brightness:
 *
 * 1. Walk inward across the side at 40 places. The background is what lies well outside;
 *    the edge is the first place that stops looking like it and stays different (print
 *    further in is never reached first, so text lines can't pull the side inward). The
 *    sharpest step there, to a fraction of a pixel, is the edge point.
 * 2. A robust straight-line fit through those points ignores fingers, glare and bent corners.
 * 3. A side that wasn't found close by is searched for further out; a side still missing
 *    between two found ones is found by trying every line that joins them.
 * 4. The corners are where the found sides meet, then everything is checked once more,
 *    close up, around the corrected outline.
 *
 * From Sealed Scan (P34).
 */
object ScanEdgeSnap {
    private const val SAMPLES = 40
    private const val MIN_INLIERS = 16
    private const val WIDE_INLIERS = 24
    private const val WINDOW = 5
    /** How far inside the paper the final edge sits, so no strip of table shows. In working pixels. */
    private const val INSET = 0.5f
    private val REACH = floatArrayOf(0.03f, 0.08f, 0.14f)

    /** Brightness plus colour, a little blurred, at working size. Plaintext: the caller calls [wipe] when done (P34). */
    class Features(val w: Int, val h: Int, val y: FloatArray, val cb: FloatArray, val cr: FloatArray) {
        /** Zeroes the three planes. */
        fun wipe() {
            y.fill(0f)
            cb.fill(0f)
            cr.fill(0f)
        }

        /** Bilinear sample at a point in pixel coordinates (pixel centres at +0.5). */
        fun at(px: Float, py: Float, out: FloatArray, add: Boolean) {
            val x = (px - 0.5f).coerceIn(0f, w - 1.001f)
            val yy = (py - 0.5f).coerceIn(0f, h - 1.001f)
            val x0 = x.toInt()
            val y0 = yy.toInt()
            val fx = x - x0
            val fy = yy - y0
            val i = y0 * w + x0
            val a = (1 - fx) * (1 - fy)
            val b = fx * (1 - fy)
            val c = (1 - fx) * fy
            val d = fx * fy
            val v0 = y[i] * a + y[i + 1] * b + y[i + w] * c + y[i + w + 1] * d
            val v1 = cb[i] * a + cb[i + 1] * b + cb[i + w] * c + cb[i + w + 1] * d
            val v2 = cr[i] * a + cr[i + 1] * b + cr[i + w] * c + cr[i + w + 1] * d
            if (add) { out[0] += v0; out[1] += v1; out[2] += v2 } else { out[0] = v0; out[1] = v1; out[2] = v2 }
        }

        companion object {
            /** Colour counts 2.5 times brightness: a tint is often all that tells paper from table. */
            fun of(img: ScanArgb): Features {
                val n = img.width * img.height
                val y = FloatArray(n)
                val cb = FloatArray(n)
                val cr = FloatArray(n)
                for (i in 0 until n) {
                    val c = img.px[i]
                    val r = ((c shr 16) and 255).toFloat()
                    val g = ((c shr 8) and 255).toFloat()
                    val b = (c and 255).toFloat()
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    y[i] = l
                    cb[i] = (b - l) * 0.564f * 2.5f
                    cr[i] = (r - l) * 0.713f * 2.5f
                }
                // Phone JPEGs store colour at half size in coarse steps: smooth it.
                box5(cb, img.width, img.height)
                box5(cr, img.width, img.height)
                return Features(img.width, img.height, y, cb, cr)
            }

            private fun box5(a: FloatArray, w: Int, h: Int) {
                val t = FloatArray(a.size)
                for (y in 0 until h) for (x in 0 until w) {
                    var s = 0f
                    for (k in -2..2) s += a[y * w + (x + k).coerceIn(0, w - 1)]
                    t[y * w + x] = s / 5f
                }
                for (y in 0 until h) for (x in 0 until w) {
                    var s = 0f
                    for (k in -2..2) s += t[(y + k).coerceIn(0, h - 1) * w + x]
                    a[y * w + x] = s / 5f
                }
                t.fill(0f)
            }
        }
    }

    /** A straight line through [px], [py] going along ([dx], [dy]), a unit vector. */
    class Line(val px: Float, val py: Float, val dx: Float, val dy: Float)

    class Result(val corners: FloatArray, val found: Int)

    /**
     * Snaps [corners] (x, y for top-left, top-right, bottom-right, bottom-left, in [f]'s pixels).
     * [thorough] adds the wider searches and the close second pass; the camera's live frames
     * skip them to stay quick. [Result.found] counts sides that sit on a real edge.
     */
    fun snap(f: Features, corners: FloatArray, thorough: Boolean): Result {
        val side = max(f.w, f.h).toFloat()
        val q = corners.copyOf()
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        val paper = paperLevel(f, q)
        val lines = arrayOfNulls<Line>(4)
        val reaches = if (thorough) REACH else floatArrayOf(REACH[0])
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            for ((k, r) in reaches.withIndex()) {
                val (ln, inl) = findSide(f, q[2 * i], q[2 * i + 1], q[2 * j], q[2 * j + 1], cx, cy, r * side, paper)
                if (ln != null && inl >= (if (k == 0) MIN_INLIERS else WIDE_INLIERS)) { lines[i] = ln; break }
            }
        }
        if (thorough) {
            for (i in 0 until 4) {
                if (lines[i] == null && lines[(i + 3) % 4] != null && lines[(i + 1) % 4] != null) {
                    lines[i] = sweep(f, q, lines, i, side)
                }
            }
        }
        var out = corners(q, lines, 0.25f * side)
        if (thorough && lines.any { it != null }) {
            val ncx = (out[0] + out[2] + out[4] + out[6]) / 4f
            val ncy = (out[1] + out[3] + out[5] + out[7]) / 4f
            val close = arrayOfNulls<Line>(4)
            for (i in 0 until 4) {
                val j = (i + 1) % 4
                val (ln, inl) = findSide(f, out[2 * i], out[2 * i + 1], out[2 * j], out[2 * j + 1], ncx, ncy, 0.012f * side, paper)
                if (ln != null && inl >= MIN_INLIERS) close[i] = ln
            }
            out = corners(out, close, 0.02f * side)
        }
        return Result(out, lines.count { it != null })
    }

    // ---- one side ----

    /**
     * How bright the page's own paper is: the upper quartile of brightness over the middle of the
     * outline. Print is far darker than this, which is how an edge into a text line is told from the
     * paper's edge.
     */
    private fun paperLevel(f: Features, q: FloatArray): Float {
        val v = FloatArray(15 * 15)
        val tmp = FloatArray(3)
        var n = 0
        for (a in 0 until 15) for (b in 0 until 15) {
            val u = 0.15f + 0.7f * a / 14f
            val t = 0.15f + 0.7f * b / 14f
            val x = (q[0] * (1 - u) + q[2] * u) * (1 - t) + (q[6] * (1 - u) + q[4] * u) * t
            val y = (q[1] * (1 - u) + q[3] * u) * (1 - t) + (q[7] * (1 - u) + q[5] * u) * t
            f.at(x, y, tmp, false)
            v[n++] = tmp[0]
        }
        v.sort(0, n)
        return v[(n * 3) / 4]
    }

    private fun findSide(f: Features, ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, reach: Float, paper: Float): Pair<Line?, Int> {
        val len = hypot(bx - ax, by - ay)
        if (len < 8f || reach < 2f) return null to 0
        val tx = (bx - ax) / len
        val ty = (by - ay) / len
        var nx = -ty
        var ny = tx
        if ((cx - (ax + bx) / 2) * nx + (cy - (ay + by) / 2) * ny < 0) { nx = -nx; ny = -ny }

        val first = -1.8f * reach
        val count = (reach + WINDOW + 1 - first).toInt() + 1
        val offs = FloatArray(count) { first + it }
        val prof = FloatArray(count * 3)
        val tmp = FloatArray(3)
        val bgList = FloatArray(count * 3)
        val dist = FloatArray(count)
        val xs = FloatArray(SAMPLES)
        val ys = FloatArray(SAMPLES)
        val ws = FloatArray(SAMPLES)
        var m = 0
        for (s in 0 until SAMPLES) {
            val t = 0.1f + 0.8f * s / (SAMPLES - 1)
            val px = ax + t * (bx - ax)
            val py = ay + t * (by - ay)
            // The profile across the side, averaged over a 5 px strip along it.
            for (j in 0 until count) {
                prof[3 * j] = 0f; prof[3 * j + 1] = 0f; prof[3 * j + 2] = 0f
                for (k in -2..2) {
                    f.at(px + offs[j] * nx + k * tx, py + offs[j] * ny + k * ty, tmp, false)
                    prof[3 * j] += tmp[0] / 5f; prof[3 * j + 1] += tmp[1] / 5f; prof[3 * j + 2] += tmp[2] / 5f
                }
            }
            // What the background looks like, and how much it varies by itself.
            var nb = 0
            for (j in 0 until count) if (offs[j] < -reach) nb++
            if (nb < 3) continue
            val bg = FloatArray(3)
            for (c in 0 until 3) {
                for (j in 0 until nb) bgList[j] = prof[3 * j + c]
                bg[c] = median(bgList, nb)
            }
            for (j in 0 until nb) bgList[j] = d3(prof, j, bg)
            val sig = 1.4826f * median(bgList, nb) + 0.3f
            val th = max(4f * sig, 2.5f)
            for (j in 0 until count) dist[j] = d3(prof, j, bg)
            // The first place, walking inward, that stays unlike the background.
            var j0 = -1
            for (j in 0 until count) {
                if (offs[j] < -reach || offs[j] > reach) continue
                if (j + WINDOW > count) break
                var all = true
                for (k in j until j + WINDOW) if (dist[k] <= th) { all = false; break }
                if (all) { j0 = j; break }
            }
            if (j0 < 0) continue
            // The sharpest step there, in the direction from background to whatever is inside.
            val inn = FloatArray(3)
            if (j0 + WINDOW < count - 2) {
                val a = j0 + WINDOW
                val b = min(count, j0 + 3 * WINDOW)
                for (c in 0 until 3) {
                    for (k in a until b) bgList[k - a] = prof[3 * k + c]
                    inn[c] = median(bgList, b - a)
                }
            } else {
                for (c in 0 until 3) inn[c] = prof[3 * (j0 + WINDOW - 1) + c]
            }
            // Stepping into something far darker than the page's paper, from something lighter, is
            // stepping into print: the paper's edge, if this side has one, lies further out.
            if (inn[0] < paper - 45f && inn[0] < bg[0] - 25f) continue
            var ux = inn[0] - bg[0]; var uy = inn[1] - bg[1]; var uz = inn[2] - bg[2]
            val un = sqrt(ux * ux + uy * uy + uz * uz) + 1e-6f
            ux /= un; uy /= un; uz /= un
            val lo = max(1, j0 - 2)
            val hi = min(count - 1, j0 + 2 * WINDOW)
            if (hi <= lo) continue
            val g = FloatArray(hi - lo) { idx ->
                val k = lo + idx
                (prof[3 * (k + 1)] - prof[3 * (k - 1)]) * ux +
                    (prof[3 * (k + 1) + 1] - prof[3 * (k - 1) + 1]) * uy +
                    (prof[3 * (k + 1) + 2] - prof[3 * (k - 1) + 2]) * uz
            }
            var kk = 0
            for (idx in g.indices) if (g[idx] > g[kk]) kk = idx
            var sub = 0f
            if (kk > 0 && kk < g.size - 1) {
                val den = g[kk - 1] - 2 * g[kk] + g[kk + 1]
                if (den < 0f) sub = 0.5f * (g[kk - 1] - g[kk + 1]) / den
            }
            for (k in 0 until WINDOW) bgList[k] = dist[j0 + k]
            val strength = min(median(bgList, WINDOW) / th, 6f)
            val o = offs[lo + kk] + sub
            xs[m] = px + o * nx
            ys[m] = py + o * ny
            ws[m] = strength
            m++
        }
        if (m < 10) return null to m
        val fit = fitLine(xs, ys, ws, m, tx, ty) ?: return null to 0
        var lnx = -fit.first.dy
        var lny = fit.first.dx
        if ((cx - fit.first.px) * lnx + (cy - fit.first.py) * lny < 0) { lnx = -lnx; lny = -lny }
        val l = fit.first
        return Line(l.px + INSET * lnx, l.py + INSET * lny, l.dx, l.dy) to fit.second
    }

    /** A weighted straight line through the points that ignores the ones that don't fit (Tukey weights). */
    private fun fitLine(xs: FloatArray, ys: FloatArray, w0: FloatArray, n: Int, tx: Float, ty: Float): Pair<Line, Int>? {
        val w = w0.copyOf(n)
        var mx = 0f; var my = 0f; var dx = tx; var dy = ty
        val r = FloatArray(n)
        val ar = FloatArray(n)
        repeat(10) {
            var sw = 0f; mx = 0f; my = 0f
            for (i in 0 until n) { sw += w[i]; mx += w[i] * xs[i]; my += w[i] * ys[i] }
            if (sw < 1e-6f) return null
            mx /= sw; my /= sw
            var a = 0f; var b = 0f; var c = 0f
            for (i in 0 until n) {
                val ex = xs[i] - mx; val ey = ys[i] - my
                a += w[i] * ex * ex; b += w[i] * ex * ey; c += w[i] * ey * ey
            }
            val th = 0.5f * atan2(2 * b, a - c)
            dx = cos(th); dy = sin(th)
            for (i in 0 until n) { r[i] = (xs[i] - mx) * -dy + (ys[i] - my) * dx; ar[i] = abs(r[i]) }
            val sc = max(0.7f, 1.4826f * median(ar.copyOf(), n)) * 4.7f
            for (i in 0 until n) {
                val u = 1f - (r[i] / sc) * (r[i] / sc)
                w[i] = if (u > 0f) w0[i] * u * u else 0f
            }
        }
        var inl = 0
        for (i in 0 until n) if (abs(r[i]) < 1.5f) inl++
        return Line(mx, my, dx, dy) to inl
    }

    // ---- corners ----

    private fun cross(a: Line, bx: Float, by: Float, bdx: Float, bdy: Float): FloatArray? {
        val det = a.dx * -bdy - (-bdx) * a.dy
        if (abs(det) < 1e-6f) return null
        val rx = bx - a.px
        val ry = by - a.py
        val t = (rx * -bdy - (-bdx) * ry) / det
        return floatArrayOf(a.px + t * a.dx, a.py + t * a.dy)
    }

    /** Each corner where its two sides meet; a corner with one found side slides along the other. */
    private fun corners(q: FloatArray, lines: Array<Line?>, maxMove: Float): FloatArray {
        val out = q.copyOf()
        for (i in 0 until 4) {
            val la = lines[(i + 3) % 4]
            val lb = lines[i]
            val p: FloatArray? = when {
                la == null && lb == null -> null
                la != null && lb != null -> cross(la, lb.px, lb.py, lb.dx, lb.dy)
                else -> {
                    val ln = la ?: lb!!
                    val o = if (la != null) (i + 1) % 4 else (i + 3) % 4
                    cross(ln, q[2 * o], q[2 * o + 1], q[2 * i] - q[2 * o], q[2 * i + 1] - q[2 * o + 1])
                }
            }
            if (p != null && hypot(p[0] - q[2 * i], p[1] - q[2 * i + 1]) <= maxMove) {
                out[2 * i] = p[0]; out[2 * i + 1] = p[1]
            }
        }
        return out
    }

    // ---- a side the walk could not find ----

    /**
     * Tries every line from a point on one found neighbour to a point on the other, coarse
     * then fine, and keeps the one with the clearest step from background to paper all the way
     * along. Steps into print, or far stronger than any paper edge, don't count.
     */
    private fun sweep(f: Features, q: FloatArray, lines: Array<Line?>, i: Int, side: Float): Line? {
        val lp = lines[(i + 3) % 4] ?: return null
        val ln = lines[(i + 1) % 4] ?: return null
        val j = (i + 1) % 4
        val sdx = q[2 * j] - q[2 * i]
        val sdy = q[2 * j + 1] - q[2 * i + 1]
        val a0 = cross(lp, q[2 * i], q[2 * i + 1], sdx, sdy) ?: return null
        val b0 = cross(ln, q[2 * i], q[2 * i + 1], sdx, sdy) ?: return null
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        // What background and paper look like beside the two found sides.
        val bgs = FloatArray(34)
        val pps = FloatArray(34)
        val tmp = FloatArray(3)
        var k = 0
        for (l in arrayOf(lp, ln)) {
            var nx = -l.dy; var ny = l.dx
            if ((cx - l.px) * nx + (cy - l.py) * ny < 0) { nx = -nx; ny = -ny }
            for (s in -8..8) {
                val px = l.px + s * 10f * l.dx
                val py = l.py + s * 10f * l.dy
                f.at(px - 6 * nx, py - 6 * ny, tmp, false); bgs[k] = tmp[0]
                f.at(px + 6 * nx, py + 6 * ny, tmp, false); pps[k] = tmp[0]
                k++
            }
        }
        val bgY = median(bgs, k)
        val ppY = pps.copyOf(k).sorted()[(k * 3) / 4]
        val span = 0.3f * side
        fun score(sa: Float, sb: Float): Float {
            val ax = a0[0] + sa * lp.dx; val ay = a0[1] + sa * lp.dy
            val bx = b0[0] + sb * ln.dx; val by = b0[1] + sb * ln.dy
            return contrastAlong(f, ax, ay, bx, by, cx, cy, bgY, ppY)
        }
        var best = 0f; var bsa = 0f; var bsb = 0f
        var sa = -span
        while (sa <= span) {
            var sb = -span
            while (sb <= span) {
                val c = score(sa, sb)
                if (c > best) { best = c; bsa = sa; bsb = sb }
                sb += 9f
            }
            sa += 9f
        }
        val ca = bsa; val cb = bsb
        var fa = ca - 9f
        while (fa <= ca + 9f) {
            var fb = cb - 9f
            while (fb <= cb + 9f) {
                val c = score(fa, fb)
                if (c > best) { best = c; bsa = fa; bsb = fb }
                fb += 1.5f
            }
            fa += 1.5f
        }
        if (best < 3f) return null
        val ax = a0[0] + bsa * lp.dx; val ay = a0[1] + bsa * lp.dy
        val bx = b0[0] + bsb * ln.dx; val by = b0[1] + bsb * ln.dy
        val len = hypot(bx - ax, by - ay)
        if (len < 8f) return null
        return Line(ax, ay, (bx - ax) / len, (by - ay) / len)
    }

    private fun contrastAlong(f: Features, ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, bgY: Float, ppY: Float): Float {
        val len = hypot(bx - ax, by - ay)
        if (len < 10f) return 0f
        val tx = (bx - ax) / len; val ty = (by - ay) / len
        var nx = -ty; var ny = tx
        if ((cx - (ax + bx) / 2) * nx + (cy - (ay + by) / 2) * ny < 0) { nx = -nx; ny = -ny }
        val n = 32
        val c = FloatArray(n)
        val ins = FloatArray(3)
        val out = FloatArray(3)
        for (s in 0 until n) {
            val t = 0.08f + 0.84f * s / (n - 1)
            val px = ax + t * (bx - ax); val py = ay + t * (by - ay)
            ins.fill(0f); out.fill(0f)
            for (k in 0 until 4) {
                val o = 1.5f + k
                f.at(px + o * nx, py + o * ny, ins, true)
                f.at(px - o * nx, py - o * ny, out, true)
            }
            for (ch in 0 until 3) { ins[ch] /= 4f; out[ch] /= 4f }
            val d0 = ins[0] - out[0]; val d1 = ins[1] - out[1]; val d2 = ins[2] - out[2]
            var v = sqrt(d0 * d0 + d1 * d1 + d2 * d2)
            if (ins[0] < out[0] - 15f || abs(d0) > 80f) v = 0f
            if (abs(out[0] - bgY) > 18f || abs(ins[0] - ppY) > 18f) v = 0f
            c[s] = v
        }
        return median(c, n)
    }

    // ---- small helpers ----

    private fun d3(p: FloatArray, j: Int, c: FloatArray): Float {
        val a = p[3 * j] - c[0]; val b = p[3 * j + 1] - c[1]; val d = p[3 * j + 2] - c[2]
        return sqrt(a * a + b * b + d * d)
    }

    /** Median of the first [n] values (reorders them). */
    internal fun median(a: FloatArray, n: Int): Float {
        if (n <= 0) return 0f
        a.sort(0, n)
        return if (n % 2 == 1) a[n / 2] else (a[n / 2 - 1] + a[n / 2]) / 2f
    }
}

package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A sheet found in a frame: corners as fractions of the frame, and how sure we are (0..1). */
data class ScanDetection(val quad: ScanQuad, val score: Float)

/**
 * Finds a document's four corners in a camera frame. Pure Kotlin on the luminance plane, so it runs
 * on any phone without OpenCV and the JVM tests reach it. Typical cost on a 240 px working image is a
 * few milliseconds.
 *
 * 1. Shrink to [WORK_SIDE] on the long side and blur.
 * 2. Sobel edges, kept where the gradient is in the strongest part of the frame.
 * 3. Two candidate regions: everything the frame's border cannot reach without crossing an edge
 *    (the sheet as an island), and the largest bright blob (Otsu), for sheets that touch the border.
 * 4. Each region's convex hull is cut down to the largest-area quadrilateral on it.
 * 5. Candidates are scored by how much of each side sits on real edges, and checked for size and angles.
 *
 * From Sealed Scan (P34): the page finder's fallback when there is no corner model, and the only finder on the
 * iPhone. Sealed's debug hook is left out.
 */
object ScanEdges {
    const val WORK_SIDE = 240
    const val MIN_AREA = 0.12f
    private const val MIN_ANGLE = 35.0
    private const val MAX_ANGLE = 145.0
    const val MIN_SCORE = 0.45f

    /**
     * [lum] holds the frame's luminance, one byte per pixel, rows [rowStride] bytes apart
     * (pixel stride 1, as CameraX's Y plane usually is; [pixelStride] covers the rest).
     */
    fun detect(lum: ByteArray, width: Int, height: Int, rowStride: Int = width, pixelStride: Int = 1): ScanDetection? {
        if (width < 16 || height < 16) return null
        val scale = max(width, height).toFloat() / WORK_SIDE
        val w = max(8, (width / scale).roundToInt())
        val h = max(8, (height / scale).roundToInt())
        val g = shrink(lum, width, height, rowStride, pixelStride, w, h)
        // The small copies are plaintext pictures of the page: zeroed before they are let go (P34).
        var mag: IntArray? = null
        var edges: BooleanArray? = null
        var thick: BooleanArray? = null
        try {
            blur(g, w, h)
            val m = sobel(g, w, h).also { mag = it }
            val e = threshold(m, w, h).also { edges = it }
            val t = dilate(e, w, h).also { thick = it }

            val candidates = ArrayList<ScanDetection>(2)
            island(t, w, h)?.let { region -> fit(region, w, h, e)?.let(candidates::add) }
            brightBlob(g, w, h)?.let { region -> fit(region, w, h, e)?.let(candidates::add) }
            return candidates.maxByOrNull { it.score }
        } finally {
            g.fill(0)
            mag?.fill(0)
            edges?.fill(false)
            thick?.fill(false)
        }
    }

    // ---- image steps ----

    private fun shrink(src: ByteArray, sw: Int, sh: Int, stride: Int, ps: Int, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = y * sh / h
            val y1 = max(y0 + 1, (y + 1) * sh / h)
            for (x in 0 until w) {
                val x0 = x * sw / w
                val x1 = max(x0 + 1, (x + 1) * sw / w)
                // Sample a 2x2 grid inside the box: cheap and smooth enough for edges.
                val xa = min(sw - 1, x0 + (x1 - x0) / 4); val xb = min(sw - 1, x0 + 3 * (x1 - x0) / 4)
                val ya = min(sh - 1, y0 + (y1 - y0) / 4); val yb = min(sh - 1, y0 + 3 * (y1 - y0) / 4)
                val s = (src[ya * stride + xa * ps].toInt() and 0xFF) + (src[ya * stride + xb * ps].toInt() and 0xFF) +
                    (src[yb * stride + xa * ps].toInt() and 0xFF) + (src[yb * stride + xb * ps].toInt() and 0xFF)
                out[y * w + x] = s shr 2
            }
        }
        return out
    }

    /** 5-tap binomial blur, separable, in place. */
    private fun blur(g: IntArray, w: Int, h: Int) {
        val tmp = IntArray(g.size)
        for (y in 0 until h) for (x in 0 until w) {
            fun at(xx: Int) = g[y * w + xx.coerceIn(0, w - 1)]
            tmp[y * w + x] = (at(x - 2) + 4 * at(x - 1) + 6 * at(x) + 4 * at(x + 1) + at(x + 2)) shr 4
        }
        for (y in 0 until h) for (x in 0 until w) {
            fun at(yy: Int) = tmp[yy.coerceIn(0, h - 1) * w + x]
            g[y * w + x] = (at(y - 2) + 4 * at(y - 1) + 6 * at(y) + 4 * at(y + 1) + at(y + 2)) shr 4
        }
    }

    private fun sobel(g: IntArray, w: Int, h: Int): IntArray {
        val m = IntArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = -g[i - w - 1] - 2 * g[i - 1] - g[i + w - 1] + g[i - w + 1] + 2 * g[i + 1] + g[i + w + 1]
            val gy = -g[i - w - 1] - 2 * g[i - w] - g[i - w + 1] + g[i + w - 1] + 2 * g[i + w] + g[i + w + 1]
            m[i] = abs(gx) + abs(gy)
        }
        return m
    }

    /** Edge pixels: the strongest ~12% of gradients, never below an absolute floor (flat frames have none). */
    private fun threshold(mag: IntArray, w: Int, h: Int): BooleanArray {
        val hist = IntArray(2048)
        for (v in mag) hist[min(v, 2047)]++
        val target = (w * h * 0.88f).toInt()
        var acc = 0
        var t = 0
        while (t < 2047 && acc + hist[t] < target) { acc += hist[t]; t++ }
        // Text makes many strong edges; the page outline may be weaker, so the cut never goes above 120.
        val cut = t.coerceIn(48, 120)
        return BooleanArray(w * h) { mag[it] > cut }
    }

    private fun dilate(e: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(e.size)
        for (y in 0 until h) for (x in 0 until w) {
            if (!e[y * w + x]) continue
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until w && yy in 0 until h) out[yy * w + xx] = true
            }
        }
        return out
    }

    /** Pixels the border cannot reach across edges; the largest 8-connected group of them. */
    private fun island(edges: BooleanArray, w: Int, h: Int): BooleanArray? {
        val outside = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var sp = 0
        fun push(i: Int) { if (!outside[i] && !edges[i]) { outside[i] = true; stack[sp++] = i } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (sp > 0) {
            val i = stack[--sp]
            val x = i % w; val y = i / w
            if (x > 0) push(i - 1)
            if (x < w - 1) push(i + 1)
            if (y > 0) push(i - w)
            if (y < h - 1) push(i + w)
        }
        val inside = BooleanArray(w * h) { !outside[it] }
        return largestGroup(inside, w, h)
    }

    /** The largest bright blob after an Otsu split of the blurred image. */
    private fun brightBlob(g: IntArray, w: Int, h: Int): BooleanArray? {
        val hist = IntArray(256)
        for (v in g) hist[v.coerceIn(0, 255)]++
        val total = g.size
        var sum = 0.0
        for (i in 0..255) sum += i.toDouble() * hist[i]
        var sumB = 0.0; var wB = 0; var best = 0.0; var t = 127
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += i.toDouble() * hist[i]
            val mB = sumB / wB; val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; t = i }
        }
        // Too little contrast between the two halves: there is no sheet to find this way.
        var lo = 0.0; var nLo = 0; var hi = 0.0; var nHi = 0
        for (v in g) if (v > t) { hi += v; nHi++ } else { lo += v; nLo++ }
        if (nLo == 0 || nHi == 0 || hi / nHi - lo / nLo < 28) return null
        var bright = BooleanArray(total) { g[it] > t }
        // Close small gaps (lines of text, a staple) so the sheet stays one piece.
        repeat(2) { bright = grow(bright, w, h, true) }
        repeat(2) { bright = grow(bright, w, h, false) }
        return largestGroup(bright, w, h)
    }

    /** One 3x3 dilation ([on] = true) or erosion of a mask. */
    private fun grow(m: BooleanArray, w: Int, h: Int, on: Boolean): BooleanArray {
        val out = BooleanArray(m.size)
        for (y in 0 until h) for (x in 0 until w) {
            var v = !on
            loop@ for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, w - 1); val yy = (y + dy).coerceIn(0, h - 1)
                if (m[yy * w + xx] == on) { v = on; break@loop }
            }
            out[y * w + x] = v
        }
        return out
    }

    private fun largestGroup(mask: BooleanArray, w: Int, h: Int): BooleanArray? {
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        var bestLabel = 0; var bestSize = 0; var next = 0
        for (start in mask.indices) {
            if (!mask[start] || label[start] != 0) continue
            next++
            var sp = 0; var size = 0
            stack[sp++] = start; label[start] = next
            while (sp > 0) {
                val i = stack[--sp]; size++
                val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val xx = x + dx; val yy = y + dy
                    if (xx !in 0 until w || yy !in 0 until h) continue
                    val j = yy * w + xx
                    if (mask[j] && label[j] == 0) { label[j] = next; stack[sp++] = j }
                }
            }
            if (size > bestSize) { bestSize = size; bestLabel = next }
        }
        if (bestSize < w * h * MIN_AREA * 0.6f) return null
        return BooleanArray(w * h) { label[it] == bestLabel }
    }

    // ---- shape fitting ----

    private fun fit(region: BooleanArray, w: Int, h: Int, edges: BooleanArray): ScanDetection? {
        // Row extremes are enough for the hull of a filled region.
        val pts = ArrayList<ScanPoint>(2 * h)
        var count = 0
        for (y in 0 until h) {
            var lo = -1; var hi = -1
            for (x in 0 until w) if (region[y * w + x]) { if (lo < 0) lo = x; hi = x; count++ }
            if (lo >= 0) { pts.add(ScanPoint(lo.toFloat(), y.toFloat())); if (hi != lo) pts.add(ScanPoint(hi.toFloat(), y.toFloat())) }
        }
        if (pts.size < 4) return null
        val hull = simplify(convexHull(pts), 1.5f)
        if (hull.size < 4) return null
        val quad = largestQuad(hull) ?: return null
        val hullArea = polygonArea(hull)
        val qArea = ScanMath.area(quad)
        if (qArea < MIN_AREA * w * h) return null
        if (qArea < 0.88f * hullArea) return null // the region is not four-sided
        if (count < 0.8f * qArea) return null // a ring or a scatter, not a sheet
        if (!ScanMath.isConvex(quad) || !anglesOk(quad)) return null
        val support = edgeSupport(quad, w, h, edges)
        if (support < MIN_SCORE) return null
        val norm = ScanQuad(
            ScanPoint((quad.topLeft.x + .5f) / w, (quad.topLeft.y + .5f) / h), ScanPoint((quad.topRight.x + .5f) / w, (quad.topRight.y + .5f) / h),
            ScanPoint((quad.bottomRight.x + .5f) / w, (quad.bottomRight.y + .5f) / h), ScanPoint((quad.bottomLeft.x + .5f) / w, (quad.bottomLeft.y + .5f) / h),
        )
        val clamped = ScanQuad(clamp(norm.topLeft), clamp(norm.topRight), clamp(norm.bottomRight), clamp(norm.bottomLeft))
        val sizeBonus = (qArea / (w * h)).coerceAtMost(0.6f) / 0.6f * 0.15f
        return ScanDetection(clamped, (support * 0.85f + sizeBonus).coerceAtMost(1f))
    }

    private fun clamp(p: ScanPoint) = ScanPoint(p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f))

    /** Andrew's monotone chain; returns the hull in clockwise screen order. */
    fun convexHull(input: List<ScanPoint>): List<ScanPoint> {
        val p = input.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (p.size < 3) return p
        fun cross(o: ScanPoint, a: ScanPoint, b: ScanPoint) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<ScanPoint>()
        for (pt in p) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), pt) <= 0) lower.removeAt(lower.size - 1); lower.add(pt) }
        val upper = ArrayList<ScanPoint>()
        for (pt in p.asReversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), pt) <= 0) upper.removeAt(upper.size - 1); upper.add(pt) }
        lower.removeAt(lower.size - 1); upper.removeAt(upper.size - 1)
        return lower + upper
    }

    /** Drops hull points that sit within [eps] of the line between their neighbours. */
    private fun simplify(hull: List<ScanPoint>, eps: Float): List<ScanPoint> {
        var pts = hull
        var changed = true
        while (changed && pts.size > 4) {
            changed = false
            val out = ArrayList<ScanPoint>(pts.size)
            for (i in pts.indices) {
                val a = pts[(i - 1 + pts.size) % pts.size]; val b = pts[i]; val c = pts[(i + 1) % pts.size]
                if (out.size + (pts.size - i) > 4 && lineDist(b, a, c) < eps && !changed) { changed = true; continue }
                out.add(b)
            }
            pts = out
        }
        return pts
    }

    private fun lineDist(p: ScanPoint, a: ScanPoint, b: ScanPoint): Float {
        val len = ScanMath.dist(a, b)
        if (len < 1e-6f) return ScanMath.dist(p, a)
        return abs((b.x - a.x) * (a.y - p.y) - (a.x - p.x) * (b.y - a.y)) / len
    }

    private fun polygonArea(p: List<ScanPoint>): Float {
        var s = 0f
        for (i in p.indices) s += p[i].x * p[(i + 1) % p.size].y - p[(i + 1) % p.size].x * p[i].y
        return abs(s) / 2f
    }

    private fun tri(a: ScanPoint, b: ScanPoint, c: ScanPoint) = abs((b.x - a.x) * (c.y - a.y) - (c.x - a.x) * (b.y - a.y)) / 2f

    /** The largest-area quadrilateral whose corners are hull points (O(n^3), n is small after simplifying). */
    private fun largestQuad(hull: List<ScanPoint>): ScanQuad? {
        val pts = if (hull.size > 60) hull.filterIndexed { i, _ -> i % ((hull.size + 59) / 60) == 0 } else hull
        val n = pts.size
        if (n < 4) return null
        var best = -1f
        var pick: IntArray? = null
        for (i in 0 until n) for (j in i + 2 until n) {
            if (i == 0 && j == n - 1) continue
            var bk = -1; var ba = -1f
            for (k in i + 1 until j) { val a = tri(pts[i], pts[k], pts[j]); if (a > ba) { ba = a; bk = k } }
            var bl = -1; var bb = -1f
            var l = (j + 1) % n
            while (l != i) { val a = tri(pts[j], pts[l], pts[i]); if (a > bb) { bb = a; bl = l }; l = (l + 1) % n }
            if (bk < 0 || bl < 0) continue
            if (ba + bb > best) { best = ba + bb; pick = intArrayOf(i, bk, j, bl) }
        }
        val p = pick ?: return null
        return ScanMath.order(p.map { pts[it] })
    }

    private fun anglesOk(q: ScanQuad): Boolean {
        val p = q.points
        for (i in 0..3) {
            val a = p[(i + 3) % 4]; val b = p[i]; val c = p[(i + 1) % 4]
            val v1x = a.x - b.x; val v1y = a.y - b.y; val v2x = c.x - b.x; val v2y = c.y - b.y
            val d = sqrt((v1x * v1x + v1y * v1y).toDouble()) * sqrt((v2x * v2x + v2y * v2y).toDouble())
            if (d < 1e-6) return false
            val ang = degrees(acos(((v1x * v2x + v1y * v2y) / d).coerceIn(-1.0, 1.0)))
            if (ang < MIN_ANGLE || ang > MAX_ANGLE) return false
        }
        return true
    }

    /**
     * Share of points along the four sides that lie on (or within 2 px of) an edge. A side running along
     * the frame's border counts as supported: the sheet simply goes past the frame there.
     */
    private fun edgeSupport(q: ScanQuad, w: Int, h: Int, edges: BooleanArray): Float {
        var worst = 1f
        var total = 0f
        for (i in 0..3) {
            val a = q.corner(i); val b = q.corner((i + 1) % 4)
            val onBorder = (a.x <= 1.5f && b.x <= 1.5f) || (a.y <= 1.5f && b.y <= 1.5f) ||
                (a.x >= w - 2.5f && b.x >= w - 2.5f) || (a.y >= h - 2.5f && b.y >= h - 2.5f)
            val s = if (onBorder) 1f else sideSupport(a, b, w, h, edges)
            worst = min(worst, s)
            total += s
        }
        // One weak side (a shadow, a fold) is forgiven a little; two are not.
        return min(total / 4f, worst + 0.3f)
    }

    private fun sideSupport(a: ScanPoint, b: ScanPoint, w: Int, h: Int, edges: BooleanArray): Float {
        val len = ScanMath.dist(a, b)
        val n = max(8, len.toInt())
        var hit = 0; var seen = 0
        for (s in 1 until n) {
            val t = s.toFloat() / n
            if (t < 0.08f || t > 0.92f) continue // corners are often rounded or shadowed
            val x = (a.x + (b.x - a.x) * t).roundToInt(); val y = (a.y + (b.y - a.y) * t).roundToInt()
            seen++
            var found = false
            loop@ for (dy in -2..2) for (dx in -2..2) {
                val xx = x + dx; val yy = y + dy
                if (xx in 0 until w && yy in 0 until h && edges[yy * w + xx]) { found = true; break@loop }
            }
            if (found) hit++
        }
        return if (seen == 0) 0f else hit.toFloat() / seen
    }

    private fun degrees(radians: Double) = radians * 180.0 / kotlin.math.PI
}

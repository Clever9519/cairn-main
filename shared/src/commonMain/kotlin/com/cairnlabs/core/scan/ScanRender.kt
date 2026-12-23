package com.cairnlabs.core.scan


/** Pixels as 0xAARRGGBB, row by row (Sealed Scan's ArgbImage, P34). Plaintext: [wipe] zeroes them. */
class ScanArgb(val px: IntArray, val width: Int, val height: Int) {
    fun wipe() = px.fill(0)
}

/**
 * The page steps of Sealed Scan's renderer (P34) in pure Kotlin: the edge trim, the border clean, the quarter turn, and
 * a whole render (flatten, clean, look, marks, turns) for the JVM tests and the iPhone. On Android the flattening is
 * the GPU-backed `Matrix.setPolyToPoly` in `AndroidScanPlatform`, which then calls the same steps on the pixels.
 * Sealed's enlarging of B&W pages to 8 MP before the threshold is left out: Cairn's High (2,339 px) is the ceiling
 * (plan §4).
 */
object ScanRender {
    /** Stretch of an edge, as a share of its length, whose usual depth caps how far [cleanBorder] paints. */
    private const val BORDER_SPAN = 0.16f

    /**
     * Flattens the sheet [quad] (normalised, 0..1 of [img]) onto a page of its own shape with [longSide] on its long
     * side ([ScanMath.outputSize]) and applies [look]. [clean] false skips the edge trim and border paint, for a page
     * that is already flat (a card sheet). A flat page kept whole at its size is not warped at all, so it does not
     * soften. The caller wipes the result; [img] is left as it was.
     */
    fun render(img: ScanArgb, quad: ScanQuad, look: CleanUp, longSide: Int = ScanMath.HIGH_SIDE, clean: Boolean = true): ScanArgb {
        if (!clean && quad == ScanQuad.UNIT && maxOf(img.width, img.height) <= longSide) {
            // A finished page kept whole: no warp, so it doesn't soften a little each time it is made.
            val px = img.px.copyOf()
            ScanFilters.apply(look, px, img.width, img.height)
            return ScanArgb(px, img.width, img.height)
        }
        val (ow, oh) = ScanMath.outputSize(quad.inPixels(img.width, img.height), longSide)
        val flat = ScanWarp.perspective(img.px, img.width, img.height, quad, ow, oh)
        try {
            if (clean) {
                trimEdges(flat, ow, oh)
                cleanBorder(flat, ow, oh)
            }
            ScanFilters.apply(look, flat, ow, oh)
        } catch (t: Throwable) {
            flat.fill(0)
            throw t
        }
        return ScanArgb(flat, ow, oh)
    }

    /**
     * The finished page (Sealed's `PageMaking.turned`): [render], then [marks] drawn where they sat before the
     * [turns] quarter turns clockwise, then turned. [flat] is a page that is already flat (no trim, no border clean).
     */
    fun page(
        img: ScanArgb,
        quad: ScanQuad,
        look: CleanUp,
        longSide: Int = ScanMath.HIGH_SIDE,
        flat: Boolean = false,
        marks: List<PageMark> = emptyList(),
        turns: Int = 0,
    ): ScanArgb {
        var out = render(img, quad, look, longSide, clean = !flat)
        if (marks.isNotEmpty()) PageMarks.draw(out, PageMarks.unturn(marks, turns))
        repeat(turns and 3) {
            val next = rotate(out)
            out.wipe()
            out = next
        }
        return out
    }

    /**
     * True when the finished page is the picture exactly as it came (Sealed's `PageRecipe.keptAsItCame`): already
     * flat, whole, in its own colours, unturned and unmarked. Such a page needs no render.
     */
    fun keptAsItCame(quad: ScanQuad, look: CleanUp, flat: Boolean, turns: Int, marks: List<PageMark>): Boolean =
        flat && look == CleanUp.ORIGINAL && quad == ScanQuad.UNIT && (turns and 3) == 0 && marks.isEmpty()

    /**
     * A page found a pixel or two wide leaves a thin dark line of the table along its edge, which the
     * filters would then sharpen into a border. Each side's outermost lines (at most 1% of the page, and at
     * most 4) that are clearly darker than the page just inside are replaced by the first good line.
     */
    internal fun trimEdges(px: IntArray, w: Int, h: Int) {
        if (w < 40 || h < 40) return
        val depth = minOf(4, maxOf(1, minOf(w, h) / 100))
        fun lineMean(horizontal: Boolean, k: Int): Float {
            var s = 0L
            if (horizontal) { val o = k * w; for (x in 0 until w) s += ScanFilters.lum(px[o + x]); return s.toFloat() / w }
            for (y in 0 until h) s += ScanFilters.lum(px[y * w + k]); return s.toFloat() / h
        }
        fun copyLine(horizontal: Boolean, from: Int, to: Int) {
            if (horizontal) px.copyInto(px, to * w, from * w, from * w + w)
            else for (y in 0 until h) px[y * w + to] = px[y * w + from]
        }
        for (side in 0 until 4) {
            val horizontal = side < 2
            val n = if (horizontal) h else w
            val line = { k: Int -> if (side % 2 == 0) k else n - 1 - k }
            val inside = lineMean(horizontal, line(depth + 2))
            var bad = -1
            for (k in 0 until depth) if (lineMean(horizontal, line(k)) < inside * 0.82f) bad = k
            if (bad < 0) continue
            for (k in 0..bad) copyLine(horizontal, line(bad + 1), line(k))
        }
    }

    /** How far in from each side [cleanBorder] may paint, as a share of that side's length. */
    const val BORDER_DEPTH = 0.035f

    /**
     * Whatever is left of the desk, a shadow or a finger along the page's edges is painted over with the
     * paper's own colour. From each edge, every line of pixels is walked inward and painted while it is
     * clearly darker than the paper there, stopping at the first two pixels of paper, and never deeper than
     * [BORDER_DEPTH]. A printed border with white margin outside it is left alone, because the walk stops at
     * that margin before reaching it.
     */
    internal fun cleanBorder(px: IntArray, w: Int, h: Int) {
        if (w < 60 || h < 60) return
        val paper = ScanFilters.Paper(px, w, h)
        fun isPaper(x: Int, y: Int, p: FloatArray): Boolean {
            paper.at(x, y, p)
            val pl = 0.30078f * p[0] + 0.58594f * p[1] + 0.11328f * p[2]
            return ScanFilters.lum(px[y * w + x]) >= pl * 0.82f
        }
        /** How deep the dark band at the edge goes along one line of pixels (0 when it starts on paper). */
        fun reach(depth: Int, p: FloatArray, x: (Int) -> Int, y: (Int) -> Int): Int {
            var run = 0
            var end = 0
            var k = 0
            while (k < depth) {
                if (isPaper(x(k), y(k), p)) { run++; if (run >= 2) break } else { run = 0; end = k + 1 }
                k++
            }
            return end
        }
        /**
         * Leftover desk or shadow runs along an edge for a good stretch and changes depth smoothly. Where a
         * printed line meets the desk at the very edge, the band suddenly reaches deeper for a short stretch,
         * through the line. Each line's depth is capped at the usual depth around it (the median over
         * [BORDER_SPAN] of the edge), so those short dips are left alone and the printed line stays whole.
         */
        fun capped(ends: IntArray, depth: Int): IntArray {
            val n = ends.size
            val half = (n * BORDER_SPAN / 2).toInt().coerceAtLeast(1)
            val hist = IntArray(depth + 1)
            var count = 0
            fun add(v: Int, d: Int) { hist[v] += d; count += d }
            for (i in 0..minOf(half, n - 1)) add(ends[i], 1)
            val out = IntArray(n)
            for (i in 0 until n) {
                var need = (count + 1) / 2
                var m = 0
                while (m < depth && need > hist[m]) { need -= hist[m]; m++ }
                out[i] = minOf(ends[i], m + 1)
                val leave = i - half
                val enter = i + half + 1
                if (leave >= 0) add(ends[leave], -1)
                if (enter < n) add(ends[enter], 1)
            }
            return out
        }
        val paint = BooleanArray(w * h)
        val scratch = FloatArray(3)
        fun mark(ends: IntArray, depth: Int, x: (Int, Int) -> Int, y: (Int, Int) -> Int) {
            val c = capped(ends, depth)
            for (i in c.indices) for (k in 0 until c[i]) {
                val xx = x(i, k); val yy = y(i, k)
                if (!isPaper(xx, yy, scratch)) paint[yy * w + xx] = true
            }
        }
        val dx = (w * BORDER_DEPTH).toInt().coerceAtLeast(2)
        val dy = (h * BORDER_DEPTH).toInt().coerceAtLeast(2)
        /** One side's reach for each of its [n] lines of pixels, the lines shared out between cores. */
        fun side(n: Int, line: (Int, FloatArray) -> Int): IntArray {
            val ends = IntArray(n)
            ScanParallel.rows(n, w * h) { from, to ->
                val p = FloatArray(3)
                for (i in from until to) ends[i] = line(i, p)
            }
            return ends
        }
        val top = side(w) { c, p -> reach(dy, p, { c }, { it }) }
        val bottom = side(w) { c, p -> reach(dy, p, { c }, { h - 1 - it }) }
        val left = side(h) { r, p -> reach(dx, p, { it }, { r }) }
        val right = side(h) { r, p -> reach(dx, p, { w - 1 - it }, { r }) }
        mark(top, dy, { i, _ -> i }, { _, k -> k })
        mark(bottom, dy, { i, _ -> i }, { _, k -> h - 1 - k })
        mark(left, dx, { _, k -> k }, { i, _ -> i })
        mark(right, dx, { _, k -> w - 1 - k }, { i, _ -> i })
        ScanParallel.rows(h, w * h) { from, to ->
            val p = FloatArray(3)
            for (y in from until to) for (x in 0 until w) {
                val i = y * w + x
                if (!paint[i]) continue
                paper.at(x, y, p)
                px[i] = (0xFF shl 24) or (p[0].toInt().coerceIn(0, 255) shl 16) or (p[1].toInt().coerceIn(0, 255) shl 8) or p[2].toInt().coerceIn(0, 255)
            }
        }
        paint.fill(false)
        paper.wipe()
    }

    /** A quarter-turn clockwise, as a new picture; [img] is left as it was. */
    fun rotate(img: ScanArgb): ScanArgb {
        val w = img.width; val h = img.height
        val out = IntArray(w * h)
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in from until to) for (x in 0 until w) out[x * h + (h - 1 - y)] = img.px[y * w + x]
        }
        return ScanArgb(out, h, w)
    }
}

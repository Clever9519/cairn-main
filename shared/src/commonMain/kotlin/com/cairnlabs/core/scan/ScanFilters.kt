package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The scanner's looks (P34, Sealed Scan's page filters, replacing P32.9's `ScanPixels`; Owner's Q2). Plain ARGB
 * IntArrays as Android's `Bitmap.getPixels` gives them, so the same code runs on the phone and in the JVM tests.
 * Pixels are plaintext: every working buffer made here is zeroed before it is let go (as `ScanPixels` promised,
 * P18.6); the caller zeroes the pixels it passed in.
 *
 * Every document filter starts from [Paper]: an estimate of what bare paper looks like at every point of
 * the page, in red, green and blue. Dividing by it removes shadows, a lamp's warm cast and light falloff in
 * one step, before any contrast work, so the curves below never have to fight uneven light.
 *
 * - Clean: one white balance for the page, then only brightness evened and stretched in a straight line;
 *   colour, stamps and highlighter left as they are. No sharpening, so letters keep smooth edges.
 * - B&W (Sealed's Crisp B&W): Sauvola-style local threshold over a wide window on the evened page, drawn with a narrow
 *   anti-aliased ramp instead of a hard cut, so letters keep smooth edges. Small specks removed whole.
 * - Grey (Sealed's Grayscale): the same light fix in grey, then edge-keeping smoothing of paper grain.
 * - Vivid: for photos, ID cards and colourful pages: light evened and paper whitened first (really coloured
 *   paper keeps its colour), then levels and saturation.
 * - Original: untouched.
 */
object ScanFilters {
    fun apply(look: CleanUp, px: IntArray, w: Int, h: Int) {
        require(px.size >= w * h)
        if (w < 4 || h < 4) return
        when (look) {
            CleanUp.ORIGINAL -> Unit
            CleanUp.CLEAN -> clean(px, w, h)
            CleanUp.BLACK_WHITE -> blackAndWhite(px, w, h)
            CleanUp.GREY -> gray(px, w, h)
            CleanUp.VIVID -> vivid(px, w, h)
        }
    }

    /**
     * The look Smart scan picks for a flattened page: Clean for paper with writing on it (letters,
     * forms, receipts, whiteboards read as paper too), Vivid when the page is mostly picture or strong
     * colour (an ID card, a photo, a coloured brochure), where evening it out to white paper would spoil it.
     */
    fun choose(px: IntArray, w: Int, h: Int): CleanUp {
        if (w < 8 || h < 8) return CleanUp.CLEAN
        val paper = Paper(px, w, h)
        val level = paper.level
        val paperCoverage = paper.coverage
        paper.wipe()
        val step = max(1, (w * h) / 40_000)
        var n = 0; var coloured = 0; var dark = 0
        var i = 0
        while (i < w * h) {
            val c = px[i]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val hi = max(r, max(g, b)); val lo = min(r, min(g, b))
            if (hi - lo > 48 && hi > 50) coloured++
            if (hi < level * 0.45f) dark++
            n++
            i += step
        }
        val colourShare = coloured.toFloat() / n
        val darkShare = dark.toFloat() / n
        return when {
            paperCoverage < 0.5f -> CleanUp.VIVID
            colourShare > 0.22f -> CleanUp.VIVID
            darkShare > 0.45f -> CleanUp.VIVID
            else -> CleanUp.CLEAN
        }
    }

    // ---------------------------------------------------------------- paper estimate

    /**
     * The paper's colour on a coarse grid ([cell] pixels square), smoothed, read back with bilinear
     * interpolation. Built from the brightest pixels of each cell (bare paper between the ink); cells with
     * no paper at all (a photo, a filled box) borrow from their neighbours.
     */
    class Paper(px: IntArray, private val w: Int, private val h: Int) {
        val cell = max(12, max(w, h) / 36)
        private val gw = (w + cell - 1) / cell
        private val gh = (h + cell - 1) / cell
        private val r = FloatArray(gw * gh)
        private val g = FloatArray(gw * gh)
        private val b = FloatArray(gw * gh)

        /** Median paper brightness over the page, 0..255. */
        val level: Float

        /** Share of the page's cells that showed bare paper (low on a photo, an ID card or a dark slide). */
        val coverage: Float

        init {
            val lumHist = IntArray(256)
            val valid = BooleanArray(gw * gh)
            val l = FloatArray(gw * gh)
            val step = max(1, cell / 12)
            for (cy in 0 until gh) for (cx in 0 until gw) {
                lumHist.fill(0)
                val x0 = cx * cell; val y0 = cy * cell
                val x1 = min(w, x0 + cell); val y1 = min(h, y0 + cell)
                var n = 0
                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) { lumHist[lum(px[y * w + x])]++; n++; x += step }
                    y += step
                }
                // The 85th percentile: high enough to skip ink, low enough to skip glare.
                val target = (n * 0.85f).toInt()
                var acc = 0; var p = 0
                while (p < 255 && acc + lumHist[p] <= target) { acc += lumHist[p]; p++ }
                // Average colour of the pixels at or just under that level: the paper's own tint.
                var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0
                val lo = p - 12
                y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        val c = px[y * w + x]
                        if (lum(c) >= lo) { sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF; cnt++ }
                        x += step
                    }
                    y += step
                }
                val i = cy * gw + cx
                if (cnt > 0) { r[i] = sr.toFloat() / cnt; g[i] = sg.toFloat() / cnt; b[i] = sb.toFloat() / cnt }
                l[i] = p.toFloat()
            }
            val sorted = l.sortedArray()
            level = sorted[(sorted.size * 0.6f).toInt().coerceAtMost(sorted.size - 1)].coerceAtLeast(40f)
            // Cells far darker than the page's paper hold a picture or a filled area, not paper in shadow.
            for (i in l.indices) valid[i] = l[i] >= level * 0.42f
            coverage = valid.count { it }.toFloat() / valid.size
            fillInvalid(valid)
            // Text-heavy cells read a little dark: lift each from its brightest neighbours, then smooth.
            maxFilter(r); maxFilter(g); maxFilter(b)
            repeat(2) { smooth(r); smooth(g); smooth(b) }
            lumHist.fill(0)
            valid.fill(false)
            l.fill(0f)
            sorted.fill(0f)
        }

        /** Zeroes the paper's colours (they are a coarse picture of the page). */
        fun wipe() {
            r.fill(0f)
            g.fill(0f)
            b.fill(0f)
        }

        private fun fillInvalid(valid: BooleanArray) {
            if (valid.none { it }) { valid.fill(true); return }
            var pending = valid.count { !it }
            var guard = 0
            while (pending > 0 && guard++ < gw + gh) {
                val nextValid = valid.copyOf()
                for (cy in 0 until gh) for (cx in 0 until gw) {
                    val i = cy * gw + cx
                    if (valid[i]) continue
                    var sr = 0f; var sg = 0f; var sb = 0f; var n = 0
                    for (dy in -1..1) for (dx in -1..1) {
                        val x = cx + dx; val y = cy + dy
                        if (x !in 0 until gw || y !in 0 until gh) continue
                        val j = y * gw + x
                        if (valid[j]) { sr += r[j]; sg += g[j]; sb += b[j]; n++ }
                    }
                    if (n > 0) { r[i] = sr / n; g[i] = sg / n; b[i] = sb / n; nextValid[i] = true; pending-- }
                }
                nextValid.copyInto(valid)
                nextValid.fill(false)
            }
        }

        /**
         * Each cell takes the third brightest of itself and its eight neighbours: a cell darkened by dense
         * text recovers its paper, while one bright outlier (a punched hole, a glint) cannot spread a halo.
         */
        private fun maxFilter(a: FloatArray) {
            val src = a.copyOf()
            val win = FloatArray(9)
            for (cy in 0 until gh) for (cx in 0 until gw) {
                var k = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val x = (cx + dx).coerceIn(0, gw - 1); val y = (cy + dy).coerceIn(0, gh - 1)
                    win[k++] = src[y * gw + x]
                }
                win.sort()
                a[cy * gw + cx] = win[6]
            }
            src.fill(0f)
            win.fill(0f)
        }

        private fun smooth(a: FloatArray) {
            val src = a.copyOf()
            for (cy in 0 until gh) for (cx in 0 until gw) {
                var s = 0f
                for (dy in -1..1) for (dx in -1..1) {
                    val x = (cx + dx).coerceIn(0, gw - 1); val y = (cy + dy).coerceIn(0, gh - 1)
                    s += src[y * gw + x] * (if (dx == 0 && dy == 0) 4f else if (dx == 0 || dy == 0) 2f else 1f)
                }
                a[cy * gw + cx] = s / 16f
            }
            src.fill(0f)
        }

        /** Paper colour at a pixel, written into [out] as r, g, b (each at least 1). */
        fun at(x: Int, y: Int, out: FloatArray) {
            val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val x0 = fx.toInt(); val y0 = fy.toInt()
            val x1 = min(gw - 1, x0 + 1); val y1 = min(gh - 1, y0 + 1)
            val tx = fx - x0; val ty = fy - y0
            fun bl(a: FloatArray): Float {
                val top = a[y0 * gw + x0] * (1 - tx) + a[y0 * gw + x1] * tx
                val bot = a[y1 * gw + x0] * (1 - tx) + a[y1 * gw + x1] * tx
                return max(1f, top * (1 - ty) + bot * ty)
            }
            out[0] = bl(r); out[1] = bl(g); out[2] = bl(b)
        }
    }

    fun lum(c: Int): Int = (77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /**
     * The page with uneven light taken out: every channel divided by the paper under it, so bare paper
     * reads 255 everywhere. Returned as three planes of 0..255 floats (r, g, b). Where the page shows little
     * paper (a photo, an ID card), [strength] below 1 mixes in one global white instead, so a picture is not
     * flattened into grey.
     */
    private class Even(val r: FloatArray, val g: FloatArray, val b: FloatArray, val paper: Paper) {
        fun wipe() {
            r.fill(0f)
            g.fill(0f)
            b.fill(0f)
            paper.wipe()
        }
    }

    private fun even(px: IntArray, w: Int, h: Int): Even {
        val paper = Paper(px, w, h)
        val n = w * h
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n)
        // Global white: the average colour of the brightest 2%, used where there is little paper to go by.
        val hist = lumHistogram(px, w, h)
        var acc = 0; var cut = 255
        while (cut > 0 && acc + hist[cut] < n * 0.02f) { acc += hist[cut]; cut-- }
        // The bright pixels' colours, counted per value so bands can be added up exactly.
        val bright = ScanParallel.histogram(h, n, 3 * 256) { from, to, part ->
            for (i in from * w until to * w) {
                val c = px[i]
                if (lum(c) >= cut) { part[(c shr 16) and 0xFF]++; part[256 + ((c shr 8) and 0xFF)]++; part[512 + (c and 0xFF)]++ }
            }
        }
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var cnt = 0
        for (v in 0..255) {
            sr += v.toDouble() * bright[v]; sg += v.toDouble() * bright[256 + v]; sb += v.toDouble() * bright[512 + v]
            cnt += bright[v]
        }
        hist.fill(0)
        bright.fill(0)
        val gr = max(1f, (sr / max(1, cnt)).toFloat()); val gg = max(1f, (sg / max(1, cnt)).toFloat()); val gb = max(1f, (sb / max(1, cnt)).toFloat())
        val s = ((paper.coverage - 0.35f) / 0.35f).coerceIn(0f, 1f)
        ScanParallel.rows(h, n) { from, to ->
            val p = FloatArray(3)
            for (y in from until to) for (x in 0 until w) {
                paper.at(x, y, p)
                val i = y * w + x
                val c = px[i]
                r[i] = ((c shr 16) and 0xFF) * 255f / (gr + (p[0] - gr) * s)
                g[i] = ((c shr 8) and 0xFF) * 255f / (gg + (p[1] - gg) * s)
                b[i] = (c and 0xFF) * 255f / (gb + (p[2] - gb) * s)
            }
        }
        return Even(r, g, b, paper)
    }

    // ---------------------------------------------------------------- the light, on brightness only

    /**
     * One colour correction for the whole page, taken from its brightest 15% (mostly bare paper): each
     * channel's gain brings the paper's median colour to a neutral grey of the same brightness. Gains stay
     * within 0.75..1.33. If the paper is still clearly coloured after that, the paper itself is coloured
     * rather than the light, and the correction fades out.
     */
    internal fun whiteGains(px: IntArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val step = max(1, sqrt(n / 250_000.0).toInt())
        val hist = IntArray(256)
        var count = 0
        var y = 0
        while (y < h) { var x = 0; while (x < w) { hist[lum(px[y * w + x])]++; count++; x += step }; y += step }
        var acc = 0; var cut = 255
        while (cut > 0 && acc + hist[cut] < count * 0.15f) { acc += hist[cut]; cut-- }
        val hr = IntArray(256); val hg = IntArray(256); val hb = IntArray(256)
        var m = 0
        y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = px[y * w + x]
                if (lum(c) >= cut) { hr[(c shr 16) and 0xFF]++; hg[(c shr 8) and 0xFF]++; hb[c and 0xFF]++; m++ }
                x += step
            }
            y += step
        }
        hist.fill(0)
        val none = floatArrayOf(1f, 1f, 1f)
        if (m == 0) return none
        fun median(a: IntArray): Float { var s = 0; for (v in 0..255) { s += a[v]; if (s * 2 >= m) return max(1, v).toFloat() }; return 255f }
        val pr = median(hr); val pg = median(hg); val pb = median(hb)
        hr.fill(0); hg.fill(0); hb.fill(0)
        val target = (pr + pg + pb) / 3f
        if (target < 40f) return none
        val full = floatArrayOf((target / pr).coerceIn(0.75f, 1.33f), (target / pg).coerceIn(0.75f, 1.33f), (target / pb).coerceIn(0.75f, 1.33f))
        val cr = pr * full[0]; val cg = pg * full[1]; val cb = pb * full[2]
        val left = max(cr, max(cg, cb)) - min(cr, min(cg, cb))
        val t = ((16f - left) / 8f).coerceIn(0f, 1f)
        val strength = t * t * (3 - 2 * t)
        return FloatArray(3) { 1f + (full[it] - 1f) * strength }
    }

    /**
     * The page's brightness with the light evened out: each pixel divided by the brightness of the paper
     * under it, so shadows and falloff go while colour is left alone. Where the page shows little paper (a
     * photo, an ID card), one page-wide white is used instead, so a picture is not flattened into grey.
     * [px] must already be white-balanced. Returns 0..255 per pixel, paper at about 255.
     */
    private fun flatLight(px: IntArray, w: Int, h: Int): ByteArray {
        val paper = Paper(px, w, h)
        val n = w * h
        val hist = lumHistogram(px, w, h)
        var acc = 0; var cut = 255
        while (cut > 0 && acc + hist[cut] < n * 0.02f) { acc += hist[cut]; cut-- }
        var sum = 0L; var cnt = 0
        for (l in cut..255) { sum += l.toLong() * hist[l]; cnt += hist[l] }
        hist.fill(0)
        val global = max(1f, sum.toFloat() / max(1, cnt))
        val s = ((paper.coverage - 0.35f) / 0.35f).coerceIn(0f, 1f)
        val out = ByteArray(n)
        ScanParallel.rows(h, n) { from, to ->
            val p = FloatArray(3)
            for (y in from until to) for (x in 0 until w) {
                paper.at(x, y, p)
                val pl = 0.30078f * p[0] + 0.58594f * p[1] + 0.11328f * p[2]
                val white = global + (pl - global) * s
                val i = y * w + x
                out[i] = (lum(px[i]) * 255f / max(1f, white)).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        paper.wipe()
        return out
    }

    /**
     * A straight-line contrast stretch, no curve: the darkest 0.1% (the ink) is drawn at half its level, so
     * faded print reads dark, and [white] and above become pure white. Grey edges of letters stay grey in
     * between, so text stays smooth.
     */
    private fun stretch(flat: ByteArray, white: Int): IntArray {
        val hist = byteHistogram(flat)
        var acc = 0; var lo = 0
        while (lo < 255 && acc + hist[lo] < flat.size * 0.001f) { acc += hist[lo]; lo++ }
        lo = lo.coerceAtMost(100)
        hist.fill(0)
        val lo2 = lo * 0.5f
        return IntArray(256) { v ->
            if (v <= lo) (v * lo2 / max(1, lo)).roundToInt()
            else (lo2 + (v - lo) * (255 - lo2) / max(1, white - lo)).roundToInt().coerceIn(0, 255)
        }
    }

    private fun applyGains(px: IntArray, g: FloatArray) {
        if (g[0] == 1f && g[1] == 1f && g[2] == 1f) return
        val lr = IntArray(256) { (it * g[0]).roundToInt() }
        val lg = IntArray(256) { (it * g[1]).roundToInt() }
        val lb = IntArray(256) { (it * g[2]).roundToInt() }
        ScanParallel.rows(px.size, px.size) { from, to ->
            for (i in from until to) { val c = px[i]; px[i] = argb(lr[(c shr 16) and 0xFF], lg[(c shr 8) and 0xFF], lb[c and 0xFF]) }
        }
    }

    /** White-balanced, light-evened, stretched brightness: the shared start of Grey and B&W. The caller zeroes it. */
    private fun evenedGray(px: IntArray, w: Int, h: Int, white: Int): ByteArray {
        applyGains(px, whiteGains(px, w, h))
        val flat = flatLight(px, w, h)
        val k = stretch(flat, white)
        ScanParallel.rows(flat.size, flat.size) { from, to ->
            for (i in from until to) flat[i] = k[flat[i].toInt() and 0xFF].toByte()
        }
        return flat
    }

    // ---------------------------------------------------------------- Clean (colour)

    const val CLEAN_WHITE = 240

    /** Levels below this are ink and are made darker by [inkCurve]; paper and light marks above it are kept. */
    private const val INK_KNEE = 215
    private const val INK_GAMMA = 2f
    const val CLEAN_SHARPEN = 0.8f
    /** Colourfulness (spread / brightest channel) at which a mark counts as coloured and keeps its tone. */
    private const val INK_SATURATION = 0.35f

    /**
     * Colour kept as photographed; only brightness is changed. One white balance for the page, then each
     * pixel scaled so its brightness becomes the evened, stretched one: shadows go, paper turns white, and
     * stamps keep their colour. Ink is then deepened (a page's darkest marks are often a logo or a ruled
     * line, which leaves ordinary text mid-grey after the stretch) and letter edges are firmed up a little,
     * on brightness only, so colours don't fringe.
     */
    private fun clean(px: IntArray, w: Int, h: Int) {
        applyGains(px, whiteGains(px, w, h))
        val flat = flatLight(px, w, h)
        var target: ByteArray? = null
        var sharpened: ByteArray? = null
        try {
            val plain = stretch(flat, CLEAN_WHITE)
            val k = inkCurve(plain)
            val levels = ByteArray(flat.size).also { target = it }
            ScanParallel.rows(flat.size, flat.size) { from, to ->
                for (i in from until to) levels[i] = k[flat[i].toInt() and 0xFF].toByte()
            }
            val sharp = sharpenLevels(levels, w, h, CLEAN_SHARPEN).also { sharpened = it }
            colourFromLevels(px, w, h, flat, plain, sharp)
        } finally {
            flat.fill(0)
            target?.fill(0)
            sharpened?.fill(0)
        }
    }

    /** Clean's last step: each pixel's colour scaled so its brightness becomes the firmer level. */
    private fun colourFromLevels(px: IntArray, w: Int, h: Int, flat: ByteArray, plain: IntArray, sharp: ByteArray) {
        ScanParallel.rows(h, w * h) { from, to ->
            for (i in from * w until to * w) {
                val c = px[i]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                val l = lum(c)
                // Grey ink gets the deeper, firmer level; coloured marks (stamps, signatures in blue) keep their tone.
                val hi = max(r, max(g, b)); val lo = min(r, min(g, b))
                val grey = if (hi == 0) 1f else (1f - (hi - lo).toFloat() / hi / INK_SATURATION).coerceIn(0f, 1f)
                val p0 = plain[flat[i].toInt() and 0xFF]
                val t = (p0 + ((sharp[i].toInt() and 0xFF) - p0) * grey).roundToInt().coerceIn(0, 255)
                px[i] = if (l < 2) argb(t, t, t) else {
                    val f = t.toFloat() / l
                    argb((r * f).roundToInt(), (g * f).roundToInt(), (b * f).roundToInt())
                }
            }
        }
    }

    /** Darkens the levels below [INK_KNEE] along a power curve; it meets the levels above it unchanged. */
    private fun inkCurve(k: IntArray): IntArray = IntArray(256) { v ->
        val x = k[v]
        if (x >= INK_KNEE) x else (INK_KNEE * (x.toFloat() / INK_KNEE).pow(INK_GAMMA)).roundToInt()
    }

    /** A 3x3 unsharp mask on one channel of levels. */
    private fun sharpenLevels(g: ByteArray, w: Int, h: Int, amount: Float): ByteArray {
        val out = g.copyOf()
        val a = (amount * 256).roundToInt()
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in max(1, from) until min(h - 1, to)) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    var sum = 0
                    for (dy in -1..1) { val o = i + dy * w; sum += (g[o - 1].toInt() and 0xFF) + (g[o].toInt() and 0xFF) + (g[o + 1].toInt() and 0xFF) }
                    val v = g[i].toInt() and 0xFF
                    out[i] = (v + ((v - sum / 9) * a shr 8)).coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }

    // ---------------------------------------------------------------- Crisp B&W

    const val BW_K = 0.2f
    const val BW_RAMP = 5f
    private const val BW_PAPER = 222

    /**
     * Sauvola-style local threshold on the evened page, over a wide window (a tenth of the page), drawn
     * with a narrow anti-aliased ramp so letter edges stay smooth. Specks smaller than a full stop at this
     * size are removed whole. (Sealed's renderer made B&W pages larger first; Cairn keeps High, 2,339 px, as the
     * ceiling, P34 plan §4.)
     */
    private fun blackAndWhite(px: IntArray, w: Int, h: Int) {
        val n = evenedGray(px, w, h, white = 236)
        val out = ByteArray(w * h)
        try {
            threshold(n, out, w, h)
            removeSpecks(out, w, h, minArea = max(2, (max(w, h) / 1600).let { it * it }))
            greyToArgb(out, px, w, h)
        } finally {
            n.fill(0)
            out.fill(0)
        }
    }

    /** B&W's threshold of the evened page [n] into [out]: local mean and spread, then the anti-aliased ramp. */
    private fun threshold(n: ByteArray, out: ByteArray, w: Int, h: Int) {
        val inkBlack = inkLevelGray(n, floor = 40, cap = 100)
        // Local mean and spread at a quarter of the resolution (they change slowly), read back smoothly.
        val f = 4
        val sw = (w + f - 1) / f; val sh = (h + f - 1) / f
        val m1 = DoubleArray(sw * sh); val m2 = DoubleArray(sw * sh); val cnt = IntArray(sw * sh)
        // Banded by rows of the small grid, so no two threads add into the same cell.
        ScanParallel.rows(sh, w * h) { from, to ->
            for (y in from * f until min(h, to * f)) for (x in 0 until w) {
                val v = (n[y * w + x].toInt() and 0xFF).toDouble()
                val j = (y / f) * sw + x / f
                m1[j] += v; m2[j] += v * v; cnt[j]++
            }
        }
        for (j in m1.indices) { m1[j] /= cnt[j]; m2[j] /= cnt[j] }
        val radius = max(4, max(w, h) / 20 / f)
        val mean = boxMean(m1, sw, sh, radius)
        val sq = boxMean(m2, sw, sh, radius)
        val thr = FloatArray(sw * sh)
        for (j in thr.indices) {
            val sd = sqrt(max(0.0, sq[j] - mean[j] * mean[j]))
            thr[j] = (mean[j] * (1 + BW_K * (sd / 128.0 - 1))).toFloat()
        }
        m1.fill(0.0)
        m2.fill(0.0)
        cnt.fill(0)
        mean.fill(0.0)
        sq.fill(0.0)
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in from until to) {
                val fy = ((y + 0.5f) / f - 0.5f).coerceIn(0f, (sh - 1).toFloat())
                val y0 = fy.toInt(); val y1 = min(sh - 1, y0 + 1); val ty = fy - y0
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) / f - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                    val x0 = fx.toInt(); val x1 = min(sw - 1, x0 + 1); val tx = fx - x0
                    val t = (thr[y0 * sw + x0] * (1 - tx) + thr[y0 * sw + x1] * tx) * (1 - ty) +
                        (thr[y1 * sw + x0] * (1 - tx) + thr[y1 * sw + x1] * tx) * ty
                    val v = n[y * w + x].toInt() and 0xFF
                    val o = when {
                        v >= BW_PAPER -> 255 // clean paper is always white: no grain, no speckle
                        v <= inkBlack -> 0 // real ink is always black, whatever its surroundings
                        else -> (128 + (v - min(t, BW_PAPER - 8f)) * BW_RAMP).roundToInt().coerceIn(0, 255)
                    }
                    out[y * w + x] = o.toByte()
                }
            }
        }
        thr.fill(0f)
    }

    /** Darker quarter of the ink on an evened grey page, as [inkLevel] does for colour. */
    private fun inkLevelGray(g: ByteArray, floor: Int, cap: Int): Int {
        val hist = byteHistogram(g)
        var ink = 0
        for (l in 0 until 170) ink += hist[l]
        if (ink < g.size / 500) return floor.also { hist.fill(0) }
        var acc = 0; var v = 0
        while (v < 169 && acc + hist[v] < ink * 0.25f) { acc += hist[v]; v++ }
        hist.fill(0)
        return v.coerceIn(floor, cap)
    }

    /**
     * Dark blobs (8-connected) smaller than [minArea] pixels are turned white, with the grey rim around
     * them: dust, grain and noise. The size is kept well under the dot of an i at the page's size.
     */
    private fun removeSpecks(g: ByteArray, w: Int, h: Int, minArea: Int) {
        val seen = BooleanArray(w * h)
        val stack = IntArray(minArea + 1)
        val blob = IntArray(minArea + 1)
        for (start in 0 until w * h) {
            if (seen[start] || (g[start].toInt() and 0xFF) >= 128) continue
            var sp = 0; var size = 0; var big = false
            stack[sp++] = start; seen[start] = true
            // Walk the blob; once it is known to be big enough, keep marking it seen but stop recording.
            val queue = ArrayDeque<Int>()
            while (sp > 0 || queue.isNotEmpty()) {
                val i = if (sp > 0) stack[--sp] else queue.removeLast()
                if (!big) { if (size < blob.size) blob[size] = i; size++; if (size >= minArea) big = true }
                val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (seen[j] || (g[j].toInt() and 0xFF) >= 128) continue
                    seen[j] = true
                    if (sp < stack.size) stack[sp++] = j else queue.addLast(j)
                }
            }
            if (big) continue
            for (k in 0 until size) {
                val i = blob[k]
                val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h) g[ny * w + nx] = 255.toByte()
                }
            }
        }
        seen.fill(false)
        stack.fill(0)
        blob.fill(0)
    }

    /** Box mean of radius [r] using a summed-area table (small, quarter-resolution grids only). */
    private fun boxMean(a: DoubleArray, w: Int, h: Int, r: Int): DoubleArray {
        val s = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0.0
            for (x in 0 until w) { row += a[y * w + x]; s[(y + 1) * (w + 1) + x + 1] = s[y * (w + 1) + x + 1] + row }
        }
        val out = DoubleArray(w * h)
        // [w] x [h] is the quarter-size grid; reading the table back is the only part that can be split.
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in from until to) for (x in 0 until w) {
                val x0 = max(0, x - r); val y0 = max(0, y - r); val x1 = min(w, x + r + 1); val y1 = min(h, y + r + 1)
                val sum = s[y1 * (w + 1) + x1] - s[y0 * (w + 1) + x1] - s[y1 * (w + 1) + x0] + s[y0 * (w + 1) + x0]
                out[y * w + x] = sum / ((x1 - x0) * (y1 - y0))
            }
        }
        s.fill(0.0)
        return out
    }

    // ---------------------------------------------------------------- Grayscale

    /**
     * The same light fix as Clean, in grey, then an edge-keeping smoothing: paper grain and noise that the
     * evening brings up are smoothed away, while letter edges, which differ a lot from their neighbours,
     * are left as they are.
     */
    private fun gray(px: IntArray, w: Int, h: Int) {
        val g = evenedGray(px, w, h, white = 238)
        var smoothed: ByteArray? = null
        try {
            val out = edgeKeepingSmooth(g, w, h, sigma = 14f).also { smoothed = it }
            greyToArgb(out, px, w, h)
        } finally {
            g.fill(0)
            smoothed?.fill(0)
        }
    }

    /** A 3x3 bilateral filter: neighbours count less the further they are and the more they differ. */
    private fun edgeKeepingSmooth(g: ByteArray, w: Int, h: Int, sigma: Float): ByteArray {
        val range = FloatArray(256) { d -> kotlin.math.exp(-(d * d) / (2f * sigma * sigma)) }
        val out = g.copyOf()
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in max(1, from) until min(h - 1, to)) for (x in 1 until w - 1) {
                val i = y * w + x
                val c = g[i].toInt() and 0xFF
                var sum = c.toFloat(); var wt = 1f
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val v = g[i + dy * w + dx].toInt() and 0xFF
                    val k = range[abs(v - c)] * (if (dx == 0 || dy == 0) 0.6f else 0.37f)
                    sum += v * k; wt += k
                }
                out[i] = (sum / wt).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    // ---------------------------------------------------------------- Vivid

    private fun vivid(px: IntArray, w: Int, h: Int) {
        // First the light: every channel divided by the paper under it, so shadows, falloff and a lamp's
        // cast all go and white paper comes out white. Only then levels and colour, so the boost lands on
        // the ink, stamps and pictures, never on a shadow.
        val e = even(px, w, h)
        try {
            vividFrom(e, px, w, h)
        } finally {
            e.wipe()
        }
        sharpen(px, w, h, 0.3f)
    }

    private fun vividFrom(e: Even, px: IntArray, w: Int, h: Int) {
        val n = w * h
        // Paper that is really coloured (a pink form, a yellow note) keeps its colour: its tint, measured
        // on the paper estimate, is put back. A mild tint is the lamp, and stays removed.
        val p = FloatArray(3)
        var tr = 0.0; var tg = 0.0; var tb = 0.0; var nt = 0
        val step = max(1, e.paper.cell / 2)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) { e.paper.at(x, y, p); tr += p[0]; tg += p[1]; tb += p[2]; nt++; x += step }
            y += step
        }
        val ar = (tr / nt).toFloat(); val ag = (tg / nt).toFloat(); val ab = (tb / nt).toFloat()
        val top = max(ar, max(ag, ab))
        val tint = (top - min(ar, min(ag, ab))) / max(1f, top)
        val keep = ((tint - 0.14f) / 0.12f).coerceIn(0f, 1f)
        val kr = 1f + (ar / top - 1f) * keep; val kg = 1f + (ag / top - 1f) * keep; val kb = 1f + (ab / top - 1f) * keep
        val hist = ScanParallel.histogram(n, n) { from, to, part ->
            for (i in from until to) {
                e.r[i] *= kr; e.g[i] *= kg; e.b[i] *= kb
                part[(0.30078f * e.r[i] + 0.58594f * e.g[i] + 0.11328f * e.b[i]).roundToInt().coerceIn(0, 255)]++
            }
        }
        var acc = 0; var lo = 0
        while (lo < 255 && acc + hist[lo] < n * 0.005f) { acc += hist[lo]; lo++ }
        hist.fill(0)
        val black = lo.coerceAtMost(60)
        val s = IntArray(256) { v ->
            val t = ((v - black).toFloat() / (236 - black)).coerceIn(0f, 1f)
            val sc = t * t * (3 - 2 * t)
            ((0.6f * t + 0.4f * sc) * 255).roundToInt()
        }
        ScanParallel.rows(n, n) { from, to ->
            for (i in from until to) {
                val rr = s[e.r[i].roundToInt().coerceIn(0, 255)]
                val gg = s[e.g[i].roundToInt().coerceIn(0, 255)]
                val bb = s[e.b[i].roundToInt().coerceIn(0, 255)]
                val l = (77 * rr + 150 * gg + 29 * bb) shr 8
                px[i] = argb((l + (rr - l) * 1.4f).roundToInt(), (l + (gg - l) * 1.4f).roundToInt(), (l + (bb - l) * 1.4f).roundToInt())
            }
        }
    }

    // ---------------------------------------------------------------- shared

    private fun lumHistogram(px: IntArray, w: Int, h: Int): IntArray =
        ScanParallel.histogram(h, w * h) { from, to, hist -> for (i in from * w until to * w) hist[lum(px[i])]++ }

    private fun byteHistogram(a: ByteArray): IntArray =
        ScanParallel.histogram(a.size, a.size) { from, to, hist -> for (i in from until to) hist[a[i].toInt() and 0xFF]++ }

    private fun greyToArgb(g: ByteArray, px: IntArray, w: Int, h: Int) {
        ScanParallel.rows(h, w * h) { from, to ->
            for (i in from * w until to * w) { val v = g[i].toInt() and 0xFF; px[i] = argb(v, v, v) }
        }
    }

    /** Unsharp mask with a 3x3 box: adds [amount] of each pixel's difference from its neighbourhood. */
    private fun sharpen(px: IntArray, w: Int, h: Int, amount: Float) {
        val src = px.copyOf()
        try {
            sharpenFrom(src, px, w, h, amount)
        } finally {
            src.fill(0)
        }
    }

    private fun sharpenFrom(src: IntArray, px: IntArray, w: Int, h: Int, amount: Float) {
        val a = (amount * 256).roundToInt()
        ScanParallel.rows(h, w * h) { from, to ->
            for (y in max(1, from) until min(h - 1, to)) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    var sr = 0; var sg = 0; var sb = 0
                    for (dy in -1..1) for (dx in -1..1) {
                        val c = src[i + dy * w + dx]
                        sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
                    }
                    val c = src[i]
                    val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                    px[i] = argb(r + ((r - sr / 9) * a shr 8), g + ((g - sg / 9) * a shr 8), b + ((b - sb / 9) * a shr 8))
                }
            }
        }
    }
}

package com.cairnlabs.core.scan

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P34: the five looks (Sealed Scan's filters, Owner's Q2) and Smart scan's pick, from Sealed's ScanEngineTest and
 * SmartScanTest, rewired to Cairn's names.
 */
class ScanFiltersTest {

    @Test
    fun theLooksAreSealedsFiveInCairnsOrderAndWords() {
        assertEquals(listOf("Original", "Clean", "B&W", "Grey", "Vivid"), CleanUp.entries.map { it.label })
    }

    /** A flat page under a lamp: light falling off to one corner, a warm cast, grey text, a red stamp. */
    private fun litPage(w: Int = 600, h: Int = 800): Pair<IntArray, (Int, Int) -> Char> {
        val kind = { x: Int, y: Int ->
            when {
                x in 380..470 && y in 80..150 -> 'r' // stamp
                y in 200..700 && (y - 200) % 30 < 8 && x in 60..(540 - ((y - 200) / 30 % 4) * 40) -> 't'
                else -> 'p'
            }
        }
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val lit = 1f - 0.45f * (x + y).toFloat() / (w + h) // a strong shadow toward the bottom right
            val (r, g, b) = when (kind(x, y)) {
                'r' -> Triple(200, 40, 40)
                't' -> Triple(95, 92, 88)
                else -> Triple(235, 220, 190)
            }
            px[y * w + x] = (0xFF shl 24) or ((r * lit).roundToInt() shl 16) or ((g * lit).roundToInt() shl 8) or (b * lit).roundToInt()
        }
        return px to kind
    }

    private fun ch(c: Int, k: Int) = (c shr (16 - 8 * k)) and 0xFF

    private fun hex(c: Int) = c.toUInt().toString(16)

    @Test
    fun originalLeavesThePageAsItIs() {
        val (px, _) = litPage()
        val before = px.copyOf()
        ScanFilters.apply(CleanUp.ORIGINAL, px, 600, 800)
        assertContentEquals(before, px)
    }

    @Test
    fun cleanMakesShadowedTintedPaperWhiteAndTextBlackAndKeepsTheStampRed() {
        val (px, kind) = litPage()
        ScanFilters.apply(CleanUp.CLEAN, px, 600, 800)
        for (y in 10 until 790 step 7) for (x in 10 until 590 step 7) {
            val c = px[y * 600 + x]
            when (kind(x, y)) {
                'p' -> if (kind(x + 3, y) == 'p' && kind(x - 3, y) == 'p' && kind(x, y + 3) == 'p' && kind(x, y - 3) == 'p') {
                    assertTrue(ch(c, 0) >= 245 && ch(c, 1) >= 245 && ch(c, 2) >= 245, "paper at $x,$y not white: ${hex(c)}")
                }
                't' -> if (kind(x, y + 2) == 't' && kind(x, y - 2) == 't') assertTrue(ScanFilters.lum(c) < 70, "text at $x,$y too light")
                'r' -> if (x in 390..460 && y in 90..140) assertTrue(ch(c, 0) > ch(c, 1) + 80, "stamp at $x,$y lost its red")
            }
        }
    }

    @Test
    fun vividEvensTheLightAndPushesColour() {
        val (px, kind) = litPage()
        ScanFilters.apply(CleanUp.VIVID, px, 600, 800)
        var lo = 255
        var hi = 0
        for (y in 20 until 780 step 9) for (x in 20 until 580 step 9) {
            if (kind(x, y) != 'p' || kind(x, y + 9) != 'p' || kind(x, y - 9) != 'p') continue
            val l = ScanFilters.lum(px[y * 600 + x])
            lo = minOf(lo, l)
            hi = max(hi, l)
        }
        assertTrue(hi - lo < 16, "paper brightness should be even across the shadow, spread was ${hi - lo}")
        val stamp = px[115 * 600 + 425]
        assertTrue(ch(stamp, 0) - ch(stamp, 1) > 140, "the stamp should be strong red")
    }

    @Test
    fun blackAndWhiteIsOnlyPaperAndInk() {
        val (px, kind) = litPage()
        ScanFilters.apply(CleanUp.BLACK_WHITE, px, 600, 800)
        for (y in 10 until 790 step 5) for (x in 10 until 590 step 5) {
            val c = px[y * 600 + x]
            assertTrue(ch(c, 0) == ch(c, 1) && ch(c, 1) == ch(c, 2), "grey at $x,$y")
            val v = ScanFilters.lum(c)
            when (kind(x, y)) {
                'p' -> if (kind(x, y + 4) == 'p' && kind(x, y - 4) == 'p' && kind(x + 4, y) == 'p' && kind(x - 4, y) == 'p') {
                    assertEquals(255, v, "paper at $x,$y")
                }
                't' -> if (kind(x, y + 2) == 't' && kind(x, y - 2) == 't') assertTrue(v < 40, "text at $x,$y is $v")
            }
        }
    }

    @Test
    fun greyIsNeutralAndEven() {
        val (px, kind) = litPage()
        ScanFilters.apply(CleanUp.GREY, px, 600, 800)
        for (y in 10 until 790 step 11) for (x in 10 until 590 step 11) {
            val c = px[y * 600 + x]
            assertTrue(ch(c, 0) == ch(c, 1) && ch(c, 1) == ch(c, 2))
            if (kind(x, y) == 'p' && kind(x, y + 4) == 'p' && kind(x, y - 4) == 'p' && kind(x + 4, y) == 'p' && kind(x - 4, y) == 'p' && kind(x + 30, y) != 'r') {
                assertTrue(ch(c, 0) >= 245, "paper at $x,$y is ${ch(c, 0)}")
            }
        }
    }

    @Test
    fun aTinyPictureIsLeftAlone() {
        for (look in CleanUp.entries) {
            val px = IntArray(9) { 0xFF123456.toInt() }
            ScanFilters.apply(look, px, 3, 3)
            assertTrue(px.all { it == 0xFF123456.toInt() }, "$look on 3 x 3")
        }
    }

    // ------------------------------------------------------------------ Smart scan

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun aLetterOnPaperGetsClean() {
        val w = 600
        val h = 800
        val rnd = Random(3)
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            // Warm, slightly shaded paper with lines of dark text.
            val shade = 200 + (40 * x / w) - (20 * y / h)
            val ink = (y / 18) % 2 == 0 && x in 60..540 && rnd.nextFloat() < 0.35f
            if (ink) argb(30, 30, 35) else argb(shade, shade - 8, shade - 22)
        }
        val before = px.copyOf()
        assertEquals(CleanUp.CLEAN, ScanFilters.choose(px, w, h))
        assertContentEquals(before, px, "choosing does not change the page")
    }

    @Test
    fun aReceiptAndAWhiteboardStayClean() {
        val w = 400
        val h = 900
        val px = IntArray(w * h) { i -> if ((i / w) % 30 < 3 && (i % w) in 40..360) argb(20, 20, 20) else argb(236, 236, 230) }
        assertEquals(CleanUp.CLEAN, ScanFilters.choose(px, w, h))
    }

    @Test
    fun aColourfulCardGetsVivid() {
        val w = 860
        val h = 540
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                x < 280 && y in 120..440 -> argb(150 + (x % 40), 110, 90) // a photo
                y < 100 -> argb(20, 80, 170) // a blue band
                else -> argb(200, 220, 235) // tinted card stock
            }
        }
        assertEquals(CleanUp.VIVID, ScanFilters.choose(px, w, h))
    }

    @Test
    fun aPhotoGetsVivid() {
        val w = 500
        val h = 500
        val rnd = Random(9)
        val px = IntArray(w * h) { argb(rnd.nextInt(30, 200), rnd.nextInt(30, 160), rnd.nextInt(20, 140)) }
        assertEquals(CleanUp.VIVID, ScanFilters.choose(px, w, h))
    }
}

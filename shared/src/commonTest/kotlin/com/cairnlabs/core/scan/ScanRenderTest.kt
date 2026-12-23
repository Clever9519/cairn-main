package com.cairnlabs.core.scan

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P34: the page steps of Sealed Scan's renderer (from its ScanEngineTest, TrackerTest and ScannerToolsTest), rewired. */
class ScanRenderTest {

    private fun g(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test
    fun theBorderCleanerKeepsAPrintedLineWhereTheDeskTouchesIt() {
        val w = 600
        val h = 800
        val px = IntArray(w * h) { g(240) }
        // A printed frame line, rows 10..12, all along the top.
        for (y in 10..12) for (x in 0 until w) px[y * w + x] = g(20)
        // Desk left along the top edge: 4 rows deep, but 10 deep (touching the line) for a short stretch.
        for (x in 0 until w) for (y in 0 until (if (x in 300..330) 10 else 4)) px[y * w + x] = g(70)
        ScanRender.cleanBorder(px, w, h)
        fun lum(x: Int, y: Int) = px[y * w + x] and 0xFF
        assertTrue(lum(100, 2) > 200, "the desk along the edge is painted over")
        assertTrue(lum(315, 2) > 200, "the desk is painted over where it reaches the line too")
        assertTrue(lum(315, 11) < 60, "the printed line stays where the desk touches it")
        assertTrue(lum(100, 11) < 60, "the printed line stays")
    }

    @Test
    fun aThinDarkSliverAtThePageEdgeIsTrimmed() {
        val w = 400
        val h = 500
        val px = IntArray(w * h) { 0xFFF5F5F5.toInt() }
        for (y in 0 until h) {
            px[y * w] = 0xFF202020.toInt()
            px[y * w + 1] = 0xFF404040.toInt()
        }
        ScanRender.trimEdges(px, w, h)
        for (y in 0 until h) assertTrue(ScanFilters.lum(px[y * w]) > 200 && ScanFilters.lum(px[y * w + 1]) > 200)
        // A page without one is left exactly as it was.
        val clean = IntArray(w * h) { 0xFFF5F5F5.toInt() }
        ScanRender.trimEdges(clean, w, h)
        assertTrue(clean.all { it == 0xFFF5F5F5.toInt() })
    }

    @Test
    fun aQuarterTurnMovesEveryPixel() {
        val r = ScanRender.rotate(ScanArgb(IntArray(6) { it }, 3, 2))
        assertEquals(2, r.width)
        assertEquals(3, r.height)
        assertEquals(listOf(3, 0, 4, 1, 5, 2), r.px.toList())
    }

    @Test
    fun aFlatPageKeptWholeIsNotResampled() {
        val rnd = Random(4)
        val img = ScanArgb(IntArray(300 * 420) { 0xFF000000.toInt() or rnd.nextInt(0xFFFFFF) }, 300, 420)
        val out = ScanRender.render(img, ScanQuad.UNIT, CleanUp.ORIGINAL, longSide = 600, clean = false)
        assertContentEquals(img.px, out.px, "a flat page kept as it is keeps every pixel")
        assertFalse(out.px === img.px, "and is a copy the caller can wipe")
        assertTrue(ScanRender.keptAsItCame(ScanQuad.UNIT, CleanUp.ORIGINAL, flat = true, turns = 4, marks = emptyList()))
        assertFalse(ScanRender.keptAsItCame(ScanQuad.UNIT, CleanUp.ORIGINAL, flat = false, turns = 0, marks = emptyList()))
        assertFalse(ScanRender.keptAsItCame(ScanQuad.UNIT, CleanUp.CLEAN, flat = true, turns = 0, marks = emptyList()))
        assertFalse(ScanRender.keptAsItCame(ScanQuad.UNIT, CleanUp.ORIGINAL, flat = true, turns = 1, marks = emptyList()))
        assertFalse(
            ScanRender.keptAsItCame(ScanQuad.UNIT, CleanUp.ORIGINAL, flat = true, turns = 0, marks = listOf(PageMark.Hide(MarkBox(0f, 0f, 0.1f, 0.1f)))),
        )
    }

    @Test
    fun aPageIsFlattenedMarkedAndTurned() {
        // White page, a black box over its top-left quarter, turned a quarter clockwise: the box ends at the top right.
        val img = ScanArgb(IntArray(200 * 300) { 0xFFFFFFFF.toInt() }, 200, 300)
        val box = PageMark.Hide(MarkBox(0f, 0f, 0.5f, 0.5f))
        // The mark is placed on the turned page, as the owner sees it: top right after the turn is turnedCw of top left.
        val out = ScanRender.page(img, ScanQuad.UNIT, CleanUp.ORIGINAL, longSide = 300, flat = true, marks = listOf(box.turnedCw()), turns = 1)
        assertEquals(300, out.width)
        assertEquals(200, out.height)
        fun at(x: Int, y: Int) = out.px[y * out.width + x]
        assertEquals(0xFF000000.toInt(), at(280, 10), "the box is at the top right of the turned page")
        assertEquals(0xFFFFFFFF.toInt(), at(10, 10))
        assertEquals(0xFFFFFFFF.toInt(), at(280, 190))
    }
}

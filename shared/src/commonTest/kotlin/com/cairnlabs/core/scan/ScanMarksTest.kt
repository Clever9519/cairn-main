package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34: black-out boxes, the signature and the ID card sheet (Sealed Scan's ScannerToolsTest, rewired). */
class ScanMarksTest {

    @Test
    fun aBlackBoxCoversEveryPixelOfItsArea() {
        val img = ScanArgb(IntArray(100 * 80) { 0xFFFFFFFF.toInt() }, 100, 80)
        PageMarks.draw(img, listOf(PageMark.Hide(MarkBox(0.105f, 0.2f, 0.5f, 0.505f))))
        for (y in 0 until 80) for (x in 0 until 100) {
            val inside = x in 10 until 50 && y in 16 until 41
            assertEquals(inside, img.px[y * 100 + x] == 0xFF000000.toInt(), "pixel $x,$y")
        }
    }

    @Test
    fun marksFollowThePageWhenItTurns() {
        val box = MarkBox(0.11f, 0.22f, 0.33f, 0.61f)
        assertTrue(close(box, box.turnedCw().turnedCcw()))
        var b = box
        repeat(4) { b = b.turnedCw() }
        assertTrue(close(box, b))
        // Drawing turned marks on a turned page matches turning the page with the marks drawn.
        val w = 60
        val h = 40
        val base = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val hide = PageMark.Hide(box)
        val a = ScanArgb(base.copyOf(), w, h).also { PageMarks.draw(it, listOf(hide)) }.let(ScanRender::rotate)
        val c = ScanRender.rotate(ScanArgb(base.copyOf(), w, h)).also { PageMarks.draw(it, listOf(hide.turnedCw())) }
        assertContentEquals(a.px, c.px)
        assertTrue(close(box, PageMarks.unturn(listOf(hide.turnedCw()), 1).single().box))
    }

    @Test
    fun signatureInkLandsInsideItsBox() {
        val img = ScanArgb(IntArray(400 * 300) { 0xFFFFFFFF.toInt() }, 400, 300)
        val sig = Signature(listOf(floatArrayOf(0.1f, 0.5f, 0.9f, 0.5f)), 4f)
        PageMarks.draw(img, listOf(PageMark.Sign(sig, MarkBox(0.25f, 0.5f, 0.75f, 0.6f))))
        var inked = 0
        for (y in 0 until 300) for (x in 0 until 400) {
            if (img.px[y * 400 + x] != 0xFFFFFFFF.toInt()) {
                inked++
                assertTrue(x in 100..300 && y in 140..190, "ink at $x,$y is outside the box")
            }
        }
        assertTrue(inked > 150, "a line was drawn ($inked pixels)")
        // Turned a quarter, the line runs down instead of across.
        val turned = ScanArgb(IntArray(300 * 400) { 0xFFFFFFFF.toInt() }, 300, 400)
        PageMarks.draw(turned, listOf(PageMark.Sign(sig, MarkBox(0.25f, 0.5f, 0.75f, 0.6f)).turnedCw()))
        var minY = 400
        var maxY = 0
        var minX = 300
        var maxX = 0
        for (y in 0 until 400) for (x in 0 until 300) {
            if (turned.px[y * 300 + x] != 0xFFFFFFFF.toInt()) {
                minY = minOf(minY, y)
                maxY = maxOf(maxY, y)
                minX = minOf(minX, x)
                maxX = maxOf(maxX, x)
            }
        }
        assertTrue(maxY - minY > 3 * (maxX - minX), "vertical after the turn")
    }

    @Test
    fun aDrawnSignatureIsBoxedAndLongStrokesAreThinnedButKeepTheirEnds() {
        val drawn = listOf(floatArrayOf(10f, 40f, 60f, 10f, 110f, 40f), floatArrayOf(30f, 50f))
        val sig = Signature.fromDrawing(drawn, pen = 4f)!!
        assertEquals(108f / 48f, sig.aspect, 0.01f)
        assertEquals(2, sig.strokes.size)
        assertNull(Signature.fromDrawing(emptyList(), 4f))

        val pts = FloatArray(4000) { if (it % 2 == 0) it.toFloat() else (it % 7).toFloat() }
        val long = Signature.fromDrawing(listOf(pts), 2f)!!
        val s = long.strokes.single()
        assertTrue(s.size / 2 <= 601)
        assertEquals(1f, s[s.size - 2], 0.01f, "the last point stays")
    }

    @Test
    fun aSignatureIsComparedByItsPointsAndWipedInPlace() {
        val a = Signature(listOf(floatArrayOf(0f, 0.5f, 0.5f, 0f, 1f, 1f)), 3f)
        val b = Signature(listOf(floatArrayOf(0f, 0.5f, 0.5f, 0f, 1f, 1f)), 3f)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, Signature(listOf(floatArrayOf(0f, 0.5f)), 3f))
        a.wipe()
        assertTrue(a.strokes.single().all { it == 0f }, "nothing of the signature is left in memory")
    }

    @Test
    fun frontAndBackSitOnOneWhitePage() {
        val front = ScanArgb(IntArray(856 * 540) { 0xFFFF0000.toInt() }, 856, 540)
        val back = ScanArgb(IntArray(856 * 540) { 0xFF0000FF.toInt() }, 856, 540)
        val sheet = CardSheet.combine(front, back, 1240, 1754)
        assertEquals(1240, sheet.width)
        assertEquals(1754, sheet.height)
        fun at(x: Int, y: Int) = sheet.px[y * sheet.width + x]
        assertEquals(0xFFFFFFFF.toInt(), at(5, 5), "white margin")
        assertEquals(0xFFFF0000.toInt(), at(620, 877 - 300), "front on top")
        assertEquals(0xFF0000FF.toInt(), at(620, 877 + 300), "back below")
        // Grown to fit, not cut: 70% of the page width.
        var red = 0
        for (x in 0 until 1240) if (at(x, 877 - 300) == 0xFFFF0000.toInt()) red++
        assertTrue(abs(868 - red) <= 2, "front is $red pixels wide")
        assertTrue(front.px.all { it == 0xFFFF0000.toInt() }, "the sides given are the caller's: left as they were")
    }

    @Test
    fun theCardSheetIsCairnsHighSizeNotSealedsA4At300Dpi() {
        assertEquals(1654, CardSheet.WIDTH)
        assertEquals(2339, CardSheet.HEIGHT)
        val side = ScanArgb(IntArray(86 * 54) { 0xFF336699.toInt() }, 86, 54)
        val sheet = CardSheet.combine(side, side)
        assertEquals(1654 to 2339, sheet.width to sheet.height)
    }

    private fun close(a: MarkBox, b: MarkBox) =
        listOf(a.l - b.l, a.t - b.t, a.r - b.r, a.b - b.b).all { abs(it) < 1e-5f }
}

package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P34: the pure-Kotlin flattening (Sealed Scan's Warp, for the tests and the iPhone; Android draws with its GPU). */
class ScanWarpTest {

    /** A white page on grey, photographed square-on: pixels 100..299 across and 50..249 down of 400 x 300. */
    private fun photo(): ScanArgb {
        val w = 400
        val h = 300
        return ScanArgb(
            IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if (x in 100..299 && y in 50..249) 0xFFF0F0F0.toInt() else 0xFF505050.toInt()
            },
            w,
            h,
        )
    }

    @Test
    fun aPageIsFoundFlattenedAndTurned() {
        val img = photo()
        val q = ScanFinder(null).refine(img, null)
        assertTrue(q.topLeft.x in 0.23f..0.27f && q.topLeft.y in 0.14f..0.19f, q.toString())
        val out = ScanRender.render(img, q, CleanUp.ORIGINAL, longSide = 200)
        assertEquals(200 to 200, out.width to out.height, "a square sheet comes out square")
        // Only the page is left: no grey desk round it.
        var desk = 0
        for (y in 3 until 197) for (x in 3 until 197) if (ScanFilters.lum(out.px[y * 200 + x]) < 150) desk++
        assertEquals(0, desk, "no desk inside the flattened page")
    }

    @Test
    fun theWarpMapsTheCornersOntoTheRectangle() {
        val w = 100
        val h = 80
        // Each pixel says where it is: red is x, green is y.
        val img = IntArray(w * h) { i -> (0xFF shl 24) or ((i % w) shl 16) or ((i / w) shl 8) }
        val quad = ScanQuad(ScanPoint(0.2f, 0.25f), ScanPoint(0.8f, 0.25f), ScanPoint(0.8f, 0.75f), ScanPoint(0.2f, 0.75f))
        val out = ScanWarp.perspective(img, w, h, quad, 60, 40)
        fun x(c: Int) = (c shr 16) and 0xFF
        fun y(c: Int) = (c shr 8) and 0xFF
        assertTrue(x(out[0]) in 20..21 && y(out[0]) in 20..21, "top-left from 20,20")
        assertTrue(x(out[59]) in 78..80 && y(out[59]) in 20..21, "top-right from 79,20")
        assertTrue(x(out[39 * 60 + 59]) in 78..80 && y(out[39 * 60 + 59]) in 58..60, "bottom-right from 79,59")
    }

    /** P33.23: the mapping is written out for speed; each pixel must still come from where [ScanMath.map] says. */
    @Test
    fun aSlantedPageIsReadWhereTheMapSays() {
        val w = 240
        val h = 200
        val img = IntArray(w * h) { i -> (0xFF shl 24) or ((i % w) shl 16) or ((i / w) shl 8) }
        val quad = ScanQuad(ScanPoint(0.1f, 0.15f), ScanPoint(0.85f, 0.05f), ScanPoint(0.95f, 0.9f), ScanPoint(0.2f, 0.8f))
        val out = ScanWarp.perspective(img, w, h, quad, 90, 70)
        val hm = ScanMath.homography(ScanMath.rectPoints(90, 70), quad.scaled(w.toFloat(), h.toFloat()).toArray())!!
        for (y in 0 until 70) for (x in 0 until 90) {
            val p = ScanMath.map(hm, x + 0.5f, y + 0.5f)
            val c = out[y * 90 + x]
            assertTrue(kotlin.math.abs(((c shr 16) and 0xFF) - (p.x - 0.5f)) <= 0.51f, "x at $x,$y")
            assertTrue(kotlin.math.abs(((c shr 8) and 0xFF) - (p.y - 0.5f)) <= 0.51f, "y at $x,$y")
        }
    }
}

package com.cairnlabs.core.smart.text

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A PDF page in the picture text reading looks at on iPhone (2026-12-29): whole, upright as the page says, in its size. */
class PdfPagePlaceTest {
    private fun PdfPagePlace.at(x: Double, y: Double) = a * x + c * y + tx to b * x + d * y + ty

    /** Pixel corners of a 200 x 400 page box at (10, 20): the page's top left, top right and bottom left. */
    private fun corners(turn: Int): Pair<PdfPagePlace, List<Pair<Double, Double>>> {
        val p = assertNotNull(PdfPagePlace.of(10.0, 20.0, 200.0, 400.0, turn, 800))
        return p to listOf(p.at(10.0, 420.0), p.at(210.0, 420.0), p.at(10.0, 20.0))
    }

    private fun same(want: List<Pair<Double, Double>>, got: List<Pair<Double, Double>>) {
        for ((w, g) in want.zip(got)) assertTrue(abs(w.first - g.first) < 1e-6 && abs(w.second - g.second) < 1e-6, "$want $got")
    }

    @Test
    fun aPageIsTurnedClockwiseAsItSays() {
        // y goes up, as Core Graphics draws: the top of the picture is its height.
        corners(0).let { (p, c) -> assertEquals(400 to 800, p.width to p.height); same(listOf(0.0 to 800.0, 400.0 to 800.0, 0.0 to 0.0), c) }
        corners(90).let { (p, c) -> assertEquals(800 to 400, p.width to p.height); same(listOf(800.0 to 400.0, 800.0 to 0.0, 0.0 to 400.0), c) }
        corners(180).let { (p, c) -> assertEquals(400 to 800, p.width to p.height); same(listOf(400.0 to 0.0, 0.0 to 0.0, 400.0 to 800.0), c) }
        corners(270).let { (p, c) -> assertEquals(800 to 400, p.width to p.height); same(listOf(0.0 to 0.0, 0.0 to 400.0, 800.0 to 0.0), c) }
        same(corners(270).second, corners(-90).second)
        same(corners(90).second, corners(450).second)
    }

    @Test
    fun theLongSideIsTheAskedOneAlsoForOddShapes() {
        assertEquals(1483 to 1920, PdfPagePlace.of(0.0, 0.0, 612.0, 792.0, 0, 1920)!!.let { it.width to it.height })
        assertEquals(1920 to 1, PdfPagePlace.of(0.0, 0.0, 1e6, 0.5, 0, 1920)!!.let { it.width to it.height })
    }

    @Test
    fun aBoxThatIsNoPageGivesNothing() {
        assertNull(PdfPagePlace.of(0.0, 0.0, 0.0, 100.0, 0, 1920))
        assertNull(PdfPagePlace.of(0.0, 0.0, -5.0, 100.0, 0, 1920))
        assertNull(PdfPagePlace.of(0.0, 0.0, Double.NaN, 100.0, 0, 1920))
        assertNull(PdfPagePlace.of(Double.POSITIVE_INFINITY, 0.0, 10.0, Double.POSITIVE_INFINITY, 0, 1920), "Core Graphics' empty box")
        assertNull(PdfPagePlace.of(0.0, 0.0, 10.0, 10.0, 0, 0))
    }
}

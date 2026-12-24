package com.cairnlabs.core.gallery

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P33.24: the sums of the iPhone grid's pinch zoom. Width 392, so the sides are 195, 129.33 and 76.8. */
class GridZoomTest {

    private val header = 40.0
    private fun zoom(vararg counts: Int, wide: Boolean = false) = GridZoom(counts, 392.0, header, wide)
    private val several = zoom(7, 1, 12, 30)

    private fun near(a: Double, b: Double, message: String = "") = assertTrue(abs(a - b) < 1e-6, "$message $a != $b")

    private fun view(z: GridZoom, step: Int, offset: Double, gridTop: Double = 0.0) =
        GridViewport(offset, gridTop, 700.0, 100.0, 80.0, gridTop + 80.0)

    @Test
    fun stepsAreTwoThreeFiveAndTwiceThatWhenWide() {
        assertEquals(listOf(2, 3, 5), (0..2).map { GridZoom.columns(it, false) })
        assertEquals(listOf(4, 6, 10), (0..2).map { GridZoom.columns(it, true) })
        near(several.side(0), 195.0)
        near(several.side(2), 76.8)
        near(zoom(3, wide = true).side(0), 96.5)
    }

    @Test
    fun heightsAndPlacesWithPartFilledRows() {
        val s = several.side(1)
        near(several.gridHeight(0, 1), 3 * s + 4)
        near(several.gridHeight(1, 1), s)
        near(several.contentHeight(1), 4 * header + (3 * s + 4) + s + (4 * s + 6) + (10 * s + 18))
        val last = several.rect(6, 1)
        near(last.x, 0.0)
        near(last.y, header + 2 * (s + 2))
        val alone = several.rect(7, 1)
        near(alone.x, 0.0)
        near(alone.y, several.monthTop(1, 1) + header)
        near(several.rect(9, 1).x, s + 2)
    }

    @Test
    fun aPointFindsItsTileOrTheNearest() {
        for (step in 0..2) {
            for (i in 0 until several.tileCount) {
                val r = several.rect(i, step)
                assertEquals(i, several.index(r.x + r.side / 2, r.y + r.side / 2, step))
            }
        }
        assertEquals(0, several.index(10.0, -500.0, 1))
        assertEquals(49, several.index(1000.0, 1e6, 1))
        // Past the end of a part-filled row: its last tile.
        assertEquals(6, several.index(380.0, several.rect(6, 1).y + 5, 1))
        // On the second month's header, just under the first month.
        assertEquals(6, several.index(5.0, several.monthTop(1, 1) + 1, 1))
        assertEquals(7, several.index(5.0, several.monthTop(1, 1) + header - 1, 1))
    }

    @Test
    fun theWindowHoldsExactlyTheTilesInIt() {
        for (step in 0..2) {
            var top = -300.0
            while (top < several.contentHeight(step) + 300) {
                val bottom = top + 333
                val seen = (0 until several.tileCount).filter {
                    val r = several.rect(it, step)
                    r.y + r.side > top && r.y < bottom
                }
                val first = several.firstIndex(step, top, bottom)
                val last = several.lastIndex(step, top, bottom)
                if (seen.isEmpty()) assertTrue(first < 0 || last < 0 || last < first) else {
                    assertEquals(seen.first(), first, "first at $top, step $step")
                    assertEquals(seen.last(), last, "last at $top, step $step")
                }
                top += 57
            }
        }
    }

    @Test
    fun oneTileAndNone() {
        val one = zoom(1)
        assertEquals(0, one.index(300.0, 900.0, 2))
        near(one.contentHeight(0), header + 195)
        val none = zoom()
        assertEquals(-1, none.index(1.0, 1.0, 1))
        assertEquals(-1, none.anchor(1.0, 1.0, 1).index)
        assertEquals(-1, none.firstIndex(1, 0.0, 500.0))
        assertEquals(-1, none.lastIndex(1, 0.0, 500.0))
        near(none.contentHeight(1), 0.0)
    }

    @Test
    fun betweenStepsAndPastTheEnds() {
        val mid = several.between((several.side(0) + several.side(1)) / 2)
        assertEquals(0 to 1, mid.from to mid.to)
        near(mid.t, 0.5)
        val low = several.between((several.side(1) + several.side(2)) / 2)
        assertEquals(1 to 2, low.from to low.to)
        near(low.t, 0.5)
        val big = several.between(195.0 + 90)
        near(big.side, 225.0)
        assertTrue(big.from == 0 && big.t < 0)
        val small = several.between(76.8 - 30)
        near(small.side, 66.8)
        assertTrue(small.to == 2 && small.t > 1)
    }

    @Test
    fun itSettlesOnTheNearestStepAndFollowsAFlick() {
        assertEquals(1, several.nearestStep(135.0, 0.0))
        assertEquals(0, several.nearestStep(180.0, 0.0))
        assertEquals(2, several.nearestStep(10.0, 0.0))
        assertEquals(0, several.nearestStep(140.0, 300.0))
        assertEquals(2, several.nearestStep(120.0, -300.0))
    }

    @Test
    fun theEndsOfTheMoveAreTheRealGrid() {
        val z = several
        val start = 600.0
        val v = view(z, 1, start)
        val anchor = z.anchor(200.0, start + 350, 1)
        for (pair in listOf(0 to 1, 1 to 2)) {
            val (a, b) = pair
            // Just inside the pair, at each end.
            for ((wanted, step) in listOf(z.side(a) - 1e-9 to a, z.side(b) + 1e-9 to b)) {
                val pose = z.pose(wanted, anchor, 350.0, v)
                val layer = if (step == pose.from.step) pose.from else pose.to
                assertEquals(step, layer.step)
                val top = -z.offset(step, anchor, 350.0, v)
                assertTrue(abs(layer.x) < 1e-3 && abs(layer.y - top) < 1e-3, "step $step: ${layer.x}, ${layer.y} / $top")
                assertTrue(abs(layer.scale - 1) < 1e-6 && layer.alpha > 0.999)
                assertTrue(abs(pose.monthsTop - top) < 1e-3)
            }
        }
        // Nothing has moved when the pinch begins.
        near(z.offset(1, anchor, 350.0, v), start)
    }

    @Test
    fun theAnchorStaysAtTheFingersHeight() {
        val z = several
        val v = view(z, 1, 600.0)
        val anchor = z.anchor(200.0, 950.0, 1)
        near(z.anchorY(anchor, 0) - z.offset(0, anchor, 350.0, v), 350.0)
    }

    @Test
    fun theOffsetStaysWithinTheContent() {
        val z = several
        val top = view(z, 1, -100.0)
        val first = z.anchor(10.0, 50.0, 1)
        near(z.offset(2, first, 600.0, top), -100.0)
        val end = z.contentHeight(1) + 80 - 700 + 80
        val bottom = view(z, 1, end)
        val last = z.anchor(10.0, z.contentHeight(1) - 10, 1)
        near(z.offset(2, last, 100.0, bottom), z.contentHeight(2) + 80 - 700 + 80)
        // Content shorter than the screen stays at the top.
        near(zoom(2).offset(2, zoom(2).anchor(10.0, 50.0, 1), 10.0, view(zoom(2), 1, -100.0)), -100.0)
    }

    @Test
    fun withAlbumsInViewTheScrollPlaceStays() {
        val v = view(several, 1, 30.0, gridTop = 200.0)
        val anchor = several.anchor(10.0, 90.0, 1)
        near(several.offset(0, anchor, 400.0, v), 30.0)
        near(several.offset(2, anchor, 400.0, v), 30.0)
        near(several.pose(several.side(0), anchor, 400.0, v).monthsTop, 170.0)
    }
}

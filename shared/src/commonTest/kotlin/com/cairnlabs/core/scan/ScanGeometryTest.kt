package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.6: the corner maths, apart from any bitmap. */
class ScanGeometryTest {

    private fun near(expected: Float, actual: Float, within: Float = 0.01f) =
        assertTrue(abs(expected - actual) <= within, "expected $expected, got $actual")

    private val sheet = ScanQuad(ScanPoint(100f, 50f), ScanPoint(900f, 120f), ScanPoint(880f, 1300f), ScanPoint(60f, 1200f))

    @Test
    fun aPageIsShrunkToTheLongSideAndNeverEnlarged() {
        assertEquals(1000 to 1654, ScanMath.fit(2000, 3308))
        assertEquals(1654 to 1000, ScanMath.fit(3308, 2000))
        assertEquals(1000 to 800, ScanMath.fit(1000, 800))
        assertEquals(1654 to 1654, ScanMath.fit(5000, 5000))
        assertEquals(1654 to 1, ScanMath.fit(100_000, 40))
    }

    @Test
    fun theCornersStartJustInsideThePage() {
        val q = ScanQuad.inset(1000, 2000)
        assertEquals(ScanPoint(50f, 100f), q.topLeft)
        assertEquals(ScanPoint(950f, 100f), q.topRight)
        assertEquals(ScanPoint(950f, 1900f), q.bottomRight)
        assertEquals(ScanPoint(50f, 1900f), q.bottomLeft)
        assertTrue(ScanMath.isUsable(q, 1000, 2000))
    }

    @Test
    fun cornersAreInOrderTopLeftTopRightBottomRightBottomLeft() {
        assertContentEquals(floatArrayOf(100f, 50f, 900f, 120f, 880f, 1300f, 60f, 1200f), sheet.toArray())
        assertContentEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 20f, 0f, 20f), ScanMath.rectPoints(10, 20))
        for (i in 0..3) assertEquals(sheet.corner(i), sheet.with(i, ScanPoint(1f, 2f)).let { sheet.corner(i) })
        assertEquals(ScanPoint(1f, 2f), sheet.with(2, ScanPoint(1f, 2f)).bottomRight)
    }

    @Test
    fun aBowTieADentAndAFlatCornerAreNotUsable() {
        val bowTie = ScanQuad(ScanPoint(0f, 0f), ScanPoint(100f, 100f), ScanPoint(100f, 0f), ScanPoint(0f, 100f))
        assertFalse(ScanMath.isConvex(bowTie))
        val dent = ScanQuad(ScanPoint(0f, 0f), ScanPoint(100f, 0f), ScanPoint(20f, 20f), ScanPoint(0f, 100f))
        assertFalse(ScanMath.isConvex(dent))
        val flat = ScanQuad(ScanPoint(0f, 0f), ScanPoint(50f, 0f), ScanPoint(100f, 0f), ScanPoint(0f, 100f))
        assertFalse(ScanMath.isConvex(flat))
        assertTrue(ScanMath.isConvex(sheet))
    }

    @Test
    fun aTinyOrOffPageShapeIsNotUsable() {
        val tiny = ScanQuad(ScanPoint(10f, 10f), ScanPoint(20f, 10f), ScanPoint(20f, 20f), ScanPoint(10f, 20f))
        assertFalse(ScanMath.isUsable(tiny, 1000, 1000))
        val off = sheet.with(1, ScanPoint(1200f, 120f))
        assertFalse(ScanMath.isUsable(off, 1000, 1400))
        assertFalse(ScanMath.isUsable(sheet.with(0, ScanPoint(Float.NaN, 5f)), 1000, 1400))
        assertTrue(ScanMath.isUsable(sheet, 1000, 1400))
    }

    @Test
    fun draggingACornerKeepsItOnThePageAndRefusesAShapeThatCrossesOver() {
        val q = ScanQuad.inset(1000, 1000)
        // Past the edge: held at the edge.
        val edge = ScanMath.dragCorner(q, 0, -50f, -70f, 1000, 1000)
        assertEquals(ScanPoint(0f, 0f), edge.topLeft)
        assertEquals(q.bottomRight, edge.bottomRight)
        // Across the opposite corner: the shape would cross over, so nothing moves.
        val crossed = ScanMath.dragCorner(q, 0, 990f, 990f, 1000, 1000)
        assertEquals(q, crossed)
        // A move that is fine is made exactly.
        val moved = ScanMath.dragCorner(q, 2, 800f, 900f, 1000, 1000)
        assertEquals(ScanPoint(800f, 900f), moved.bottomRight)
        // Not a number: unchanged.
        assertEquals(q, ScanMath.dragCorner(q, 1, Float.NaN, 3f, 1000, 1000))
    }

    @Test
    fun aSheetCloseToA4IsSavedA4ShapedUprightOrOnItsSide() {
        val (w, h) = ScanMath.outputSize(sheet)
        assertEquals(1654, h)
        assertEquals(1170, w)
        val wide = ScanQuad(ScanPoint(0f, 0f), ScanPoint(1400f, 0f), ScanPoint(1400f, 1000f), ScanPoint(0f, 1000f))
        assertTrue(ScanMath.isLandscape(wide))
        assertEquals(1654 to 1170, ScanMath.outputSize(wide))
        // The preview is the same shape, smaller.
        assertEquals(849 to 1200, ScanMath.outputSize(sheet, 1200))
    }

    @Test
    fun aReceiptKeepsItsLongNarrowShape() {
        // P20.3: a receipt three times as long as it is wide is no longer squashed onto an A4 page.
        val receipt = ScanQuad(ScanPoint(100f, 0f), ScanPoint(500f, 0f), ScanPoint(500f, 1200f), ScanPoint(100f, 1200f))
        assertEquals(551 to 1654, ScanMath.outputSize(receipt))
        // A card on its side keeps its shape too.
        val card = ScanQuad(ScanPoint(0f, 0f), ScanPoint(856f, 0f), ScanPoint(856f, 540f), ScanPoint(0f, 540f))
        assertEquals(1654 to 1043, ScanMath.outputSize(card))
        // A square stays square.
        val square = ScanQuad(ScanPoint(0f, 0f), ScanPoint(700f, 0f), ScanPoint(700f, 700f), ScanPoint(0f, 700f))
        assertEquals(1654 to 1654, ScanMath.outputSize(square))
    }

    @Test
    fun aSheetNearA4IsA4AndAThinStripIsWidenedToTheNarrowestShape() {
        // US Letter (0.773) is kept as it is; 0.68 is near enough to A4 (0.707) to be A4.
        val letter = ScanQuad(ScanPoint(0f, 0f), ScanPoint(850f, 0f), ScanPoint(850f, 1100f), ScanPoint(0f, 1100f))
        assertEquals(1278 to 1654, ScanMath.outputSize(letter))
        val nearA4 = ScanQuad(ScanPoint(0f, 0f), ScanPoint(680f, 0f), ScanPoint(680f, 1000f), ScanPoint(0f, 1000f))
        assertEquals(1170 to 1654, ScanMath.outputSize(nearA4))
        val strip = ScanQuad(ScanPoint(0f, 0f), ScanPoint(20f, 0f), ScanPoint(20f, 1000f), ScanPoint(0f, 1000f))
        assertEquals(165 to 1654, ScanMath.outputSize(strip))
    }

    @Test
    fun theMapTakesTheFourCornersOntoTheRectangleAndTheDiagonalsCrossingToItsCentre() {
        val (w, h) = ScanMath.outputSize(sheet)
        val dst = ScanMath.rectPoints(w, h)
        val m = assertNotNull(ScanMath.homography(sheet.toArray(), dst))
        for (i in 0..3) {
            val p = ScanMath.map(m, sheet.corner(i).x, sheet.corner(i).y)
            near(dst[2 * i], p.x, 0.05f)
            near(dst[2 * i + 1], p.y, 0.05f)
        }
        // The diagonals of the sheet cross where the middle of the page must land.
        val cross = diagonalsCross(sheet)
        val c = ScanMath.map(m, cross.x, cross.y)
        near(w / 2f, c.x, 0.1f)
        near(h / 2f, c.y, 0.1f)
        // A point on the top edge stays on the top edge.
        val onTop = ScanPoint((sheet.topLeft.x + sheet.topRight.x) / 2, (sheet.topLeft.y + sheet.topRight.y) / 2)
        near(0f, ScanMath.map(m, onTop.x, onTop.y).y, 0.05f)
    }

    @Test
    fun aSquareSheetMapsByPlainScaling() {
        val q = ScanQuad(ScanPoint(100f, 200f), ScanPoint(300f, 200f), ScanPoint(300f, 600f), ScanPoint(100f, 600f))
        val m = assertNotNull(ScanMath.homography(q.toArray(), ScanMath.rectPoints(200, 400)))
        val p = ScanMath.map(m, 200f, 400f)
        near(100f, p.x)
        near(200f, p.y)
    }

    @Test
    fun pointsOnALineHaveNoMap() {
        val line = floatArrayOf(0f, 0f, 1f, 1f, 2f, 2f, 3f, 3f)
        assertNull(ScanMath.homography(line, ScanMath.rectPoints(10, 10)))
    }

    @Test
    fun theMagnifierStaysInsideThePage() {
        assertEquals(ScanPoint(0f, 0f), ScanMath.magnifierOrigin(ScanPoint(5f, 5f), 100f, 1000, 1000))
        assertEquals(ScanPoint(900f, 900f), ScanMath.magnifierOrigin(ScanPoint(1000f, 1000f), 100f, 1000, 1000))
        assertEquals(ScanPoint(450f, 450f), ScanMath.magnifierOrigin(ScanPoint(500f, 500f), 100f, 1000, 1000))
    }

    @Test
    fun rotatingTheLabelsTurnsThePageAQuarterAndFourTurnsComeBack() {
        assertEquals(sheet, sheet.rotated().rotated().rotated().rotated())
        val turned = sheet.rotated()
        assertEquals(sheet.bottomLeft, turned.topLeft)
        assertEquals(sheet.topLeft, turned.topRight)
        assertFalse(ScanMath.isLandscape(sheet))
        assertTrue(ScanMath.isLandscape(turned), "an upright sheet turned a quarter is on its side")
        assertEquals(1654 to 1170, ScanMath.outputSize(turned))
        assertTrue(ScanMath.isUsable(turned, 1000, 1400))
    }

    private fun diagonalsCross(q: ScanQuad): ScanPoint {
        val (x1, y1) = q.topLeft
        val (x2, y2) = q.bottomRight
        val (x3, y3) = q.topRight
        val (x4, y4) = q.bottomLeft
        val d = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
        val a = x1 * y2 - y1 * x2
        val b = x3 * y4 - y3 * x4
        return ScanPoint(((a * (x3 - x4)) - ((x1 - x2) * b)) / d, ((a * (y3 - y4)) - ((y1 - y2) * b)) / d)
    }

    // ---- P32.8: edge handles ----

    @Test
    fun anEdgeShiftsParallelAndKeepsItsAngle() {
        val q = ScanMath.dragEdge(ScanQuad.inset(1000, 1000), 0, 0f, 100f, 1000, 1000)
        // The top edge moves down by 100: both ends, the same distance, still level.
        assertEquals(ScanPoint(50f, 150f), q.topLeft)
        assertEquals(ScanPoint(950f, 150f), q.topRight)
        assertEquals(ScanPoint(950f, 950f), q.bottomRight)
        // A tilted edge keeps its tilt: right edge of a leaning sheet moves along its normal only.
        val lean = ScanQuad(ScanPoint(100f, 100f), ScanPoint(900f, 200f), ScanPoint(900f, 900f), ScanPoint(100f, 900f))
        val moved = ScanMath.dragEdge(lean, 0, 0f, 50f, 1000, 1000)
        val before = lean.topRight.y - lean.topLeft.y
        near(before, moved.topRight.y - moved.topLeft.y)
        near(lean.topRight.x - lean.topLeft.x, moved.topRight.x - moved.topLeft.x)
        // Both ends moved by the same vector, perpendicular to the edge.
        val vx = moved.topLeft.x - lean.topLeft.x
        val vy = moved.topLeft.y - lean.topLeft.y
        near(vx, moved.topRight.x - lean.topRight.x)
        near(vy, moved.topRight.y - lean.topRight.y)
        near(0f, vx * (lean.topRight.x - lean.topLeft.x) + vy * (lean.topRight.y - lean.topLeft.y), 1f)
    }

    @Test
    fun aMovementAlongAnEdgeDoesNothing() {
        val q = ScanQuad.inset(1000, 1000)
        assertEquals(q, ScanMath.dragEdge(q, 0, 120f, 0f, 1000, 1000))
        assertEquals(q, ScanMath.dragEdge(q, 3, 0f, -80f, 1000, 1000))
        // Only the across part of a slanting drag counts.
        val r = ScanMath.dragEdge(q, 1, -60f, 90f, 1000, 1000)
        assertEquals(ScanPoint(890f, 50f), r.topRight)
        assertEquals(ScanPoint(890f, 950f), r.bottomRight)
    }

    @Test
    fun anEdgeStopsAtThePageBorderWithBothEndsInside() {
        val q = ScanQuad.inset(1000, 1000)
        val up = ScanMath.dragEdge(q, 0, 0f, -400f, 1000, 1000)
        assertEquals(0f, up.topLeft.y)
        assertEquals(0f, up.topRight.y)
        assertEquals(q.bottomLeft, up.bottomLeft)
        val right = ScanMath.dragEdge(q, 1, 900f, 0f, 1000, 1000)
        assertEquals(1000f, right.topRight.x)
        assertEquals(1000f, right.bottomRight.x)
        // A tilted edge: it is cut short so the end that would leave first stays on the page, the other with it.
        val lean = ScanQuad(ScanPoint(100f, 300f), ScanPoint(900f, 100f), ScanPoint(900f, 900f), ScanPoint(100f, 900f))
        val clamped = ScanMath.dragEdge(lean, 0, 0f, -800f, 1000, 1000)
        for (p in listOf(clamped.topLeft, clamped.topRight)) {
            assertTrue(p.x in 0f..1000f && p.y in 0f..1000f, "$p inside")
        }
        assertTrue(ScanMath.isUsable(clamped, 1000, 1000))
        assertTrue(clamped.topRight.y < lean.topRight.y, "it did move that way as far as it could")
    }

    @Test
    fun anEdgeIsNotMovedAcrossTheOppositeOne() {
        val q = ScanQuad.inset(1000, 1000)
        assertEquals(q, ScanMath.dragEdge(q, 0, 0f, 880f, 1000, 1000))
        assertEquals(q, ScanMath.dragEdge(q, 2, 0f, -880f, 1000, 1000))
        assertEquals(null, ScanMath.shiftEdge(q, 0, 0f, 880f, 1000, 1000))
        assertEquals(q, ScanMath.dragEdge(q, 0, Float.NaN, 5f, 1000, 1000))
        assertNotNull(ScanMath.shiftEdge(q, 0, 0f, 100f, 1000, 1000))
    }

    @Test
    fun aTurnedSheetsEdgesAreStillItsOwn() {
        // Turned a quarter, the label "top" is the old left edge: it is still edge 0 of the new quad and shifts across itself.
        val q = ScanQuad.inset(1000, 1000).rotated()
        val r = ScanMath.dragEdge(q, 0, 100f, 40f, 1000, 1000)
        assertEquals(ScanPoint(150f, 950f), r.topLeft)
        assertEquals(ScanPoint(150f, 50f), r.topRight)
        assertEquals(q.bottomRight, r.bottomRight)
        assertTrue(ScanMath.isUsable(r, 1000, 1000))
    }

    // ---------------------------------------------------------------- P34: merged from Sealed Scan's Geometry

    private val tilted = ScanQuad(ScanPoint(0.22f, 0.12f), ScanPoint(0.74f, 0.08f), ScanPoint(0.80f, 0.88f), ScanPoint(0.18f, 0.92f))

    @Test
    fun fourLoosePointsArePutInCornerOrder() {
        assertEquals(tilted, ScanMath.order(listOf(tilted.bottomRight, tilted.topLeft, tilted.bottomLeft, tilted.topRight)))
        assertEquals(tilted, ScanMath.order(tilted.points.reversed()))
    }

    @Test
    fun theMiddleOfEachSide() {
        val page = ScanQuad(ScanPoint(0.2f, 0.2f), ScanPoint(0.8f, 0.2f), ScanPoint(0.8f, 0.8f), ScanPoint(0.2f, 0.8f))
        assertEquals(ScanPoint(0.5f, 0.2f), ScanMath.sideMid(page, 0))
        assertEquals(ScanPoint(0.8f, 0.5f), ScanMath.sideMid(page, 1))
        assertEquals(ScanPoint(0.5f, 0.8f), ScanMath.sideMid(page, 2))
        assertEquals(ScanPoint(0.2f, 0.5f), ScanMath.sideMid(page, 3))
    }

    @Test
    fun scaledLerpAndTheNormalisedRoundTrip() {
        val q = tilted.scaled(2f, 3f)
        near(0.44f, q.topLeft.x, 1e-5f)
        near(0.36f, q.topLeft.y, 1e-5f)
        assertEquals(tilted, tilted.lerp(ScanQuad.UNIT, 0f))
        assertEquals(ScanQuad.UNIT, tilted.lerp(ScanQuad.UNIT, 1f))
        val half = tilted.lerp(ScanQuad.UNIT, 0.5f)
        near(0.11f, half.topLeft.x)
        near(0.9f, half.bottomRight.x)
        // Page pixels to normalised and back: the finder's outline becomes a page's corners (plan §2.1).
        val pixels = tilted.inPixels(1654, 2339)
        near(0.22f * 1654, pixels.topLeft.x, 0.01f)
        near(0.92f * 2339, pixels.bottomLeft.y, 0.01f)
        val back = pixels.normalised(1654, 2339)
        for (i in 0..3) {
            near(tilted.corner(i).x, back.corner(i).x, 1e-5f)
            near(tilted.corner(i).y, back.corner(i).y, 1e-5f)
        }
        assertTrue(ScanMath.isUsable(pixels, 1654, 2339))
        assertEquals(ScanQuad.full(1654, 2339), ScanQuad.UNIT.inPixels(1654, 2339))
    }

    @Test
    fun aNormalisedQuadIsUsableOnlyOnThePictureConvexAndBigEnough() {
        assertTrue(ScanMath.isUsableNormalised(ScanQuad.UNIT))
        assertTrue(ScanMath.isUsableNormalised(tilted))
        assertFalse(ScanMath.isUsableNormalised(tilted.scaled(2f, 1f)), "off the picture")
        val small = ScanQuad(ScanPoint(0.4f, 0.4f), ScanPoint(0.6f, 0.4f), ScanPoint(0.6f, 0.6f), ScanPoint(0.4f, 0.6f))
        assertTrue(ScanMath.isUsableNormalised(small), "4% of the picture passes the usual 2%")
        assertFalse(ScanMath.isUsableNormalised(small, 0.05f), "but not a 5% floor")
        val bowTie = ScanQuad(tilted.topLeft, tilted.bottomRight, tilted.topRight, tilted.bottomLeft)
        assertFalse(ScanMath.isUsableNormalised(bowTie))
    }

    @Test
    fun aNormalisedA4SheetComesOutA4Shaped() {
        val (w, h) = ScanMath.outputSize(ScanQuad.inset(1, 1, 0.1f).inPixels(2100, 2970), 2339)
        assertTrue(h > w && abs(h.toFloat() / w - ScanMath.A4_RATIO) < 0.01f, "A4 snap: $w x $h")
    }
}

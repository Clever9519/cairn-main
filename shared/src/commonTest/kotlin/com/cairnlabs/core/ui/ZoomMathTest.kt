package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.3: the viewer's zoom maths. */
class ZoomMathTest {
    private val view = Size(1000f, 2000f)

    private fun near(a: Float, b: Float, eps: Float = 0.01f) = assertTrue(abs(a - b) <= eps, "$a vs $b")
    private fun abs(x: Float) = if (x < 0) -x else x

    @Test
    fun portraitPhotoInPortraitViewFitsTheWidth() {
        val fit = fittedSize(view, 3000, 4000)
        near(1000f, fit.width)
        near(1333.33f, fit.height)
    }

    @Test
    fun landscapePhotoFitsTheWidthAndLeavesBlackAbove() {
        val fit = fittedSize(view, 4000, 2000)
        near(1000f, fit.width)
        near(500f, fit.height)
    }

    @Test
    fun smallPictureIsScaledUpToFit() {
        val fit = fittedSize(view, 100, 100)
        near(1000f, fit.width)
        near(1000f, fit.height)
    }

    @Test
    fun noSizeGivesNothing() {
        assertEquals(Size.Zero, fittedSize(view, 0, 100))
        assertEquals(Size.Zero, fittedSize(Size.Zero, 100, 100))
    }

    @Test
    fun noRoomAt1xOnASideThatFits() {
        val fit = fittedSize(view, 4000, 2000)
        val l = panLimits(view, fit, 1f)
        assertEquals(0f, l.x)
        assertEquals(0f, l.y)
    }

    @Test
    fun landscapeAt4xHasLittleRoomUpAndDown() {
        // Fitted 1000 x 500; at 4x it is 4000 x 2000 in a 1000 x 2000 view: room sideways, none up or down.
        val l = panLimits(view, fittedSize(view, 4000, 2000), 4f)
        near(1500f, l.x)
        assertEquals(0f, l.y)
    }

    @Test
    fun landscapeAt2xStillCentredUpAndDown() {
        // 2000 x 1000 in a 1000 x 2000 view: the height is smaller than the view, so no room (the old code allowed 1000).
        val l = panLimits(view, fittedSize(view, 4000, 2000), 2f)
        near(500f, l.x)
        assertEquals(0f, l.y)
    }

    @Test
    fun portraitAt4xHasRoomBothWays() {
        val l = panLimits(view, fittedSize(view, 3000, 4000), 4f)
        near(1500f, l.x)
        near((1333.33f * 4 - 2000f) / 2f, l.y)
    }

    @Test
    fun tallPhotoFitsTheHeightAndHasRoomSidewaysFromTheStart() {
        val tall = Size(1000f, 1000f)
        val fit = fittedSize(tall, 1000, 2000)
        near(500f, fit.width)
        near(1000f, fit.height)
        val l = panLimits(tall, fit, 4f)
        near(500f, l.x)
        near(1500f, l.y)
    }

    @Test
    fun clampKeepsInsideTheLimits() {
        val l = Offset(100f, 50f)
        assertEquals(Offset(100f, -50f), clampPan(Offset(300f, -80f), l))
        assertEquals(Offset(-20f, 10f), clampPan(Offset(-20f, 10f), l))
    }

    @Test
    fun theSameFocalPointStaysUnderTheFingers() {
        val m = Offset(view.width / 2, view.height / 2)
        for (s in listOf(1f, 1.5f, 3f)) for (t in listOf(1f, 2f, 4f, 0.9f)) {
            for (o in listOf(Offset.Zero, Offset(120f, -40f), Offset(-300f, 250f))) {
                for (c in listOf(Offset(0f, 0f), Offset(500f, 1000f), Offset(900f, 300f))) {
                    // The point of the picture under c before: p = (c - m - o) / s, in the picture's own units.
                    val before = (c - m - o) / s
                    val o2 = zoomAbout(c, view, o, s, t, Offset.Zero)
                    val after = (c - m - o2) / t
                    near(before.x, after.x, 0.001f)
                    near(before.y, after.y, 0.001f)
                }
            }
        }
    }

    @Test
    fun theFingersMovingPansByTheSameAmount() {
        val o = zoomAbout(Offset(300f, 300f), view, Offset(10f, 20f), 2f, 2f, Offset(30f, -5f))
        assertEquals(Offset(40f, 15f), o)
    }

    @Test
    fun zoomingAboutTheMiddleKeepsACentredPictureCentred() {
        val o = zoomAbout(Offset(500f, 1000f), view, Offset.Zero, 1f, 3f, Offset.Zero)
        near(0f, o.x)
        near(0f, o.y)
    }

    @Test
    fun resistanceIsNoneInsideTheRange() {
        for (s in listOf(1f, 1.7f, 4f)) assertEquals(s, resistedScale(s))
    }

    @Test
    fun resistanceBelow1xNeverGoesPast085() {
        var last = 1f
        for (raw in listOf(0.95f, 0.9f, 0.8f, 0.5f, 0.2f, 0.01f)) {
            val shown = resistedScale(raw)
            assertTrue(shown < last, "$raw gives $shown, after $last")
            assertTrue(shown > 0.85f, "$raw gives $shown")
            assertTrue(shown >= raw || raw < 0.85f)
            last = shown
        }
    }

    @Test
    fun resistanceAbove4xNeverGoesPast115Times() {
        var last = MAX_ZOOM
        for (raw in listOf(4.1f, 4.5f, 5f, 8f, 20f, 200f)) {
            val shown = resistedScale(raw)
            assertTrue(shown > last, "$raw gives $shown, after $last")
            assertTrue(shown < 1.15f * MAX_ZOOM, "$raw gives $shown")
            last = shown
        }
    }

    @Test
    fun resistanceStartsOffNearlyOneToOne() {
        near(0.99f, resistedScale(0.99f), 0.001f)
        near(MAX_ZOOM + 0.01f, resistedScale(MAX_ZOOM + 0.01f), 0.001f)
    }

    @Test
    fun releaseSettlesToTheNearestAllowedScale() {
        assertEquals(1f, restingScale(0.9f))
        assertEquals(MAX_ZOOM, restingScale(4.4f))
        assertEquals(2f, restingScale(2f))
    }

    @Test
    fun releaseOver4xKeepsTheFocalPointAndStaysInside() {
        val fit = fittedSize(view, 3000, 4000)
        val (to, o) = settleTarget(4.4f, Offset(1650f, 0f), Offset(900f, 1000f), view, fit)
        assertEquals(MAX_ZOOM, to)
        assertTrue(o.x <= panLimits(view, fit, MAX_ZOOM).x + 0.001f)
    }

    @Test
    fun releaseUnder1xGoesBackToTheMiddle() {
        val fit = fittedSize(view, 3000, 4000)
        val (to, o) = settleTarget(0.9f, Offset(10f, -10f), Offset(100f, 100f), view, fit)
        assertEquals(1f, to)
        assertEquals(Offset.Zero, o)
    }

    @Test
    fun doubleTapZoomsAboutThePointAndKeepsItUnderTheFinger() {
        val fit = fittedSize(view, 3000, 4000)
        val at = Offset(300f, 700f)
        val m = Offset(500f, 1000f)
        val (to, o) = doubleTapTarget(1f, Offset.Zero, at, view, fit)
        assertEquals(DOUBLE_TAP_ZOOM, to)
        val limits = panLimits(view, fit, to)
        // Unless held back by an edge, the point stays where it was.
        if (abs(o.x) < limits.x && abs(o.y) < limits.y) {
            val p = (at - m - o) / to
            val q = (at - m) / 1f
            near(q.x, p.x * 1f, 0.01f)
        }
        assertTrue(abs(o.x) <= limits.x && abs(o.y) <= limits.y)
    }

    @Test
    fun doubleTapOnALandscapePhotoStaysCentredUpAndDown() {
        val fit = fittedSize(view, 4000, 2000)
        val (_, o) = doubleTapTarget(1f, Offset.Zero, Offset(300f, 100f), view, fit)
        assertEquals(0f, o.y)
    }

    @Test
    fun doubleTapWhenZoomedGoesBackTo1x() {
        val fit = fittedSize(view, 3000, 4000)
        assertEquals(1f to Offset.Zero, doubleTapTarget(2.5f, Offset(30f, 30f), Offset(300f, 700f), view, fit))
    }

    @Test
    fun zoomedCountsFromJustAbove1x() {
        assertFalse(isZoomed(1f))
        assertFalse(isZoomed(1.005f))
        assertTrue(isZoomed(1.02f))
    }

    @Test
    fun sidewaysOutwardAtTheEdgeGoesToThePager() {
        val limits = Offset(400f, 300f)
        // Dragging right shows the left edge: at it when the offset is at the maximum.
        assertTrue(handsOffToPager(Offset(30f, 4f), Offset(400f, 0f), limits))
        assertTrue(handsOffToPager(Offset(30f, 4f), Offset(399.5f, 0f), limits))
        assertTrue(handsOffToPager(Offset(-30f, 4f), Offset(-400f, 0f), limits))
    }

    @Test
    fun awayFromTheEdgeThePictureMoves() {
        val limits = Offset(400f, 300f)
        assertFalse(handsOffToPager(Offset(30f, 4f), Offset(390f, 0f), limits))
        assertFalse(handsOffToPager(Offset(-30f, 4f), Offset(0f, 0f), limits))
    }

    @Test
    fun atTheLeftEdgeADragLeftIsInwardAndPans() {
        val limits = Offset(400f, 300f)
        assertFalse(handsOffToPager(Offset(-30f, 4f), Offset(400f, 0f), limits))
    }

    @Test
    fun mainlyUpOrDownNeverGoesToThePager() {
        val limits = Offset(400f, 300f)
        assertFalse(handsOffToPager(Offset(10f, 30f), Offset(400f, 0f), limits))
        assertFalse(handsOffToPager(Offset(10f, 10f), Offset(400f, 0f), limits))
    }

    @Test
    fun aSideThatFitsIsAtBothEdges() {
        val limits = Offset(0f, 300f)
        assertTrue(handsOffToPager(Offset(30f, 4f), Offset.Zero, limits))
        assertTrue(handsOffToPager(Offset(-30f, 4f), Offset.Zero, limits))
    }
}

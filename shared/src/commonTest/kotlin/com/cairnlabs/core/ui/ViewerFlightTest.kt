package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.cairnlabs.core.BackEdge
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P22.4: the viewer's flight maths (plan B4 step 10). */
class ViewerFlightTest {
    private val view = Rect(0f, 0f, 1000f, 2000f)

    private fun near(a: Float, b: Float, eps: Float = 0.01f) = assertTrue(abs(a - b) <= eps, "$a vs $b")
    private fun abs(x: Float) = if (x < 0) -x else x
    private fun near(a: Rect, b: Rect) {
        near(a.left, b.left)
        near(a.top, b.top)
        near(a.right, b.right)
        near(a.bottom, b.bottom)
    }

    // ---- Rectangles ----

    @Test
    fun theFittedRectangleHasThePicturesShapeInTheMiddle() {
        near(fittedRect(view, 4000, 3000), Rect(0f, 625f, 1000f, 1375f))
        near(fittedRect(view, 3000, 6000), Rect(0f, 0f, 1000f, 2000f))
        // A viewer that is not at the root's corner.
        near(fittedRect(Rect(0f, 100f, 1000f, 2100f), 1000, 1000), Rect(0f, 600f, 1000f, 1600f))
    }

    @Test
    fun anUnknownShapeIsTakenAsSquare() {
        near(fittedRect(view, 0, 0), Rect(0f, 500f, 1000f, 1500f))
    }

    @Test
    fun aRectangleScalesAboutItsMiddle() {
        near(scaledAbout(Rect(100f, 100f, 300f, 500f), 0.9f), Rect(110f, 120f, 290f, 480f))
    }

    @Test
    fun theFlightGoesBetweenTheTileAndTheFittedPicture() {
        val tile = Rect(10f, 300f, 330f, 620f)
        val fit = fittedRect(view, 4000, 3000)
        near(androidx.compose.ui.geometry.lerp(tile, fit, 0f), tile)
        near(androidx.compose.ui.geometry.lerp(tile, fit, 1f), fit)
        val half = androidx.compose.ui.geometry.lerp(tile, fit, 0.5f)
        near(half.left, 5f)
        near(half.top, 462.5f)
    }

    // ---- Cover ----

    @Test
    fun aSquareBoxShowsTheSquareMiddleOfThePhoto() {
        near(coverSource(4000, 3000, Size(320f, 320f)), Rect(500f, 0f, 3500f, 3000f))
        near(coverSource(3000, 4000, Size(100f, 100f)), Rect(0f, 500f, 3000f, 3500f))
    }

    @Test
    fun aBoxOfThePhotosShapeShowsAllOfIt() {
        near(coverSource(4000, 3000, Size(1000f, 750f)), Rect(0f, 0f, 4000f, 3000f))
    }

    @Test
    fun coverInBetweenKeepsTheBoxsShapeAndStaysInsideThePhoto() {
        val src = coverSource(4000, 3000, Size(660f, 535f))
        near(src.width / src.height, 660f / 535f, 0.001f)
        assertTrue(src.left >= 0f && src.top >= 0f && src.right <= 4000.01f && src.bottom <= 3000.01f)
        near(src.center.x, 2000f)
        near(src.center.y, 1500f)
    }

    @Test
    fun aSquareThumbnailCoversASquareTileWhole() {
        near(coverSource(320, 320, Size(100f, 100f)), Rect(0f, 0f, 320f, 320f))
    }

    // ---- Where the picture is ----

    @Test
    fun atRestThePictureIsItsFittedRectangle() {
        val fit = fittedRect(view, 4000, 3000)
        near(poseRect(fit, 1f, Offset.Zero), fit)
    }

    @Test
    fun theSwipeScalesAboutTheMiddleThenMoves() {
        val fit = Rect(0f, 625f, 1000f, 1375f)
        near(poseRect(fit, 0.8f, Offset(30f, 200f)), Rect(130f, 900f, 930f, 1500f))
    }

    @Test
    fun aZoomedPictureIsPlacedByItsZoomFirst() {
        val fit = Rect(0f, 625f, 1000f, 1375f)
        // 2x about the middle, moved 100 right: then the pose (1x, none).
        near(poseRect(fit, 1f, Offset.Zero, zoom = 2f, zoomOffset = Offset(100f, 0f)), Rect(-400f, 250f, 1600f, 1750f))
        // The pose scales the zoomed picture and its offset alike, as the layer does.
        near(poseRect(fit, 0.5f, Offset.Zero, zoom = 2f, zoomOffset = Offset(100f, 0f)), Rect(50f, 625f, 1050f, 1375f))
    }

    // ---- The swipe ----

    @Test
    fun theSwipeShrinksAndDimsUpTo400dpAndNoFurther() {
        near(swipeScale(0f), 1f)
        near(swipeScale(200f), 0.9f)
        near(swipeScale(400f), 0.8f)
        near(swipeScale(900f), 0.8f)
        near(swipeScale(-100f), 1f)
        near(swipeBlack(0f), 1f)
        near(swipeBlack(200f), 0.7f)
        near(swipeBlack(400f), 0.4f)
        near(swipeBlack(1000f), 0.4f)
    }

    @Test
    fun aSlowShortSwipeGoesBack() {
        assertFalse(closesOnRelease(dyDp = 100f, velocityDpS = 100f))
        assertFalse(closesOnRelease(dyDp = 150f, velocityDpS = 0f))
    }

    @Test
    fun aSlowLongSwipeCloses() {
        assertTrue(closesOnRelease(dyDp = 200f, velocityDpS = 0f))
        // Held still, a few dp/s either way.
        assertTrue(closesOnRelease(dyDp = 200f, velocityDpS = -20f))
    }

    @Test
    fun aFastShortSwipeCloses() {
        // 60 dp + 1200 dp/s * 0.15 s = 240 dp.
        assertTrue(closesOnRelease(dyDp = 60f, velocityDpS = 1200f))
        assertFalse(closesOnRelease(dyDp = 60f, velocityDpS = 600f))
    }

    @Test
    fun aSwipeMovingUpGoesBackHoweverFar() {
        assertFalse(closesOnRelease(dyDp = 380f, velocityDpS = -300f))
        assertFalse(closesOnRelease(dyDp = 380f, velocityDpS = -60f))
    }

    @Test
    fun oneTickWhenTheSwipePasses120dpGoingDown() {
        assertTrue(passesTick(100f, 125f))
        assertTrue(passesTick(119.9f, 120f))
        assertFalse(passesTick(125f, 140f))
        assertFalse(passesTick(130f, 100f))
        assertFalse(passesTick(10f, 50f))
    }

    @Test
    fun onlyAMainlyDownwardMoveStartsTheSwipe() {
        assertTrue(startsSwipeDown(Offset(3f, 10f)))
        assertFalse(startsSwipeDown(Offset(10f, 9f)), "mainly sideways: the pager's")
        assertFalse(startsSwipeDown(Offset(-12f, 10f)))
        assertFalse(startsSwipeDown(Offset(0f, -10f)), "upward")
        assertFalse(startsSwipeDown(Offset(10f, 10f)), "a tie is not mainly down")
    }

    @Test
    fun theReleaseSpeedBecomesTheFlightsStartSpeed() {
        val from = Rect(0f, 0f, 100f, 100f)
        val to = Rect(0f, 1000f, 100f, 1100f)
        near(flightSpeed(Offset(0f, 2000f), from, to), 2f)
        near(flightSpeed(Offset(500f, 0f), from, to), 0f, 0.0001f)
        near(flightSpeed(Offset(0f, -1000f), from, to), -1f)
        near(flightSpeed(Offset(0f, 1e9f), from, to), MAX_FLIGHT_SPEED)
        near(flightSpeed(Offset(0f, 5000f), from, from), 0f)
    }

    // ---- The Back preview ----

    @Test
    fun thePreviewStopsAtNinetyPercentAndSixtyPercentBlack() {
        near(previewScale(0f), 1f)
        near(previewScale(1f), PREVIEW_MIN_SCALE)
        near(previewScale(2f), PREVIEW_MIN_SCALE)
        near(previewScale(-1f), 1f)
        near(previewBlack(0f), 1f)
        near(previewBlack(1f), PREVIEW_MIN_BLACK)
        for (i in 0..20) {
            val f = i / 20f
            assertTrue(previewScale(f) in PREVIEW_MIN_SCALE..1f)
            assertTrue(previewBlack(f) in PREVIEW_MIN_BLACK..1f)
        }
    }

    @Test
    fun thePreviewMovesMostOfItsWayEarly() {
        assertTrue(previewEase(0.2f) > 0.5f, "${previewEase(0.2f)}")
        assertTrue(previewEase(0.5f) < previewEase(0.6f))
        near(previewEase(1f), 1f)
    }

    @Test
    fun thePreviewShiftsAwayFromTheEdgeByAtMostAWidthOverTwentyLessEightDp() {
        val width = 1080f
        val inset = 8f * 2.75f
        val most = width / 20f - inset
        near(previewShift(1f, width, inset, BackEdge.LEFT), most)
        near(previewShift(1f, width, inset, BackEdge.RIGHT), -most)
        near(previewShift(1f, width, inset, BackEdge.NONE), 0f)
        for (i in 0..20) assertTrue(abs(previewShift(i / 20f, width, inset, BackEdge.LEFT)) <= most + 0.01f)
        // A screen too narrow for it does not move, and never towards the edge.
        near(previewShift(1f, 300f, inset, BackEdge.LEFT), 0f)
    }

    // ---- The "no tile" choice ----

    @Test
    fun aTileOnScreenIsFlownTo() {
        val area = Rect(0f, 300f, 1080f, 2100f)
        assertEquals(CloseTo.TILE, closeTo(Rect(10f, 400f, 360f, 750f), area))
        // Partly under the tab bar still counts: the flight slides under it.
        assertEquals(CloseTo.TILE, closeTo(Rect(10f, 2000f, 360f, 2350f), area))
    }

    @Test
    fun noTileShrinksAndFades() {
        val area = Rect(0f, 300f, 1080f, 2100f)
        assertEquals(CloseTo.SHRINK, closeTo(null, area), "filtered out or another screen")
        assertEquals(CloseTo.SHRINK, closeTo(Rect(10f, 400f, 360f, 750f), null), "no grid shown")
        assertEquals(CloseTo.SHRINK, closeTo(Rect(10f, 2200f, 360f, 2550f), area), "laid out but off screen")
        assertEquals(CloseTo.SHRINK, closeTo(Rect(10f, 400f, 10f, 400f), area), "nothing to fly to")
    }

    @Test
    fun aTileIsScrolledToOnlyWhenNotFullyShown() {
        val area = Rect(0f, 300f, 1080f, 2100f)
        assertTrue(fullyInside(Rect(10f, 400f, 360f, 750f), area))
        assertTrue(fullyInside(Rect(0f, 299.5f, 360f, 650f), area), "within a pixel")
        assertFalse(fullyInside(Rect(10f, 200f, 360f, 550f), area), "under the app bar")
        assertFalse(fullyInside(Rect(10f, 1900f, 360f, 2250f), area), "under the tab bar")
    }

    // ---- Finding the tile in the grid ----

    @Test
    fun aGridKeyNamesItsItemsTile() {
        assertTrue(tileKeyIs("ab12-cd34", "ab12"), "Photos: id and thumbnail")
        assertTrue(tileKeyIs("ab12", "ab12"), "Recently deleted: id")
        assertFalse(tileKeyIs("ab123-cd34", "ab12"))
        assertFalse(tileKeyIs("month-3", "ab12"))
        assertFalse(tileKeyIs(42, "ab12"))
    }

    @Test
    fun theGridIndexCountsTheCardsAndMonthHeadersAbove() {
        // Two cards, then March (items 0..2) and February (items 3..4).
        val months = listOf(0 to 3, 3 to 2)
        assertEquals(3, tileIndex(0, leading = 2, months = months))
        assertEquals(5, tileIndex(2, leading = 2, months = months))
        assertEquals(7, tileIndex(3, leading = 2, months = months))
        assertEquals(8, tileIndex(4, leading = 2, months = months))
        assertNull(tileIndex(5, leading = 2, months = months))
        assertNull(tileIndex(-1, leading = 2, months = months))
    }

    // ---- P30.1: the shape a video flies at ----

    private fun item(type: Long, w: Long = 1080, h: Long = 1920) = ItemV2(
        id = ObjectId.of(ByteArray(16) { 1 }), thumbId = ObjectId.of(ByteArray(16) { 2 }), mediaType = type,
        mimeType = if (type == ItemV2.MEDIA_VIDEO) "video/mp4" else "image/jpeg", plaintextSize = 2_048,
        createdAt = 100, addedAt = 200, width = w, height = h,
    )

    @Test
    fun aVideoFliesAsItsSquareThumbnailNotItsOwnShape() {
        assertEquals(IntSize(1, 1), flightShape(item(ItemV2.MEDIA_VIDEO), shown = null))
        // Landed, it fills the width as a square, as its page's thumbnail does: no zoom and no snap.
        near(fittedRect(view, flightShape(item(ItemV2.MEDIA_VIDEO), null).width, flightShape(item(ItemV2.MEDIA_VIDEO), null).height), Rect(0f, 500f, 1000f, 1500f))
        // Its square thumbnail covers that rectangle whole: nothing is cropped away.
        near(coverSource(512, 512, Size(1000f, 1000f)), Rect(0f, 0f, 512f, 512f))
    }

    @Test
    fun aPhotoFliesAtItsDecodedShapeElseItsStoredOne() {
        assertEquals(IntSize(4000, 3000), flightShape(item(ItemV2.MEDIA_PHOTO), shown = IntSize(4000, 3000)))
        assertEquals(IntSize(1080, 1920), flightShape(item(ItemV2.MEDIA_PHOTO), shown = null))
    }
}

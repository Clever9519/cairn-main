package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import com.cairnlabs.core.scan.CardStep
import kotlin.test.Test
import kotlin.test.assertEquals

/** P21.34: the Scan board's words, and the geometry of dragging a page and of the turned corner editor. */
class ScanBoardTest {

    /**
     * P34.6: the S25 Ultra's live outline. The viewfinder's box is the preview less the 120 px under the zoom row; the
     * frame is the whole preview. The page's corners stay on the frame's, top and bottom alike.
     */
    @Test
    fun theLiveOutlineReachesThePreviewsBottomUnderTheZoomRow() {
        val p = com.cairnlabs.core.scan.ScanPoint(0.25f, 1f)
        assertEquals(Offset(250f, 1200f), framePoint(p, 1000f, 1080f, 0f, 120f))
        assertEquals(Offset(250f, 0f), framePoint(com.cairnlabs.core.scan.ScanPoint(0.25f, 0f), 1000f, 1080f, 0f, 120f))
        // A top bar over the preview: its top is above the box, by as much.
        assertEquals(Offset(500f, -60f), framePoint(com.cairnlabs.core.scan.ScanPoint(0.5f, 0f), 1000f, 1020f, 60f, 120f))
        assertEquals(Offset(500f, 540f), framePoint(com.cairnlabs.core.scan.ScanPoint(0.5f, 0.5f), 1000f, 1020f, 60f, 120f))
    }

    @Test
    fun thePillSaysWhatToDoNext() {
        // Spec S1: the first that applies. P34.6: "Hold still" first, while the camera focuses and takes the photo.
        assertEquals("Hold still…", captureHint(added = 3, joining = true, adding = true, shooting = true))
        assertEquals("Page 3 added", captureHint(added = 3, joining = true, adding = true))
        assertEquals("Putting both sides on one page…", captureHint(joining = true, adding = true))
        assertEquals("Adding the page…", captureHint(adding = true))
        assertEquals("Hold still…", captureHint(shooting = true, retaking = 2, card = CardStep.FRONT))
        assertEquals("Retake page 2 · fit it in the frame", captureHint(retaking = 2, card = CardStep.FRONT, starting = true))
        assertEquals("ID card · fit the front in the box", captureHint(card = CardStep.FRONT, starting = true))
        assertEquals("Now the back · fit it in the box", captureHint(card = CardStep.BACK))
        assertEquals("Starting the camera…", captureHint(starting = true))
        assertEquals("Looking for the page…", captureHint())
        assertEquals("Page found · tap the shutter", captureHint(seen = true, auto = false, steady = true))
        assertEquals("Hold steady", captureHint(seen = true, auto = true, steady = false))
        assertEquals("Page found · hold still", captureHint(seen = true, auto = true, steady = true))
        assertEquals("Tap the shutter for each page. You can fix the edges after.", CAPTURE_NOTE)
        assertEquals("Tap the shutter for each page, or + to add photos. You can fix the edges after.", CAPTURE_NOTE_GALLERY)
    }

    @Test
    fun theSaveSealingAndSavedPagesRead() {
        assertEquals("1 page · encrypted on this phone", saveSubtitle(1))
        assertEquals("2 pages · encrypted on this phone", saveSubtitle(2))
        assertEquals("Sealing 2 pages", sealingTitle(2))
        assertEquals(
            "Making the PDF and encrypting it. The pages you took are wiped from memory as soon as it's sealed.",
            SEALING_TEXT,
        )
        assertEquals("In Files", savedPlace(forNote = false, folder = null))
        assertEquals("In Files › Tax 2026", savedPlace(forNote = false, folder = "Tax 2026"))
        assertEquals("Added to your note", savedPlace(forNote = true, folder = null))
        assertEquals("2 pages · 1.2 MB", savedMeta(2, 1_258_291))
        assertEquals("Page 3. Tap to edit, drag to move.", pageCardDescription(3))
        assertEquals("Page 2, marked. Tap to edit, drag to move.", pageCardDescription(2, marked = true))
    }

    @Test
    fun aDraggedCardBelongsInTheCellItsCentreIsOver() {
        // Two columns, cells 100 apart across and 140 down, five pages.
        fun slot(x: Float, y: Float) = reorderSlot(x, y, stepX = 100f, stepY = 140f, columns = 2, count = 5)
        assertEquals(0, slot(50f, 70f))
        assertEquals(1, slot(150f, 70f))
        assertEquals(2, slot(50f, 210f))
        assertEquals(3, slot(150f, 210f))
        assertEquals(4, slot(50f, 350f))
        // Past the last page, past the edges and above the grid: the nearest page's place.
        assertEquals(4, slot(150f, 350f), "the Add a page tile is not a place for a page")
        assertEquals(4, slot(150f, 2_000f))
        assertEquals(0, slot(-40f, -200f))
        assertEquals(1, slot(900f, -5f))
        assertEquals(0, reorderSlot(10f, 10f, 100f, 140f, 2, count = 0))
        assertEquals(0, reorderSlot(10f, 10f, 0f, 0f, 2, count = 3))
    }

    @Test
    fun aTurnedPicturePlacesItsCornersWhereTheyAreSeen() {
        val w = 100
        val h = 200
        // The picture's top left corner goes round clockwise: top right, bottom right, bottom left.
        assertEquals(Offset(0f, 0f), turnedPoint(0f, 0f, w, h, 0))
        assertEquals(Offset(200f, 0f), turnedPoint(0f, 0f, w, h, 1))
        assertEquals(Offset(100f, 200f), turnedPoint(0f, 0f, w, h, 2))
        assertEquals(Offset(0f, 100f), turnedPoint(0f, 0f, w, h, 3))
        // After one turn the shot's bottom left is seen at the top left, the corner now called top left.
        assertEquals(Offset(0f, 0f), turnedPoint(0f, h.toFloat(), w, h, 1))
        assertEquals(turnedPoint(10f, 20f, w, h, 1), turnedPoint(10f, 20f, w, h, 5))
    }

    @Test
    fun aFingerOnATurnedPictureMovesThePointItSees() {
        val w = 100
        val h = 200
        val move = Offset(3f, -7f)
        for (turns in 0..3) {
            val back = unturnedDelta(move, turns)
            val from = turnedPoint(40f, 60f, w, h, turns)
            val to = turnedPoint(40f + back.x, 60f + back.y, w, h, turns)
            assertEquals(move, to - from, "after $turns turns")
        }
    }

    @Test
    fun theLoupeSitsInTheTopCornerAwayFromTheHandle() {
        val box = 400f
        val d = 120f
        val m = 8f
        // A handle left of the sheet's middle: the loupe is top-right; right of it: top-left.
        assertEquals(true, loupeOnRight(handleX = 100f, centreX = 200f))
        assertEquals(false, loupeOnRight(handleX = 300f, centreX = 200f))
        assertEquals(Offset(box - d - m, m), loupeOrigin(Offset(100f, 300f), 200f, box, d, m, 12f))
        assertEquals(Offset(m, m), loupeOrigin(Offset(300f, 300f), 200f, box, d, m, 12f))
    }

    @Test
    fun aHandleUnderTheLoupeSendsItToTheOtherCorner() {
        val box = 400f
        val d = 120f
        val m = 8f
        // A handle left of the middle, dragged up under the top-right loupe: the loupe goes to the top-left.
        assertEquals(Offset(m, m), loupeOrigin(Offset(300f, 60f), 350f, box, d, m, 12f))
        // A handle right of the middle, dragged up under the top-left loupe: it goes to the top-right.
        assertEquals(Offset(box - d - m, m), loupeOrigin(Offset(60f, 60f), 20f, box, d, m, 12f))
        // Just outside the square plus the clearance it stays.
        assertEquals(Offset(box - d - m, m), loupeOrigin(Offset(300f, 160f), 350f, box, d, m, 12f))
    }

    @Test
    fun theLoupeSideFollowsTheSheetAsDrawnAfterATurn() {
        // A page 200 x 100 with a corner at its left (0,50) and the sheet's middle at (100,50).
        val w = 200
        val h = 100
        val left = turnedPoint(0f, 50f, w, h, 0)
        val middle = turnedPoint(100f, 50f, w, h, 0)
        assertEquals(true, loupeOnRight(left.x, middle.x))
        // Turned a quarter, that same corner is at the top of the sheet, level with its middle across: the side is decided
        // by the screen x, so a corner now on the right of the middle puts the loupe on the left.
        val q = turnedPoint(200f, 50f, w, h, 1)
        val c = turnedPoint(100f, 50f, w, h, 1)
        assertEquals(q.x < c.x, loupeOnRight(q.x, c.x))
        val p = turnedPoint(150f, 20f, w, h, 1)
        assertEquals(p.x < c.x, loupeOnRight(p.x, c.x))
        assertEquals("Top edge", edgeName(0))
        assertEquals("Left edge", edgeName(3))
    }

    /** P34.6: the ID card's box is in the middle, under a pill of two lines, and never off the bottom. */
    @Test
    fun theCardBoxStartsUnderThePill() {
        assertEquals(350f, cardGuideTop(room = 1000f, box = 300f, under = 100f))
        assertEquals(420f, cardGuideTop(room = 1000f, box = 300f, under = 420f))
        assertEquals(700f, cardGuideTop(room = 1000f, box = 300f, under = 900f))
        assertEquals(0f, cardGuideTop(room = 200f, box = 300f, under = 50f))
    }
}

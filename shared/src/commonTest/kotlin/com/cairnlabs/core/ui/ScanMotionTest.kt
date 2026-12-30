package com.cairnlabs.core.ui

import com.cairnlabs.core.scan.ScanStep
import kotlin.test.Test
import kotlin.test.assertEquals

class ScanMotionTest {
    @Test
    fun stepsComeInFromTheRightAndBackFromTheLeft() {
        assertEquals(SlideFrom.RIGHT, scanSlide(ScanStep.PAGES, ScanStep.EDIT))
        assertEquals(SlideFrom.RIGHT, scanSlide(ScanStep.SAVE, ScanStep.SEALING))
        assertEquals(SlideFrom.RIGHT, scanSlide(ScanStep.SEALING, ScanStep.SAVED))
        assertEquals(SlideFrom.LEFT, scanSlide(ScanStep.EDIT, ScanStep.PAGES))
        assertEquals(SlideFrom.LEFT, scanSlide(ScanStep.SEALING, ScanStep.SAVE))
    }

    @Test
    fun theCameraTheFirstStepAndTheSameStepShowAtOnce() {
        assertEquals(SlideFrom.NONE, scanSlide(null, ScanStep.PAGES))
        assertEquals(SlideFrom.NONE, scanSlide(ScanStep.PAGES, ScanStep.CAMERA))
        assertEquals(SlideFrom.NONE, scanSlide(ScanStep.EDIT, ScanStep.EDIT))
    }

    @Test
    fun theNextPageStandsBesideTheOneOpenOnTheSideTheStripRunsTo() {
        val one = listOf(StripSlot(1, 0))
        assertEquals(listOf(StripSlot(1, 0), StripSlot(3, 1)), stripAfter(one, 3, 1, 0f))
        assertEquals(listOf(StripSlot(1, 0), StripSlot(3, -1)), stripAfter(one, 3, -1, 0f))
    }

    @Test
    fun aQuickSecondTapGoesStraightOnToTheNewestPage() {
        // Page 3 is half way in when page 4 is tapped: the row runs on over 3 to 4; nothing is queued and nothing jumps.
        val two = listOf(StripSlot(1, 0), StripSlot(3, 1))
        assertEquals(listOf(StripSlot(1, 0), StripSlot(3, 1), StripSlot(4, 2)), stripAfter(two, 4, 1, 0.5f))
        // Back to 1 while half way: it takes its own place again.
        assertEquals(listOf(StripSlot(3, 1), StripSlot(1, 0)), stripAfter(two, 1, -1, 0.5f))
        // Once the row stands, the pages passed are let go.
        assertEquals(listOf(StripSlot(3, 1), StripSlot(4, 2)), stripAfter(two, 4, 1, 1f))
    }

    @Test
    fun onlyThePageAsItNowIsMayStandInTheRow() {
        assertEquals(PageStill.COVER, pageStill(edges = false, marked = false, coverCurrent = true, alive = true))
        assertEquals(PageStill.COVER, pageStill(edges = false, marked = true, coverCurrent = true, alive = true))
        // A black-out and no current cover: the plain box, never a picture without it.
        assertEquals(PageStill.NONE, pageStill(edges = false, marked = true, coverCurrent = false, alive = true))
        assertEquals(PageStill.NONE, pageStill(edges = false, marked = false, coverCurrent = false, alive = true))
        assertEquals(PageStill.PHOTO, pageStill(edges = true, marked = false, coverCurrent = true, alive = true))
        assertEquals(PageStill.NONE, pageStill(edges = true, marked = true, coverCurrent = true, alive = true))
        // Retaken or wiped.
        assertEquals(PageStill.NONE, pageStill(edges = false, marked = false, coverCurrent = true, alive = false))
    }

    @Test
    fun aTurnGoesTheShortWayRound() {
        assertEquals(1, cumulativeTurns(0, 1))
        assertEquals(4, cumulativeTurns(3, 0))
        assertEquals(7, cumulativeTurns(6, 3))
        assertEquals(-1, cumulativeTurns(0, 3))
        assertEquals(5, cumulativeTurns(5, 1))
        assertEquals(2, cumulativeTurns(0, 2))
    }

    @Test
    fun quickTapsAddUpToOneLongTurn() {
        var total = 0
        for (turns in listOf(1, 2, 3, 0, 1)) total = cumulativeTurns(total, turns)
        assertEquals(5, total)
    }

    @Test
    fun aPageFitsTheBoxAllTheWayRoundHoweverFarItHasYetToTurn() {
        // Upright it fits 1.5, on its side 0.75, seen from a layout for no turns.
        fun at(residual: Float) = turnScale(600f, 300f, 400, 200, 0, residual)
        assertEquals(0.5f, at(-90f), 1e-5f)
        assertEquals(1f, at(-180f), 1e-5f)
        assertEquals(0.5f, at(-270f), 1e-5f)
        assertEquals(1f, at(-360f), 1e-5f)
    }

    @Test
    fun aTurnedPageKeepsItsOldFitAtTheStartAndTheNewOneAtTheEnd() {
        // A 400x200 picture in a 300x300 box: unturned it fits 0.75, turned (200x400) 0.75 too; use a box that tells them apart.
        val atRest = turnScale(600f, 300f, 400, 200, 1, 0f)
        assertEquals(1f, atRest)
        val start = turnScale(600f, 300f, 400, 200, 1, -90f)
        // now: turned page 200x400 fits min(3, 0.75) = 0.75; before: 400x200 fits min(1.5, 1.5) = 1.5; so it starts 2x.
        assertEquals(2f, start, 1e-5f)
        assertEquals(1f, turnScale(600f, 300f, 400, 200, 1, -0.0001f), 1e-3f)
        assertEquals(1f, turnScale(0f, 0f, 400, 200, 1, -90f))
    }
}

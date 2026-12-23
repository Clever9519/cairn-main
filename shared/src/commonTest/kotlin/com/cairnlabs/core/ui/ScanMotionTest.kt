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
    fun aTurnGoesTheShortWayRound() {
        assertEquals(1, cumulativeTurns(0, 1))
        assertEquals(4, cumulativeTurns(3, 0))
        assertEquals(7, cumulativeTurns(6, 3))
        assertEquals(-1, cumulativeTurns(0, 3))
        assertEquals(5, cumulativeTurns(5, 1))
        assertEquals(2, cumulativeTurns(0, 2))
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

package com.cairnlabs.core.ui

import com.cairnlabs.core.setup.SetupStep
import kotlin.test.Test
import kotlin.test.assertEquals

class OnboardingMotionTest {
    @Test
    fun onlyTheStepsWithoutASecretMove() {
        val still = listOf(
            SetupStep.WELCOME, SetupStep.ENTER, SetupStep.WARNINGS, SetupStep.CONFIRM, SetupStep.SHOW_PHRASE,
            SetupStep.SAVING_FILE, SetupStep.CONFIRM_SKIP, SetupStep.CREATING, SetupStep.DONE,
        )
        for (to in still) for (from in SetupStep.values()) assertEquals(SlideFrom.NONE, setupSlide(from, to), "$from to $to")
    }

    @Test
    fun theScreenLockStepAndAFailureComeInFromTheirSide() {
        assertEquals(SlideFrom.RIGHT, setupSlide(SetupStep.WELCOME, SetupStep.NEEDS_SCREEN_LOCK))
        assertEquals(SlideFrom.LEFT, setupSlide(SetupStep.CREATING, SetupStep.NEEDS_SCREEN_LOCK))
        assertEquals(SlideFrom.RIGHT, setupSlide(SetupStep.CREATING, SetupStep.FAILED))
    }

    @Test
    fun theFirstStepAndTheSameStepShowAtOnce() {
        assertEquals(SlideFrom.NONE, setupSlide(null, SetupStep.NEEDS_SCREEN_LOCK))
        assertEquals(SlideFrom.NONE, setupSlide(SetupStep.FAILED, SetupStep.FAILED))
    }

    @Test
    fun theDotsFollowTheDragAndAreWholeOnAPage() {
        assertEquals(1f, dotNearness(2f, 2))
        assertEquals(0.5f, dotNearness(1.5f, 2))
        assertEquals(0.5f, dotNearness(1.5f, 1))
        assertEquals(0f, dotNearness(0f, 3))
    }

    @Test
    fun aTickFillsFirstAndThenIsDrawn() {
        assertEquals(0f, tickFill(-1f))
        assertEquals(1f, tickFill(1.2f))
        assertEquals(0f, tickStroke(0.4f))
        assertEquals(1f, tickStroke(1f))
        assertEquals(1f, tickStroke(1.3f))
        assertEquals(0.5f, tickStroke(0.7f), 1e-6f)
    }
}

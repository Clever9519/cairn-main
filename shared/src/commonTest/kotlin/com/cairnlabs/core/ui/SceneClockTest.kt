package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.16: a scene's clock pauses and resumes without a jump; a page is "in view" while any of it shows. */
class SceneClockTest {
    @Test
    fun theLoopIsLinearAndReversesOrRestarts() {
        assertEquals(0f, loopValue(0, 1000, reverse = true))
        assertEquals(0.5f, loopValue(500, 1000, reverse = true))
        assertEquals(1f, loopValue(1000, 1000, reverse = true))
        assertEquals(0.5f, loopValue(1500, 1000, reverse = true))
        assertEquals(0f, loopValue(2000, 1000, reverse = true))
        assertEquals(0.25f, loopValue(1250, 1000, reverse = false))
        assertEquals(0f, loopValue(3000, 1000, reverse = false))
    }

    @Test
    fun theClockHoldsWhilePausedAndResumesWithNoJump() {
        val t = SceneTime()
        repeat(10) { t.advance(16, running = true) }
        val before = loopValue(t.ms, 1600, reverse = true)
        // Off screen for a long while: nothing moves, however many frames pass.
        repeat(500) { t.advance(16, running = false) }
        assertEquals(160L, t.ms)
        assertEquals(before, loopValue(t.ms, 1600, reverse = true))
        // Back in view: the next frame continues from where it froze.
        t.advance(16, running = true)
        assertEquals(176L, t.ms)
        assertTrue(kotlin.math.abs(loopValue(t.ms, 1600, reverse = true) - before) < 0.02f)
    }

    @Test
    fun aHitchCountsForAtMostOneStep() {
        val t = SceneTime()
        t.advance(5_000, running = true)
        assertEquals(SceneTime.MAX_STEP_MS, t.ms)
        t.advance(-30, running = true)
        assertEquals(SceneTime.MAX_STEP_MS, t.ms)
    }

    @Test
    fun aPageIsInViewWhileAnyOfItShows() {
        // Pager at page 0: offset 0, then 0.4 and 0.6 of the way to page 1, then page 1 settled.
        for ((position, page0, page1) in listOf(
            Triple(0f, true, false), Triple(0.4f, true, true), Triple(0.6f, true, true), Triple(1f, false, true),
        )) {
            assertEquals(page0, sceneVisible(position, 0), "page 0 at $position")
            assertEquals(page1, sceneVisible(position, 1), "page 1 at $position")
        }
        assertFalse(sceneVisible(0f, 2))
        assertTrue(sceneVisible(-0.3f, 0))
    }

    @Test
    fun theCatBlinksAndFlicksOnItsOwnLoopAndRestsOtherwise() {
        assertEquals(1f, catBlinkAt(0))
        assertEquals(1f, catBlinkAt(5_059))
        assertEquals(0.08f, catBlinkAt(5_225), 0.001f)
        assertEquals(1f, catBlinkAt(5_500))
        assertEquals(0f, catTailAt(0))
        assertEquals(0f, catTailAt(2_800), 0.001f)
        assertEquals(-8f, catTailAt(3_200), 0.001f)
        assertEquals(4f, catTailAt(3_600), 0.001f)
        assertEquals(0f, catTailAt(4_000), 0.001f)
    }
}

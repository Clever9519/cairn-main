package com.cairnlabs.core.ui.onboarding

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimelineTest {
    private fun near(a: Float, b: Float) = assertTrue(abs(a - b) < 0.001f, "$a != $b")

    @Test
    fun everyEaseStartsAtZeroAndEndsAtOne() {
        val all = with(Ease) {
            listOf(linear, p1Out, p1InOut, p2In, p2Out, p2InOut, p3Out, p3InOut, sineInOut, expoOut, backOut(2f), elasticOut(1.1f, 0.45f), bounceOut)
        }
        for (ease in all) {
            near(ease(0f), 0f)
            near(ease(1f), 1f)
        }
    }

    @Test
    fun aLineHoldsItsStartThenFollowsTheLatestTween() {
        val line = Line(5f, set(2f, 9f), Track(1f, 1f, 0f, 1f))
        near(line.at(0f), 5f)
        near(line.at(1.5f), 0.5f)
        near(line.at(3f), 9f)
        near(line.end, 2f)
    }

    @Test
    fun yoyoComesBackAndKeysEndOnTheLastValue() {
        near(Line(1f, yoyo(0f, 0.1f, 1f, 0.5f)).at(1f), 1f)
        near(keys(10f, 0f, 1f, floatArrayOf(0f, 8f, -6f, 3f)), 3f)
        near(keys(-1f, 0f, 1f, floatArrayOf(2f, 8f)), 2f)
    }

    @Test
    fun theGroundBlendsBetweenPagesAndStaysPutOnThem() {
        val grounds = listOf(EMBER_GROUND, CREAM_GROUND, EMBER_GROUND)
        assertEquals(EMBER_GROUND, groundAt(grounds, 0f))
        assertEquals(CREAM_GROUND, groundAt(grounds, 1f))
        assertEquals(EMBER_GROUND, groundAt(grounds, 2f))
        val half = groundAt(grounds, 0.5f).paper
        assertTrue(half != EMBER_GROUND.paper && half != CREAM_GROUND.paper)
        assertEquals(EMBER_GROUND, groundAt(grounds, -0.4f))
    }
}

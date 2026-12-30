package com.cairnlabs.core.memories

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The memory player's clock and steps. */
class MemoryPlaybackTest {
    private val play = MemoryPlayback()

    @Test
    fun eachHighlightHasFourSecondsAndTheLastOneEndsIt() {
        assertFalse(play.run(3_999, 2))
        assertEquals(0, play.index)
        assertFalse(play.run(1, 2))
        assertEquals(1 to 0f, play.index to play.progress)
        assertTrue(play.run(4_000, 2))
    }

    @Test
    fun aLongFrameMovesOneHighlightOnly() {
        assertFalse(play.run(60_000, 3))
        assertEquals(1, play.index)
    }

    @Test
    fun pausedNothingRunsButATapStillMoves() {
        play.paused = true
        assertFalse(play.run(9_000, 2))
        assertEquals(0 to 0f, play.index to play.progress)
        assertFalse(play.next(2))
        assertEquals(1, play.index)
    }

    @Test
    fun backFromTheFirstStartsItAgain() {
        play.run(2_000, 3)
        play.back()
        assertEquals(0 to 0f, play.index to play.progress)
        play.next(3)
        play.back()
        assertEquals(0, play.index)
    }

    @Test
    fun theMarksAreFullBehindAndEmptyAhead() {
        play.next(3)
        play.run(1_000, 3)
        assertEquals(listOf(1f, 0.25f, 0f), List(3, play::mark))
    }

    @Test
    fun itStaysOnAHighlightThatIsThere() {
        repeat(4) { play.next(5) }
        play.keepWithin(2)
        assertEquals(1, play.index)
        play.keepWithin(0)
        assertEquals(1, play.index)
    }
}

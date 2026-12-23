package com.cairnlabs.core.unlock

import com.cairnlabs.core.ui.countdown
import kotlin.test.Test
import kotlin.test.assertEquals

/** P5.3 decision 1: the delay table. */
class LockoutPolicyTest {

    @Test
    fun theTable() {
        val expected = mapOf(
            0L to 0L, 1L to 0L, 4L to 0L,
            5L to 30_000L, 6L to 60_000L, 7L to 300_000L, 8L to 900_000L, 9L to 1_800_000L,
            10L to 3_600_000L, 11L to 3_600_000L, 1_000L to 3_600_000L,
        )
        for ((n, ms) in expected) assertEquals(ms, LockoutPolicy.delayAfter(n), "after $n")
    }

    @Test
    fun aDamagedCounterStartsWhereTheLongestStepDoes() {
        assertEquals(LockoutPolicy.LONGEST_MS, LockoutPolicy.delayAfter(LockoutPolicy.DAMAGED_FAILED_ATTEMPTS))
    }

    @Test
    fun countdownsRoundUpToTheSecond() {
        assertEquals("0:30", countdown(30_000))
        assertEquals("0:30", countdown(29_001))
        assertEquals("4:59", countdown(299_000))
        assertEquals("1:00:00", countdown(3_600_000))
    }
}

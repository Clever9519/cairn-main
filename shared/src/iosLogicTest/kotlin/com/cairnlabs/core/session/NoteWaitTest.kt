package com.cairnlabs.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

/** The lock never holds the main thread twice for one busy worker (review, 2026-12-30). */
class NoteWaitTest {
    private var now = 1_000L
    private val queue = ArrayList<() -> Unit>()
    private val wait = NoteWait(2_000, clock = { now }, main = { queue += it })

    /** A worker that never answers: every wait lasts its whole time. */
    private fun hold(ms: Long): Long = ms.also { now += it }

    @Test
    fun leavingAndTheLockBehindItWaitTwoSecondsInAll() {
        val held = hold(wait.leaving(2_000)) + hold(wait.locking())
        assertEquals(2_000, held)
    }

    @Test
    fun aShakeWaitsOneSecondInAll() {
        val held = hold(wait.leaving(1_000)) + hold(wait.locking())
        assertEquals(1_000, held)
        assertEquals(0, wait.locking(), "nothing left, never less than nothing")
    }

    @Test
    fun aShakeWhoseTimeTheRecordingTookWaitsNoMore() {
        assertEquals(0, wait.leaving(0))
        assertEquals(0, wait.locking())
    }

    @Test
    fun whatIsSavedSoonLeavesTheRestToTheLock() {
        wait.leaving(2_000)
        now += 300
        assertEquals(1_700, wait.locking())
    }

    @Test
    fun aLockLaterHasItsOwnTime() {
        assertEquals(2_000, wait.locking())
        hold(wait.leaving(2_000))
        queue.forEach { it() }
        assertEquals(2_000, wait.locking())
    }

    @Test
    fun anOlderTurnDoesNotEndANewerWait() {
        hold(wait.leaving(2_000))
        val older = queue.toList()
        now += 10
        hold(wait.leaving(2_000))
        older.forEach { it() }
        assertEquals(0, wait.locking())
    }
}

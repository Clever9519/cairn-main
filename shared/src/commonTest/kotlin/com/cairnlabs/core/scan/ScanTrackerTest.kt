package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34: the camera outline's smoothing and Auto scan's timing (Sealed Scan's TrackerTest, rewired). */
class ScanTrackerTest {
    private val page = ScanQuad(ScanPoint(0.2f, 0.15f), ScanPoint(0.8f, 0.17f), ScanPoint(0.78f, 0.85f), ScanPoint(0.22f, 0.83f))

    private fun jitter(q: ScanQuad, d: Float) = ScanQuad(
        ScanPoint(q.topLeft.x + d, q.topLeft.y), ScanPoint(q.topRight.x, q.topRight.y - d),
        ScanPoint(q.bottomRight.x - d, q.bottomRight.y), ScanPoint(q.bottomLeft.x, q.bottomLeft.y + d),
    )

    @Test
    fun firesOnceAfterHoldingStill() {
        val t = ScanTracker(holdMs = 1000)
        var fired = 0
        var time = 0L
        repeat(40) { i ->
            val s = t.update(ScanDetection(jitter(page, if (i % 2 == 0) 0.004f else -0.004f), 0.9f), time, auto = true)
            if (s.fire) fired++
            time += 66
        }
        assertEquals(1, fired, "one capture for one sheet")
    }

    @Test
    fun aMovingPageNeverFires() {
        val t = ScanTracker(holdMs = 1000)
        var time = 0L
        repeat(60) { i ->
            val s = t.update(ScanDetection(jitter(page, (i % 10) * 0.01f), 0.9f), time, auto = true)
            assertFalse(s.fire)
            time += 66
        }
    }

    @Test
    fun rearmsForTheNextSheet() {
        val t = ScanTracker(holdMs = 600)
        var time = 0L
        var fired = 0
        fun feed(q: ScanQuad?, frames: Int) = repeat(frames) {
            if (t.update(q?.let { ScanDetection(it, 0.9f) }, time, auto = true).fire) fired++
            time += 66
        }
        feed(page, 20)
        feed(null, 10) // sheet taken away
        feed(page, 20) // next sheet in the same place
        assertEquals(2, fired)
    }

    @Test
    fun aBriefMissKeepsTheOutlineAndAutoOffNeverFires() {
        val t = ScanTracker()
        t.update(ScanDetection(page, 0.9f), 0, auto = false)
        assertNotNull(t.update(null, 66, auto = false).quad)
        var time = 132L
        repeat(60) {
            assertFalse(t.update(ScanDetection(page, 0.9f), time, auto = false).fire)
            time += 66
        }
    }

    @Test
    fun aManualShotDoesNotFireAgainOnTheSameSheetAndResetForgetsIt() {
        val t = ScanTracker(holdMs = 600)
        var time = 0L
        t.update(ScanDetection(page, 0.9f), time, auto = true)
        t.captured()
        repeat(30) {
            time += 66
            assertFalse(t.update(ScanDetection(page, 0.9f), time, auto = true).fire, "taken by hand already")
        }
        t.reset()
        assertNull(t.update(null, time, auto = true).quad)
        var fired = 0
        repeat(20) {
            time += 66
            if (t.update(ScanDetection(page, 0.9f), time, auto = true).fire) fired++
        }
        assertTrue(fired == 1, "after a reset the sheet may be taken again")
    }
}

package com.cairnlabs.core.format

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The real clocks behind the lockout (spec §8, N-6). Changing the clock in
 * Settings cannot be done from a test; these check what the phone reports.
 */
class AndroidLockoutClockTest {

    private val clock = AndroidLockoutClock(InstrumentationRegistry.getInstrumentation().targetContext.contentResolver)

    @Test
    fun timeSinceBootMovesForward() {
        val a = clock.sinceBootMs()
        SystemClock.sleep(20)
        val b = clock.sinceBootMs()
        assertTrue(a > 0 && b >= a + 20, "$a then $b")
    }

    @Test
    fun theBootCountIsKnownAndStable() {
        // BOOT_COUNT exists from API 24 (minSdk is 26). If a phone ever reports
        // none, Lockout falls back to the time-since-boot check, and this test
        // fails to say so rather than hiding it.
        val first = assertNotNull(clock.bootCount(), "this phone gives no BOOT_COUNT")
        assertEquals(first, clock.bootCount())
    }

    @Test
    fun aLockoutRunsDownOnTheRealClock() {
        val state = Lockout.start(failedAttempts = 5, durationMs = 60_000, clock = clock)
        SystemClock.sleep(50)
        val status = Lockout.status(state, clock)
        assertEquals(null, status.restarted)
        assertTrue(status.remainingMs in 1..59_950, "${status.remainingMs}")
    }
}

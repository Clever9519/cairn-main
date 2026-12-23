package com.cairnlabs.core.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Spec §8, finding N-6: a lockout is measured from boot. There is no
 * wall-clock input at all, so moving the clock in Settings cannot touch it;
 * these tests cover what can: time passing, a reboot, and a phone that will
 * not give its boot count.
 */
class LockoutTest {

    private class FakeClock(var sinceBoot: Long, var boot: Long?) : LockoutClock {
        override fun sinceBootMs() = sinceBoot
        override fun bootCount() = boot
    }

    @Test
    fun startRecordsTheBootAndTheTimeSinceBoot() {
        val clock = FakeClock(sinceBoot = 5_000, boot = 12)
        assertEquals(AttemptsState.Known(6, bootCount = 12, lockoutStartedAt = 5_000, lockoutMs = 30_000), Lockout.start(6, 30_000, clock))
        clock.boot = null
        assertEquals(0, Lockout.start(6, 30_000, clock).bootCount, "unknown boot count is stored as 0")
    }

    @Test
    fun aLockoutRunsDownAndEnds() {
        val clock = FakeClock(sinceBoot = 1_000, boot = 3)
        val state = Lockout.start(5, 60_000, clock)
        assertEquals(LockoutStatus(60_000, null), Lockout.status(state, clock))
        clock.sinceBoot += 45_000
        assertEquals(LockoutStatus(15_000, null), Lockout.status(state, clock))
        clock.sinceBoot += 15_000
        assertEquals(LockoutStatus(0, null), Lockout.status(state, clock))
        clock.sinceBoot += 1_000_000
        assertEquals(LockoutStatus(0, null), Lockout.status(state, clock))
    }

    @Test
    fun aRebootRestartsTheDelayInFullAndNeverShortensIt() {
        val clock = FakeClock(sinceBoot = 600_000, boot = 3)
        val state = Lockout.start(5, 60_000, clock)
        clock.sinceBoot = 650_000 // 10 s left
        clock.boot = 4            // reboot, then wait long enough that time since boot passed the start again
        clock.sinceBoot = 700_000
        val status = Lockout.status(state, clock)
        assertEquals(60_000, status.remainingMs, "the full delay again, not 10 s and not 0")
        assertEquals(state.copy(bootCount = 4, lockoutStartedAt = 700_000), status.restarted)
        // Once the restarted state is written, it runs down normally.
        clock.sinceBoot += 20_000
        assertEquals(LockoutStatus(40_000, null), Lockout.status(status.restarted!!, clock))
    }

    @Test
    fun timeSinceBootGoingBackwardsIsAReboot() {
        val clock = FakeClock(sinceBoot = 900_000, boot = null)
        val state = Lockout.start(5, 60_000, clock)
        clock.sinceBoot = 2_000 // rebooted; the phone gives no boot count
        val status = Lockout.status(state, clock)
        assertEquals(60_000, status.remainingMs)
        assertEquals(2_000, status.restarted!!.lockoutStartedAt)
    }

    @Test
    fun withNoBootCountTimeSinceBootStillCounts() {
        val clock = FakeClock(sinceBoot = 1_000, boot = null)
        val state = Lockout.start(5, 60_000, clock)
        clock.sinceBoot += 30_000
        assertEquals(LockoutStatus(30_000, null), Lockout.status(state, clock))
        // A boot count that becomes known later is not a reboot by itself.
        clock.boot = 9
        assertEquals(LockoutStatus(30_000, null), Lockout.status(state, clock))
    }

    @Test
    fun noLockoutNeedsNothingEvenAfterAReboot() {
        val clock = FakeClock(sinceBoot = 1_000, boot = 3)
        val state = AttemptsState.Known(failedAttempts = 2, bootCount = 3)
        clock.boot = 4
        clock.sinceBoot = 10
        val status = Lockout.status(state, clock)
        assertEquals(0, status.remainingMs)
        assertNull(status.restarted)
    }
}

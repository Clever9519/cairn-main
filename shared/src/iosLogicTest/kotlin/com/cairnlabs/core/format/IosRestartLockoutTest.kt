package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.AttemptsV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.AttemptCounter
import com.cairnlabs.core.unlock.LockoutPolicy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The wait after wrong guesses on iPhone (VAULT_FORMAT §25.4; SECURITY_REVIEW "P33.4 gate" R7). `IosLockoutClock`
 * (`iosMain`) answers no restart marker, ever; [IphoneClock] is the same clock with a hand-moved time, since `iosMain`
 * does not run on the PC. A restart is a clock that starts again near 0.
 */
class IosRestartLockoutTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** `IosLockoutClock`: time since the restart, and `bootCount` always null. */
    private class IphoneClock(var sinceBoot: Long) : LockoutClock {
        override fun sinceBootMs() = sinceBoot
        override fun bootCount(): Long? = null
    }

    private val minute = 60_000L
    private val hour = 60 * minute

    @Test
    fun aWaitIsWrittenWithBootCountZero() {
        val clock = IphoneClock(5 * hour)
        assertEquals(0, Lockout.start(6, 5 * minute, clock).bootCount)
        assertEquals(0, LockoutV2.wrongGuess(6, 5 * minute, clock).bootCount)
    }

    @Test
    fun aClockThatWentBackwardsRestartsTheWaitInFull() {
        val clock = IphoneClock(5 * hour)
        val waiting = LockoutV2.wrongGuess(7, 15 * minute, clock)
        clock.sinceBoot += 14 * minute
        assertEquals(minute, Lockout.status(waiting, clock).remainingMs, "a minute left before the restart")

        clock.sinceBoot = 20_000 // restarted, 20 s ago
        val status = Lockout.status(waiting, clock)
        assertEquals(15 * minute, status.remainingMs, "the whole wait again")
        val restarted = assertNotNull(status.restarted)
        assertEquals(20_000, restarted.lockoutStartedAt)
        assertEquals(0, restarted.bootCount)
        assertEquals(7, restarted.failedAttempts)
    }

    @Test
    fun aLateRestartNeverEndsTheWaitEarly() {
        // A restart the clock does not show: the new clock has already passed the old start time. Whatever the times,
        // the wait cannot end before its whole length has passed since the restart, so never before it would have.
        val starts = listOf(0L, 1_000L, 10 * minute, 3 * hour)
        val waits = listOf(30_000L, 5 * minute, 15 * minute, hour)
        for (start in starts) for (wait in waits) {
            val state = LockoutV2.wrongGuess(8, wait, IphoneClock(start))
            for (sinceRestart in listOf(start, start + 1, start + wait / 2, start + wait - 1, start + wait, start + 2 * wait)) {
                val status = Lockout.status(state, IphoneClock(sinceRestart))
                assertNull(status.restarted, "not seen as a restart")
                // Real time since the wrong guess is at least sinceRestart (the time before the restart only adds).
                assertTrue(
                    sinceRestart + status.remainingMs >= wait,
                    "start $start, wait $wait, $sinceRestart ms after the restart: ends ${status.remainingMs} ms later",
                )
            }
        }
    }

    @Test
    fun theTwoHourlyFallIsNeverFasterAfterARestart() {
        val fall = AttemptsV2.FALL_MS
        // Seen restart: the clock starts the two hours again, with no fall.
        val state = LockoutV2.wrongGuess(9, 0, IphoneClock(10 * hour))
        val seen = LockoutV2.fall(state, IphoneClock(hour))
        assertEquals(9, seen.failedAttempts)
        assertEquals(hour, seen.lockoutStartedAt)
        assertEquals(0, seen.bootCount)

        // Unseen restart: whatever the times, no more steps fall than real time since the wrong guess allows.
        for (start in listOf(0L, minute, hour, 5 * hour)) {
            val s = LockoutV2.wrongGuess(9, 0, IphoneClock(start))
            for (sinceRestart in listOf(start, start + fall - 1, start + fall, start + 3 * fall + 5, start + 20 * fall)) {
                val fallen = LockoutV2.fall(s, IphoneClock(sinceRestart))
                val stepsAllowed = sinceRestart / fall // real time since the guess is at least sinceRestart
                assertTrue(9 - fallen.failedAttempts <= stepsAllowed, "start $start, $sinceRestart after the restart")
            }
        }
    }

    @Test
    fun theCounterRestartsAnInterruptedWaitAndWritesIt() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
        val store = VaultStoreV2(fs)
        val clock = IphoneClock(6 * hour)
        val counter = AttemptCounter(store, clock)
        repeat(LockoutPolicy.FREE_ATTEMPTS + 3) {
            counter.guess<Unit> { throw com.cairnlabs.core.engine.WrongCredentialException(com.cairnlabs.core.engine.WrongCredentialException.Credential.PATTERN) }
            clock.sinceBoot += LockoutPolicy.LONGEST_MS
        }
        val before = assertIs<AttemptsState.Known>(store.readAttempts())
        assertTrue(before.lockoutMs > 0)

        clock.sinceBoot = 1_000 // restarted
        val now = counter.current().state
        assertEquals(before.failedAttempts, now.failedAttempts, "a restart gives no fall")
        assertEquals(1_000, now.lockoutStartedAt)
        assertEquals(before.lockoutMs, counter.remainingMs(now), "the wait starts again in full")
        assertEquals(now, store.readAttempts(), "and is written before waiting")
    }
}

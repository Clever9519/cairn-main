package com.cairnlabs.core.pro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P11.1b, plan §3.2: changing the phone's date does not extend the trial. */
class TrialClockTest {

    private val clock = FakeProClock()
    private val trial = TrialClock(clock)
    private val start = clock.wall

    private val hour = 60 * 60 * 1000L
    private val day = 24 * hour

    private fun started() = trial.start(ProState())

    @Test
    fun theTrialIsSevenDays() = assertEquals(7 * day, ProRules.TRIAL_MS)

    /**
     * 2026-12-09, 3 days to 7: the `pro` file keeps the time used, not an end date, so a trial that ended under the
     * 3-day rule gets the rest of the 7 days back after the update. Accepted (no public release had the 3-day trial).
     */
    @Test
    fun aTrialEndedUnderTheThreeDayRuleGetsTheRestOfSevenDays() {
        val s = started().copy(trialUsedMs = 3 * day)
        assertEquals(4 * day, TrialClock.msLeft(s))
        assertTrue(ProStatus.of(s).hasPro)
    }

    // ---- P28.1: a restored vault's trial counts from its first item -------------------

    @Test
    fun anAnchorTenDaysBackMeansTheTrialIsOver() {
        val s = trial.startAt(ProState(), start - 10 * day)
        assertEquals(start - 10 * day, s.trialStartWall)
        assertEquals(ProRules.TRIAL_MS, s.trialUsedMs)
        assertEquals(0, TrialClock.msLeft(s))
        assertFalse(ProStatus.of(s).hasPro)
        assertTrue(s.proEnded)
    }

    @Test
    fun anAnchorOneDayBackLeavesAboutSixDays() {
        val s = trial.startAt(ProState(), start - day)
        assertEquals(6 * day, TrialClock.msLeft(s))
        assertTrue(ProStatus.of(s).hasPro)
    }

    @Test
    fun aFutureAnchorCountsAsNow() {
        val s = trial.startAt(ProState(), start + 5 * day)
        assertEquals(start, s.trialStartWall)
        assertEquals(0, s.trialUsedMs)
        assertEquals(ProRules.TRIAL_MS, TrialClock.msLeft(s))
    }

    @Test
    fun startAtDoesNothingOnceATrialHasStarted() {
        val s = started()
        assertEquals(s, trial.startAt(s, start - 10 * day))
    }

    @Test
    fun startingTakesTheClocksAndHappensOnce() {
        val s = started()
        assertEquals(ProState(trialStartWall = start, lastWall = start, lastElapsed = 5_000, lastBoot = 7), s)
        clock.restart(off = day)
        assertEquals(s, trial.start(s), "an existing start is never moved")
    }

    @Test
    fun aClockAtZeroStillCountsAsStarted() {
        clock.wall = 0
        assertEquals(1, started().trialStartWall)
    }

    @Test
    fun nothingIsCountedBeforeTheStart() {
        clock.pass(10 * day)
        clock.network = clock.wall
        assertEquals(ProState(), trial.checkpoint(ProState()))
        assertEquals(0, TrialClock.msLeft(ProState()))
    }

    @Test
    fun timeInOneBootIsCountedFromTheElapsedClock() {
        var s = started()
        clock.pass(2 * hour)
        s = trial.checkpoint(s)
        assertEquals(2 * hour, s.trialUsedMs)
        clock.pass(hour)
        s = trial.checkpoint(s)
        assertEquals(3 * hour, s.trialUsedMs)
        assertEquals(clock.wall, s.lastWall)
    }

    @Test
    fun movingTheDateBackInOneBootChangesNothing() {
        var s = started()
        clock.pass(day)
        clock.wall -= 30 * day
        s = trial.checkpoint(s)
        assertEquals(day, s.trialUsedMs)
        assertEquals(start, s.lastWall, "the high-water mark never goes back")
    }

    @Test
    fun movingTheDateForwardInOneBootChangesNothing() {
        var s = started()
        clock.pass(hour)
        clock.wall += 30 * day
        s = trial.checkpoint(s)
        assertEquals(hour, s.trialUsedMs)
        assertEquals(clock.wall, s.lastWall)
    }

    @Test
    fun aRestartCountsTheWallClockForward() {
        var s = started()
        clock.restart(off = day - 60_000)
        s = trial.checkpoint(s)
        assertEquals(day, s.trialUsedMs)
        assertEquals(clock.boot, s.lastBoot)
        assertEquals(clock.elapsed, s.lastElapsed)
        clock.pass(hour)
        assertEquals(day + hour, trial.checkpoint(s).trialUsedMs)
    }

    @Test
    fun aRestartWithTheDateMovedBackNeverGivesTimeBack() {
        var s = started()
        clock.pass(day)
        s = trial.checkpoint(s)
        clock.restart(off = hour)
        clock.wall -= 30 * day
        s = trial.checkpoint(s)
        assertEquals(day + 60_000, s.trialUsedMs, "only this boot's minute is added")
        assertEquals(start + day, s.lastWall)
    }

    /** P11.1c: a date held back and no network time must not stretch the trial across restarts. */
    @Test
    fun aRestartCountsAtLeastTheTimeSinceBootWithTheDateHeldBack() {
        var s = started()
        repeat((ProRules.TRIAL_MS / day).toInt()) { n ->
            clock.restart(off = hour, sinceBoot = day) // a day of use before the app is first opened
            clock.wall = start - day
            s = trial.checkpoint(s)
            assertEquals((n + 1) * day, s.trialUsedMs)
        }
        assertEquals(ProStatus.Free, ProStatus.of(s))
    }

    @Test
    fun theTimeSinceBootIsNotAddedToTheWallClocksCount() {
        var s = started()
        clock.restart(off = day, sinceBoot = hour)
        s = trial.checkpoint(s)
        assertEquals(day + hour, s.trialUsedMs, "the larger of the two, never their sum")
    }

    @Test
    fun anElapsedClockThatWentBackIsARestartEvenWithNoBootCount() {
        clock.boot = 0
        clock.elapsed = 10 * hour
        var s = started()
        clock.elapsed = 2 * hour
        clock.wall -= day
        s = trial.checkpoint(s)
        assertEquals(2 * hour, s.trialUsedMs)
    }

    @Test
    fun aBootCountFirstReadLaterIsNotTakenForARestart() {
        clock.boot = 0
        clock.elapsed = 5 * day // up for days when the trial starts
        var s = started()
        clock.boot = 7
        clock.pass(hour)
        s = trial.checkpoint(s)
        assertEquals(hour, s.trialUsedMs)
    }

    @Test
    fun anUnknownBootCountUsesTheWallClock() {
        clock.boot = 0
        var s = started()
        clock.pass(hour)
        clock.elapsed += 5 * day // not to be believed without a boot count
        s = trial.checkpoint(s)
        assertEquals(hour, s.trialUsedMs)
    }

    @Test
    fun networkTimeAheadRaisesTheCount() {
        var s = started()
        clock.network = start + 2 * day
        s = trial.checkpoint(s)
        assertEquals(2 * day, s.trialUsedMs)
    }

    @Test
    fun networkTimeBehindIsIgnored() {
        var s = started()
        clock.pass(day)
        clock.network = start + hour
        s = trial.checkpoint(s)
        assertEquals(day, s.trialUsedMs)
        clock.network = start - 100 * day
        assertEquals(day, trial.checkpoint(s).trialUsedMs)
    }

    @Test
    fun missingOrThrowingNetworkTimeFallsBack() {
        var s = started()
        clock.pass(hour)
        clock.network = null
        s = trial.checkpoint(s)
        assertEquals(hour, s.trialUsedMs)
        clock.networkThrows = true
        clock.restart(off = hour, sinceBoot = 0)
        s = trial.checkpoint(s)
        assertEquals(2 * hour, s.trialUsedMs)
    }

    @Test
    fun oneMsShortIsOnAndExactlyTheLengthIsOff() {
        val s = started()
        clock.pass(ProRules.TRIAL_MS - 1)
        val almost = trial.checkpoint(s)
        assertEquals(1, TrialClock.msLeft(almost))
        assertEquals(ProStatus.Trial(1), ProStatus.of(almost))
        clock.pass(1)
        val over = trial.checkpoint(almost)
        assertEquals(0, TrialClock.msLeft(over))
        assertEquals(ProStatus.Free, ProStatus.of(over))
    }

    @Test
    fun aHugeJumpDoesNotOverflow() {
        var s = started().copy(trialUsedMs = Long.MAX_VALUE - 5)
        clock.restart(off = 0)
        clock.wall = Long.MAX_VALUE
        s = trial.checkpoint(s)
        assertEquals(Long.MAX_VALUE, s.trialUsedMs)
        assertEquals(0, TrialClock.msLeft(s))
    }
}

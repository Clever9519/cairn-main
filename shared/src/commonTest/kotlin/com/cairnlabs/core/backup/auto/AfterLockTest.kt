package com.cairnlabs.core.backup.auto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P35.26: how the Drive run after a lock starts and waits, and that a cancelled one is not brought back. */
class AfterLockTest {

    @Test
    fun fromAndroid12TheServiceStartsBeforeTheWait() {
        for (sdk in 31..37) assertTrue(AfterLockStart.of(1_000, 1_200, sdk).foregroundFirst, "$sdk")
        for (sdk in 26..30) assertFalse(AfterLockStart.of(1_000, 1_200, sdk).foregroundFirst, "$sdk")
    }

    @Test
    fun theWaitIsWhatIsLeftOfTenSecondsAfterTheLock() {
        fun wait(lockedAt: Long, now: Long) = AfterLockStart.of(lockedAt, now, 35).waitMs
        assertEquals(10_000, wait(50_000, 50_000))
        assertEquals(9_700, wait(50_000, 50_300))
        assertEquals(0, wait(50_000, 60_000))
        assertEquals(0, wait(50_000, 900_000), "Wi-Fi came back much later")
        assertEquals(10_000, wait(50_000, 1_000), "the clock was set back")
        assertEquals(0, wait(0, 1_000), "not queued by a lock")
    }

    @Test
    fun theWaitEndsEarlyWhenItIsOver() {
        var slept = 0L
        assertTrue(waitUnless(950, { slept += it }) { false })
        assertEquals(950, slept)
        slept = 0
        assertFalse(waitUnless(10_000, { slept += it }) { slept >= 1_000 }, "opened again, or stopped")
        assertTrue(slept in 1_000L..1_200L, "$slept")
        slept = 0
        assertFalse(waitUnless(0, { slept += it }) { true })
        assertTrue(waitUnless(0, { slept += it }) { false })
        assertEquals(0, slept)
    }

    @Test
    fun theRunWaitsForTheSyncThatIsStillSending() {
        var slept = 0L
        waitWhile({ slept < 1_000 }, { slept += it }) { false }
        assertEquals(1_000, slept)
        waitWhile({ true }, { slept += it }) { slept >= 2_000 }
        assertEquals(2_000, slept, "stopped, or opened again")
        waitWhile({ false }, { slept += it }) { false }
        assertEquals(2_000, slept)
    }

    @Test
    fun aLongRunOfChangesIsSealedOnTheWay() {
        assertEquals(3_000, sealDelay(firstAt = 1_000, now = 1_000))
        assertEquals(0, sealDelay(firstAt = 1_000, now = 1_000, asked = 0))
        // A change every second: always put off by 3 s, but done 15 s after the first.
        var now = 1_000L
        var due: Long
        do { due = now + sealDelay(1_000, now); now += 1_000 } while (due > now)
        assertEquals(16_000, due)
        assertEquals(0, sealDelay(firstAt = 1_000, now = 60_000))
    }

    @Test
    fun aRunThatLooksAgainBringsBackNoCancelledJob() {
        val turn = JobTurn()
        val seen = turn.now()
        assertEquals("queued", turn.ifSame(seen) { "queued" })
        turn.change { }
        assertNull(turn.ifSame(seen) { "queued" })
        assertEquals("queued", turn.ifSame(turn.now()) { "queued" })
    }

    @Test
    fun nothingIsKeptForADriveThatIsOff() {
        val states = AutoBackupStateStore(com.cairnlabs.core.io.MemoryFileSystem())
        assertFalse(states.driveIsOn())
        states.update { it.copy(drive = DriveDestinationState("a@b.c")) }
        assertTrue(states.driveIsOn())
        assertFalse(keepForDrive(states, null))
        assertTrue(keepForDrive(states) { true })
        assertFalse(keepForDrive(states) { throw IllegalStateException() })
        states.update { it.copy(drive = DriveDestinationState("a@b.c", deleting = true)) }
        assertFalse(keepForDrive(states) { true })
        states.update { it.copy(drive = DriveDestinationState("")) }
        assertFalse(states.driveIsOn())
    }
}

package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Build 22 (P33.14b): when Google Drive is brought up to date on iPhone without being asked. */
class IosDriveRunRulesTest {
    private val day = 86_400_000L
    private val now = 1_000L * day

    private fun state(interval: BackupInterval = BackupInterval.DAILY, success: Long = now - day / 2, problem: Problem? = null, deleting: Boolean = false) =
        AutoBackupState(interval, drive = DriveDestinationState("a@example.com", lastSuccessAt = success, lastProblem = problem, deleting = deleting))

    @Test
    fun withoutDriveNothingRuns() {
        assertFalse(driveRunDue(AutoBackupState(), outboxUnsent = true, now))
        assertNull(nextDriveRunAt(AutoBackupState(), outboxUnsent = true, now))
    }

    @Test
    fun theIntervalDecides() {
        assertFalse(driveRunDue(state(), outboxUnsent = false, now))
        assertEquals(now - day / 2 + day, nextDriveRunAt(state(), outboxUnsent = false, now))
        assertTrue(driveRunDue(state(success = now - 2 * day), outboxUnsent = false, now))
        assertTrue(driveRunDue(state(success = 0), outboxUnsent = false, now), "never copied yet")
        assertTrue(driveRunDue(state(success = now + day), outboxUnsent = false, now), "a clock set back")
        assertTrue(driveRunDue(state(BackupInterval.AFTER_CHANGES), outboxUnsent = false, now), "after every lock and unlock")
    }

    @Test
    fun whatWaitsGoesAtOnceEvenWithNever() {
        assertTrue(driveRunDue(state(), outboxUnsent = true, now), "the open vault's changes")
        assertTrue(driveRunDue(state(BackupInterval.NEVER, deleting = true), outboxUnsent = false, now), "a copy being deleted")
        assertFalse(driveRunDue(state(BackupInterval.NEVER), outboxUnsent = false, now))
        assertNull(nextDriveRunAt(state(BackupInterval.NEVER), outboxUnsent = false, now))
        assertEquals(now + 15 * 60_000L, nextDriveRunAt(state(), outboxUnsent = true, now))
        assertEquals(now + 60 * 60_000L, nextDriveRunAt(state(success = 0, problem = Problem.UNREACHABLE), outboxUnsent = false, now))
    }
}

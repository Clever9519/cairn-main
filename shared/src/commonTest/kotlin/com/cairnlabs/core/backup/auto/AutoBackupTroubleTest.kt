package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.9b: the card that watches every automatic backup (plan decision 8). */
class AutoBackupTroubleTest {

    private val day = 86_400_000L
    private val now = 1_763_500_000_000L
    private val folder = FolderDestinationState("content://tree/one", "One")
    private val drive = DriveDestinationState("a@example.com")

    @Test
    fun noTroubleUnder3Days() {
        assertNull(autoBackupTrouble(AutoBackupState(), now), "nothing set up")
        assertNull(autoBackupTrouble(AutoBackupState(folder = folder, drive = drive), now), "no problem")
        val young = AutoBackupState(folder = folder.copy(lastProblem = Problem.UNREACHABLE, problemSince = now - 3 * day + 1))
        assertNull(autoBackupTrouble(young, now), "one ms short of 3 days")
        // A problem with no time (written before P10.9) is not counted until the next run gives it one.
        assertNull(autoBackupTrouble(AutoBackupState(folder = folder.copy(lastProblem = Problem.FULL)), now))
        // A time with no problem (which a run never writes) is not trouble.
        assertNull(autoBackupTrouble(AutoBackupState(folder = folder.copy(problemSince = now - 9 * day)), now))
    }

    @Test
    fun troubleAt3Days() {
        val f = AutoBackupState(folder = folder.copy(lastProblem = Problem.UNREACHABLE, problemSince = now - 3 * day))
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.UNREACHABLE), autoBackupTrouble(f, now))
        val d = AutoBackupState(drive = drive.copy(lastProblem = Problem.SIGNED_OUT, problemSince = now - 10 * day))
        assertEquals(BackupTrouble(DestinationKind.DRIVE, Problem.SIGNED_OUT), autoBackupTrouble(d, now))
    }

    @Test
    fun theOldestProblemWins() {
        val both = AutoBackupState(
            folder = folder.copy(lastProblem = Problem.FULL, problemSince = now - 4 * day),
            drive = drive.copy(lastProblem = Problem.FAILED, problemSince = now - 5 * day),
        )
        assertEquals(BackupTrouble(DestinationKind.DRIVE, Problem.FAILED), autoBackupTrouble(both, now))
        val folderOlder = both.copy(folder = both.folder?.copy(problemSince = now - 6 * day))
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), autoBackupTrouble(folderOlder, now))
        // Only the folder is 3 days old: the folder, though Drive also has a problem.
        val driveYoung = both.copy(drive = both.drive?.copy(problemSince = now - day))
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), autoBackupTrouble(driveYoung, now))
    }

    @Test
    fun nothingAtIntervalNever() {
        val f = AutoBackupState(BackupInterval.NEVER, folder.copy(lastProblem = Problem.FULL, problemSince = now - 9 * day))
        assertNull(autoBackupTrouble(f, now), "nothing runs by itself, so nothing keeps trying")
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), autoBackupTrouble(f.copy(interval = BackupInterval.WEEKLY), now))
    }

    @Test
    fun aDeletingDriveCopyIsNotTrouble() {
        val deleting = AutoBackupState(
            drive = drive.copy(lastProblem = Problem.UNREACHABLE, problemSince = now - 9 * day, deleting = true, deletingSetHex = "ab"),
        )
        assertNull(autoBackupTrouble(deleting, now))
        val withFolder = deleting.copy(folder = folder.copy(lastProblem = Problem.FULL, problemSince = now - 3 * day))
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), autoBackupTrouble(withFolder, now))
    }

    /** Review Focus 6: the host's answer for an area that does not own the set is null. */
    @Test
    fun aDecoyNeverSeesIt() {
        val trouble = AutoBackupState(folder = folder.copy(lastProblem = Problem.FULL, problemSince = now - 9 * day))
        var read = 0
        val state = { read++; trouble }
        for (standing in listOf(null, SetStatus.NONE, SetStatus.ELSEWHERE)) {
            assertNull(autoBackupTroubleFor(standing, state, now), "standing $standing")
        }
        assertEquals(0, read, "a non-owner's answer does not even read the state")
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), autoBackupTroubleFor(SetStatus.OWNED, state, now))
        assertEquals(1, read)
    }

    @Test
    fun cardCopy() {
        fun card(kind: DestinationKind, p: Problem) = BackupTrouble(kind, p).let { it.title to it.detail }
        val keeps = "It hasn't finished for 3 days. It keeps trying."
        assertEquals("Google Drive backup stopped" to "Sign in to Google again to keep backing up.", card(DestinationKind.DRIVE, Problem.SIGNED_OUT))
        assertEquals("Google Drive backup stopped" to "Your Google Drive is full.", card(DestinationKind.DRIVE, Problem.FULL))
        assertEquals("Google Drive backup isn't finishing" to keeps, card(DestinationKind.DRIVE, Problem.UNREACHABLE))
        assertEquals("Google Drive backup isn't finishing" to keeps, card(DestinationKind.DRIVE, Problem.FAILED))
        assertEquals("Folder backup stopped" to "The backup folder can't be reached. Choose it again.", card(DestinationKind.FOLDER, Problem.UNREACHABLE))
        assertEquals("Folder backup stopped" to "The backup folder is full.", card(DestinationKind.FOLDER, Problem.FULL))
        assertEquals("Folder backup isn't finishing" to keeps, card(DestinationKind.FOLDER, Problem.SIGNED_OUT))
        assertEquals("Folder backup isn't finishing" to keeps, card(DestinationKind.FOLDER, Problem.FAILED))
        // The disguise: no card says "vault".
        for (kind in DestinationKind.entries) for (p in Problem.entries) {
            val (title, detail) = card(kind, p)
            assertFalse("vault" in (title + detail).lowercase(), "$kind $p")
            assertTrue(title.isNotEmpty() && detail.isNotEmpty())
        }
    }
}

package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveStanding
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.NowJob
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.backUpNowLine
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.engine.v2.DriveCount
import com.cairnlabs.core.engine.v2.PhotosForDrive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.8: what the one Backup page's ring says in every state, and which parts the page has. */
class BackupPageTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val done = now - 2 * hour

    private val folder = FolderDestinationState("content://tree/A", "Backups", headGenerationThere = 3, itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
    private val drive = DriveDestinationState("someone@example.com", itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)

    private fun view(folder: FolderDestinationState? = null, drive: DriveDestinationState? = null, words: Boolean = true, interval: BackupInterval = BackupInterval.AFTER_CHANGES) =
        BackupPageView(known = true, state = AutoBackupState(interval, folder, drive), now = now, wordsSaved = words)

    private fun ring(view: BackupPageView) = backupRing(view)

    @Test
    fun offSaysOffAndTheWordsComeFirst() {
        assertEquals(RingKind.OFF, ring(view()).kind)
        assertEquals("Backup is off", ring(view()).title)
        val noWords = ring(view(words = false))
        assertEquals("Backup is off", noWords.title)
        assertEquals("Save your 12 recovery words first. Without them, a backup cannot be opened.", noWords.line)
        // On and finished, but nobody could open it.
        assertEquals(RingKind.NO_WORDS, ring(view(folder, drive, words = false)).kind)
        assertEquals("Save your recovery words", ring(view(folder, words = false)).title)
        assertEquals(RingKind.UNKNOWN, ring(view(folder, drive).copy(known = false)).kind)
    }

    @Test
    fun aFinishedBackupWithNothingNewIsAWholeRing() {
        for (v in listOf(view(folder), view(drive = drive), view(folder, drive), view(drive = drive, interval = BackupInterval.NEVER))) {
            assertEquals(BackupRing(RingKind.SAFE, "Backed up", "Last backup today · 12 items", 1f), ring(v))
        }
        // Two places: the older one's time.
        val older = folder.copy(lastSuccessAt = now - 50 * hour, lastAttemptAt = now - 50 * hour)
        assertEquals("Last backup 2 days ago · 12 items", ring(view(older, drive)).line)
        assertEquals("Backed up just now · 12 items", ring(view(folder.copy(lastSuccessAt = now, lastAttemptAt = now))).line)
    }

    @Test
    fun beforeTheFirstOneItSaysNoBackupYet() {
        val first = ring(view(drive = DriveDestinationState("a@b.c")))
        assertEquals(RingKind.NEVER to "No backup yet", first.kind to first.title)
        // One place done and the other never: not safe.
        assertEquals(RingKind.NEVER, ring(view(folder.copy(lastSuccessAt = 0, lastAttemptAt = 0), drive)).kind)
        assertTrue("Tap Back up now" in ring(view(folder.copy(lastSuccessAt = 0, lastAttemptAt = 0), interval = BackupInterval.NEVER)).line)
        assertTrue(beforeFirstBackup(view(drive = DriveDestinationState("a@b.c"))))
        assertFalse(beforeFirstBackup(view()) || beforeFirstBackup(view(folder)))
    }

    /** P36.18: what was seen on the S25: hours of uploading, and "No backup yet" until the very last photo. */
    @Test
    fun aHalfDoneBackupSaysHowFarItIs() {
        val first = view(drive = drive.copy(lastSuccessAt = 0, itemsThere = 312))
        val some = DriveStanding(DriveCount(312, 1240))
        assertEquals(
            BackupRing(RingKind.BEHIND, "First backup isn't finished", "312 of 1,240 items on Drive. 928 to go.", 312f / 1240),
            ring(first.copy(driveStanding = some)),
        )
        assertEquals("No backup yet", ring(first.copy(driveStanding = DriveStanding(DriveCount(0, 1240)))).title)
        assertEquals(
            BackupRing(RingKind.BEHIND, "Not everything is backed up yet", "312 of 1,240 items on Drive. 928 to go.", 312f / 1240),
            ring(view(drive = drive).copy(driveStanding = some)),
        )
        for (problem in listOf(Problem.UNREACHABLE, Problem.FAILED)) {
            val failed = view(drive = drive.copy(lastSuccessAt = 0, itemsThere = 312, lastProblem = problem))
            assertEquals("First backup isn't finished", ring(failed.copy(driveStanding = some)).title, "the reason is under the Drive row")
            assertEquals(RingKind.PROBLEM, ring(failed).kind)
        }
        assertEquals(RingKind.PROBLEM, ring(view(drive = drive.copy(lastProblem = Problem.FULL)).copy(driveStanding = some)).kind, "for the owner to put right")
        assertEquals(BackupRing(RingKind.RUNNING, "Backing up", "312 of 1,240 items on Drive", 312f / 1240), ring(first.copy(driveCopying = 312 to 1240, driveStanding = some)))
        val making = some.copy(ready = PhotosForDrive(1200, 1155, phoneFull = false))
        assertEquals(BackupRing(RingKind.RUNNING, "Backing up", "Getting photos ready: 45 of 1,200", 312f / 1240), ring(first.copy(driveStanding = making)))
        // The Vault card says the same.
        val header = VaultHeader(items = 1240, lastBackup = "Never backed up", autoBackup = "Google Drive", wordsSaved = true, driveLeft = 928)
        val card = vaultStatus(header, ring(first.copy(driveStanding = some)))
        assertEquals("First backup isn't finished" to "312 of 1,240 items on Drive. 928 to go.", card.headline to card.sub)
        assertFalse(card.sealed)
    }

    @Test
    fun aRunShowsItsProgressAndNeverAWholeRing() {
        val half = ring(view(drive = drive).copy(driveCopying = 6 to 12))
        assertEquals(BackupRing(RingKind.RUNNING, "Backing up", "6 of 12 items on Drive", 0.5f), half)
        assertEquals("Copying 1 of 1 item", ring(view(folder).copy(folderCopying = 1 to 1)).line)
        for (p in listOf(1 to 1, 5 to 5, 7 to 5)) assertTrue(ring(view(folder).copy(folderCopying = p)).part < 1f, "$p")
        assertEquals(0f, ring(view(folder).copy(folderCopying = 0 to 0)).part)
        val starting = ring(view(folder, drive).copy(folderRequested = "Starting…"))
        assertEquals(RingKind.RUNNING to "Starting…", starting.kind to starting.line)
    }

    @Test
    fun everyLineOfBackUpNowIsWaitingOrRunning() {
        for (kind in DestinationKind.entries) for (job in NowJob.entries) for (bits in 0 until 16) {
            val phone = PhoneConditions(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0)
            val line = backUpNowLine(kind, job, phone, bits and 8 != 0)
            val v = if (kind == DestinationKind.DRIVE) view(drive = drive).copy(driveRequested = line) else view(folder).copy(folderRequested = line)
            val waits = line in setOf("Waiting for a connection", "Waiting for Wi-Fi", "Waiting: the battery is low. Plug in the phone or open Cairn.")
            assertEquals(if (waits) RingKind.WAITING else RingKind.RUNNING, ring(v).kind, line)
            assertEquals(line, ring(v).line)
        }
    }

    @Test
    fun everyProblemOutranksWhatTheOtherPlaceDoes() {
        for (problem in Problem.entries) {
            val badDrive = drive.copy(lastProblem = problem, lastAttemptAt = now)
            val badFolder = folder.copy(lastProblem = problem, lastAttemptAt = now)
            for (v in listOf(view(drive = badDrive), view(badFolder), view(folder, badDrive), view(badFolder, drive), view(badFolder, drive).copy(driveCopying = 1 to 9))) {
                assertEquals(RingKind.PROBLEM, ring(v).kind, "$problem")
                assertEquals(0f, ring(v).part)
            }
        }
        assertEquals("Sign in to Google again", ring(view(folder, drive.copy(lastProblem = Problem.SIGNED_OUT))).title)
        assertEquals("Your Google Drive is full", ring(view(drive = drive.copy(lastProblem = Problem.FULL))).title)
        assertEquals("The backup folder can't be reached", ring(view(folder.copy(lastProblem = Problem.UNREACHABLE))).title)
        // The run that puts it right shows its own progress, as its row does.
        assertEquals(RingKind.RUNNING, ring(view(drive = drive.copy(lastProblem = Problem.FAILED)).copy(driveCopying = 1 to 2)).kind)
    }

    @Test
    fun whateverIsNotThereYetIsSaid() {
        val behind = listOf(
            "a newer item" to view(folder).copy(changes = BackupChanges(at = done + 1)),
            "any change the sealed copy lacks" to view(folder).copy(changes = BackupChanges(unsealed = true)),
            "a sealed head the folder has not taken (changed, then locked)" to view(folder).copy(sealed = 4),
            "the same with a Drive set that does not sync yet" to view(drive = drive).copy(sealed = 2),
            "the folder, when only Drive has the change" to view(folder, drive).copy(changes = BackupChanges(syncs = true), sealed = 4),
            "a folder beside a syncing Drive, changed since the seal" to view(folder, drive).copy(changes = BackupChanges(unsealed = true, syncs = true)),
            "a run that ended without finishing" to view(folder.copy(lastAttemptAt = done + 1)),
            "a Drive run that ended without finishing" to view(drive = drive.copy(lastAttemptAt = done + 1)),
            "a clock set back" to view(folder.copy(lastSuccessAt = now + hour, lastAttemptAt = now + hour)),
            "only one of two is behind" to view(folder.copy(lastAttemptAt = now), drive),
        )
        for ((why, v) in behind) assertEquals(RingKind.BEHIND to "Not everything is backed up yet", ring(v).let { it.kind to it.title }, why)
        assertEquals("Last backup today · 12 items", ring(behind.first().second).line)
        // A vault that syncs: the background run after each sync has nothing it may do, and says so by an attempt alone.
        // Its sealed copy and its generations are not what Drive holds: the sync's own changes are.
        val synced = view(drive = drive.copy(lastAttemptAt = done + 1)).copy(changes = BackupChanges(at = done, unsealed = true, syncs = true), sealed = 9)
        assertEquals(RingKind.SAFE, ring(synced).kind)
        assertEquals(RingKind.BEHIND, ring(synced.copy(changes = BackupChanges(at = done + 1, syncs = true))).kind)
        assertEquals(RingKind.SAFE, ring(view(folder).copy(sealed = 3)).kind, "the folder holds the sealed head")
        assertEquals(RingKind.SAFE, ring(view(drive = drive).copy(sealed = 1)).kind, "a first backup is the first head")
    }

    @Test
    fun anOlderCairnOnAnotherPhoneHoldsItUp() {
        val v = view(drive = drive).copy(sync = DriveSyncView(emptyList(), 0, oldAppSeen = true, revoked = false))
        assertEquals(RingKind.WAITING, ring(v).kind)
        // Another phone took over: Drive is off here.
        assertEquals(RingKind.OFF, ring(view().copy(sync = DriveSyncView(emptyList(), 0, oldAppSeen = false, revoked = true))).kind)
    }

    @Test
    fun aCopyBeingDeletedIsNoBackup() {
        val going = drive.copy(deleting = true)
        assertEquals("Deleting the backup from Google Drive…", ring(view(drive = going)).line)
        assertEquals(RingKind.DELETING, ring(view(drive = going)).kind)
        assertEquals(RingKind.SAFE, ring(view(folder, going)).kind, "the folder still has one")
        assertEquals(RingKind.NEVER, ring(view(folder.copy(lastSuccessAt = 0, lastAttemptAt = 0), going)).kind)
    }

    /** The one rule that matters, over every mix of states: a whole ring only for a backup that is really there. */
    @Test
    fun theRingIsWholeOnlyWhenEveryPlaceIsSafe() {
        val successes = listOf(0L, done, now + hour)
        val attempts = listOf(done, done + 1)
        val problems = listOf(null) + Problem.entries
        val folders = listOf(null) + successes.flatMap { s -> attempts.flatMap { a -> problems.map { p -> folder.copy(lastSuccessAt = s, lastAttemptAt = a, lastProblem = p) } } }
        val drives = listOf(null) + successes.flatMap { s ->
            attempts.flatMap { a -> problems.flatMap { p -> listOf(true, false).map { d -> drive.copy(lastSuccessAt = s, lastAttemptAt = a, lastProblem = p, deleting = d) } } }
        }
        var safe = 0
        for (f in folders) for (d in drives) for (words in listOf(true, false)) for (changed in listOf(0L, done + 1)) for (copying in listOf(null, 9 to 9)) {
            val v = view(f, d, words).copy(driveCopying = copying, changes = BackupChanges(at = changed))
            val r = ring(v)
            assertEquals(r.kind == RingKind.SAFE, r.part == 1f)
            if (r.kind != RingKind.SAFE) {
                assertFalse(r.title == "Backed up")
                continue
            }
            safe++
            assertTrue(words && changed == 0L)
            val live = d?.takeIf { !it.deleting }
            assertTrue(f != null || live != null)
            if (f != null) assertTrue(f.lastProblem == null && f.lastSuccessAt == done && f.lastAttemptAt == done)
            if (live != null) assertTrue(live.lastProblem == null && live.lastSuccessAt == done && live.lastAttemptAt == done && copying == null)
        }
        assertTrue(safe > 0)
    }

    @Test
    fun aWrongClocksItemIsNotNewForEver() {
        assertEquals(5L, newestAdded(listOf(3, 5, now + 1), now))
        assertEquals(0L, newestAdded(emptyList(), now))
    }

    @Test
    fun aNewPageHasTheSwitchesAndTheWayBack() {
        val all = view().copy(reminderRow = true, qualityRow = true, driveListRow = true)
        val always = listOf(BackupPart.DRIVE, BackupPart.FOLDER, BackupPart.WORDS, BackupPart.RESTORE, BackupPart.REMINDER)
        assertEquals(always, backupParts(all), "nothing about timing or Drive while it is off (P26.4)")
        assertEquals(listOf(BackupPart.SAVE_WORDS) + always, backupParts(all.copy(wordsSaved = false)))
    }

    @Test
    fun everyPartShowsWhenTodaysPageShowsIt() {
        val here = DeviceView(ObjectId.of(ByteArray(16) { 1 }), null, revoked = false, merged = 0, isThisPhone = true)
        val everything = view(folder, drive, words = false).copy(
            sync = DriveSyncView(listOf(here), heldDeletes = 3, oldAppSeen = true, revoked = false),
            message = "x", asksNotifications = true, waitingForGoogle = true, oldBackup = "y", batteryLine = true,
            qualityRow = true, driveListRow = true, reminderRow = true, reminderFailed = true,
        )
        assertEquals(BackupPart.entries.toList(), backupParts(everything))
        // While the Drive copy is being deleted its list is not offered; the switch, which gives the delete up, stays.
        val deleting = backupParts(everything.copy(state = AutoBackupState(drive = drive.copy(deleting = true))))
        assertTrue(BackupPart.DRIVE_LIST !in deleting && BackupPart.DRIVE in deleting)
        // Nor is "Back up now", with no other place to back up to.
        assertTrue(BackupPart.BACK_UP_NOW !in deleting)
        val withFolder = backupParts(everything.copy(state = AutoBackupState(folder = folder, drive = drive.copy(deleting = true))))
        assertTrue(BackupPart.BACK_UP_NOW in withFolder)
        val folderOnly = backupParts(everything.copy(state = AutoBackupState(folder = folder), oldBackup = null))
        assertEquals(emptyList(), folderOnly.filter { it in setOf(BackupPart.MOBILE_DATA, BackupPart.PHONES, BackupPart.QUALITY, BackupPart.DRIVE_LIST, BackupPart.OLD_BACKUP) })
        assertTrue(BackupPart.HOW_OFTEN in folderOnly && BackupPart.BACK_UP_NOW in folderOnly)
    }

    @Test
    fun restoringIsExplainedAndNeverStartedHere() {
        assertEquals("Restoring starts on the first page of a fresh Cairn, not here.", RESTORE_ELSEWHERE)
        assertTrue(RESTORE_STEPS.any { "I already have a backup" in it.first })
        assertTrue(RESTORE_STEPS.any { "12 recovery words" in it.first })
        assertTrue(SettingsWords.RESTORE_HERE in SettingsWords.RESTORE_INFO && "deletes everything in the app on this phone for good" in SettingsWords.RESTORE_HERE)
    }
}

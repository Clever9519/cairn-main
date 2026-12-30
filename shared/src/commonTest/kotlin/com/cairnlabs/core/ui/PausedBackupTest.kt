package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AnswerLook
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.sync.DeviceView
import com.cairnlabs.core.sync.HeldCounts
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.ui.RemovedPhoneWords as W
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 4: every place that says that Google Drive backup waits for the owner's answer, in the words Owner approved (HANDOFF_ADDITIONS.md C, D and E, HANDOFF_FINAL.md 3.15). */
class PausedBackupTest {
    private val now = 1_800_000_000_000L
    private val done = now - 7_200_000L
    private val folder = FolderDestinationState("content://tree/A", "Backups", headGenerationThere = 3, itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
    private val drive = DriveDestinationState("someone@example.com", itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
    private val phone = DeviceView(ObjectId.of(ByteArray(16) { 1 }), SyncDevice("My phone", SyncDevice.ANDROID, done, done), false, 0, true)

    private fun view(paused: Paused?, folder: FolderDestinationState? = null, drive: DriveDestinationState? = this.drive, sync: DriveSyncView? = null) =
        BackupPageView(known = true, state = AutoBackupState(BackupInterval.AFTER_CHANGES, folder, drive), now = now, wordsSaved = true, paused = paused, sync = sync)

    private fun header(view: BackupPageView, held: Boolean = false) = VaultHeader(
        items = 12, lastBackup = "Last backup today", autoBackup = "Google Drive", wordsSaved = view.wordsSaved, backedUp = true, ring = backupRing(view), deletesWait = held,
    )

    private val alone = Paused(folder = false)
    private val withFolder = Paused(folder = true)

    @Test
    fun theQuestion() {
        assertEquals("A phone you removed backs up here", W.TITLE)
        assertEquals("You removed Galaxy A52 from your other backup. It uses this Google account.", W.line("Galaxy A52"))
        assertEquals("You removed a phone from your other backup. It uses this Google account.", W.line(null))
        assertEquals("Share this backup with it" to "Both phones show the same photos. A delete on one deletes on both.", W.SHARE to W.SHARE_DETAIL)
        assertEquals(
            "Keep it removed" to "It stops backing up. Nothing on it is deleted. Its photos that aren't on your other phones yet won't show there.",
            W.KEEP to W.KEEP_DETAIL,
        )
    }

    @Test
    fun theRefusedDelete() {
        assertEquals("This backup can't be deleted yet", W.REFUSED)
        assertEquals("A phone you removed backs up here too. Deleting this backup would delete its photos from Google Drive.", W.REFUSED_LINE)
        assertEquals("Answer first" to "Share this backup with it, or keep it removed.", W.ANSWER_FIRST to W.ANSWER_FIRST_DETAIL)
        assertEquals("Turn off without deleting" to "The backup stays on Google Drive.", W.WITHOUT to W.WITHOUT_DETAIL)
    }

    @Test
    fun theBackupPageSaysItUnderTheCatAndInItsCard() {
        val ring = backupRing(view(alone))
        assertEquals(RingKind.PAUSED, ring.kind)
        assertEquals("Backup is paused" to "It needs your answer below.", ring.title to ring.line)
        assertEquals(0f, ring.part, "an empty ring")
        assertEquals("Google Drive backup is paused. Nothing is deleted. New photos stay on this phone and back up after you answer.", W.pageLine(alone))
        assertEquals("Paused until you answer", W.ROW)
        val both = backupRing(view(withFolder, folder))
        assertEquals("Google Drive backup is paused" to "It needs your answer below.", both.title to both.line)
        assertEquals("Google Drive backup is paused. Nothing is deleted. New photos still go to your folder, and to Google Drive after you answer.", W.pageLine(withFolder))
    }

    /** Whatever else holds of either place: only the answer starts it again. */
    @Test
    fun thePauseComesBeforeEveryOtherState() {
        val bad = drive.copy(lastProblem = Problem.SIGNED_OUT, problemSince = done)
        val gone = folder.copy(lastProblem = Problem.UNREACHABLE, problemSince = done)
        for (v in listOf(
            view(alone, drive = bad), view(withFolder, gone), view(alone).copy(driveCopying = 3 to 12), view(alone).copy(driveRequested = "Waiting for Wi-Fi"),
            view(alone, drive = drive.copy(lastSuccessAt = 0, lastAttemptAt = 0)), view(withFolder, folder).copy(folderCopying = 1 to 9),
        )) assertEquals(RingKind.PAUSED, backupRing(v).kind)
    }

    @Test
    fun theCardStandsFirstAndWhatIsNotKnownThenIsLeftOut() {
        val sync = DriveSyncView(listOf(phone), heldDeletes = 2, oldAppSeen = false, revoked = false)
        val usual = view(null, sync = sync)
        assertNull(pauseToShow(usual))
        assertTrue(showsGoogleStorage(usual) && BackupPart.PHONES in backupParts(usual))
        val stopped = view(alone, sync = sync).copy(message = "Something", asksNotifications = true, waitingForGoogle = true)
        assertEquals(alone, pauseToShow(stopped))
        assertFalse(showsGoogleStorage(stopped))
        val parts = backupParts(stopped)
        assertTrue(BackupPart.BACK_UP_NOW in parts, "it stays, and asks too")
        assertTrue(BackupPart.SYNC_NOTICES in parts, "deletes that wait, under the pause")
        assertFalse(BackupPart.PHONES in parts)
        assertFalse(showsGoogleStorage(view(null, folder, drive = null)) || showsGoogleStorage(view(null, drive = drive.copy(deleting = true))), "only with Drive backup on")
    }

    @Test
    fun theLeftMenu() {
        val head = header(view(alone))
        val card = vaultStatus(head, head.ring)
        assertEquals("Backup is paused", card.headline)
        assertEquals("Nothing is deleted. New photos stay on this phone and back up after you answer.", card.sub)
        assertEquals("Answer" to StatusAction.ANSWER, card.button to card.action)
        assertEquals(CatPose.Mood(CatMood.CAREFUL), vaultCardPose(card))
        assertFalse(card.sealed)
        assertEquals("Paused" to Tone.WARN, groupValue(VaultGroup.BACKUP, head, AppSettings(), null, ember = true))
        val both = header(view(withFolder, folder)).let { vaultStatus(it, it.ring) }
        assertEquals("Google Drive backup is paused", both.headline)
        assertEquals("Nothing is deleted. New photos still go to your folder, and to Google Drive after you answer.", both.sub)
    }

    @Test
    fun afterATapOnAnswer() {
        val asking = header(view(Paused(false, AnswerLook.CHECKING))).let { vaultStatus(it, it.ring) }
        assertEquals("Checking…" to false, asking.button to asking.buttonOn)
        assertNull(asking.note)
        val offline = Paused(false, AnswerLook.NO_INTERNET)
        val card = header(view(offline)).let { vaultStatus(it, it.ring) }
        assertEquals("No internet. Connect, then tap Answer again.", card.note)
        assertEquals("Answer" to true, card.button to card.buttonOn)
        assertEquals("Nothing is deleted. New photos stay on this phone and back up after you answer.", card.sub, "the line stays")
        assertEquals("Google Drive isn't answering. Tap Answer again later.", W.look(Paused(true, AnswerLook.NOT_ANSWERING)))
        assertNull(W.look(alone))
    }

    @Test
    fun photosHasOneCardUntilItIsClosedAndNoOtherAboutTheBackup() {
        assertEquals(false to null, pausedOnPhotos(null, closed = false, {}, {}).let { it.paused to it.card })
        assertNotNull(pausedOnPhotos(alone, closed = false, {}, {}).card)
        val closed = pausedOnPhotos(alone, closed = true, {}, {})
        assertNull(closed.card)
        assertTrue(closed.paused, "no other card about the backup takes its place")
        assertNull(pausedOnPhotos(null, closed = true, {}, {}).card)
    }

    @Test
    fun theDot() {
        assertTrue(backupNeedsOwner(backupRing(view(alone))))
        assertFalse(backupNeedsOwner(backupRing(view(null))))
        val held = DriveSyncView(listOf(phone), heldDeletes = 1, oldAppSeen = false, revoked = false)
        assertTrue(deletesWait(held))
        assertFalse(deletesWait(held.copy(heldDeletes = 0)) || deletesWait(null))
        assertEquals("Settings, needs you", settingsButtonLabel(true))
        assertEquals("Encrypted backup, needs you", needsYouLabel(menuTitle(VaultGroup.BACKUP)))
    }

    /** A decoy's model is always off and never paused ([com.cairnlabs.core.backup.auto.AutoBackupModel.paused]): its pages are those of any vault with backup off. */
    @Test
    fun aDecoyShowsNoneOfIt() {
        val decoy = view(null, drive = null)
        assertEquals(RingKind.OFF, backupRing(decoy).kind)
        assertFalse(backupNeedsOwner(backupRing(decoy)))
        val parts = backupParts(decoy)
        assertFalse(pauseToShow(decoy) != null || showsGoogleStorage(decoy) || BackupPart.SYNC_NOTICES in parts)
        val head = header(decoy).copy(autoBackup = null)
        assertEquals("Off" to Tone.NEUTRAL, groupValue(VaultGroup.BACKUP, head, AppSettings(), null, ember = true))
        assertFalse(vaultStatus(head, head.ring).action == StatusAction.ANSWER)
        // Even if it were told: with no Drive backup of its own there is nothing to pause.
        assertEquals(RingKind.OFF, backupRing(view(alone, drive = null)).kind)
        assertNull(pauseToShow(view(alone, drive = null)))
    }

    /** Red only where something is deleted for good. */
    @Test
    fun heldDeletesAreRedOnlyForGood() {
        assertEquals(DialogStyle.FILLED, HeldWords.style(HeldCounts(toRecentlyDeleted = 1)))
        assertEquals(DialogStyle.FILLED, HeldWords.style(HeldCounts(toRecentlyDeleted = 4)))
        assertEquals(DialogStyle.DANGER, HeldWords.style(HeldCounts(toRecentlyDeleted = 3, forGood = 1)))
        assertEquals(DialogStyle.DANGER, HeldWords.style(HeldCounts(forGood = 1)))
        assertEquals(DialogStyle.DANGER, HeldWords.style(HeldCounts(outOfRecentlyDeleted = 12)))
    }
}

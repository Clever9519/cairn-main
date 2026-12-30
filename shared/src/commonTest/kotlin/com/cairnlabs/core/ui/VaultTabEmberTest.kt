package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.8: Ember's Vault tab: its groups and values, and a status card that keeps the Backup page's rule. */
class VaultTabEmberTest {
    private val now = 1_800_000_000_000L
    private val done = now - 7_200_000L
    private val folder = FolderDestinationState("content://tree/A", "Backups", headGenerationThere = 3, itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
    private val drive = DriveDestinationState("someone@example.com", itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)

    private val groups = vaultGroups(backup = true, storage = true, privacy = true, appearance = true)

    private fun view(folder: FolderDestinationState? = null, drive: DriveDestinationState? = null, words: Boolean = true) =
        BackupPageView(known = true, state = AutoBackupState(BackupInterval.AFTER_CHANGES, folder, drive), now = now, wordsSaved = words)

    private fun header(view: BackupPageView) = VaultHeader(
        items = 12,
        lastBackup = "Last backup today",
        autoBackup = if (view.state.anyOn) "Google Drive · Daily" else null,
        wordsSaved = view.wordsSaved,
        backedUp = true,
        ring = backupRing(view),
    )

    private fun card(view: BackupPageView) = header(view).let { vaultStatus(it, it.ring) }

    @Test
    fun protectionThenAppWithHelpLast() {
        assertEquals(
            listOf(
                "Protection" to listOf(VaultGroup.BACKUP, VaultGroup.LOCK, VaultGroup.PRIVACY),
                "App" to listOf(VaultGroup.CAMERA, VaultGroup.SMART, VaultGroup.APPEARANCE, VaultGroup.STORAGE, VaultGroup.ABOUT, VaultGroup.HELP),
            ),
            vaultSections(groups),
        )
        assertEquals("Help and privacy", vaultSections(groups).last().second.last().title)
        assertFalse(VaultGroup.APPEARANCE in vaultGroups(backup = true, storage = true, privacy = true), "not on the old look")
    }

    @Test
    fun rowsShowTheirValueAndDisguiseAndDecoyNone() {
        val off = header(view())
        val on = header(view(folder))
        assertEquals("Off" to Tone.NEUTRAL, groupValue(VaultGroup.BACKUP, off, AppSettings(), null, ember = true))
        assertEquals("On" to Tone.NEUTRAL, groupValue(VaultGroup.BACKUP, on, AppSettings(), null, ember = true))
        assertEquals("Recovery words not saved" to Tone.WARN, groupValue(VaultGroup.BACKUP, header(view(words = false)), AppSettings(), null, ember = true))
        assertEquals("PIN, locks after 2 min" to Tone.NEUTRAL, groupValue(VaultGroup.LOCK, off, AppSettings(), null, UnlockKind.PIN, ember = true))
        for (h in listOf(off, on, header(view(words = false)), null)) for (camera in listOf(true, false, null)) for (kind in listOf(UnlockKind.PIN, UnlockKind.PATTERN, null)) {
            assertNull(groupValue(VaultGroup.PRIVACY, h, AppSettings(), camera, kind, ember = true).first)
        }
    }

    /** Every state the Backup page can be in: the card says "backed up" exactly when the ring does. */
    @Test
    fun theCardNeverSaysSafeWhenTheBackupPageWouldNot() {
        val never = folder.copy(lastSuccessAt = 0, lastAttemptAt = 0)
        val base = listOf(
            view(), view(folder), view(drive = drive), view(folder, drive), view(never), view(never, drive),
            view(drive = drive.copy(deleting = true)), view(folder.copy(lastAttemptAt = now)),
        ) + Problem.entries.map { view(folder.copy(lastProblem = it)) } + Problem.entries.map { view(drive = drive.copy(lastProblem = it)) }
        val all = base.flatMap { v ->
            listOf(
                v, v.copy(wordsSaved = false), v.copy(known = false), v.copy(folderCopying = 1 to 2, driveCopying = 1 to 2),
                v.copy(folderRequested = "Waiting for Wi-Fi", driveRequested = "Starting…"),
                v.copy(changes = BackupChanges(at = now, unsealed = true)), v.copy(sealed = 9),
            )
        }
        for (v in all) {
            val ring = backupRing(v)
            val card = card(v)
            assertEquals(ring.kind == RingKind.SAFE, card.sealed, "$ring")
            assertEquals(card.sealed, card.headline == "Everything is encrypted and backed up", "$ring")
            assertEquals(card.sealed, vaultCardPose(card) == CatPose.Mood(CatMood.ON_GUARD), "$ring")
        }
        assertTrue(all.any { card(it).sealed })
    }

    @Test
    fun theCardsWordsAboutBackup() {
        val noWords = card(view(words = false))
        assertEquals("Backup is off", noWords.headline)
        assertEquals("Only your 12 recovery words open an encrypted backup.", noWords.sub)
        assertEquals(SAVE_RECOVERY_WORDS to StatusAction.SAVE_WORDS, noWords.button to noWords.action)
        val off = card(view())
        assertEquals("One step left" to SET_UP_BACKUPS, off.headline to off.button)
        assertEquals("Turn on encrypted backup.", off.sub)
        assertEquals("Waiting for the first backup", card(view(folder.copy(lastSuccessAt = 0, lastAttemptAt = 0))).headline)
        // No automatic backup on this host: an old export alone never says "backed up".
        val exported = VaultHeader(items = 1, lastBackup = "Last backup today", autoBackup = "Folder", wordsSaved = true, backedUp = true)
        assertFalse(vaultStatus(exported, null).sealed)
    }

    /** The design's list of 27 December (point 18): a problem has its short line, and "Open" only where the owner can fix it. */
    @Test
    fun aProblemHasOpenOnlyWhereTheOwnerCanFixIt() {
        fun said(v: BackupPageView) = card(v).let { assertEquals(Tone.WARN, it.tone); assertEquals(it.button != null, it.action == StatusAction.OPEN_BACKUP); Triple(it.headline, it.sub, it.button) }
        fun onDrive(p: Problem) = said(view(drive = drive.copy(lastProblem = p)))
        fun inFolder(p: Problem) = said(view(folder.copy(lastProblem = p)))
        assertEquals(Triple("Sign in to Google again", "Backup is paused until you do.", "Open"), onDrive(Problem.SIGNED_OUT))
        assertEquals(Triple("Your Google Drive is full", "Free up space to resume backup.", "Open"), onDrive(Problem.FULL))
        assertEquals(Triple("Google Drive can't be reached", "It will try again.", null), onDrive(Problem.UNREACHABLE))
        assertEquals(Triple("The last backup didn't finish", "It will try again.", null), onDrive(Problem.FAILED))
        assertEquals(Triple("The backup folder is full", "Free up space to resume backup.", "Open"), inFolder(Problem.FULL))
        assertEquals(Triple("The backup folder can't be reached", "Choose it again.", "Open"), inFolder(Problem.UNREACHABLE))
        assertEquals(Triple("The last backup didn't finish", "It will try again.", null), inFolder(Problem.FAILED))
    }

    /** The dot on the settings button goes by the card's button while a backup is on. */
    @Test
    fun theDotIsThereExactlyWhenABackupThatIsOnNeedsTheOwner() {
        val all = listOf(view(folder), view(drive = drive), view(folder, drive), view(folder, words = false), view(drive = drive, words = false)) +
            Problem.entries.flatMap { listOf(view(folder.copy(lastProblem = it)), view(drive = drive.copy(lastProblem = it))) }
        for (v in all) assertEquals(card(v).button != null, backupNeedsOwner(backupRing(v)), "${backupRing(v)}")
        assertTrue(all.any { backupNeedsOwner(backupRing(it)) })
    }

    /** What the card also says in a decoy brings no dot in any vault, or a button without a dot would give a decoy away (Owner 2026-12-27). */
    @Test
    fun aBackupThatIsOffHasAButtonAndNoDot() {
        for (v in listOf(view(), view(words = false))) {
            assertTrue(card(v).button != null, "$v")
            assertFalse(backupNeedsOwner(backupRing(v)), "${backupRing(v)}")
        }
        assertFalse(backupNeedsOwner(backupRing(view(words = false).copy(known = false))), "not before it is known whose backup it is")
        assertFalse(backupNeedsOwner(null))
    }
}

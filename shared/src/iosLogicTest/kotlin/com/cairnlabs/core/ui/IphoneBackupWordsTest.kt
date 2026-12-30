package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FOLDER_AFTER_JOIN
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Owner's four lines on the backup, 2026-12-29: the iPhone's alone. Android's stay byte for byte. */
class IphoneBackupWordsTest {
    private val refused = AutoBackupModel.REFUSED_FOLDER
    private val off = "This folder can't be used, so automatic backup is still off. Choose another folder in Files, or save a backup file by hand."
    private val keeps = "This folder can't be used. Your backup still goes to the folder you chose before."
    private val today = "This folder can't be used for backups. Choose another folder in Files."
    private val folder = FolderDestinationState("bookmark", "Backups", lastSuccessAt = 5)
    private val drive = DriveDestinationState("somebody@example.com")

    @Test
    fun stillOffIsSaidOnlyWhereItIsOff() {
        for (surely in listOf(true, false)) {
            assertEquals(off, iphoneBackupMessage(refused, AutoBackupState(), surely))
            assertEquals(off, iphoneBackupMessage(refused, AutoBackupState(drive = drive.copy(deleting = true)), surely), "only a copy on Drive is being deleted")
            for (on in listOf(AutoBackupState(folder = folder), AutoBackupState(folder = folder, drive = drive))) assertEquals(keeps, iphoneBackupMessage(refused, on, surely))
        }
    }

    /** Neither "off" nor "still goes" is true there. */
    @Test
    fun whereNothingGoesToTheOldFolderOrOnlyDriveIsOnItSaysNeither() {
        for (surely in listOf(true, false)) {
            for (problem in listOf(Problem.UNREACHABLE, Problem.FULL, Problem.FAILED))
                assertEquals(today, iphoneBackupMessage(refused, AutoBackupState(folder = folder.copy(lastProblem = problem)), surely), "$problem")
            assertEquals(today, iphoneBackupMessage(refused, AutoBackupState(drive = drive), surely))
        }
    }

    @Test
    fun theSharedDriveLineIsOnlyForAMainVaultThatHasIt() {
        assertEquals(FOLDER_AFTER_JOIN, iphoneBackupMessage(FOLDER_AFTER_JOIN, AutoBackupState(drive = drive, sharesSet = true), surelyMain = true))
        assertEquals(today, iphoneBackupMessage(FOLDER_AFTER_JOIN, AutoBackupState(drive = drive, sharesSet = true), surelyMain = false))
        for (surely in listOf(true, false)) assertEquals(off, iphoneBackupMessage(FOLDER_AFTER_JOIN, AutoBackupState(), surely))
    }

    @Test
    fun everyOtherMessageIsAsItWas() {
        for (m in listOf(AutoBackupModel.COULD_NOT_SAVE, "The backup could not be set up. Try again.")) assertEquals(m, iphoneBackupMessage(m, AutoBackupState(), true))
    }

    @Test
    fun deletingTheDecoyHintsAtNoBackupOfItsOwn() {
        for (duress in listOf(true, false)) for (kind in listOf(UnlockKind.PIN, UnlockKind.PATTERN)) {
            val text = VaultWords.decoyDeleteBody(duress, kind)
            assertTrue(text.endsWith("A decoy it set up is deleted too. Backup copies already in a folder stay there. Nothing in this vault changes."), text)
            assertTrue("automatic" !in text, text)
        }
        assertTrue("If it backs up automatically, that stops; copies already in a folder or on Google Drive stay there." in decoyDeleteText(true, UnlockKind.PIN), "Android's stays")
    }

    @Test
    fun withoutItsWordsNoBackupOfTheDecoyOpens() {
        for (word in listOf("PIN", "pattern")) assertEquals(
            "Without them, a forgotten decoy $word can't be reset, and no backup of it can be opened. " +
                "You can save them later in the decoy's settings, under Backup and Recovery. Your main vault is not affected.",
            VaultWords.decoySkipBody(word),
        )
        assertTrue("and the decoy's backups can't be turned on." in decoySkipWordsText("PIN"), "Android's stays")
    }
}

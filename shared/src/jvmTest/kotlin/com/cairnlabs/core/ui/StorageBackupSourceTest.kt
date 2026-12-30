package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.8a: the Storage, Recently deleted and backup pages read as text (they cannot run on a JVM):
 * - Recently deleted shows pictures, so nothing cascades or cross-fades there (principle 3);
 * - their questions keep the window's secure flag;
 * - no backup file can be chosen until the recovery words are saved (P19.5);
 * - one gradient button at a time (principle 2).
 */
class StorageBackupSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    @Test
    fun recentlyDeletedNeitherCascadesNorCrossFades() {
        val text = ui("RecentlyDeletedScreen.kt")
        assertTrue(text.length > 200)
        for (term in listOf("riseIn(", "arrive(", "Crossfade", "AnimatedContent")) assertFalse(term in text, term)
    }

    /** Private gallery: "Largest photos and videos" opens Photos in the size order and at its top, not where the grid was left. */
    @Test
    fun theLargestRowOpensPhotosAtTheTop() {
        val app = code(main.resolve("VaultApp.kt"))
        val tap = app.substringAfter("onLargest = {", "").substringBefore("page = Page.HOME")
        for (step in listOf("FirstAction.LARGEST", "nav.lists.photos.requestScrollToItem(0)", "openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)")) assertTrue(step in tap, step)
        assertTrue("FirstAction.LARGEST -> model.showLargest()" in app)
        assertTrue("onClick = onLargest" in ui("StorageScreen.kt"))
    }

    @Test
    fun noQuestionOrSheetPassesASecurePolicy() {
        for (name in listOf("StorageScreen.kt", "RecentlyDeletedScreen.kt", "BackupScreens.kt", "AutoBackupScreen.kt", "BackupEmber.kt")) {
            val text = ui(name)
            for (term in listOf("SecureOff", "securePolicy", "SecureFlagPolicy", "AlertDialog(")) assertFalse(term in text, "$name uses $term")
        }
    }

    /** P35.16: the words about every phone come only with the ticked box, as text of their own, last in the dialog. */
    @Test
    fun deletingFromDriveSaysItIsForEveryPhone() {
        assertEquals(
            "This deletes the backup for every phone using it. Other phones still using it will upload it again when they next sync.",
            DELETE_FOR_EVERY_PHONE,
        )
        val dialog = ui("AutoBackupScreen.kt").substringAfter("private fun DriveOffDialog(")
        assertEquals(1, Regex("DELETE_FOR_EVERY_PHONE").findAll(dialog).count())
        val shown = dialog.substringAfter("if (alsoDelete) {", "")
        assertTrue("DELETE_FOR_EVERY_PHONE" in shown.substringBefore("}"))
        assertTrue(dialog.indexOf("Also delete the backup from Google Drive") < dialog.indexOf("if (alsoDelete) {"))
    }

    @Test
    fun eachPageShowsOneGradientButtonAtATime() {
        // Storage: Move the extra copies. (The backup-file page went in P21.31.)
        assertEquals(1, Regex("PrimaryAction\\(").findAll(ui("StorageScreen.kt")).count())
        assertEquals(0, Regex("PrimaryAction\\(|GradientPill\\(").findAll(ui("RecentlyDeletedScreen.kt")).count())
        assertFalse("fun BackupScreen(" in ui("BackupScreens.kt"), "no backup-file page (P21.31)")
        // Automatic backup: only the sheet over the page has one.
        val auto = ui("AutoBackupScreen.kt")
        assertEquals(1, Regex("PrimaryAction\\(").findAll(auto).count())
        assertTrue("PrimaryAction(" in auto.substringAfter("private fun DriveNoticeSheet("))
    }

    /** P36.8: the one page draws the parts the tested list names, through the rows the old look uses too. */
    @Test
    fun theOneBackupPageDrawsEveryPart() {
        val page = ui("BackupEmber.kt").substringAfter("internal fun EmberBackupPage(").substringBefore("private val NOTICES")
        val always = mapOf(BackupPart.DRIVE to "DriveRow(model, now, wordsSaved, onDriveOff)", BackupPart.FOLDER to "FolderRow(model, now, wordsSaved, onFolderOff)", BackupPart.RESTORE to "SettingsWords.RESTORE_TITLE")
        for (part in BackupPart.entries) assertTrue((always[part] ?: "BackupPart.${part.name} in parts") in page, part.name)
        for (text in listOf("BACKUP_INTRO", "DRIVE_NOTE", "RESTORE_ELSEWHERE", "VaultGroup.BACKUP.intro")) assertTrue("Help($text)" in page, text)
        // Every question stays in the flow both looks share, after the page.
        val shared = ui("AutoBackupScreen.kt").substringAfter("if (model.showingDriveNotice) {").substringBefore("internal fun DriveRow(")
        for (asked in listOf("DriveNoticeSheet(", "DevicesSheet(", "DriveOffDialog(", "Remove the old backup?", "Turn off automatic backup?")) {
            assertTrue(asked in shared, asked)
        }
        // P36.18: the page "Photo quality on Drive" covers either look.
        assertTrue("DriveQualityScreen(" in ui("AutoBackupScreen.kt"))
        // The cat with a tick on its shield, and the happy one, only beside a whole ring.
        assertTrue("if (ring.kind != RingKind.SAFE) Cat(CatPose.Mood(CatMood.CAREFUL), cat)" in ui("BackupEmber.kt"))
        // Nothing on it depends on which area is open, and it never holds the words.
        for (term in listOf("decoy", "recoveryWords()", "wordsKept")) assertFalse(term in page, term)
        assertTrue("backupIsOnePage = autoBackupDetail != null" in ui("SettingsScreens.kt"))
    }

    /** P36.8: opened from the Backup page too, the words' page has no picture behind it and no Back preview. */
    @Test
    fun theWordsPageHasNoBackPreview() {
        val app = code(main.resolve("VaultApp.kt"))
        val words = app.substringAfter("private fun RecoveryWords(").substringBefore("private fun ChangeSecret(")
        assertTrue("setBackHandler" in words)
        assertFalse("setBackPreview" in words || "pageBack()" in words)
        assertTrue("onWords = { app.openRecoveryWords(from = Page.AUTO_BACKUP) }" in app)
        val open = code(main.resolve("AppNav.kt")).substringAfter("fun openRecoveryWords(from: Page) {", "").substringBefore("\n    }")
        assertTrue("wordsBack = from" in open && "home.page = Page.RECOVERY_WORDS" in open)
    }
}

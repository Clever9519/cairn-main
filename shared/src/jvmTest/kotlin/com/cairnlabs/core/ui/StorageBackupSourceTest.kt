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

    @Test
    fun noQuestionOrSheetPassesASecurePolicy() {
        for (name in listOf("StorageScreen.kt", "RecentlyDeletedScreen.kt", "BackupScreens.kt", "AutoBackupScreen.kt")) {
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
}

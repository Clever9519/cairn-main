package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P32.11: Backup and recovery has a Restore row that only explains; restore itself stays on the welcome screen. */
class RestoreRowSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val settings = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/SettingsScreens.kt").readText()
    private val setup = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/SetupScreens.kt").readText()

    @Test
    fun theRowSitsOnTheBackupPageAndOpensTheExplainer() {
        val backup = settings.substringAfter("VaultGroup.BACKUP -> GroupPage(").substringBefore("VaultGroup.LOCK -> GroupPage(")
        val section = backup.substringAfter("PageSection(\"Restore\")")
        assertTrue("SettingsWords.RESTORE_TITLE" in section)
        assertTrue("onClick = { restoreInfo = true }" in section)
        assertTrue("InfoSheet(SettingsWords.RESTORE_TITLE, SettingsWords.RESTORE_INFO)" in settings)
        // Shown in every vault alike: no decoy or area condition around it.
        assertFalse("decoy" in section.substringBefore("}").lowercase())
    }

    @Test
    fun theExplainerNamesTheWelcomeButtonAndWhatIsLost() {
        val button = "I already have a backup"
        // P33.9: the welcome button's words are in FirstRunWords.kt, for both apps.
        assertTrue("QuietAction(HAVE_A_BACKUP" in setup && com.cairnlabs.core.ui.HAVE_A_BACKUP == button, "the welcome screen's button was renamed")
        val info = SettingsWords.RESTORE_INFO
        assertTrue("\"$button\"" in info)
        assertTrue("12 recovery words" in info)
        assertTrue("deletes everything in the app on this phone for good" in info)
        assertTrue("Make a new backup first" in info)
        // Says nothing that would show a decoy or a second vault exists.
        assertFalse("decoy" in info.lowercase())
    }
}

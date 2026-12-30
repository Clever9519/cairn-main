package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.8b: the Recovery words, Unlock and lock, and Privacy and disguise pages read as text (they cannot run on a JVM):
 * - the 12 words are a secret screen: nothing in their panel animates, and a hidden word is never drawn;
 * - every question and sheet keeps the window's secure flag;
 * - one gradient button at a time (principle 2);
 * - the duress tick gates only the button, and the flow's own calls are unchanged;
 * - the pattern stays alongside the PIN;
 * - the backup notification never names the app or the vault (the disguise).
 */
class WordsLockPrivacySourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val shared = root.resolve("shared/src")
    private val main = shared.resolve("commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    private val files = listOf(
        "RecoveryWordsScreens.kt", "ProtectionScreens.kt", "HistoryScreens.kt",
        "IntruderPhotoSheet.kt", "DisguiseScreens.kt", "CameraWhileLockedSheet.kt",
    )

    @Test
    fun theWordsPanelNeitherAnimatesNorDrawsAHiddenWord() {
        val panel = ui("RecoveryWordsScreens.kt").substringAfter("internal fun RecoveryWordsPanel(").substringBefore("internal fun SkipWordsDialog(")
        assertTrue(panel.length > 500)
        for (term in listOf("arrive(", "riseIn(", "animate", "AnimatedVisibility", "AnimatedContent", "Crossfade", "graphicsLayer")) {
            assertFalse(term in panel, term)
        }
        // The cells draw from wordCells, which holds no word before Show; the list itself is never indexed for text.
        assertTrue("wordCells(words, revealed)" in panel)
        assertFalse("words[i]" in panel)
        assertTrue("enabled = wroteDownEnabled(revealed, busy)" in panel)
    }

    @Test
    fun theStepsThatShowTheWordsDoNotArrive() {
        val words = ui("RecoveryWordsScreens.kt").substringAfter("fun RecoveryWordsScreen(")
        assertTrue("if (wordsOnScreen(flow.step)) Modifier else Modifier.arrive()" in words)
        assertTrue("if (setupWordsOnScreen(flow.step)) Modifier else Modifier.arrive()" in ui("SetupScreens.kt"))
        val decoy = ui("ProtectionScreens.kt").substringAfter("fun DecoySetupScreen(").substringBefore("private fun Explain(")
        assertTrue("if (words) Modifier else Modifier.arrive()" in decoy)
    }

    @Test
    fun noQuestionOrSheetPassesASecurePolicyOrUsesThePlainDialog() {
        for (name in files + "SettingsScreens.kt") {
            val text = ui(name)
            for (term in listOf("SecureOff", "securePolicy", "SecureFlagPolicy")) assertFalse(term in text, "$name uses $term")
        }
        for (name in files) assertFalse("AlertDialog(" in ui(name) || "ModalBottomSheet(" in ui(name), "$name: the B2 dialog and sheet")
        val settings = ui("SettingsScreens.kt")
        val erase = settings.substringAfter("fun AutoWipeRow(").substringBefore("internal fun autoWipeConfirmText(")
        assertFalse("AlertDialog(" in erase)
        assertTrue("DangerAction(" in erase, "the erase's answer is rose")
    }

    @Test
    fun eachScreenShowsOneGradientButtonAtATime() {
        val panel = ui("RecoveryWordsScreens.kt").substringAfter("internal fun RecoveryWordsPanel(").substringBefore("internal fun SkipWordsDialog(")
        assertEquals(1, Regex("PrimaryAction\\(").findAll(panel).count())
        val duress = ui("ProtectionScreens.kt").substringAfter("private fun DuressExplain(").substringBefore("private fun ChooseDuressKind(")
        assertEquals(1, Regex("PrimaryAction\\(").findAll(duress).count())
        // The decoy and duress pages have none: Delete and Remove are rows, never the gradient.
        val pages = ui("ProtectionScreens.kt").substringAfter("fun DecoyPage(").substringBefore("fun DecoyFindScreen(") +
            ui("ProtectionScreens.kt").substringAfter("fun DuressPage(").substringBefore("internal fun FingerprintBackDialog(")
        assertEquals(0, Regex("PrimaryAction\\(").findAll(pages).count())
        assertEquals(1, Regex("PrimaryAction\\(").findAll(ui("DisguiseScreens.kt")).count())
        assertEquals(1, Regex("PrimaryAction\\(").findAll(ui("CameraWhileLockedSheet.kt")).count())
        assertEquals(1, Regex("PrimaryAction\\(").findAll(ui("IntruderPhotoSheet.kt")).count())
    }

    @Test
    fun theDuressTickGatesOnlyTheButton() {
        val explain = ui("ProtectionScreens.kt").substringAfter("private fun DuressExplain(").substringBefore("private fun ChooseDuressKind(")
        assertTrue("PrimaryAction(duressWording(\"Choose a duress PIN\", flow.fixedKind), onBegin, enabled = duressCanBegin(understood))" in explain)
        // The screens call the flows as before: no erase, wipe or remove is started from a screen of this batch.
        for (name in files) {
            val text = ui(name)
            for (term in listOf("wipe(", "erase(", "eraseArea", "removeDuressSecret", "AutoWipe.run")) assertFalse(term in text, "$name: $term")
        }
    }

    /** P21.11 F5: every "duress PIN" line the pages show goes through the pattern-or-PIN wording. */
    @Test
    fun theDuressPagesSayEveryDuressPinLineInTheVaultsKind() {
        val code = ui("ProtectionScreens.kt").lines().map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
        val raw = code.filter { Regex("\"[^\"]*[Dd]uress PIN").containsMatchIn(it) && "say(" !in it && "duressWording(" !in it }
        assertEquals(emptyList(), raw)
        assertFalse("Title(com.cairnlabs.core.protection.ProtectionModel.DURESS_ROW_TITLE)" in ui("ProtectionScreens.kt"))
        val host = shared.resolve("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("soundFiles = true" in host.substringAfter("fun newAudioImport(").substringBefore("private val originals"))
    }

    @Test
    fun thePatternStaysWhereASecretIsChosenOrAsked() {
        val protection = ui("ProtectionScreens.kt")
        assertTrue("PatternPad(" in protection.substringAfter("private fun FindEntry("))
        assertTrue(Regex("EnterSecret\\(\\s*flow, background, confirming = false, allowOtherKind").findAll(protection).count() == 2)
        assertTrue("Current(flow, background, showTrail, onDone)" in ui("RecoveryWordsScreens.kt"))
    }

    @Test
    fun theBackupNotificationNeverNamesTheAppOrTheVault() {
        val worker = shared.resolve("androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt").readText()
        val strings = Regex("const val (CHANNEL_NAME|NOTIFICATION_TEXT) = \"([^\"]*)\"").findAll(worker).map { it.groupValues[2] }.toList()
        assertEquals(2, strings.size)
        for (s in strings) assertFalse("cairn" in s.lowercase() || "vault" in s.lowercase(), s)
    }
}

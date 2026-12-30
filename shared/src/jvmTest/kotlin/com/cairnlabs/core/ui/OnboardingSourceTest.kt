package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The fresh-install findings (F21–F27), read as text where they cannot run on a JVM:
 * - whether the words are shown is held by the flow that holds the words, never by a screen that outlives them;
 * - setup, restore and repair answer the system Back;
 * - the buttons that let the words go wait until they are shown;
 * - nothing on screen says "recovery phrase".
 */
class OnboardingSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(path: String): String {
        val noBlock = main.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun theWordsShownStateBelongsToTheFlow() {
        for (name in listOf("ui/SetupScreens.kt", "ui/ProtectionScreens.kt", "ui/RecoveryWordsScreens.kt")) {
            val text = code(name)
            assertTrue("revealed = flow.wordsShown" in text, name)
            assertTrue("onReveal = flow::showWords" in text, name)
            assertFalse("rememberWordsShown" in text, name)
        }
    }

    @Test
    fun setupRestoreAndRepairAnswerTheSystemBack() {
        val app = code("VaultApp.kt")
        val setup = app.substringAfter("private fun Setup(").substringBefore("private fun LockedShare(")
        assertTrue("if (handlesBack) host.setBackHandler(flow::back)" in setup)
        for ((name, next) in listOf("private fun Restore(" to "private fun Setup(", "private fun Repair(" to "internal fun appLookOf(")) {
            val screen = app.substringAfter(name).substringBefore(next)
            assertTrue("host.setBackHandler { if (!flow.back()) onCancel() }" in screen, name)
            assertTrue("host.setBackHandler(null)" in screen, name)
        }
    }

    @Test
    fun p28TheDecoyWordsPageUsesTheSharedKeepSheetNotItsOwnRemoveButton() {
        val setup = code("ui/SetupScreens.kt")
        val decoy = code("ui/ProtectionScreens.kt")
        assertEquals(1, Regex("fun KeepWordsSheet\\(").findAll(setup).count(), "one definition")
        assertEquals(0, Regex("fun KeepWordsSheet\\(").findAll(decoy).count(), "no copy in the decoy's screens")
        assertTrue("KeepWordsSheet(ask, word, onRemove = flow::removeWords, onKeep = flow::keepWords, onDismiss = flow::dismissKeepAsk, keepDetail = SpareKeyText.decoyKeepDetail(word))" in decoy)
        assertTrue("onWroteDown = flow::wroteDown," in decoy)
        assertFalse("onDontKeep" in decoy, "Remove from this phone is a choice in the sheet now")
    }

    @Test
    fun lettingTheWordsGoWaitsForShow() {
        val actions = code("ui/RecoveryWordsScreens.kt").substringAfter("internal fun RecoveryWordsActions(").substringBefore("internal fun SkipWordsDialog(")
        assertTrue("QuietAction(dontKeepLabel, { confirming = 1 }, enabled = wroteDownEnabled(revealed, busy))" in actions)
        assertTrue("enabled = wroteDownEnabled(revealed, busy))\n" in actions)
        assertEquals(2, Regex("wroteDownEnabled\\(revealed, busy\\)").findAll(actions).count())
    }

    @Test
    fun noScreenSaysRecoveryPhrase() {
        val literal = Regex("\"(?:[^\"\\\\\\n]|\\\\.)*\"")
        val found = main.resolve("ui").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            literal.findAll(code("ui/" + file.relativeTo(main.resolve("ui")).invariantSeparatorsPath))
                .map { it.value }
                .filter { "phrase" in it.lowercase() }
                .map { "${file.name}: $it" }
        }.toList()
        assertEquals(emptyList(), found)
    }

    @Test
    fun forgotYourPinShowsTheCheckAndTakesNoInputDuringIt() {
        // F28: the words are checked at step 1; meanwhile the entry is busy, not re-keyed, so refused words stay.
        assertTrue("busy = flow.checking" in code("ui/UnlockScreens.kt"))
        assertTrue("busy = flow.checking" in code("ui/BackupScreens.kt"), "the restore's words too (P21.30)")
        val entry = code("ui/SetupScreens.kt").substringAfter("internal fun TwelveWordEntry(").substringBefore("internal fun WordGrid(")
        assertTrue("if (busy) \"Checking…\" else submitLabel" in entry)
        assertTrue("enabled = !busy &&" in entry)
        assertTrue("acceptsInput = !busy" in entry)
        assertTrue("if (!busy) slots.select(i)" in entry)
        val keypad = code("ui/PhraseKeypad.kt")
        assertEquals(3, Regex("if \\(!acceptsInput\\) return@").findAll(keypad).count(), "word, letter and delete taps")
    }
}

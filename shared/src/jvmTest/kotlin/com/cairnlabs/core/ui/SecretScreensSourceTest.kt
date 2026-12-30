package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.4: the secret screens' wiring read as text (they cannot run on a JVM), for DESIGN principles 3 and 4 and plan
 * rule 5:
 * - every pad and phrase screen leaves in the frame a lock lands: no exit animation, cross-fade or cascade on them,
 *   and the app's root choice of screen is a plain `when`, so a lock swaps the screen at once;
 * - the cat's paws are driven only by [catCoversEyes] (a count above zero, or a touch), never by the secret;
 * - the unlock screen has no branch on which area opens.
 */
class SecretScreensSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    /** What would keep a secret on screen after it is closed, or make it leave late. */
    private val lingering = listOf(
        "AnimatedVisibility", "AnimatedContent", "Crossfade", "fadeOut", "slideOut", "shrinkOut", "scaleOut",
        "ExitTransition", "exit =", "riseIn(",
    )

    @Test
    fun noPadOrPhraseScreenAnimatesOut() {
        val secretScreens = mapOf(
            "UnlockScreens.kt" to ui("UnlockScreens.kt"),
            "SecretPads.kt" to ui("SecretPads.kt"),
            "SetupScreens.kt" to ui("SetupScreens.kt"),
            "PhraseKeypad.kt" to ui("PhraseKeypad.kt"),
            "UpgradeScreens.kt" to ui("UpgradeScreens.kt"),
            "RecoveryWordsScreens.kt" to ui("RecoveryWordsScreens.kt"),
            // The restore screen, with its pads and the typed words.
            "RestoreScreen" to ui("BackupScreens.kt").substringAfter("fun RestoreScreen(").substringBefore("internal const val RESTORE_COPY_OFFER"),
            // Change PIN and the "current pattern or PIN" step it shares with Recovery words.
            "ChangeSecretScreen" to ui("SettingsScreens.kt").substringAfter("fun ChangeSecretScreen(").substringBefore("fun FingerprintRow("),
        )
        for ((name, text) in secretScreens) {
            assertTrue(text.length > 200, "$name was not found")
            for (term in lingering) assertFalse(term in text, "$name uses $term")
        }
    }

    @Test
    fun theRootChoiceOfScreenIsAPlainWhenSoALockSwapsItAtOnce() {
        val app = code(main.resolve("VaultApp.kt"))
        val rootChoice = app.substringAfter("VaultTheme(dark = dark").substringBefore("if (app.fingerprintBackDue")
        for (screen in listOf("UpgradeScreen(", "LockedShare(", "Repair(", "Unlock(", "Restore(", "Setup(")) {
            assertTrue(screen in rootChoice, "$screen is chosen elsewhere")
        }
        for (term in lingering) assertFalse(term in rootChoice, "the root choice uses $term")
        // P33.7: the choice is the shared model's, and its lock listener clears the pages, the tab, the group and the
        // first camera in one call.
        assertTrue("val screen = app.screen" in rootChoice && "if (screen !in drawnElsewhere) when (screen)" in rootChoice)
        assertTrue("val remove = app.attach {" in app.substringAfter("DisposableEffect(app) {").substringBefore("onDispose"))
        val nav = code(main.resolve("AppNav.kt"))
        assertTrue(Regex("host\\.addLockListener \\{\\s+first\\(\\)\\s+locked\\(\\)\\s+\\}").containsMatchIn(nav))
        assertTrue("home.locked()" in nav.substringAfter("fun locked() {").substringBefore("\n    }"))
        val locked = nav.substringAfter("class HomeNav").substringAfter("fun locked() {").substringBefore("}")
        for (field in listOf("page = Page.HOME", "group = null", "ready = false", "start = null")) assertTrue(field in locked, field)
    }

    @Test
    fun eachStepIsKeyedSoTheOneBeforeIsGoneAtOnce() {
        for ((name, text) in listOf(
            "SetupScreen" to ui("SetupScreens.kt").substringAfter("fun SetupScreen(").substringBefore("fun StepBar("),
            "RepairScreen" to ui("UnlockScreens.kt").substringAfter("fun RepairScreen("),
            "RestoreScreen" to ui("BackupScreens.kt").substringAfter("fun RestoreScreen("),
            "ChangeSecretScreen" to ui("SettingsScreens.kt").substringAfter("fun ChangeSecretScreen("),
            "UpgradeScreen" to ui("UpgradeScreens.kt").substringAfter("fun UpgradeScreen("),
        )) {
            // P22.13: an easy pattern's warning is the entry page itself, so those two steps share a key.
            val keyed = Regex("key\\((if \\(flow\\.warned\\) \\w+\\.ENTER else )?flow\\.step\\)")
            assertTrue(keyed.containsMatchIn(text.substringBefore("when (flow.step)")), "$name does not key its steps")
        }
        // The unlock pads are keyed by kind, so switching pads wipes the old one.
        assertTrue("key(flow.kind)" in ui("UnlockScreens.kt"))
    }

    @Test
    fun thePawsReadOnlyTheCountAndTheTouch() {
        val pads = ui("SecretPads.kt")
        assertTrue("internal fun catCoversEyes(digitsTyped: Int, patternTouching: Boolean): Boolean = digitsTyped > 0 || patternTouching" in pads)
        assertTrue("val touching: Boolean get() = finger != null" in pads)
        // Every covering cat in the app: only the unlock one, through catCoversEyes. "Only you" draws its cat in
        // OnboardingScenes.kt, a picture that reads nothing typed (P21.33).
        val calls = main.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            Regex("CatPose\\.CoveringEyes\\(([^)]*\\)?)\\)").findAll(code(f)).map { f.name to it.groupValues[1] }
        }.toList()
        // P24.3: and setup's pad (screens 5–6), the same way.
        assertEquals(
            listOf(
                "SetupScreens.kt" to "catCoversEyes(pinPad?.length ?: 0, patternPad?.touching == true)",
                "UnlockScreens.kt" to "catCoversEyes(pinPad?.length ?: 0, patternPad?.touching == true)",
            ),
            calls.sortedBy { it.first },
        )
    }

    @Test
    fun everyFlowsRepeatGoesOnByItself() {
        // P27.2 (F1, reverses P24.3): one rule in the interface's default; no flow overrides it.
        val overrides = main.walkTopDown().filter { it.extension == "kt" && "override val repeatContinuesAt" in code(it) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), overrides)
        val setup = ui("SetupScreens.kt")
        assertEquals(2, Regex("EnterSecret[(]flow, background, confirming = (true|false), purpose = SecretPurpose.SETUP, look = look[)]").findAll(setup).count())
        for (other in listOf("BackupScreens.kt", "ProtectionScreens.kt", "SettingsScreens.kt", "UnlockScreens.kt")) {
            assertFalse("SecretPurpose.SETUP" in ui(other), other)
        }
        // The repeat is handed over only through repeatAutoSubmits, and the button is gone only then.
        assertTrue("if (repeatAutoSubmits(typed, continuesAt)) pinPad.submit(submit)" in setup)
        assertTrue("pinPad != null && continuesAt != null -> Unit" in setup)
    }

    @Test
    fun theUnlockScreenHasNoBranchOnTheArea() {
        val unlock = ui("UnlockScreens.kt").substringBefore("fun RepairScreen(")
        for (term in listOf("decoy", "duress", "area", "parent", "child")) {
            assertFalse(term in unlock.lowercase(), "the unlock screen reads $term")
        }
        // The cat, the ring and the warning take the pad, the clock and the counter, as before.
        assertTrue("unlockStatus(pattern, remaining, checking, flow.tryAgain, flow.wrong, flow.failedAttempts, flow.wipeArmed)" in unlock)
    }

    @Test
    fun thePatternStaysEverywhereAPinIsAsked() {
        // Plan rule 3: setup, restore, repair and Change PIN still offer the pattern.
        val setup = ui("SetupScreens.kt")
        assertTrue("\"Use a PIN instead\" else \"Use a pattern instead\"" in setup)
        assertTrue("KindCard(VaultIcons.Pattern, \"Pattern\"" in setup)
        assertTrue("PatternPad(" in ui("UnlockScreens.kt"))
        assertTrue("PatternPad(" in ui("SettingsScreens.kt").substringAfter("internal fun Current("))
    }
}

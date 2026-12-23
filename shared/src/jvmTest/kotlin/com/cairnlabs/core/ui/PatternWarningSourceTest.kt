package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.13: an easy pattern's warning and "Use this anyway" are on the page it was drawn on, in all six flows. */
class PatternWarningSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun source(path: String) = main.resolve(path).readText()

    private val steps = mapOf(
        "SetupStep" to ("ui/SetupScreens.kt" to "setup/SetupFlow.kt"),
        "RepairStep" to ("ui/UnlockScreens.kt" to "unlock/RepairFlow.kt"),
        "RestoreStep" to ("ui/BackupScreens.kt" to "backup/RestoreFlow.kt"),
        "ChangeStep" to ("ui/SettingsScreens.kt" to "unlock/ChangeSecretFlow.kt"),
        "DecoyStep" to ("ui/ProtectionScreens.kt" to "protection/DecoySetupFlow.kt"),
        "DuressStep" to ("ui/ProtectionScreens.kt" to "protection/DuressSetupFlow.kt"),
    )

    @Test
    fun theWarningIsTheEntryPageWithItsPad() {
        for ((step, files) in steps) {
            val screen = source(files.first)
            assertTrue("key(if (flow.warned) $step.ENTER else flow.step)" in screen, "$step: one key for both")
            assertTrue("$step.ENTER, $step.WARNINGS -> " in screen, "$step: one call for both")
            assertFalse("$step.WARNINGS -> Warnings(" in screen, step)
            assertTrue("override val warned: Boolean get() = step == $step.WARNINGS" in source(files.second), step)
        }
    }

    @Test
    fun theButtonNeverUsesAPatternThatIsNotOnThePad() {
        val screen = source("ui/SetupScreens.kt").substringAfter("internal fun EnterSecret(").substringBefore("internal class EntryHint")
        assertTrue("if (!confirming && flow.warned) flow.tryAnother()" in screen.substringAfter("onStart = {").substringBefore("onPattern"), "a touch")
        assertTrue("background { if (flow.warned) flow.tryAnother() }" in screen, "leaving the app")
        assertTrue("if (!warned && !pad.touching) pad.clear()" in screen, "Back")
        assertTrue("{ if (flow.warned) flow.useAnyway() }, enabled = warned)" in screen)
        val pad = source("ui/SecretPads.kt").substringAfter("val down = awaitFirstDown()").substringBefore("fun pass(")
        assertTrue(pad.indexOf("state.clear()") in 0 until pad.indexOf("currentOnStart()"), "told before any dot is added")
    }

    /** Change PIN, decoy and duress leave on Back; from the warning they stay on the page, as the other three do. */
    @Test
    fun backFromTheWarningStaysOnThePage() {
        val app = source("VaultApp.kt")
        assertEquals(3, Regex("if \\(flow\\.warned\\) (\\{\\s+)?flow\\.tryAnother\\(\\)").findAll(app).count())
    }

    @Test
    fun theWords() {
        assertEquals("Use this anyway", USE_ANYWAY)
        assertFalse("\"Use this pattern\"" in source("ui/SetupScreens.kt"))
    }
}

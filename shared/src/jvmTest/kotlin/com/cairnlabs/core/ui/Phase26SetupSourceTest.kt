package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P26.2: the setup and keypad layout of the UI audit, read as text (a pad cannot run on a JVM). CRLF-proof. */
class Phase26SetupSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(path: String) = main.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun oneKeypadLayoutWithTheOkKeyAtSixDigits() {
        val pads = text("ui/SecretPads.kt")
        assertTrue("val last = listOf(DELETE, d[9], OK)" in pads, "Delete left, 0, then the ✓ on every pad")
        assertTrue("OK -> length >= maxOf(okFrom, PinRules.MIN_DIGITS)" in pads, "the ✓ waits for six digits, or more where asked")
        assertFalse("okKey" in pads, "no pad without a ✓ any more")
    }

    @Test
    fun setupUsesTheSharedPadAndHasNoContinueButton() {
        val setup = text("ui/SetupScreens.kt")
        // P26.8 review: the repeat's ✓ waits for the first PIN's length (P24.3).
        assertTrue("PinPad(state = pinPad, onPin = onPin, compact = setup, okFrom = continuesAt ?: PinRules.MIN_DIGITS)" in setup)
        assertFalse("PrimaryAction(\"Continue\"" in setup)
        // The weak-PIN path still ends in "use it" when the ✓ is pressed on a warned first PIN.
        assertTrue("flow.useAnyway()" in setup)
        assertFalse("KeepPicker" in setup, "the keep page is gone (H7)")
    }

    @Test
    fun getStartedHasNoProTagAndFoldsOnAnEmptyTab() {
        val app = text("VaultApp.kt")
        assertFalse("shortcutsTag" in app, "D5: no Pro tag in Get started")
        assertTrue("GetStartedCard(state.withOpen(expanded)" in text("ui/GalleryScreen.kt"))
    }
}

package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P32.12: the pads fit their page, read as text (a pad cannot run on a JVM). Comments are left out. */
class PadFitSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun code(name: String): String {
        val noBlock = main.resolve("ui/$name").readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    @Test
    fun everyStepPageToldItsPadHowMuchRoomThereIs() {
        val column = code("Components.kt").substringAfter("fun StepColumn(").substringBefore("internal class PageRoom")
        assertTrue("onSizeChanged { room.viewport = it.height }.verticalScroll(" in column, "the scrolling area's height, read outside the scroll")
        assertTrue("onSizeChanged { room.content = it.height }" in column, "the page's own height")
        assertTrue("CompositionLocalProvider(LocalPageRoom provides room)" in column)
    }

    @Test
    fun bothPadsFitAndNoKeyIsAFixedSize() {
        val pads = code("SecretPads.kt")
        assertTrue("rememberPadFit(KEY_MOST, KEY_LEAST, rows = 4)" in pads, "four rows of PIN keys share the overflow")
        assertTrue("rememberPadFit(PATTERN_MOST, PATTERN_LEAST, rows = 1)" in pads, "the pattern square takes all of it")
        assertFalse("size(76.dp)" in pads, "a key drawn at a fixed size cannot fit a short phone")
        assertTrue("Modifier.size(size)" in pads.substringAfter("private fun PinKey("))
    }

    @Test
    fun aFitIsMadeOncePerScreenHeightSoKeysNeverResizeUnderAFinger() {
        val fit = code("SecretPads.kt").substringAfter("private fun rememberPadFit(").substringBefore("\n}\n")
        assertTrue("viewport == fittedFor" in fit, "only a new screen height fits again, not a notice coming or going (P27.10 B2)")
        assertTrue("LocalPageRoom.current ?: return fit" in fit, "outside a step page the pad keeps its full size")
    }

    @Test
    fun onlyTheTickAndDeleteChangeColourSoNoDigitShowsAPress() {
        val key = code("SecretPads.kt").substringAfter("private fun PinKey(")
        assertTrue("if (isOk || isDelete) okContainer else container" in key)
        // P32.13: a digit key is an input, so it takes the Raised colour, which shows on the light page.
        assertTrue("else -> scheme.surfaceContainerHighest" in key)
        assertFalse("pressScale" in key, "the secret keys gain no motion (principle 4)")
    }

    @Test
    fun onA320By568PhoneThePinPadsLastRowIsOnScreen() {
        // P36.1: 568 dp less a 24 dp status bar and a 48 dp navigation bar, with three buttons.
        val room = 568f - 24f - 48f
        assertTrue(room.dp < SHORT_PAGE_BELOW, "this phone gets the short page")
        assertTrue(KEY_LEAST >= 48.dp, "a 48 dp target at least")
        val pads = code("SecretPads.kt")
        assertTrue("val tight = compact || LocalShortPage.current" in pads, "the unlock screen's pad is the tight one there")
        assertTrue("if (tight) 10.dp else 20.dp" in pads && "if (tight) 3.dp else 7.dp" in pads)
        // Dots, the gap, four rows of the smallest keys.
        val pinPad = 36f + 10f + 4 * (KEY_LEAST.value + 6f)
        // The lock screen down to the pad's foot: padding, mark, gap, name, gap, status line.
        assertTrue("Modifier.size(if (short) SHORT_MARK else 112.dp)" in code("UnlockScreens.kt"))
        assertTrue(16f + SHORT_MARK.value + 4f + 27f + 6f + 32f + pinPad <= room, "lock screen")
        // Setup's: padding, step bar, gap, title, the hint's room, with the cat gone and the text under the pad.
        val setup = code("SetupScreens.kt")
        assertTrue("if (!short) {\n            Cat(CatPose.CoveringEyes(" in setup)
        assertTrue("if (!short) Body(setupEntryBody(purpose, page, pattern))" in setup)
        assertTrue(16f + 32f + 4f + 44f + 80f + pinPad <= room, "setup")
    }
}

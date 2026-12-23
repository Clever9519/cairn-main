package com.cairnlabs.core.ui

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
}

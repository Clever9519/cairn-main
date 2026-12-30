package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.34: the scanner's wiring read as text (the screens cannot run on a JVM):
 * - the Name field is one the keyboard does not learn from, and the pages never leave in an animation;
 * - a save leaves the owner on the Saved page: only its buttons and Back move them on;
 * - the discard question is the board's sheet, with keeping first.
 */
class ScanFlowSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val screens = code(main.resolve("ui/ScanScreens.kt"))
    private val app = code(main.resolve("VaultApp.kt"))

    @Test
    fun theNameFieldTeachesTheKeyboardNothing() {
        val field = screens.substringAfter("private fun NameField(").substringBefore("/* ---- Sealing and Saved")
        assertTrue(field.indexOf("NoKeyboardLearning {") in 0 until field.indexOf("BasicTextField("))
        // The scanner's two text fields (the name; P34.5's watermark words) are both so.
        assertTrue(Regex("TextField\\(").findAll(screens).count() == 2)
        val words = screens.substringAfter("private fun WatermarkRow(").substringBefore("private fun NameField(")
        assertTrue(words.indexOf("NoKeyboardLearning {") in 0 until words.indexOf("BasicTextField("))
    }

    @Test
    fun noScannerPageAnimatesAway() {
        for (term in listOf("AnimatedVisibility", "AnimatedContent", "Crossfade", "fadeOut", "ExitTransition", "exit =", "animateItem")) {
            assertFalse(term in screens, "ScanScreens.kt uses $term")
        }
    }

    @Test
    fun savingDoesNotMoveTheOwner() {
        val made = Regex("made = host\\.newScan\\(vault\\) \\{ saved ->(.*?)\\n\\s*\\}\\n", RegexOption.DOT_MATCHES_ALL).findAll(app).map { it.groupValues[1] }.toList()
        assertTrue(made.size == 2, "the camera's scan and the viewer's: ${made.size}")
        for (body in made) {
            assertTrue("filesTab.scanned(saved, made.destination)" in body, "filed into the folder chosen")
            for (term in listOf("onTab(", "goTo(", "cameraOpen = false", "viewing = null")) assertFalse(term in body, "after a save: $term")
        }
    }

    @Test
    fun leavingACameraScanWithPagesAsksOnTheBoardsSheet() {
        assertTrue("DiscardScanSheet(" in app)
        val sheet = screens.substringAfter("fun DiscardScanSheet(")
        assertTrue("VaultSheet(" in sheet)
        assertTrue(sheet.indexOf("\"Keep scanning\"") in 0 until sheet.indexOf("\"Discard\""))
    }
}

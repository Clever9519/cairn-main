package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21.7: the Audio, Files and Notes screens read as text (they cannot run on a JVM), for DESIGN principles 2 and 3:
 * - no cascade or cross-fade on a screen that shows names, text or pages;
 * - the recorder, the note editor and the readers are never wrapped in something that animates them away, so a lock
 *   removes them in the same frame;
 * - a tab shows one gradient button, not the empty state's and the floating one together.
 */
class LibraryScreensSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun ui(name: String) = code(main.resolve("ui/$name"))

    @Test
    fun noCascadeOrCrossFadeOnTheAudioFilesAndNotesScreens() {
        val files = listOf(
            "AudioScreens.kt", "RecordingNames.kt", "FileScreens.kt", "FolderScreens.kt",
            "NoteScreens.kt", "NoteAttachments.kt", "JournalScreens.kt",
        )
        for (name in files) {
            val text = ui(name)
            assertTrue(text.length > 200, "$name was not found")
            for (term in listOf("riseIn(", "Crossfade")) assertFalse(term in text, "$name uses $term")
        }
    }

    @Test
    fun theRecorderTheEditorAndTheReadersLeaveInOneFrame() {
        val app = code(main.resolve("VaultApp.kt"))
        for ((start, screen) in listOf(
            "editing?.let { (item, kind) ->" to "NoteEditorScreen(",
            "if (fileReader != null) {" to "PdfReaderScreen(",
            "if (recording) {" to "RecorderScreen(",
        )) {
            val block = app.substringAfter(start).substringBefore(screen)
            assertTrue("arriveZoom(" in block, "$screen arrives")
            assertFalse("AnimatedVisibility" in block, "$screen leaves in one frame")
        }
    }

    @Test
    fun theEmptyAudioAndNotesTabsHideTheirFloatingButtons() {
        for (name in listOf("AudioScreens.kt", "NoteScreens.kt")) {
            assertTrue("visible = !empty" in ui(name), name)
        }
    }

    @Test
    fun eachScreenHasOneFloatingGradientButton() {
        // Notes has two in its source, one for Notes and one for Journal, never both shown.
        assertEquals(1, Regex("GradientPill\\(").findAll(ui("AudioScreens.kt")).count())
        assertEquals(1, Regex("GradientPill\\(").findAll(ui("FileScreens.kt")).count())
        assertEquals(2, Regex("GradientPill\\(").findAll(ui("NoteScreens.kt")).count())
        // P26.7 (M9): Attach is the paperclip in the note editor top bar, so its section has no gradient button.
        assertEquals(0, Regex("GradientPill\\(").findAll(ui("NoteAttachments.kt")).count())
    }

    @Test
    fun takingANoteFromTheVaultStartsNothingInTheApp() {
        assertTrue(
            "if (option.source == NoteAddSource.VAULT) choosing = true else host.onAdd(option.source)" in ui("NoteAttachments.kt"),
            "From the vault is the screen's own list; the app is not asked to save or start anything",
        )
    }
}

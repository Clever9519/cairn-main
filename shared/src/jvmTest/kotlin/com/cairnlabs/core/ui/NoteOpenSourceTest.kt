package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P36.18: the wiring of opening an attachment over a note, which a logic test cannot reach. */
class NoteOpenSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun source(path: String) = main.resolve(path).readText().replace("\r\n", "\n")
    private val app = source("VaultApp.kt")

    @Test
    fun whatIsTypedIsSavedBeforeAnythingOpens() {
        val open = app.substringAfter("fun openFromNote(").substringBefore("\n    }\n")
        assertTrue(open.indexOf("editor.saveNow {}") in 0 until open.indexOf("when (opens)"))
        assertTrue("if (vault.isLocked || viewing != null || noteSound != null) return" in open)
    }

    @Test
    fun theReaderTakesBackFromTheNoteAndGivesItAgain() {
        assertTrue("val overRecord = cameraOpen || phoneCover || viewing != null || recording || filesTab.page != null" in app)
    }

    @Test
    fun aClosedNoteTakesWhatItOpenedWithIt() {
        val layer = app.substringAfter("private fun GalleryParts.NoteEditorLayer(")
        assertTrue("leaveNote()" in layer.substringAfter("DisposableEffect(editor) {").substringBefore("\n        }\n"))
    }

    @Test
    fun theQuestionForAnotherAppIsDrawnOnce() {
        assertEquals(1, app.split("OpenElsewhereOffer(filesTab, openInApp)").size - 1)
        assertEquals(1, source("ui/FileScreens.kt").split("OpenElsewhereSheet(\n            item").size - 1)
    }

    @Test
    fun theNotesPlayerIsTheAudioTabsAndIsFreedWithTheSheet() {
        val sheet = source("ui/RecordingPage.kt").substringAfter("internal fun RecordingSheet(").substringBefore("\n}\n")
        assertTrue("DisposableEffect(player) { onDispose { player.release() } }" in sheet)
        assertTrue("PlayerControls(player, position, lease?.value, item, onPlay = {}, onFavourite = null)" in sheet)
    }
}

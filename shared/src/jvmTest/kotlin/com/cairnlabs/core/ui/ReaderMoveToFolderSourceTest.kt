package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P24.8: the file reader's ⋮ opens the list's own folder picker (the screens cannot run on a JVM, so the wiring is read as text). */
class ReaderMoveToFolderSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private val app = main.resolve("VaultApp.kt").readText().replace("\r\n", "\n")
    private val files = main.resolve("ui/FileScreens.kt").readText().replace("\r\n", "\n")

    @Test
    fun theReadersMenuAndTheListShareOneFolderState() {
        val reader = app.lineSequence().first { "val readerMenu" in it }
        assertTrue("onMoveToFolder = { fileActions.folders.addTo = listOf(it.id) }" in reader)
        assertTrue("folders = fileActions.folders," in app)
    }

    @Test
    fun theAppDrawsTheFolderPickerOnceAndTheListDoesNot() {
        assertEquals(1, app.split("FolderDialogs(fileActions.folders, filesTab)").size - 1)
        assertTrue("FolderDialogs(folders, tab)" !in files)
    }

    /** P24.9 fix: no gallery-level local for the picker; on Android one more local there broke the gallery's first frame. */
    @Test
    fun thePickerStateLivesInTheFileActionsState() {
        assertTrue("val folders = FolderDialogsState()" in files)
        assertTrue("remember(vault) { com.cairnlabs.core.ui.FolderDialogsState() }" !in app)
    }
}

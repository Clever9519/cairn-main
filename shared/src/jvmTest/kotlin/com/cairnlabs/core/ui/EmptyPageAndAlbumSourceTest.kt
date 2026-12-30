package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** P21.18, S25 findings F11 and F12: the wiring that a logic test cannot reach. */
class EmptyPageAndAlbumSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun source(path: String) = main.resolve(path).readText()

    /** P22 B2: the album last shown is kept above the screen (`ListPlaces`), so a change made while it was away counts. */
    @Test
    fun openingOrLeavingAnAlbumStartsTheGridAtItsTop() {
        assertTrue("if (shownAlbum.startsAtTop(albumKey)) grid.requestScrollToItem(0)" in source("ui/GalleryScreen.kt"))
        assertTrue("val albumKey = model.open?.key" in source("ui/GalleryScreen.kt"), "a category and a person as well")
        assertTrue("if (shownFolder.startsAtTop(folder?.id)) files.requestScrollToItem(0)" in source("ui/FileScreens.kt"))
        val app = source("VaultApp.kt")
        assertTrue("shownAlbum = lists.photosAlbum" in app && "shownFolder = lists.filesFolder" in app)
    }

    /** P21.19 F14: both tabs that take rows away while selecting. */
    @Test
    fun photosAndFilesShowTheirTopRowsAgainAfterSelecting() {
        assertTrue(
            "ShowTopRowsAfterSelecting(selecting, { shownGrid.firstVisibleItemIndex }) { shownGrid.requestScrollToItem(0) }" in
                source("ui/GalleryScreen.kt"),
        )
        assertTrue(
            "ShowTopRowsAfterSelecting(selecting, { shownList.firstVisibleItemIndex }) { shownList.requestScrollToItem(0) }" in
                source("ui/FileScreens.kt"),
        )
    }

    @Test
    fun theTabsWithButtonsInTheirEmptyPageAskAboutTheUndoBar() {
        assertTrue("undoShown = model.lastDeleted.isNotEmpty()" in source("ui/GalleryScreen.kt"))
        assertTrue("undoShown = gallery.lastDeleted.isNotEmpty()" in source("ui/AudioScreens.kt"))
        assertTrue("showsEmptyPage(" in source("ui/NoteScreens.kt"))
        val notes = source("VaultApp.kt").substringAfter("NotesScreen(").substringBefore("onOpen =")
        assertTrue("undoShown = model.lastDeleted.isNotEmpty()" in notes)
    }
}

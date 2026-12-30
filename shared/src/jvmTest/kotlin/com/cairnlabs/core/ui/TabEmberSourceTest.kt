package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P36.7: Audio, Files and Notes use the same parts as Photos, so their buttons hide on scroll like its own. */
class TabEmberSourceTest {
    private fun screen(name: String) = File("src/commonMain/kotlin/com/cairnlabs/core/ui/$name.kt").readText()

    @Test
    fun everyTabUsesTheSharedParts() {
        for (name in listOf("AudioScreens", "FileScreens", "NoteScreens")) {
            val text = screen(name)
            // Owner 2026-12-27: the filter sheet on Photos, Audio and Files; Notes keeps its two menus.
            val filter = if (name == "NoteScreens") listOf("EmberListControls(") else listOf("listFilter(", "FilterSheet(", "FilterRow(filter.chosen, filter.button")
            for (part in listOf("rememberFloatingHide(", "EmberChosenBar(", "tabMenu(") + filter) {
                assertTrue(part in text, "$name is missing $part")
            }
        }
        val photos = screen("GalleryScreen") + screen("GalleryFind")
        assertTrue("photosFilter(model, searching)" in photos && "FilterRow(filter.chosen, filter.button" in photos && "FilterSheet(" in photos)
    }

    /** Nothing changes behind the sheet before its button, and closing it any other way changes nothing. */
    @Test
    fun theSheetOnlyChangesTheListWithItsButton() {
        val sheet = screen("FilterSheet").substringAfter("internal fun <S, O> FilterSheet(").substringBefore("\n}\n")
        assertEquals(1, Regex("onDone\\(").findAll(sheet).count())
        assertTrue("{ onDone(newShow, newRange, newOrder) }" in sheet && "enabled = fits > 0 || everything" in sheet)
        assertTrue("onDismiss = onDismiss" in sheet)
    }
}

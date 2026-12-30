package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.7: the ⋮ and the bar while choosing on Audio, Files and Notes. */
class TabEmberTest {
    private val open: () -> Unit = {}
    private val places = TabPlaces(deletedCount = 2, recentlyDeleted = open, storage = open)

    private fun labels(lines: List<Pair<String, (() -> Unit)?>>) = lines.map { it.first }

    @Test
    fun theMenuKeepsOneOrderOnEveryTab() {
        assertEquals(
            listOf("Select", "New folder", "Recently deleted (2)", "Storage", "Settings"),
            labels(tabMenu(open, listOf("New folder" to open), places, "Settings" to open)),
        )
    }

    @Test
    fun insideAFolderThereIsNoStorage() {
        assertEquals(
            listOf("Select", "Rename folder", "Delete folder", "Recently deleted (2)", "Settings"),
            labels(tabMenu(open, listOf("Rename folder" to open, "Delete folder" to open), places, "Settings" to open, inFolder = true)),
        )
    }

    @Test
    fun aPlaceThatCannotBeOpenedNowHasNoAction() {
        val lines = tabMenu(null, emptyList(), TabPlaces(), "Settings" to open)
        assertEquals(listOf("Select", "Recently deleted", "Storage", "Settings"), labels(lines))
        assertNull(lines[0].second)
        assertNull(lines[1].second)
        assertNull(lines[2].second)
    }

    @Test
    fun eachTabHasItsOwnBar() {
        assertEquals(listOf("Share", "Favourite", "Delete"), audioActions(1, false, false, open, open, open).map { it.label })
        assertEquals(listOf("Share", "Favourite", "Folder", "Delete"), filesActions(1, false, "Move to folder", open, open, open, open).map { it.label })
        assertEquals(listOf("Delete"), notesActions(1, false, open).map { it.label })
    }

    @Test
    fun nothingChosenTurnsTheBarOff() {
        assertTrue(audioActions(0, false, false, open, open, open).none { it.enabled })
        assertTrue(filesActions(0, false, "Move to folder", open, open, open, open).none { it.enabled })
        assertTrue(notesActions(0, false, open).none { it.enabled })
    }

    @Test
    fun aDeleteUnderWayCannotBeStartedAgain() {
        assertFalse(audioActions(1, false, true, open, open, open).last().enabled)
        assertFalse(notesActions(1, true, open).single().enabled)
    }

    @Test
    fun theStarSaysWhatItWillDo() {
        assertEquals("Add to favourites", audioActions(1, false, false, open, open, open)[1].description)
        assertEquals("Remove from favourites", filesActions(1, true, "Move to folder", open, open, open, open)[1].description)
    }
}

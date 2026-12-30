package com.cairnlabs.core.ui

import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Categories and people as albums, and the keyboard in search (docs/SMART_SCREENS_SPEC.md, 2026-12-26): the wiring a logic test cannot reach. */
class SmartAlbumsSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun source(path: String) = main.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun aFingersScrollPutsTheKeyboardAwayAndTheAppsDoesNot() {
        assertTrue(scrollHidesKeyboard(NestedScrollSource.UserInput, -4f) && scrollHidesKeyboard(NestedScrollSource.UserInput, 4f))
        assertFalse(scrollHidesKeyboard(NestedScrollSource.SideEffect, -4f), "a fling's own movement, or the app's")
        assertFalse(scrollHidesKeyboard(NestedScrollSource.UserInput, 0f), "a row moved sideways")
    }

    @Test
    fun bothSearchFieldsTakeTheKeyboardOnlyWhenAskedAndTheSearchKeyPutsItAway() {
        val bar = source("ui/SearchBar.kt")
        assertEquals(2, Regex("requestFocus\\(\\)").findAll(bar).count())
        assertEquals(2, Regex("if \\(takesKeyboard\\(\\)\\) runCatching \\{ focus\\.requestFocus\\(\\) \\}").findAll(bar).count())
        assertEquals(2, Regex("KeyboardActions\\(onSearch = \\{ away\\(\\) \\}\\)").findAll(bar).count())
        assertTrue("takesKeyboard = search::takesKeyboard" in bar)
        // Putting it away never closes the search or touches its words.
        val away = bar.substringAfter("internal fun rememberKeyboardAway()").substringBefore("\n}\n")
        assertTrue("keyboard?.hide()" in away && "focus.clearFocus()" in away && "query" !in away && "lose()" !in away)
        // Every tab's results.
        for (tab in listOf("Gallery", "Audio", "File", "Note")) {
            assertTrue("aboveKeyboard(" in main.resolve("ui").listFiles()!!.filter { it.name.startsWith(tab) }.joinToString { it.readText() }, tab)
        }
    }

    @Test
    fun aCategoryOrPersonHasNoSearchField() {
        val grid = source("ui/GalleryScreen.kt")
        assertTrue("val searchOpen = search?.open == true && smart == null" in grid)
        assertTrue("val searching = searchOpen && !selecting" in grid)
        assertTrue("if (search != null && !search.open && smart == null)" in grid, "nor a button for one")
        assertFalse("requestFocus" in grid)
        val app = source("VaultApp.kt")
        assertTrue("OpenAlbum.Category(name, ids)" in app && "OpenAlbum.Person(person)" in app)
        val effect = app.substringAfter("private fun GalleryParts.SmartSearchEffects(").substringBefore("ask.shown()")
        assertFalse("openSearch()" in effect)
    }

    /** What lists albums to choose from lists the owner's own. */
    @Test
    fun pickersOfferOwnAlbumsOnly() {
        val users = main.walk().filter { it.extension == "kt" && Regex("\\bmodel\\.row\\b").containsMatchIn(it.readText()) }.map { it.name }.toSet()
        assertEquals(setOf("AlbumScreens.kt", "GalleryScreen.kt"), users)
        val albums = source("ui/AlbumScreens.kt")
        assertFalse("model.row" in albums.substringAfter("fun AddToAlbumDialog(").substringBefore("\n}\n"))
    }

    /** The name box and "Choose thumbnail": kept in memory for the open page only, so neither survives a lock. */
    @Test
    fun theNameBoxAndTheChooserNeverSurviveALock() {
        val grid = source("ui/GalleryScreen.kt")
        assertTrue("var renamingPerson by remember(model.open?.key) { mutableStateOf(false) }" in grid)
        assertTrue("var choosingThumb by remember(model.open?.key) { mutableStateOf(false) }" in grid)
        assertTrue("ChooseThumbPage(model, thumbChoices, smart.name, chosen = model.chosenThumb != null" in grid)
        val page = source("ui/ChooseThumbPage.kt")
        assertTrue("EmberFullPage(onClosed)" in page, "a window of the app: secure, takes Back, goes with its screen")
        assertTrue("GridCells.Fixed(3)" in page && "choosable = false" in page)
        assertFalse("rememberSaveable" in page)
    }

    @Test
    fun theSymbolIsBesideTheTitleAndOnTheCards() {
        val albums = source("ui/AlbumScreens.kt")
        assertEquals(1, Regex("if \\(tile\\.smart\\) SmartBadge\\(").findAll(albums).count(), "the old look's cards")
        // The new look (Owner 2026-12-27): the symbol is on the two folders, which hold every person and category.
        val row = albums.substringAfter("private fun EmberAlbumRow(").substringBefore("\n}\n")
        assertTrue("model.row.filter { !it.smart }" in row)
        assertEquals(listOf("PeopleText.TITLE", "SmartText.CATEGORIES"), Regex("FolderCard\\(([A-Za-z.]+), smart").findAll(row).map { it.groupValues[1] }.toList())
        assertTrue(row.indexOf("folder-people") < row.indexOf("model.row") && row.indexOf("model.row") < row.indexOf("NewAlbumCard("), "folders, own albums, New album")
        assertTrue("SmartBadge(" in albums.substringAfter("fun <T> FolderCard(").substringBefore("\n}\n"))
        assertTrue("if (smart) SmartMark(" in source("ui/GalleryEmber.kt"))
        assertTrue("smart != null) SmartMark(" in source("ui/GalleryScreen.kt"))
    }
}

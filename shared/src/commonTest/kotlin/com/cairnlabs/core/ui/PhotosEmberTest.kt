package com.cairnlabs.core.ui

import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.6: what the Photos tab's new controls show and do. */
class PhotosEmberTest {

    private fun lines(ember: Boolean, inAlbum: Boolean, hasItems: Boolean = true): List<String> = photosMenu(
        ember = ember,
        inAlbum = inAlbum,
        select = if (hasItems) ({}) else null,
        selectAll = if (hasItems) ({}) else null,
        newAlbum = {},
        renameAlbum = {},
        deleteAlbum = {},
        recentlyDeleted = "Recently deleted (2)" to {},
        storage = {},
        settings = "Settings" to {},
    ).filter { it.second != null }.map { it.first }

    @Test
    fun theMenuOnPhotos() {
        assertEquals(listOf("Select", "Select all", "New album", "Recently deleted (2)", "Storage", "Settings"), lines(ember = true, inAlbum = false))
        assertEquals(listOf("New album", "Recently deleted (2)", "Storage", "Settings"), lines(ember = true, inAlbum = false, hasItems = false))
        assertEquals(listOf("Select all", "Recently deleted (2)", "Storage", "Settings"), lines(ember = false, inAlbum = false), "the old look as it was")
    }

    @Test
    fun theMenuInAnAlbum() {
        assertEquals(listOf("Select", "Select all", "Rename album", "Delete album", "Recently deleted (2)", "Settings"), lines(ember = true, inAlbum = true))
        assertEquals(listOf("Select all", "Rename album", "Delete album", "Recently deleted (2)", "Settings"), lines(ember = false, inAlbum = true))
    }

    @Test
    fun aFilterInUseHasItsX() {
        assertFalse(filterClearShown(GalleryFilter()))
        assertTrue(filterClearShown(GalleryFilter(kind = GalleryKind.PHOTOS)))
        assertTrue(filterClearShown(GalleryFilter(kind = GalleryKind.VIDEOS)))
        assertTrue(filterClearShown(GalleryFilter(favouritesOnly = true)))
    }

    @Test
    fun theFloatingButtonsStepAsideOnTheWayDown() {
        assertTrue(buttonsHidden(false, -20f))
        assertFalse(buttonsHidden(true, 20f))
        assertTrue(buttonsHidden(true, 0f), "standing still changes nothing")
        assertFalse(buttonsShown(hidden = true, canScrollBack = true, screenReader = false))
        assertTrue(buttonsShown(hidden = true, canScrollBack = false, screenReader = false), "at the top, or a page that cannot scroll")
        assertTrue(buttonsShown(hidden = true, canScrollBack = true, screenReader = true))
        assertTrue(buttonsShown(hidden = false, canScrollBack = true, screenReader = false))
    }

    @Test
    fun choosingOffersAllThenNone() {
        assertEquals("Select all", choosingAllLabel(everything = false))
        assertEquals("Select none", choosingAllLabel(everything = true))
    }

    @Test
    fun threeAcrossOnAPhoneAndTilesOfOneSize() {
        assertEquals(3, photoColumns(available = 1064, spacing = 5, wide = 1575, min = 231))
        assertEquals(3, photoColumns(available = 704, spacing = 4, wide = 1350, min = 198))
        assertEquals(0, photoColumns(available = 1800, spacing = 5, wide = 1575, min = 231) % 2)
        assertEquals(1, equalCells(1064, 5, 3).distinct().size)
    }

    @Test
    fun overAVideoTheUndoBarLeavesTheSeekBar() {
        assertTrue(undoSpot(cameraOrScan = false, overViewer = true, overVideo = true).top)
        assertFalse(undoSpot(cameraOrScan = false, overViewer = true).top)
    }

    @Test
    fun theViewersDateFollowsTheClock() {
        assertEquals("22 Dec 2026, 02:27", clockStamp("22 Dec 2026, 02:27", is24 = true))
        assertEquals("22 Dec 2026, 2:27 am", clockStamp("22 Dec 2026, 02:27", is24 = false))
        assertEquals("22 Dec 2026, 12:05 am", clockStamp("22 Dec 2026, 00:05", is24 = false))
        assertEquals("22 Dec 2026, 12:05 pm", clockStamp("22 Dec 2026, 12:05", is24 = false))
        assertEquals("22 Dec 2026, 11:59 pm", clockStamp("22 Dec 2026, 23:59", is24 = false))
    }
}

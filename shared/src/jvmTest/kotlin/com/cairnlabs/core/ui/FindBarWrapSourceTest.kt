package com.cairnlabs.core.ui

import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryKind
import com.cairnlabs.core.gallery.GallerySort
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P32.5–P32.6: the Photos tab's find bar. P32.5 made it wrap instead of scrolling sideways; P32.6 (Owner) made it
 * three chips: Show (All, Photos, Videos, Favourites), Albums + while there are no albums, and the order, which starts
 * on Date added, newest first.
 */
class FindBarWrapSourceTest {

    /** Line endings vary with the checkout; the patterns below use \n. */
    private fun File.text(): String = readText().replace("\r\n", "\n")

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private val find = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/GalleryFind.kt").text()
    private val bar = find.substringAfter("internal fun FindBar(").substringBefore("\n}\n")

    @Test
    fun theChipsWrapAndNeverScrollSideways() {
        assertTrue("FlowRow(" in bar, "the chips flow onto a new line when the row is full")
        assertFalse("horizontalScroll" in bar, "nothing in the find bar sits off-screen")
        assertFalse("LazyRow" in bar)
    }

    @Test
    fun showThenAlbumsThenTheOrder() {
        val show = bar.indexOf("show.label")
        val albums = bar.indexOf("ALBUMS_CHIP")
        val sort = bar.indexOf("sortChipLabel(")
        assertTrue(show in 0 until albums && albums < sort, "Show, then Albums +, then the order")
        assertFalse("FavouritesChip(" in bar, "Favourites is in the Show menu, not a chip of its own")
        assertFalse("GalleryKind.entries" in bar, "no chip per kind")
        assertFalse("QuietAction(\"Clear\"" in bar, "All in the Show menu clears it")
        assertTrue("for (choice in FindShow.entries)" in bar && "for (sort in SORT_MENU)" in bar)
    }

    @Test
    fun theShowMenuIsOneChoiceAtATime() {
        assertEquals(listOf("All", "Photos", "Videos", "Favourites"), FindShow.entries.map { it.label })
        for (show in FindShow.entries) {
            val (kind, favourites) = findShowFilter(show)
            assertEquals(show, findShowOf(GalleryFilter(kind = kind, favouritesOnly = favourites)))
        }
        assertEquals(GalleryKind.ALL to true, findShowFilter(FindShow.FAVOURITES), "every favourite, photo or video")
        assertEquals(FindShow.ALL, findShowOf(GalleryFilter()))
    }

    @Test
    fun theOrderStartsOnDateAddedNewestFirst() {
        assertEquals(GallerySort.ADDED_NEWEST, GallerySort.DEFAULT)
        assertEquals(GallerySort.DEFAULT, SORT_MENU.first(), "the default heads the menu")
        assertEquals(GallerySort.entries.toSet(), SORT_MENU.toSet())
        assertEquals("Newest", sortChipLabel(GallerySort.DEFAULT))
        assertTrue("selected = model.sort != GallerySort.DEFAULT" in bar, "the chip lights up only off the default")
    }
}

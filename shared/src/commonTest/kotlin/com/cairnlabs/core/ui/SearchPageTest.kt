package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.find.ResultRun
import com.cairnlabs.core.find.SearchGroup
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.colour.Colours
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.ember.GroupPos
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The new look's search page (Owner 2026-12-27): what it lists, in what order, and what it says. */
class SearchPageTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun item(type: Long = ItemV2.MEDIA_PHOTO, title: String = "", preview: String = "", noteKind: Long = 0) =
        ItemV2(ObjectId.random(), ObjectId.random(), type, "x/y", 10, 1, 1, title = title, preview = preview, noteKind = noteKind)

    private fun photos(n: Int) = List(n) { item() }

    private fun cells(
        all: String? = null,
        runs: List<ResultRun> = emptyList(),
        categories: List<OpenAlbum.Category> = emptyList(),
        others: Map<SearchGroup, List<ItemV2>> = emptyMap(),
        lessLikely: Int = 0,
        unread: Int = 0,
        pending: Boolean = false,
        columns: Int = 4,
        inCloud: Int = 0,
    ) = searchCells(all, runs, categories, { 7 }, others, lessLikely, unread, pending, columns, inCloud)

    private fun shape(cells: List<SearchCell>) = cells.map {
        when (it) {
            is SearchCell.Head -> "head ${it.title} ${it.count}" + if (it.seeAll) " all" else ""
            is SearchCell.Photo -> "p"
            is SearchCell.Less -> "less ${it.count}"
            is SearchCell.Other -> "row ${it.pos}"
            is SearchCell.Nothing -> "nothing"
            is SearchCell.InCloud -> "cloud ${it.count} ${it.others}"
            is SearchCell.NotRead -> "not read ${it.count}"
        }
    }

    private fun run(group: SearchGroup, items: List<ItemV2>) = ResultRun(group.key, group.title, items)

    /** What matches only in the backup is said, and never "Nothing matches" over it. */
    @Test
    fun matchesOnlyInTheCloudAreSaid() {
        assertEquals(listOf("nothing"), shape(cells()))
        assertEquals(listOf("cloud 3 false"), shape(cells(inCloud = 3)))
        assertEquals(listOf("head In names 1", "p", "cloud 3 true").drop(1), shape(cells(runs = listOf(run(SearchGroup.NAME, photos(1))), inCloud = 3)).drop(1))
        assertEquals(emptyList(), shape(cells(pending = true, inCloud = 3)), "not before the search is over")
        assertEquals("3 in the encrypted cloud.", CloudListText.found(3, false, false))
        assertEquals("3 more in the encrypted folder.", CloudListText.found(3, true, true))
    }

    @Test
    fun peopleThenCategoriesThenPhotosThenTheRest() {
        val maya = OpenAlbum.Person(PersonShown(emptyList(), null), emptySet(), "person:0")
        val found = cells(
            runs = listOf(ResultRun("person:0", "Maya", photos(9), maya), run(SearchGroup.TEXT, photos(3)), run(SearchGroup.OBJECTS, photos(9)), run(SearchGroup.NAME, photos(5))),
            categories = listOf(OpenAlbum.Category("Food", emptySet(), "category:0")),
            others = mapOf(SearchGroup.AUDIO to listOf(item(ItemV2.MEDIA_AUDIO)), SearchGroup.NOTES to List(3) { item(ItemV2.MEDIA_NOTE) }),
            lessLikely = 2,
            unread = 65,
        )
        val expected = listOf("head Maya 9 all") + List(4) { "p" } +
            "head Food 7 all" +
            "head Text in photos 3" + List(3) { "p" } +
            "head Objects in photos 9 all" + List(8) { "p" } + "less 2" +
            "head Photos by name 5 all" + List(4) { "p" } +
            "head Notes 3 all" + "row First" + "row Last" +
            "head Audio 1" + "row Single" +
            "not read 65"
        assertEquals(expected, shape(found))
        assertEquals(found.size, found.map { it.key }.distinct().size, "each cell has its own key")
    }

    @Test
    fun aWiderWindowShowsMoreInARow() {
        val found = cells(runs = listOf(run(SearchGroup.COLOURS, photos(20))), columns = 8)
        assertEquals(16, found.count { it is SearchCell.Photo })
        assertEquals(listOf(4, 4, 6, 6, 8), listOf(320.dp, 600.dp, 601.dp, 840.dp, 900.dp).map(::searchColumns))
    }

    @Test
    fun aPhotosIndexIsItsCell() {
        val items = photos(6)
        val found = cells(runs = listOf(run(SearchGroup.TEXT, items.take(2)), run(SearchGroup.OBJECTS, items.drop(2))))
        assertEquals(1, searchCellIndex(found, items[0].id))
        assertEquals(4, searchCellIndex(found, items[2].id))
        assertNull(searchCellIndex(found, ObjectId.random()))
    }

    @Test
    fun nothingFoundWaitsForPhotosToBeLookedAt() {
        assertTrue(cells(pending = true, unread = 3).isEmpty())
        assertEquals(listOf("nothing", "not read 3"), shape(cells(unread = 3, others = mapOf(SearchGroup.FILES to emptyList()))))
    }

    @Test
    fun oneGroupsSeeAllListsEveryRow() {
        val files = List(30) { item(ItemV2.MEDIA_FILE) }
        val found = cells(all = "files", others = mapOf(SearchGroup.FILES to files, SearchGroup.NOTES to listOf(item(ItemV2.MEDIA_NOTE))), unread = 4)
        assertEquals("head Files 30", shape(found).first())
        assertEquals(31, found.size)
        assertEquals(GroupPos.Last, (found.last() as SearchCell.Other).pos)
        assertTrue(cells(all = "audio").isEmpty())
    }

    @Test
    fun aNoteWithoutATitleShowsItsWords() {
        assertEquals("Trip" to "pack bags", searchNoteRow(item(title = "Trip", preview = "pack\n\nbags")))
        assertEquals("pack bags" to null, searchNoteRow(item(preview = "pack\nbags")))
        assertEquals("milk, eggs" to null, searchNoteRow(item(preview = "☑ milk\n☐ eggs", noteKind = NoteKind.CHECKLIST)))
        assertEquals(SearchText.EMPTY_NOTE to null, searchNoteRow(item()))
    }

    @Test
    fun aFilesLineEndsInTheDate() =
        assertEquals("Opens in another app · 12 Nov", searchFileLine(item(ItemV2.MEDIA_FILE), FileKind.OTHER, "12 Nov"))

    @Test
    fun theSentences() {
        assertEquals(listOf("Nothing matches", "1 result", "12 results"), listOf(0, 1, 12).map(SearchText::results))
        assertEquals("See all, Notes", SearchText.seeAll("Notes"))
        assertTrue(SearchText.COLOURS.all { it in Colours.NAMES }, "each oval is a word the colour search knows")
        val on = SmartSearchUi(on = true, status = "1 of 2 photos ready", onOpen = {})
        assertEquals(SearchText.HINT, searchHint(on, ember = true))
        assertEquals("Search notes and names", searchHint(null, ember = true))
        assertTrue(searchHint(on).startsWith("Smart search"), "the old look's is as it was")
    }
}

package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.photo.MeaningHits
import com.cairnlabs.core.ui.SearchText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPhone's one search page: the groups, "see all", a late answer, and what the lock drops. */
class IphoneSearchTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun forget() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
    }

    private val later = ArrayList<() -> Unit>()
    private val meanings = ArrayList<Pair<List<String>, () -> Unit>>()
    private val notes = ArrayList<Pair<List<String>, (MeaningHits?) -> Unit>>()
    private var on: Map<SearchKind, Int> = emptyMap()
    private var smartOn = false
    private var offered: List<OpenAlbum.Smart> = emptyList()

    private fun page(c: CloudVault) = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { emptyList() },
        toTap = { offered },
        features = { on },
        anySmartOn = { smartOn },
        later = { _, block -> later += block },
        meaning = { terms, done -> meanings += terms to done },
        noteText = { terms, done -> notes += terms to done },
        is24Hour = { true },
    )

    private fun settle() {
        later.toList().also { later.clear() }.forEach { it() }
        meanings.toList().also { meanings.clear() }.forEach { it.second() }
        notes.toList().also { notes.clear() }.forEach { it.second(null) }
    }

    @Test
    fun theGroupsWithTheirCountsAndSeeAll() {
        val c = CloudVault()
        repeat(10) { c.add(caption = "red") }
        repeat(3) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf") }
        c.add(ItemV2.MEDIA_AUDIO, name = "red talk")
        c.add(caption = "blue")
        val page = page(c)
        page.type("red")
        assertTrue(page.pending)
        assertNull(page.announcement(4))
        settle()
        val sections = page.sections(4)
        assertEquals(listOf("photos", "files", "audio"), sections.map { it.kind })
        assertEquals(listOf(10, 3, 1), sections.map { it.count })
        assertEquals(4, sections[0].photos.size)
        assertTrue(sections[0].seeAll)
        assertEquals(2, sections[1].rows.size)
        assertTrue(sections[1].seeAll)
        assertEquals("file", sections[1].rows[0].kind)
        assertEquals("audio", sections[2].rows.single().kind)
        assertEquals("14 results", page.announcement(4))
        assertNull(page.nothingTitle(4))

        page.seeAll(sections[0].key)
        assertEquals(10, page.sections(4).single().photos.size)
        assertTrue(page.leaveAll())
        page.seeAll(sections[1].key)
        assertEquals(3, page.sections(4).single().rows.size)
        assertTrue(page.leaveAll())
        c.vault.lock()
    }

    @Test
    fun nothingMatchesOnlyOnceEverythingAnswered() {
        val c = CloudVault()
        c.add(caption = "blue")
        val page = page(c)
        page.type("zebra")
        assertNull(page.nothingTitle(4))
        settle()
        assertEquals("Nothing matches", page.nothingTitle(4))
        assertEquals(SearchText.NOTHING_OFF, page.nothingBody)
        c.vault.lock()
    }

    @Test
    fun aLateAnswerDoesNotReplaceANewerSearch() {
        val c = CloudVault()
        val note = c.add(ItemV2.MEDIA_NOTE)
        val page = page(c)
        page.type("alpha")
        later.removeAt(0).invoke()
        val old = notes.removeAt(0)
        page.type("beta")
        later.removeAt(0).invoke()
        notes.removeAt(0).second(MeaningHits(listOf("beta"), listOf(note.id)))
        old.second(MeaningHits(listOf("alpha"), emptyList()))
        assertEquals(listOf("beta"), ItemSearch.noteText?.terms)
        assertEquals("notes", page.sections(4).single().kind)
        c.vault.lock()
    }

    @Test
    fun beforeTypingTheIntroOrThePeopleCategoriesColoursAndWhatIsNotReadYet() {
        val c = CloudVault()
        val photo = c.add()
        val page = page(c)
        assertEquals(SearchText.INTRO_TITLE, page.start.introTitle)
        on = mapOf(SearchKind.COLOURS to 3)
        smartOn = true
        offered = listOf(OpenAlbum.Category("Dogs", setOf(photo.id), "category:0"))
        val start = page.start
        assertNull(start.introTitle)
        assertEquals(photo.id.toHex(), start.categories.single().cover)
        assertEquals(SearchText.COLOURS, start.colours)
        assertEquals("3 photos not read yet", start.notReadLine)
        assertEquals("Dogs", assertNotNull(page.smartOf(start.categories.single().key)).name)
        c.vault.lock()
    }

    @Test
    fun closingDropsTheWordsAndWhatTheyFound() {
        val c = CloudVault()
        c.add(caption = "red")
        val page = page(c)
        page.type("red")
        later.removeAt(0).invoke()
        val waiting = notes.removeAt(0)
        ItemSearch.meaning = MeaningHits(listOf("red"), emptyList())
        page.close()
        waiting.second(MeaningHits(listOf("red"), emptyList()))
        assertEquals("", page.query)
        assertNull(ItemSearch.meaning)
        assertNull(ItemSearch.noteText)
        assertTrue(page.sections(4).isEmpty())
        page.type("blue")
        assertEquals("", page.query)
        c.vault.lock()
    }

    @Test
    fun theViewerGetsEveryPhotoFoundNotOnlyTheDrawnOnes() {
        val c = CloudVault()
        repeat(10) { c.add(caption = "red") }
        val page = page(c)
        page.type("red")
        settle()
        assertEquals(4, page.sections(4).single().photos.size)
        assertEquals(10, page.everyPhoto(4).size)
        c.vault.lock()
    }

    @Test
    fun thePhotosTabsFindIsPutBackWhenThePageGoesAlsoAfterALateAnswer() {
        val c = CloudVault()
        c.add(caption = "red")
        val earlier = MeaningHits(listOf("dog"), emptyList())
        ItemSearch.meaning = earlier
        val page = page(c)
        page.type("red")
        later.removeAt(0).invoke()
        // As the host does: it writes its answer, then calls back.
        ItemSearch.meaning = MeaningHits(listOf("red"), emptyList())
        page.close()
        assertTrue(ItemSearch.meaning === earlier)
        ItemSearch.meaning = MeaningHits(listOf("red"), emptyList())
        meanings.removeAt(0).second()
        assertTrue(ItemSearch.meaning === earlier)
        c.vault.lock()
    }

    @Test
    fun nothingIsPutBackAfterALock() {
        val c = CloudVault()
        ItemSearch.meaning = MeaningHits(listOf("dog"), emptyList())
        val page = page(c)
        page.type("red")
        page.close(locked = true)
        assertNull(ItemSearch.meaning)
        c.vault.lock()
    }

    @Test
    fun aPersonsOrCategorysPageFindsThemInANewPageBeforeItHasDrawn() {
        val c = CloudVault()
        val photo = c.add()
        offered = listOf(OpenAlbum.Category("Dogs", setOf(photo.id), "category:0"))
        assertEquals("Dogs", page(c).smartOf("category-category:0")?.name)
        assertNull(page(c).smartOf("category-category:1"))
        c.vault.lock()
    }

    @Test
    fun theTabsFiltersNarrowTheResultsAndTheOrderHolds() {
        val c = CloudVault()
        val photo = c.add(name = "red b", caption = "red")
        val other = c.add(name = "red a", size = 900, caption = "red")
        val file = c.add(ItemV2.MEDIA_FILE, name = "red.pdf")
        c.vault.setFavourite(listOf(other.id), true)
        val page = page(c)
        page.type("red")
        settle()
        fun photos() = page.sections(4).filter { it.kind == "photos" }.flatMap { it.photos }
        assertEquals(listOf(other.id.toHex(), photo.id.toHex()), photos())
        page.chooseSort(IphoneSearchSort.OLDEST.ordinal)
        assertEquals(listOf(photo.id.toHex(), other.id.toHex()), photos())
        page.chooseSort(IphoneSearchSort.NAME.ordinal)
        assertEquals(listOf(other.id.toHex(), photo.id.toHex()), photos())
        page.showFavouritesOnly(true)
        assertEquals(listOf(other.id.toHex()), page.everyPhoto(4))
        assertEquals(1, page.sections(4).size)
        page.showFavouritesOnly(false)
        page.chooseKind(IphoneSearchKind.PDFS.ordinal)
        assertEquals(listOf(file.id.toHex()), page.sections(4).single().rows.map { it.key })
        assertTrue(page.narrowed)
        c.vault.lock()
    }

    @Test
    fun aSearchCanBeHeldToAnAlbumOrAFolder() {
        val c = CloudVault()
        val inside = c.add(caption = "red")
        c.add(caption = "red")
        val album = c.vault.createAlbum("Trip", c.ms).id
        c.vault.addToAlbum(album, listOf(inside.id))
        val page = page(c)
        assertEquals(listOf("Trip"), page.places.map { it.name })
        page.type("red")
        settle()
        assertEquals(2, page.everyPhoto(4).size)
        page.choosePlace(album.toHex())
        assertEquals(listOf(inside.id.toHex()), page.everyPhoto(4))
        c.vault.lock()
    }

    @Test
    fun selectAllTakesEverythingFoundAndNotesAreNotShared() {
        val c = CloudVault()
        repeat(10) { c.add(caption = "red") }
        repeat(3) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf") }
        val note = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        val page = page(c)
        page.type("red")
        settle()
        page.select(true)
        page.selectAll(4)
        val chosen = page.chosenKeys(4)
        // Four photos, two files and the note are drawn.
        assertEquals(7, chosen.size)
        assertEquals(false, page.canShare(chosen))
        page.toggle(note.id.toHex())
        assertTrue(page.canShare(page.chosenKeys(4)))
        assertEquals(false, page.allFiles(page.chosenKeys(4)))
        page.chooseKind(IphoneSearchKind.FILES.ordinal)
        page.selectAll(4)
        assertTrue(page.allFiles(page.chosenKeys(4)))
        page.select(false)
        assertTrue(page.chosenKeys(4).isEmpty())
        c.vault.lock()
    }

    @Test
    fun aMarkSaysTheKindAndTheFavourite() {
        val c = CloudVault()
        val photo = c.add()
        c.vault.setFavourite(listOf(photo.id), true)
        val mark = assertNotNull(page(c).mark(photo.id.toHex()))
        assertTrue(mark.label.startsWith("Photo, ") && mark.label.endsWith(", favourite"), mark.label)
        assertTrue(mark.favourite)
        c.vault.lock()
    }

    @Test
    fun longestFirstAndByTheDateTaken() {
        val c = CloudVault()
        fun recording(taken: Long, ms: Long): String {
            val item = c.add(ItemV2.MEDIA_AUDIO, name = "red")
            c.save { m -> m.copy(items = m.items.map { if (it.id == item.id) it.copy(createdAt = taken, durationMs = ms) else it }) }
            return item.id.toHex()
        }
        val old = recording(taken = 1_000, ms = 90_000)
        val new = recording(taken = 2_000, ms = 5_000)
        val page = page(c)
        page.type("red")
        settle()
        fun found() = page.sections(4).single().rows.map { it.key }
        page.chooseSort(IphoneSearchSort.TAKEN_NEWEST.ordinal)
        assertEquals(listOf(new, old), found())
        page.chooseSort(IphoneSearchSort.TAKEN_OLDEST.ordinal)
        assertEquals(listOf(old, new), found())
        page.chooseSort(IphoneSearchSort.LONGEST.ordinal)
        assertEquals(listOf(old, new), found())
        c.vault.lock()
    }

    @Test
    fun journalEntriesAmongTheNotesOfferTheCalendar() {
        val c = CloudVault()
        val note = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        val page = page(c)
        page.type("red")
        settle()
        assertEquals(false, page.sections(4).single().journal)
        c.save { m -> m.copy(items = m.items.map { if (it.id == note.id) it.copy(noteKind = NoteKind.JOURNAL, journalDay = 20_000) else it }) }
        page.refresh()
        assertTrue(page.sections(4).single().journal)
        c.vault.lock()
    }

    /**
     * Why: photos inside one row of a SwiftUI list are not lazy, so See All on thousands would make every tile and open
     * every preview at once, and the holds of one row's photos are not told apart, which matters for Delete.
     */
    @Test
    fun aPageWithPhotosIsNeverAList() {
        val c = CloudVault()
        repeat(10) { c.add(caption = "red") }
        c.add(ItemV2.MEDIA_FILE, name = "red.pdf")
        val page = page(c)
        page.type("red")
        settle()
        assertEquals(false, page.usesList(4))
        val photos = page.sections(4).first { it.photos.isNotEmpty() }
        page.seeAll(photos.key)
        assertEquals(false, page.usesList(4))
        page.leaveAll()
        page.seeAll(page.sections(4).first { it.rows.isNotEmpty() }.key)
        assertTrue(page.usesList(4))
        page.leaveAll()
        page.chooseKind(IphoneSearchKind.FILES.ordinal)
        assertTrue(page.usesList(4))
        c.vault.lock()
    }

    private fun drawn(page: IphoneSearch, columns: Int = 4) =
        page.sections(columns).flatMap { s -> s.photos + s.rows.map { it.key } }

    /** Owner, 2026-12-30: what is chosen stays chosen over See All, new words and a filter, and is counted, also where the page does not show it. */
    @Test
    fun whatIsChosenStaysAndIsCounted() {
        val c = CloudVault()
        repeat(5) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf", caption = "other") }
        val page = page(c)
        page.type("red")
        settle()
        page.select(true)
        page.seeAll("files")
        val fifth = drawn(page).last()
        page.toggle(fifth)
        page.leaveAll()
        assertEquals(listOf(fifth), page.chosenKeys(4), "leaving See All")
        val first = drawn(page).first()
        page.toggle(first)
        page.seeAll("files")
        assertEquals(setOf(first, fifth), page.chosenKeys(4).toSet(), "entering See All")
        assertEquals(2, page.chosenKeys(4).size, "entering See All")
        page.leaveAll()
        fun stays(why: String, change: () -> Unit) {
            page.select(true)
            val one = drawn(page).first()
            page.toggle(one)
            assertEquals(1, page.chosenKeys(4).size)
            change()
            page.type("red")
            settle()
            assertEquals(listOf(one), page.chosenKeys(4), why)
            page.chooseKind(0)
            page.showFavouritesOnly(false)
            page.showWithNoteOnly(false)
        }
        stays("new words") { page.type("other") }
        stays("kind") { page.chooseKind(IphoneSearchKind.FILES.ordinal) }
        stays("favourites") { page.showFavouritesOnly(true); page.showFavouritesOnly(false) }
        stays("note") { page.showWithNoteOnly(true); page.showWithNoteOnly(false) }
        stays("album") { page.choosePlace(null) }
        page.selectAll(4)
        assertEquals(drawn(page).toSet(), page.chosenKeys(4).toSet())
        // Fewer across after a fold: only what is still drawn counts.
        assertTrue(drawn(page, 2).containsAll(page.chosenKeys(2)))
        c.vault.lock()
    }

    @Test
    fun theTilesAreNotIndexedOncePerKey() {
        val c = CloudVault()
        repeat(40) { c.add() }
        val page = page(c)
        val keys = c.vault.items.map { it.id.toHex() }
        keys.forEach { assertNotNull(page.mark(it)) }
        assertEquals(1, page.indexed)
        c.add()
        page.mark(keys.first())
        assertEquals(2, page.indexed, "again once the vault has changed")
        c.vault.lock()
    }

    @Test
    fun whatAnItemIsCalledByItsKind() {
        val c = CloudVault()
        val recording = c.add(ItemV2.MEDIA_AUDIO)
        val file = c.add(ItemV2.MEDIA_FILE, name = "a.pdf")
        val photo = c.add(name = "b.jpg")
        assertEquals("Recording 1", IphoneNaming.shown(recording) { "Recording 1" })
        assertEquals("a.pdf", IphoneNaming.shown(file) { "no" })
        assertNull(IphoneNaming.renamed(file, "  "), "a file keeps its name")
        assertEquals("", IphoneNaming.renamed(recording, " "), "a recording goes back to its automatic name")
        assertEquals("", IphoneNaming.renamed(photo, ""))
        assertEquals("c.pdf", IphoneNaming.renamed(file, "c.pdf"))
        c.vault.lock()
    }

    @Test
    fun onATimerAndDatesNarrowAsOnTheGrid() {
        val c = CloudVault()
        val timed = c.add(caption = "red")
        val old = c.add(caption = "red")
        c.save { m ->
            m.copy(items = m.items.map {
                if (it.id == timed.id) it.copy(deleteAfter = c.ms + 86_400_000L) else if (it.id == old.id) it.copy(addedAt = 0L) else it
            })
        }
        val page = page(c)
        page.type("red")
        settle()
        assertEquals(2, page.everyPhoto(4).size)
        page.showOnTimerOnly(true)
        assertEquals(listOf(timed.id.toHex()), page.everyPhoto(4))
        page.showOnTimerOnly(false)
        val dates = IphoneSearchDates(page)
        assertEquals(2, dates.months.size)
        val first = dates.months.first().ordinal
        dates.apply(first, first)
        assertEquals(listOf(old.id.toHex()), page.everyPhoto(4))
        assertTrue(page.narrowed)
        assertEquals(-1, IphoneSearchDates(page(c)).from)
        page.showEverything()
        assertEquals(2, page.everyPhoto(4).size)
        c.vault.lock()
    }

    @Test
    fun aDragChoosesTheTilesUpToTheFingerAndGivesBackWhatItLeft() {
        val c = CloudVault()
        repeat(4) { c.add(caption = "red") }
        val page = page(c)
        page.type("red")
        settle()
        page.select(true)
        val drawn = drawn(page)
        page.dragStart(drawn[1])
        page.dragTo(drawn[3], 4)
        assertEquals(drawn.subList(1, 4), page.chosenKeys(4))
        page.dragTo(drawn[2], 4)
        assertEquals(drawn.subList(1, 3), page.chosenKeys(4))
        page.dragEnd()
        // A drag that starts on a chosen tile clears.
        page.dragStart(drawn[2])
        page.dragTo(drawn[0], 4)
        assertTrue(page.chosenKeys(4).isEmpty())
        assertTrue(page.allPictures(drawn))
        c.vault.lock()
    }

    @Test
    fun aLockedVaultShowsNothing() {
        val c = CloudVault()
        c.add(caption = "red")
        val page = page(c)
        page.type("red")
        c.vault.lock()
        assertTrue(page.sections(4).isEmpty())
        assertNull(page.start.introTitle)
    }
}

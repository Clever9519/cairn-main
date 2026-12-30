package com.cairnlabs.core.find

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.find.SearchKind.ALL
import com.cairnlabs.core.find.SearchKind.COLOURS
import com.cairnlabs.core.find.SearchKind.PEOPLE
import com.cairnlabs.core.find.SearchKind.TEXT
import com.cairnlabs.core.find.SearchKind.THINGS
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.smart.photo.MeaningHits
import com.cairnlabs.core.ui.VaultTab
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Search in Photos": which chips, which source finds what, the runs and their order, and the words around them. */
class PhotoSearchResultsTest {
    init {
        VaultCrypto.initialize() // before the ids below, whichever test runs first
    }

    private fun photo(caption: String = "") =
        ItemV2(ObjectId.random(), ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", 10, 1, 1, caption = caption)

    private class Words(private val of: Map<ObjectId, String>) {
        fun has(item: ObjectId, word: ByteArray) = of[item]?.contains(word.decodeToString()) == true
    }

    private class People(of: Map<ObjectId, String>) : PeopleFoundWords {
        private val words = Words(of)
        override val isEmpty = of.isEmpty()
        override fun has(item: ObjectId, foldedWord: ByteArray) = words.has(item, foldedWord)
    }

    private class Colour(of: Map<ObjectId, String>) : ColourFoundWords {
        private val words = Words(of)
        override val isEmpty = of.isEmpty()
        override fun has(item: ObjectId, foldedWord: ByteArray) = words.has(item, foldedWord)
    }

    private val noted = photo("ticket for the boat")
    private val anna = photo()
    private val blue = photo()
    private val best1 = photo()
    private val best2 = photo()
    private val weak = photo()
    private val pool = listOf(noted, anna, blue, best1, best2, weak)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        // Out of order on purpose: the sources are told apart by type, not by place.
        ItemSearch.otherWords = listOf(Colour(mapOf(blue.id to "ticket")), People(mapOf(anna.id to "ticket")))
    }

    @AfterTest
    fun tearDown() {
        ItemSearch.otherWords = emptyList()
        ItemSearch.meaning = null
        ItemSearch.pictureWords = null
    }

    private fun meaning(best: List<ItemV2>, less: List<ItemV2> = emptyList()) {
        ItemSearch.meaning = MeaningHits(listOf("ticket"), best.map { it.id }, less.map { it.id })
    }

    private fun of(kind: SearchKind, showLess: Boolean = false) =
        PhotoSearchResults.of(pool, listOf("ticket"), "ticket", kind, showLess)

    private fun PhotoResults.shape() = runs.map { it.title to it.items }

    @Test
    fun chipsNeedTwoKinds() {
        assertEquals(emptyList(), PhotoSearchResults.chips(emptySet()))
        assertEquals(emptyList(), PhotoSearchResults.chips(setOf(THINGS)))
        assertEquals(listOf(ALL, TEXT, COLOURS), PhotoSearchResults.chips(setOf(COLOURS, TEXT)))
        assertEquals(listOf(ALL, TEXT, THINGS, PEOPLE, COLOURS), PhotoSearchResults.chips(setOf(COLOURS, PEOPLE, THINGS, TEXT)))
        assertEquals(listOf("All", "Text", "Things", "People", "Colours"), SearchKind.entries.map { it.label })
    }

    @Test
    fun eachChipLooksOnlyInItsOwnSource() {
        meaning(listOf(best1))
        assertEquals(listOf("With “ticket” in them" to listOf(anna)), of(PEOPLE).shape())
        assertEquals(listOf("Photos with “ticket”" to listOf(blue)), of(COLOURS).shape())
        assertEquals(emptyList(), of(TEXT).shape()) // no words read from photos; the note is not text in a photo
        assertEquals(listOf("Best matches" to listOf(best1)), of(THINGS).shape())
    }

    @Test
    fun allShowsWordsFirstThenBestInItsOwnOrderThenLessLikelyOnRequest() {
        // noted is also a best match and best2 also a less likely one: each is shown once.
        meaning(listOf(best2, noted, best1), listOf(blue, weak, best2))
        val before = of(ALL)
        assertEquals(listOf("With “ticket” in them" to listOf(noted, anna, blue), "Best matches" to listOf(best2, best1)), before.shape())
        assertEquals(1, before.lessHidden)
        val after = of(ALL, showLess = true)
        assertEquals("Less likely" to listOf(weak), after.shape().last())
        assertEquals(0, after.lessHidden)
    }

    @Test
    fun thingsCountsEveryLessLikelyAndWithoutABestMatchShowsNothing() {
        meaning(listOf(best1), listOf(noted, weak))
        assertEquals(2, of(THINGS).lessHidden)
        meaning(emptyList(), listOf(weak))
        assertEquals(emptyList(), of(THINGS, showLess = true).shape())
        assertEquals(0, of(THINGS).lessHidden)
    }

    @Test
    fun hitsForOtherWordsDoNotCount() {
        ItemSearch.meaning = MeaningHits(listOf("beach"), listOf(best1.id), listOf(weak.id))
        assertEquals(emptyList(), of(THINGS).shape())
    }

    /** The keyboard comes by itself once, for a new and empty search; never on coming back to one with words. */
    @Test
    fun theKeyboardOpensForANewEmptySearchOnly() {
        val search = VaultSearch()
        assertFalse(search.takesKeyboard(), "no search")
        search.openSearch()
        assertTrue(search.takesKeyboard())
        assertFalse(search.takesKeyboard(), "the field came back: another tab, a photo closed")
        search.query = "beach"
        assertFalse(search.takesKeyboard())
        assertTrue(search.open && search.query == "beach")
        search.query = ""
        assertFalse(search.takesKeyboard(), "emptied, not new")
        search.close()
        search.openSearch()
        search.query = "beach" // filled before the field was there
        assertFalse(search.takesKeyboard())
        search.close()
        search.openSearch()
        assertTrue(search.takesKeyboard(), "a new one")
    }

    @Test
    fun whatIsStillToBeRead() {
        val left = mapOf(TEXT to 88, THINGS to 3)
        assertEquals(88, PhotoSearchResults.unread(ALL, left))
        assertEquals(3, PhotoSearchResults.unread(THINGS, left))
        assertEquals(0, PhotoSearchResults.unread(PEOPLE, left))
        assertEquals(0, PhotoSearchResults.unread(ALL, emptyMap()))
    }

    @Test
    fun wording() {
        assertEquals("1 photo so far", PhotoSearchResults.soFar(1))
        assertEquals("4 photos so far", PhotoSearchResults.soFar(4))
        assertEquals("1 photo not read yet", PhotoSearchResults.notRead(1))
        assertEquals("88 photos not read yet", PhotoSearchResults.notRead(88))
        assertEquals("Show 9 less likely", PhotoSearchResults.lessButton(9))
        assertEquals("No photos with “ticket” in them", PhotoSearchResults.noneTitle("ticket"))
        assertEquals(
            listOf("You searched only text.", "You searched only things.", "You searched only people.", "You searched only colours."),
            listOf(TEXT, THINGS, PEOPLE, COLOURS).map(PhotoSearchResults::noneBody),
        )
    }

    // The new look's groups (Owner 2026-12-27).

    private fun grouped(only: String? = null, less: Boolean = false, people: List<OpenAlbum.Person> = emptyList()) =
        PhotoSearchResults.grouped(pool, listOf("ticket"), "ticket", people, only, less)

    private fun person(name: String, vararg of: ItemV2) =
        OpenAlbum.Person(PersonShown(emptyList(), SmartPerson(name, emptyList()), of.map { it.id }), key = "person:0")

    @Test
    fun aPhotoIsInTheFirstGroupItFits() {
        meaning(listOf(best2, noted, anna, best1), listOf(blue, weak, best2))
        val found = grouped(people = listOf(person("Ticket", anna)))
        assertEquals(
            listOf("Ticket" to listOf(anna), "Objects in photos" to listOf(best2, noted, best1), "Photos with “ticket”" to listOf(blue)),
            found.shape(),
        )
        assertEquals(1, found.lessHidden)
        ItemSearch.meaning = null
        assertEquals(listOf("Photos with “ticket”" to listOf(blue), "Photos by name" to listOf(noted, anna)), grouped().shape(), "empty groups are left out")
    }

    @Test
    fun seeAllShowsOneGroupAndTheLessLikelyBeforeObjects() {
        meaning(listOf(best1), listOf(weak))
        val all = grouped(only = "name", less = true)
        assertEquals(listOf("Photos by name" to listOf(noted, anna)), all.shape())
        assertEquals(3, all.all.size, "the page of all groups keeps them")
        assertEquals(1, all.lessHidden)
        val less = grouped(only = "objects", less = true)
        assertEquals(listOf("Less likely" to listOf(weak), "Objects in photos" to listOf(best1)), less.shape())
        assertEquals(0, less.lessHidden)
        meaning(emptyList(), listOf(weak))
        assertEquals(0, grouped().lessHidden, "nothing to stand under")
    }

    @Test
    fun notesFilesAndAudioAreGroupsNewestFirst() {
        fun of(type: Long, added: Long, caption: String = "ticket") =
            ItemV2(ObjectId.random(), ObjectId.random(), type, "x/y", 10, 1, added, caption = caption)
        val old = of(ItemV2.MEDIA_NOTE, 1)
        val new = of(ItemV2.MEDIA_NOTE, 2)
        val named = of(ItemV2.MEDIA_AUDIO, 1, caption = "")
        val found = OtherResults.of(listOf(old, new, named, noted, of(ItemV2.MEDIA_FILE, 1, "other")), listOf("ticket")) { "Ticket talk" }
        assertEquals(mapOf(SearchGroup.NOTES to listOf(new, old), SearchGroup.AUDIO to listOf(named)), found)
        assertTrue(OtherResults.of(listOf(old), emptyList()) { "" }.isEmpty())
    }

    @Test
    fun leavingGoesFromOneGroupToAllThenOutToTheTabItCameFrom() {
        val search = VaultSearch()
        val shown = mutableListOf<VaultTab>()
        search.backTo = { shown += it }
        search.openSearch()
        search.query = "beach"
        search.all = "notes"
        search.query = "beaches"
        assertNull(search.all, "other words show every group")
        search.goingFrom(VaultTab.AUDIO)
        search.goingFrom(VaultTab.NOTES)
        search.all = "notes"
        search.leave()
        assertTrue(search.open && search.all == null && shown.isEmpty())
        search.leave()
        assertFalse(search.open)
        assertEquals(listOf(VaultTab.AUDIO), shown)
        search.openSearch()
        search.leave()
        assertEquals(1, shown.size, "nothing was opened from it")
    }

    @Test
    fun typingOnAGroupsOwnPageKeepsTheKeyboard() {
        val search = VaultSearch()
        search.openSearch()
        assertTrue(search.takesKeyboard())
        search.query = "dog"
        search.all = "notes"
        search.query = "dogs"
        assertFalse(search.takesKeyboard(), "the same field all along")
        search.all = "objects"
        search.query = "dogs i"
        assertTrue(search.takesKeyboard(), "the page of all groups goes on with the typing")
        assertFalse(search.takesKeyboard())
        search.all = "objects"
        search.query = "dog"
        search.close()
        search.openSearch()
        search.query = "x"
        assertFalse(search.takesKeyboard())
    }
}

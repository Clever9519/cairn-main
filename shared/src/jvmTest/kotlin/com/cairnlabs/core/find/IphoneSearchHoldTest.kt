package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.session.ViewerAsk
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.smart.photo.MeaningHits
import com.cairnlabs.core.ui.PeopleText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Search held to an album, a person or a category, and what See All and choosing take then (third review, 2026-12-29). */
class IphoneSearchHoldTest {
    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    private lateinit var c: CloudVault
    private var known: List<OpenAlbum.Smart> = emptyList()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        c = CloudVault()
    }

    @AfterTest
    fun tearDown() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        if (!c.vault.isLocked) c.vault.lock()
    }

    private fun page() = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { terms -> known.filter { of -> terms.all { it in of.name.lowercase() } } },
        toTap = { known },
        features = { emptyMap() },
        anySmartOn = { true },
        later = { _, block -> block() },
        meaning = { _, done -> done() },
        noteText = { _, done -> done(null) },
        is24Hour = { true },
    )

    private val ItemV2.key: String get() = id.toHex()

    private fun person(name: String?, photos: List<ItemV2>, key: String = "person:1") =
        OpenAlbum.Person(PersonShown(emptyList(), name?.let { SmartPerson(it, emptyList()) }, photos.map { it.id }), key = key)

    private fun album(name: String, items: List<ItemV2>): ObjectId =
        c.vault.createAlbum(name, c.ms).id.also { id -> c.vault.addToAlbum(id, items.map { it.id }) }

    private fun IphoneSearch.everyOf(group: String): Set<String> {
        select(true)
        seeAll(group)
        selectAll(4)
        val all = chosenKeys(4).toSet()
        select(false)
        leaveAll()
        return all
    }

    @Test
    fun underALimitSeeAllOfAPersonIsExactlyTheirPhotosInsideIt() {
        val theirs = List(14) { c.add() }
        repeat(3) { c.add() }
        val inside = theirs.take(9)
        val holiday = album("Holiday", inside)
        c.vault.setFavourite(theirs.takeLast(6).map { it.id }, true)
        known = listOf(person("Nina", theirs), OpenAlbum.Category("Nina's Dogs", theirs.drop(2).mapTo(LinkedHashSet()) { it.id }, "category:2"))
        val page = page()
        page.type("nina")
        val (nina, dogs) = page.sections(4).filter { it.kind == "person" || it.kind == "category" }
        assertTrue(nina.album && dogs.album, "with no limit See All is their album, with its actions")

        page.choosePlace(holiday.toHex())
        val held = page.sections(4)
        assertFalse(held.first { it.key == nina.key }.album)
        assertFalse(held.first { it.key == dogs.key }.album)
        assertEquals(9, held.first { it.key == nina.key }.count)
        assertEquals(inside.map { it.key }.toSet(), page.everyOf(nina.key))
        assertEquals(inside.drop(2).map { it.key }.toSet(), page.everyOf(dogs.key))

        page.choosePlace(null)
        page.showFavouritesOnly(true)
        assertFalse(page.sections(4).first().album)
        assertEquals(theirs.takeLast(6).map { it.key }.toSet(), page.everyOf(nina.key))
    }

    @Test
    fun aCategoryWithNothingInsideTheLimitIsNotFound() {
        val dogs = List(3) { c.add() }
        val empty = album("Holiday", listOf(c.add()))
        known = listOf(OpenAlbum.Category("Dogs", dogs.mapTo(LinkedHashSet()) { it.id }, "category:1"))
        val page = page()
        page.type("dogs")
        assertEquals(3, page.sections(4).single().count)
        page.choosePlace(empty.toHex())
        assertTrue(page.sections(4).isEmpty())
        assertNotNull(page.nothingTitle(4))
    }

    /** A photo stands once on the page, under the first who fits; See All of the second is whole all the same. */
    @Test
    fun aPhotoOfTwoPeopleIsInSeeAllOfBoth() {
        val both = c.add()
        val one = List(5) { c.add() } + both
        val two = List(5) { c.add() } + both
        known = listOf(person("Nina A", one, "person:1"), person("Nina B", two, "person:2"))
        val page = page()
        page.type("nina")
        page.showWithNoteOnly(false)
        page.chooseKind(IphoneSearchKind.PHOTOS.ordinal)
        assertEquals(one.map { it.key }.toSet(), page.everyOf("person:1"))
        assertEquals(two.map { it.key }.toSet(), page.everyOf("person:2"))
        assertEquals(listOf(6, 6), page.sections(4).filter { it.kind == "person" }.map { it.count })
    }

    private fun grid() = GalleryModel(c.vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = c.now)

    private fun holdOver(model: GalleryModel<*>) = object : IphoneSearchHold {
        override val open: OpenAlbum.Smart? get() = model.openSmart
        override fun hold(of: OpenAlbum.Smart?) = if (of == null) model.closeAlbum() else model.openAlbum(of)
    }

    @Test
    fun aSearchCanBeHeldToSomeoneWithoutANameAndFollowsWhatIsTakenOut() {
        c.vault.setFacesOn(true)
        val red = List(6) { c.add(caption = "red") }
        val theirs = red.take(5) + c.add(caption = "blue")
        val model = grid()
        val page = page().also { it.hold = holdOver(model) }
        page.type("blue")
        page.showFavouritesOnly(true)
        page.startIn(null, person(null, theirs))
        assertEquals("", page.query, "from the start, with no words and no filter of before")
        assertFalse(page.favouritesOnly)
        assertEquals(PeopleText.UNNAMED, page.placeName)
        assertTrue(page.narrowed)
        page.type("red")
        assertEquals(red.take(5).map { it.key }.toSet(), page.everyPhoto(4).toSet())
        assertEquals(red.take(5).map { it.key }.toSet(), page.everyOf("name"))
        // It stands among the albums to choose from while it is held, and is not one of the owner's.
        val place = page.places.single { it.key == page.place }
        assertTrue(place.smart && !place.folder)
        page.choosePlace(page.place)
        assertNotNull(page.place, "chosen again")

        // The viewer over it, as "This Isn't Nina" leaves it until everyone is worked out again.
        val listed = IphoneListed(c.vault, model) {}
        listed.show(page.everyPhoto(4), page.place)
        assertFalse(listed.inAlbum)
        val open = assertNotNull(model.openSmart)
        model.showCorrected(open.without(setOf(red[1].id)))
        assertEquals(4, page.everyPhoto(4).size)
        assertFalse(red[1].key in listed.items.map { it.key }, "the viewer moves on, as in their album")
        assertEquals(4, listed.items.size)
        // An edited photo is not among theirs yet, and is shown all the same.
        val copy = c.add(caption = "red")
        listed.edited(red[0].key, copy.key)
        assertTrue(copy.key in listed.items.map { it.key })

        page.choosePlace(null)
        assertNull(page.place)
        assertNull(model.openSmart)
        assertEquals(7, page.everyPhoto(4).size)
    }

    @Test
    fun anAlbumAndAPersonTakeEachOthersPlaceAndALockLeavesNeither() {
        c.vault.setFacesOn(true)
        c.vault.setPhotoSearchOn(true)
        val red = List(4) { c.add(caption = "red") }
        val trip = album("Trip", red.take(1))
        val model = grid()
        val page = page().also { it.hold = holdOver(model) }
        page.startIn(null, person("Nina", red.take(3)))
        assertEquals("Nina", page.placeName)
        page.choosePlace(trip.toHex())
        assertEquals("Trip", page.placeName)
        assertNull(model.openSmart)
        page.startIn(null, person("Nina", red.take(3)))
        assertEquals("Nina", page.placeName)
        page.showEverything()
        assertNull(page.placeName)
        page.startIn(trip.toHex(), null)
        assertEquals("Trip", page.placeName)
        page.startIn(null, person("Nina", red.take(3)))
        c.vault.lock()
        assertNull(page.place)
        assertNull(page.placeName)
        page.close()
        assertNull(page.hold)
    }

    /** Everything found on one page, so that all of it can be chosen at once and nothing chosen is off the page. */
    @Test
    fun everythingFoundStandsOnOnePageToBeChosen() {
        val photos = List(9) { c.add(caption = "red") }
        val theirs = photos.take(6) + c.add()
        val files = List(5) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf") }
        val notes = List(4) { c.add(ItemV2.MEDIA_NOTE, caption = "red") }
        val dogs = photos.take(2) + List(3) { c.add() }
        known = listOf(person("Fred", theirs), OpenAlbum.Category("Redheads", dogs.mapTo(LinkedHashSet()) { it.id }, "category:2"))
        val page = page()
        page.type("red")
        val found = (photos + theirs + files + notes + dogs).map { it.key }.toSet()
        assertEquals("See All · ${found.size} results", page.everythingLine(4))
        page.seeEverything()
        page.select(true)
        page.selectAll(4)
        val chosen = page.chosenKeys(4)
        assertEquals(found, chosen.toSet())
        assertEquals(chosen.size, chosen.toSet().size, "a photo stands once")
        assertEquals(chosen, page.sections(4).flatMap { s -> s.photos + s.rows.map { it.key } })
        assertTrue(page.sections(4).none { it.seeAll } && page.everythingLine(4) == null)
        assertTrue(page.leaveAll())
        page.type("Fred")
        assertEquals("person", page.sections(4).first().kind)
    }

    @Test
    fun notesAndJournalAreTwoKindsBesideAllNotes() {
        val note = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        val entry = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        c.save { m -> m.copy(items = m.items.map { if (it.id == entry.id) it.copy(noteKind = NoteKind.JOURNAL, journalDay = 20_000) else it }) }
        val page = page()
        page.type("red")
        fun under(label: String): Set<String> {
            page.chooseKind(IphoneSearchKind.entries.single { it.label == label }.ordinal)
            return page.sections(4).flatMap { s -> s.rows.map { it.key } }.toSet()
        }
        assertEquals(setOf(note.key, entry.key), under("All Notes"))
        assertEquals(setOf(note.key), under("Notes"))
        assertFalse(page.sections(4).single().journal)
        assertEquals(setOf(entry.key), under("Journal"))
        assertTrue(page.sections(4).single().journal, "with its calendar")
    }

    @Test
    fun seeAllOfPhotosHasTheMonthsWithSelectForEach() {
        val old = List(2) { c.add(caption = "red") }
        c.ms += 70L * 24 * 3600 * 1000
        val new = List(6) { c.add(caption = "red") }
        val page = page()
        page.type("red")
        assertTrue(page.sections(4).single().months.isEmpty(), "only in See All")
        page.seeAll("name")
        page.select(true)
        val months = page.sections(4).single().months
        assertEquals(listOf(new.map { it.key }.toSet(), old.map { it.key }.toSet()), months.map { it.photos.toSet() })
        assertEquals(page.sections(4).single().photos, months.flatMap { it.photos })
        assertEquals("2 items", months[1].countText)
        page.toggle(old[0].key)
        assertFalse(page.allChosen(months[1].photos))
        page.toggleAll(months[1].photos)
        assertTrue(page.allChosen(months[1].photos))
        assertEquals(old.map { it.key }.toSet(), page.chosenKeys(4).toSet())
        page.toggleAll(months[1].photos)
        assertTrue(page.chosenKeys(4).isEmpty())
        // By name there are no months; by size the grid's own headers.
        page.chooseSort(IphoneSearchSort.NAME.ordinal)
        assertTrue(page.sections(4).single().months.isEmpty())
        page.chooseSort(IphoneSearchSort.LARGEST.ordinal)
        assertEquals(1, page.sections(4).single().months.size)
    }

    /** The best matches stand by how well they fit, which months would tear apart. */
    @Test
    fun objectsHaveMonthsOnlyInAnOrderByDate() {
        val a = c.add()
        c.ms += 70L * 24 * 3600 * 1000
        val b = c.add()
        ItemSearch.meaning = MeaningHits(listOf("dog"), listOf(a.id, b.id))
        val page = page()
        page.type("dog")
        page.seeAll("objects")
        assertEquals(listOf(a.key, b.key), page.sections(4).single().photos)
        assertTrue(page.sections(4).single().months.isEmpty())
        page.chooseSort(IphoneSearchSort.OLDEST.ordinal)
        assertEquals(2, page.sections(4).single().months.size)
    }

    /** The photo a question was asked on, never the one that took its place. */
    @Test
    fun aQuestionGoesWithItsPhoto() {
        assertEquals("b", ViewerAsk.still("b", listOf("a", "b", "c")))
        assertNull(ViewerAsk.still("b", listOf("a", "c")))
        assertNull(ViewerAsk.still(null, listOf("a")))
    }
}

package com.cairnlabs.core.gallery

import com.cairnlabs.core.HomeNav
import com.cairnlabs.core.Page
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.addToCategory
import com.cairnlabs.core.engine.v2.chooseCategoryThumb
import com.cairnlabs.core.engine.v2.choosePersonThumb
import com.cairnlabs.core.engine.v2.removeFromCategory
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.engine.v2.setSmartPeople
import com.cairnlabs.core.engine.v2.setSmartPlace
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.albumBackWords
import com.cairnlabs.core.ui.onlyTakeOut
import com.cairnlabs.core.ui.smartCardWords
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Categories and people as albums (docs/SMART_SCREENS_SPEC.md, 2026-12-26), with a real vault in memory. */
class SmartAlbumsTest {
    private lateinit var vault: UnlockedVaultV2
    private lateinit var view: GalleryView
    private lateinit var model: GalleryModel<String>
    private lateinit var photos: List<ItemV2>
    private fun id(n: Int) = photos[n].id

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        photos = List(5) { add(1_000L + it) }
        vault.setPhotoSearchOn(true)
        vault.setFacesOn(true)
        vault.setSmartCategories(listOf(SmartCategory("Dogs"), SmartCategory("Food"), SmartCategory("Snow")))
        view = GalleryView()
        model = gallery()
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(at: Long): ItemV2 =
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at), AppVaults.source(AppVaults.content(300, seed = at.toInt())), null)

    private fun gallery(of: UnlockedVaultV2 = vault, with: GalleryView = view) =
        GalleryModel(of, NoThumbnails, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { 5_000L }, view = with)

    private fun face(n: Int, index: Int = 0) = FaceRef(id(n), index, 0, 0, 100, 100, 95, FloatArray(1))
    private fun person(name: String?, vararg on: Int, hidden: Boolean = false, faces: List<FaceRef> = on.map { face(it) }) =
        PersonShown(faces, name?.let { SmartPerson(it, listOf(faces.first().anchor), hidden) })

    /** As the host answers: [people] kept in the vault, then worked out. */
    private fun people(vararg people: PersonShown, keep: Boolean = true) {
        if (keep) vault.setSmartPeople(people.mapNotNull { it.person })
        view.smart.foundPeople(people.toList())
        model.peopleFound()
    }

    private fun categories(vararg found: Pair<String, List<Int>>) {
        val list = vault.smartCategories.associateBy { it.name }
        view.smart.foundCategories(found.map { (name, on) -> list.getValue(name) to on.map(::id) })
        model.categoriesFound()
    }

    private fun names() = model.row.map { it.name }
    private fun card(name: String) = model.row.single { it.name == name }
    private fun shown() = model.items.mapTo(HashSet()) { it.id }

    // ---- The new look's two folders --------------------------------------------------

    private fun faces() = model.folders.people.map { it.name }
    private fun covers() = model.folders.categories.map { it.id }

    @Test
    fun theFoldersHoldPeopleNamedOrNotAndACoverForEachCategory() {
        assertFalse(model.folders.any, "nothing worked out yet")
        people(person("Anna", 2, 0), person(null, 1), person("Gone", 3, hidden = true))
        categories("Dogs" to listOf(3, 1), "Food" to emptyList(), "Snow" to listOf(3, 0))
        assertEquals(listOf("Anna", null), faces(), "nobody hidden")
        assertEquals(listOf(id(3), id(0)), covers(), "no empty category, and not the same picture twice")
        people(person(null, 1), person(null, 2))
        assertEquals(2, faces().size, "also with nobody named")
        assertEquals(listOf<String>(), names().filter { it.isBlank() }, "the old look's row keeps to names")
    }

    @Test
    fun fourPicturesAtMostInAFolder() {
        people(*Array(5) { person("P$it", it) })
        assertEquals(RowFolders.MOST, faces().size)
    }

    @Test
    fun someoneHiddenSinceIsOutOfTheFolderAtOnce() {
        val anna = person("Anna", 2, 0)
        people(anna, person("Bella", 1))
        vault.setSmartPeople(listOf(SmartPerson("Anna", listOf(face(2).anchor), true), SmartPerson("Bella", listOf(face(1).anchor), false)))
        model.refresh()
        assertEquals(listOf<String?>("Bella"), faces())
    }

    @Test
    fun aFolderGoesWithItsFeatureItsPhotosAndTheLock() {
        people(person("Anna", 2))
        categories("Dogs" to listOf(3))
        vault.setFacesOn(false)
        model.refresh()
        assertTrue(faces().isEmpty() && covers().isNotEmpty())
        vault.moveToRecentlyDeleted(listOf(id(3)), 9)
        model.refresh()
        assertFalse(model.folders.any, "its only photo is deleted")
        categories("Dogs" to listOf(1))
        assertTrue(model.folders.any)
        model.locked()
        assertFalse(model.folders.any)
    }

    /** "Where they show" (Owner 2026-12-27): each switch its own place, at once; the old look's row and typed words as before. */
    @Test
    fun aPlaceHiddenByTheOwnerIsLeftOutThereOnly() {
        people(person("Anna", 2, 0))
        categories("Dogs" to listOf(3, 1))
        fun hide(place: SmartPlace, shown: Boolean = false) {
            vault.setSmartPlace(place, shown)
            model.refresh()
        }
        hide(SmartPlace.PEOPLE_IN_PHOTOS)
        assertTrue(faces().isEmpty() && covers().isNotEmpty())
        assertEquals(listOf("Anna", "Dogs"), model.toTap().map { it.name })
        hide(SmartPlace.CATEGORIES_IN_PHOTOS)
        assertFalse(model.folders.any)
        assertEquals(listOf("Anna", "Dogs"), model.row.map { it.name }, "the old look's row")
        hide(SmartPlace.PEOPLE_IN_SEARCH)
        assertEquals(listOf("Dogs"), model.toTap().map { it.name })
        hide(SmartPlace.CATEGORIES_IN_SEARCH)
        assertTrue(model.toTap().isEmpty())
        assertEquals(listOf("Anna"), model.fitting(listOf("anna")).map { it.name }, "typed words still find them")
        assertEquals(listOf("Dogs"), model.fitting(listOf("dogs")).map { it.name })
        assertEquals(listOf("Dogs"), model.categoriesOf(id(3)))
        hide(SmartPlace.PEOPLE_IN_PHOTOS, shown = true)
        assertEquals(listOf<String?>("Anna"), faces())
        assertTrue(covers().isEmpty())
    }

    @Test
    fun aDeletedPhotosFaceLeavesTheFolderAtOnce() {
        people(person("Anna", 2, 0))
        vault.moveToRecentlyDeleted(listOf(id(2)), 9)
        model.refresh()
        assertEquals(id(0), model.folders.people.single().cover?.itemId, "another face of theirs")
        vault.moveToRecentlyDeleted(listOf(id(0)), 9)
        model.refresh()
        assertTrue(faces().isEmpty())
    }

    @Test
    fun aCoverIsNotUsedTwiceWhileThereIsAnother() {
        assertEquals(listOf(1, 2, null, 1), differentCovers(listOf(listOf(1, 2), listOf(1, 2), emptyList(), listOf(1))))
    }

    /** "Choose thumbnail" (Owner 2026-12-28): the same picture on the card and in the folder; the automatic one while it cannot be shown. */
    @Test
    fun theChosenThumbnailIsOnTheCardAndInTheFolder() {
        val anna = person("Anna", 2, 0)
        people(PersonShown(anna.faces, anna.person!!.copy(thumb = id(0)), listOf(id(4))))
        categories("Dogs" to listOf(3, 1), "Snow" to listOf(1, 4))
        fun pictures() = listOf(card("Anna").cover?.id, model.folders.people.single().picture?.itemId)
        assertEquals(listOf(id(0), id(0)), pictures())
        assertEquals(listOf(id(3), id(1)), covers())
        vault.chooseCategoryThumb("Dogs", id(1))
        model.refresh()
        assertEquals(id(1), card("Dogs").cover?.id, "at once, before anything is found again")
        assertEquals(id(1), model.categoryCovers["dogs"]?.id)
        assertEquals(listOf(id(1), id(4)), covers(), "and another category takes another picture")
        vault.moveToRecentlyDeleted(listOf(id(0), id(1)), 9)
        model.refresh()
        assertEquals(listOf(id(2), id(2)), pictures())
        assertEquals(id(3), card("Dogs").cover?.id)
        vault.restore(listOf(id(0), id(1)))
        model.refresh()
        assertEquals(listOf(id(0), id(0)), pictures())
        assertEquals(id(1), card("Dogs").cover?.id)
        vault.removeFromCategory("Dogs", listOf(id(1)))
        model.refresh()
        assertEquals(id(3), card("Dogs").cover?.id, "no longer in it")
        assertEquals(id(1), vault.smartCategories.first { it.name == "Dogs" }.thumb)
    }

    @Test
    fun aChosenCoverIsAlwaysItsOwn() {
        val all = listOf(listOf(1, 2), listOf(1, 2, 3), listOf(3))
        assertEquals(listOf<Int?>(1, 2, 3), differentCovers(all, listOf(null, 2, null)))
        assertEquals(listOf<Int?>(2, 1, 3), differentCovers(all, listOf(null, 1, null)), "an earlier one makes way")
        assertEquals(listOf<Int?>(2, 2, 3), differentCovers(all, listOf(2, 2, null)), "chosen for both")
        assertEquals(listOf<Int?>(1, 2, 3), differentCovers(all, listOf(9, null, null)), "not in it")
    }

    // ---- The row -------------------------------------------------------------------

    @Test
    fun ownAlbumsThenPeopleThenCategoriesOnTheSameCards() {
        val trip = vault.createAlbum("Trip", 1)
        vault.addToAlbum(trip.id, listOf(id(4)))
        people(person("Anna", 2, 0), person("Bella", 1))
        categories("Dogs" to listOf(3, 1), "Food" to emptyList(), "Snow" to listOf(0))
        assertEquals(listOf("Trip", "Anna", "Bella", "Dogs", "Snow"), names(), "no empty category")
        assertEquals(listOf(false, true, true, true, true), model.row.map { it.smart })
        assertEquals(listOf(1, 2, 1, 2, 1), model.row.map { it.count })
        assertEquals(id(2), card("Anna").cover?.id, "the best face")
        assertEquals(id(3), card("Dogs").cover?.id, "the best match")
        assertEquals("Dogs, 2 items, made by Smart search", smartCardWords(card("Dogs")))
        assertTrue(model.row.none { c -> c.smart && listOf("Anna", "Bella", "Dogs", "Snow").any { it.lowercase() in c.key.lowercase() } }, "no name in a key")
        assertEquals(5, model.row.map { it.key }.toSet().size)
    }

    @Test
    fun theRowShowsWithSmartAlbumsOnly() {
        assertTrue(model.row.isEmpty())
        categories("Dogs" to listOf(3))
        assertEquals(listOf("Dogs"), names())
        assertTrue(model.albums.isEmpty(), "what the pickers list")
    }

    @Test
    fun onlyNamedPeopleWhoAreNotHidden() {
        people(person("Anna", 0), person(null, 1, 2), person("Bella", 3, hidden = true))
        assertEquals(listOf("Anna"), names())
        // Hidden, or the name taken away, since they were worked out: gone before that is done again.
        vault.setSmartPeople(vault.smartPeople.map { it.copy(hidden = true) })
        model.refresh()
        assertTrue(names().isEmpty())
    }

    @Test
    fun aFeatureThatIsOffTakesItsCardsAwayAndOnBringsThemBack() {
        people(person("Anna", 0))
        categories("Dogs" to listOf(1))
        vault.setFacesOn(false)
        view.resultsGone(SmartShard.KIND_FACES)
        model.refresh()
        assertEquals(listOf("Dogs"), names())
        vault.setPhotoSearchOn(false)
        model.refresh() // even before its results were let go of
        assertTrue(names().isEmpty())
        vault.setPhotoSearchOn(true)
        vault.setFacesOn(true)
        categories("Dogs" to listOf(1))
        people(person("Anna", 0), keep = false)
        assertEquals(listOf("Anna", "Dogs"), names())
    }

    @Test
    fun anotherVaultShowsItsOwnOnly() {
        people(person("Anna", 0))
        categories("Dogs" to listOf(1))
        val decoy = AppVaults.create(MemoryFileSystem())
        try {
            assertTrue(gallery(decoy, GalleryView()).row.isEmpty())
            // Even with what was found in the other one still there: none of its photos are here, nor its names.
            assertTrue(gallery(decoy, view).row.isEmpty())
        } finally {
            decoy.close()
        }
    }

    @Test
    fun theLockLetsGoOfEverything() {
        people(person("Anna", 0))
        model.openAlbum(card("Anna"))
        model.locked()
        assertNull(model.open)
        assertTrue(model.row.isEmpty())
        assertTrue(view.smart.inRow(vault.smartPeople, vault.smartCategories).isEmpty())
    }

    @Test
    fun deletedAndTakenOutPhotosAreNotCounted() {
        categories("Dogs" to listOf(3, 1))
        vault.removeFromCategory("Dogs", listOf(id(3)))
        model.refresh()
        assertEquals(1, card("Dogs").count)
        assertEquals(id(1), card("Dogs").cover?.id)
        model.openAlbum(card("Dogs"))
        model.selectAll()
        model.deleteSelected()
        assertTrue(shown().isEmpty())
        assertNotNull(model.openSmart, "the usual empty page")
        model.leaveAlbum()
        assertTrue(names().isEmpty())
    }

    // ---- The page ------------------------------------------------------------------

    @Test
    fun aCardOpensAsAnAlbumDoes() {
        val trip = vault.createAlbum("Trip", 1)
        categories("Dogs" to listOf(3, 1))
        model.search.openSearch() // a search left open on another tab
        model.search.query = "beach"
        model.setSearch(model.search.terms)
        assertTrue(model.items.isEmpty())
        model.openAlbum(card("Dogs"))
        assertEquals("Dogs", model.openSmart?.name)
        assertEquals(setOf(id(3), id(1)), shown())
        assertEquals(2, model.inScope)
        assertTrue(model.searchTerms.isEmpty(), "it is no search")
        assertNull(model.openAlbumId, "nothing can be put into it, and it is no album to leave out of a picker")
        assertNull(model.openAlbum, "nor to rename or delete")
        assertTrue(model.albums.all { it.album.id == trip.id })
        model.openAlbum(card("Trip"))
        assertEquals(trip.id, model.openAlbumId)
        assertNull(model.openSmart)
        model.leaveAlbum()
        assertEquals("beach", model.search.query, "the search is as it was")
    }

    @Test
    fun backGoesToWhereItWasOpened() {
        categories("Dogs" to listOf(1))
        model.openAlbum(card("Dogs"))
        assertFalse(model.leavesToPage)
        assertEquals("All items", albumBackWords(model.leavesToPage))
        model.leaveAlbum()
        assertNull(model.open)
        assertEquals(5, model.items.size)
        for (page in listOf(Page.CATEGORIES, Page.PEOPLE)) {
            val nav = HomeNav()
            nav.page = page
            val of = if (page == Page.PEOPLE) OpenAlbum.Person(person("Anna", 0)) else OpenAlbum.Category("Dogs", setOf(id(1)))
            nav.showFound()
            assertEquals(Page.HOME to VaultTab.PHOTOS, nav.page to nav.tab)
            model.openAlbum(of, nav::backToFound)
            assertTrue(model.leavesToPage)
            assertEquals("Back", albumBackWords(model.leavesToPage))
            model.leaveAlbum()
            assertEquals(page, nav.page)
            assertNotNull(model.open, "Photos does not flash on the way")
            model.leaveAlbum()
            assertNull(model.open, "should the page not have opened")
        }
    }

    @Test
    fun anOpenCategoryFollowsWhatIsFound() {
        categories("Dogs" to listOf(1), "Food" to listOf(4))
        model.openAlbum(card("Dogs"))
        val key = model.open?.key
        categories("Dogs" to listOf(1, 2), "Food" to listOf(4))
        assertEquals(setOf(id(1), id(2)), shown())
        assertEquals(key, model.open?.key, "the same page: the grid keeps its place")
        people(person("Anna", 0))
        assertEquals(setOf(id(1), id(2)), shown())
        // Taken off the list on the Categories page of another phone, or by hand.
        vault.setSmartCategories(vault.smartCategories.filter { it.name != "Dogs" })
        model.refresh()
        assertNull(model.open)
    }

    @Test
    fun aPageClosesWithItsOwnFeatureOnlyAndGoesNowhere() {
        for ((of, own, other) in listOf(
            Triple(OpenAlbum.Category("Dogs", setOf(id(1))), SmartShard.KIND_IMAGE_VECTORS, SmartShard.KIND_FACES),
            Triple(OpenAlbum.Person(person("Anna", 1)), SmartShard.KIND_FACES, SmartShard.KIND_IMAGE_VECTORS),
        )) {
            model.openAlbum(of) { error("goes nowhere") }
            for (kind in listOf(other, SmartShard.KIND_TEXT, SmartShard.KIND_COLOURS, SmartShard.KIND_TRANSCRIPTS)) view.resultsGone(kind)
            model.refresh()
            assertEquals(setOf(id(1)), shown(), "stays")
            model.toggle(id(1))
            view.resultsGone(own)
            model.refresh()
            assertNull(model.open)
            assertEquals(5, model.items.size)
        }
    }

    @Test
    fun anOpenPersonFollowsARenameAJoinAndHiding() {
        people(person("Anna", 0, 1), person("Bella", 2))
        model.openAlbum(card("Anna"))
        people(person("Ann", 0, 1, 3), person("Bella", 2))
        assertEquals("Ann", model.openSmart?.name)
        assertEquals(setOf(id(0), id(1), id(3)), shown())
        // Given Bella's name: the two are one, and she is who is open.
        people(person("Bella", 2, 0, 1, 3))
        assertEquals("Bella", model.openSmart?.name)
        assertEquals(4, shown().size)
        people(person("Bella", 2, 0, 1, 3, hidden = true))
        assertNull(model.open)
    }

    /** Renamed on their own page: with no face to be found by, only what was added by hand, another person having it too. */
    @Test
    fun someoneWithOnlyAddedItemsStaysOpenThroughARename() {
        fun added(name: String, vararg on: Int) = PersonShown(emptyList(), SmartPerson(name, emptyList(), also = on.map(::id)), on.map(::id))
        people(added("Anna", 0, 1), added("Leo", 0, 1, 2))
        model.openAlbum(card("Anna"))
        val key = model.open?.key
        val open = model.openSmart as OpenAlbum.Person
        model.showCorrected(open.renamed(SmartPerson("Maya", emptyList(), also = listOf(id(0), id(1)))))
        fun page(): Pair<String?, Set<ObjectId>> = model.openSmart?.name to shown()
        assertEquals("Maya" to setOf(id(0), id(1)), page(), "at once")
        people(added("Maya", 0, 1), added("Leo", 0, 1, 2))
        assertEquals("Maya" to setOf(id(0), id(1)), page())
        assertEquals(key, model.open?.key, "the same page")
        // Undo, then a rename that joins the two.
        model.showCorrected(open)
        people(added("Anna", 0, 1), added("Leo", 0, 1, 2))
        assertEquals("Anna", model.openSmart?.name)
        model.showCorrected((model.openSmart as OpenAlbum.Person).renamed(added("Leo", 0, 1, 2).person!!))
        people(added("Leo", 0, 1, 2))
        assertEquals("Leo" to setOf(id(0), id(1), id(2)), page())
    }

    @Test
    fun theOpenPageKnowsWhetherAThumbnailWasChosen() {
        people(person("Anna", 0, 1))
        categories("Dogs" to listOf(3, 1))
        assertNull(model.chosenThumb)
        model.openAlbum(card("Anna"))
        assertNull(model.chosenThumb)
        vault.choosePersonThumb((model.openSmart as OpenAlbum.Person).shown, id(1))
        assertEquals(id(1), model.chosenThumb)
        model.openAlbum(card("Dogs"))
        assertNull(model.chosenThumb)
        vault.chooseCategoryThumb("Dogs", id(3))
        assertEquals(id(3), model.chosenThumb)
    }

    /** The chooser offers the open person's or category's own only, and not what is in Recently deleted. */
    @Test
    fun theChooserOffersWhatIsOnThePageOnly() {
        categories("Dogs" to listOf(3, 1))
        fun choices() = model.thumbChoices.map { it.id }.toSet()
        assertEquals(emptySet(), choices(), "nothing open")
        model.openAlbum(card("Dogs"))
        assertEquals(setOf(id(1), id(3)), choices())
        vault.moveToRecentlyDeleted(listOf(id(1)), 9)
        model.refresh()
        assertEquals(setOf(id(3)), choices())
    }

    /** Review 2026-12-28: one that is only in the backup can be chosen too, its preview is on the phone. */
    @Test
    fun theChooserOffersWhatIsOnlyInTheCloudToo() {
        categories("Dogs" to listOf(3, 1))
        model.openAlbum(card("Dogs"))
        val away = com.cairnlabs.core.engine.v2.InCloud(100, onDrive = true)
        model.cloud.tell(com.cairnlabs.core.backup.auto.Places(mapOf(id(1) to away), any = true, backupOn = true))
        assertEquals(com.cairnlabs.core.gallery.Shelf.PHONE, model.cloud.showing)
        assertEquals(setOf(id(1), id(3)), model.thumbChoices.map { it.id }.toSet())
    }

    @Test
    fun someoneOpenedWithoutANameGetsIt() {
        val stranger = person(null, 0, 1)
        people(stranger)
        model.openAlbum(OpenAlbum.Person(stranger))
        people(person("Anna", 0, 1))
        assertEquals("Anna", model.openSmart?.name)
    }

    /** Named through "Who is this?" on their own page, which shows the correction first and is worked out again after. */
    @Test
    fun someoneNamedOnTheirOwnPageGetsTheName() {
        val stranger = person(null, 0, 1)
        people(stranger)
        model.openAlbum(OpenAlbum.Person(stranger))
        model.showCorrected(assertNotNull(model.openSmart).without(emptySet()))
        people(person("Anna", 0, 1), person("Bella", 2))
        assertEquals("Anna", model.openSmart?.name)
        assertEquals(setOf(id(0), id(1)), shown())
        // From now on they are corrected as anyone with a name.
        model.showCorrected(assertNotNull(model.openSmart).without(emptySet()))
        people(person("Bella", 2, 0, 1))
        assertEquals("Anna", model.openSmart?.name)
        assertTrue(shown().isEmpty())
    }

    @Test
    fun aPersonNobodyIsAnyMoreLeavesTheEmptyPageWithTheirName() {
        people(person("Anna", 0))
        model.openAlbum(card("Anna"))
        people()
        assertEquals("Anna", model.openSmart?.name)
        assertTrue(shown().isEmpty())
        people(person("Anna", 0))
        assertEquals(setOf(id(0)), shown())
    }

    // ---- Corrections on the open page ----------------------------------------------

    @Test
    fun takingOutShowsAtOnceIsNotPutBackByAnOlderAnswerAndUndoBringsItBack() {
        people(person("Anna", 0, 1, 2))
        categories("Dogs" to listOf(3, 1))
        for (name in listOf("Anna", "Dogs")) {
            model.openAlbum(card(name))
            val before = shown()
            val open = assertNotNull(model.openSmart)
            model.showCorrected(open.without(setOf(id(1))))
            assertEquals(before - id(1), shown())
            model.showCorrected(open)
            assertEquals(before, shown())
            // Not for a page that is no longer the one open.
            model.leaveAlbum()
            model.showCorrected(open)
            assertNull(model.open)
        }
    }

    /** Anna's last face is given to Bella: Bella does not take Anna's place on the page, so Undo finds Anna there. */
    @Test
    fun aCorrectedPersonIsNotReplacedByWhoeverHasTheirFaces() {
        people(person("Anna", 0), person("Bella", 2))
        model.openAlbum(card("Anna"))
        val anna = assertNotNull(model.openSmart)
        model.showCorrected(anna.without(emptySet()))
        people(person("Bella", 2, 0))
        assertEquals("Anna", model.openSmart?.name)
        assertTrue(shown().isEmpty())
        model.showCorrected(anna)
        people(person("Anna", 0), person("Bella", 2))
        assertEquals(setOf(id(0)), shown())
    }

    @Test
    fun theWordsOfADeleteSayHowToKeepThePhoto() {
        assertEquals("To only take it out of this album, use Not in Dogs.", onlyTakeOut(1, CorrectionText.notIn("Dogs")))
        assertEquals("To only take them out of this album, use Not Anna.", onlyTakeOut(3, CorrectionText.notPerson("Anna")))
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    // ---- The search page and an open photo's Details (Owner 2026-12-27) ---------------

    @Test
    fun aSearchFindsThePersonAndTheCategoryOfThatName() {
        people(person("Anna Lee", 2, 0), person("Max", 1, hidden = true), person(null, 3))
        categories("Dogs" to listOf(3, 1), "Snow" to listOf(4), "Food" to emptyList())
        assertEquals(listOf("Anna Lee", "Dogs", "Snow"), model.toTap().map { it.name })
        fun fits(vararg terms: String) = model.fitting(terms.toList()).map { it.name }
        assertEquals(listOf("Anna Lee"), fits("lee"))
        assertEquals(listOf("Anna Lee"), fits("anna", "lee"))
        assertEquals(listOf("Dogs"), fits("dog"))
        assertEquals(emptyList(), fits("d"), "one letter names nobody")
        assertEquals(emptyList(), fits("max"), "hidden")
        vault.setFacesOn(false)
        assertEquals(emptyList(), fits("anna"))
    }

    @Test
    fun seeAllOfOnePersonsGroupLeavesTheOthersOnTheSearchPage() {
        model.grouped = true
        people(person("Anna", 2, 0))
        model.setFavouritesOnly(true)
        view.search.query = "anna"
        model.setSearch(listOf("anna"))
        assertEquals(setOf(id(0), id(2)), shown(), "whatever the grid's filter")
        assertEquals("Anna", model.arranged.runs.single().person?.name)
        model.showGroup("name")
        assertTrue(model.items.isEmpty())
        assertEquals(1, model.arranged.runs.size)
        view.search.leave()
        model.showGroup(null)
        assertEquals(2, model.items.size)
    }

    @Test
    fun theCategoriesOfAPhotoFollowACorrectionAtOnce() {
        categories("Dogs" to listOf(3, 1), "Food" to listOf(3))
        assertEquals(listOf("Dogs", "Food"), model.categoriesOf(id(3)))
        vault.removeFromCategory("Dogs", setOf(id(3)))
        vault.addToCategory("Snow", setOf(id(3)))
        assertEquals(listOf("Food", "Snow"), model.categoriesOf(id(3)))
        vault.setPhotoSearchOn(false)
        assertEquals(emptyList(), model.categoriesOf(id(3)))
    }

    /** Settings or Recently deleted and back makes the screen anew while the search stays open. */
    @Test
    fun aScreenMadeAnewUnderAnOpenSearchHasTheGroupsAndTheOpenOne() {
        model.grouped = true
        people(person("Anna", 2, 0))
        view.search.openSearch()
        view.search.query = "anna"
        model.setSearch(listOf("anna"))
        val key = model.arranged.runs.single().key
        model = gallery().also { it.grouped = true }
        assertEquals(key, model.arranged.runs.single().key)
        model.showGroup("name")
        model = gallery().also { it.grouped = true }
        assertTrue(model.items.isEmpty(), "See all is still that group's")
        model.showGroup(null)
        assertEquals(2, model.items.size)
    }

    @Test
    fun anOwnAlbumWaitsUnderTheSearchAndIsBackAfterIt() {
        model.grouped = true
        people(person("Anna", 2, 0))
        var trip: com.cairnlabs.core.format.Album? = null
        model.createAlbum("Trip", listOf(id(1))) { trip = it }
        val album = trip!!.id
        model.openAlbum(album)
        view.search.openSearch()
        assertNull(model.open, "the search looks everywhere")
        view.search.query = "anna"
        model.setSearch(listOf("anna"))
        assertEquals(setOf(id(0), id(2)), shown())
        model.openAlbum(model.fitting(listOf("anna")).single())
        model.leaveAlbum()
        view.search.leave()
        model.setSearch(emptyList())
        assertEquals(album, model.openAlbumId)
        assertEquals(setOf(id(1)), shown())
        // Largest first looks at everything: the album does not come back over it.
        view.search.openSearch()
        model.showLargest()
        assertNull(model.open)
    }

    @Test
    fun theOldLooksSearchStaysInItsAlbum() {
        var trip: com.cairnlabs.core.format.Album? = null
        model.createAlbum("Trip", listOf(id(1))) { trip = it }
        model.openAlbum(trip!!.id)
        view.search.openSearch()
        assertEquals(trip!!.id, model.openAlbumId)
    }
}

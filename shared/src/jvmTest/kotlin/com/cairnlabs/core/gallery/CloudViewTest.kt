package com.cairnlabs.core.gallery

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.audio.AudioShow
import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.backup.auto.CloudVault.Companion.sealed
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.files.FilesShow
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.smart.photo.MeaningHits
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private object NoPictures : ThumbnailSource<Unit> {
    override fun lease(id: ObjectId): ThumbnailLease<Unit>? = null
    override fun clear() = Unit
    override fun close() = Unit
}

/** docs/PLAN_CLOUD_3.md, job 2: On this phone, Cloud and All, on all three tabs. */
class CloudViewTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** The three lists as the app wires them, with where the items are told to them as [on] says. */
    private inner class Tabs(val c: CloudVault, on: Boolean = true) {
        val view = GalleryView()
        val where = c.whereabouts(on)
        val photos = GalleryModel(c.vault, NoPictures, { it() }, { it() }, { _, _ -> false }, now = c.now, view = view).also { it.cloud.tell(where.places) }
        val files = FilesLibrary(c.vault, c.now, view = view.files)
        val audio = AudioLibrary(c.vault, c.now, view = view.audio)
        val cloud get() = view.cloud

        init { looks() }

        fun looks() { where.look(); cloud.tell(where.places); refresh() }
        fun refresh() { photos.refresh(); files.refresh(); audio.refresh() }
        fun search(text: String) = ItemSearch.terms(text).let { photos.setSearch(it); files.setSearch(it); audio.setSearch(it) }
        fun locked() { photos.locked(); files.locked(); audio.locked() }

        fun shown(): List<List<ObjectId>> = listOf(photos.items.map { it.id }, files.rows.map { it.item.id }, audio.groups.flatMap { g -> g.items.map { it.id } })
        fun pages() = listOf(photos.shelfPage, files.shelfPage, audio.shelfPage)
        fun on(shelf: Shelf): List<List<ObjectId>> { photos.setShelf(shelf); return shown() }
    }

    private val kinds = listOf(ItemV2.MEDIA_PHOTO, ItemV2.MEDIA_FILE, ItemV2.MEDIA_AUDIO)
    private fun ids(vararg items: ItemV2) = items.map { it.id }

    /** On each tab, [here] and [away] items, newest last; answers them by tab. */
    private fun CloudVault.fill(here: Int, away: Int): List<Pair<List<ItemV2>, List<ItemV2>>> = kinds.map { kind ->
        val a = List(here) { add(kind) }
        val b = List(away) { add(kind) }
        if (b.isNotEmpty()) send(*b.toTypedArray())
        a to b
    }

    @Test
    fun phoneAndCloudTogetherAreAll() {
        val c = CloudVault()
        val all = c.fill(here = 2, away = 3)
        // Its file is still to come, or gone: it stays under On this phone and says so when it is opened (rule 2).
        val missing = kinds.map { c.add(it) }
        missing.forEach { c.disk.under.delete(c.path(it.id)) }
        val t = Tabs(c)
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        val phone = t.shown()
        val cloud = t.on(Shelf.CLOUD)
        val both = t.on(Shelf.ALL)
        for (i in kinds.indices) {
            assertEquals((all[i].first + missing[i]).map { it.id }.reversed(), phone[i])
            assertEquals(all[i].second.map { it.id }.reversed(), cloud[i])
            assertEquals((all[i].first + all[i].second + missing[i]).map { it.id }.reversed(), both[i])
        }
        c.vault.lock()
    }

    /** Rule 6: "24 more in the cloud. Show". */
    @Test
    fun theNumberIsWhatShowShows() {
        val c = CloudVault()
        val all = c.fill(here = 2, away = 4)
        val album = c.vault.createAlbum("A", 1)
        val folder = c.vault.createAlbum("F", 1, forFiles = true)
        all.forEachIndexed { i, (here, away) ->
            if (i < 2) c.vault.addToAlbum(if (i == 0) album.id else folder.id, listOf(here[0].id, away[0].id, away[1].id))
            c.vault.setFavourite(listOf(here[1].id, away[1].id, away[2].id), true)
            c.vault.setCaption(away[3].id, "pier")
        }
        val t = Tabs(c)
        fun check(expected: List<Int>, why: String, places: List<Int> = listOf(0, 1, 2)) {
            assertEquals(Shelf.PHONE, t.cloud.shelf, why)
            val said = t.pages()
            val shows = t.on(Shelf.CLOUD)
            for (i in places) {
                assertEquals(expected[i], said[i].more, "$why, tab $i")
                assertEquals(expected[i], shows[i].size, "$why, tab $i")
                assertEquals(shows[i].size, said[i].cloudItems)
                assertEquals(shows[i].size * sealed(500), said[i].cloudBytes)
                assertEquals(0, t.pages()[i].more, "Cloud has no more")
                assertEquals(said[i].cloudItems, t.pages()[i].cloudItems)
            }
            t.on(Shelf.PHONE)
        }
        check(listOf(4, 4, 4), "all of it, also what is in an album")
        t.photos.openAlbum(album.id)
        t.files.openFolder(folder.id)
        check(listOf(2, 2, 4), "in an album")
        t.photos.closeAlbum()
        t.files.closeFolder()
        t.photos.setFavouritesOnly(true)
        t.files.setShow(FilesShow.FAVOURITES)
        t.audio.setShow(AudioShow.FAVOURITES)
        check(listOf(2, 2, 2), "favourites")
        t.photos.clearFilter()
        t.files.setShow(FilesShow.ALL)
        t.audio.setShow(AudioShow.ALL)
        t.search("pier")
        check(listOf(1, 1, 1), "a search")
        t.search("")
        val month = MonthKey.of(all[0].first[0].addedAt, 0)
        t.photos.setRange(MonthKey(month.year - 1, 1), MonthKey(month.year - 1, 12))
        check(listOf(0, 4, 4), "dates without any")
        t.photos.setRange(month, month)
        check(listOf(4, 4, 4), "dates")
        // By the date taken the range means the date taken, in Cloud too.
        t.photos.setSort(GallerySort.TAKEN_OLDEST)
        t.photos.setRange(month, month)
        check(listOf(4, 4, 4), "dates taken")
        c.vault.lock()
    }

    /** Rule 4: with the backup off, what is only there stays in its place. */
    @Test
    fun noBarMeansEverythingShows() {
        val c = CloudVault()
        val all = c.fill(here = 1, away = 1)
        val t = Tabs(c)
        t.on(Shelf.CLOUD)
        c.backupOff()
        t.looks()
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        assertTrue(t.pages().all { it == ShelfPage() })
        assertEquals(all.map { (a, b) -> ids(b[0], a[0]) }, t.shown())
        assertTrue(all.all { (a, b) -> t.cloud.isInCloud(b[0].id) && !t.cloud.isInCloud(a[0].id) }, "with their mark")
        t.on(Shelf.CLOUD)
        assertEquals(Shelf.PHONE, t.cloud.shelf, "there is nothing to choose")
        // On again: the bar is back, and the choice begins anew.
        c.driveOn()
        t.looks()
        assertEquals(all.map { (a, _) -> ids(a[0]) }, t.shown())
        // The last one comes back while Cloud is chosen.
        t.on(Shelf.CLOUD)
        all.dropLast(1).forEach { (_, b) -> c.bringBack(b[0]) }
        t.looks()
        assertEquals(Shelf.CLOUD, t.cloud.shelf)
        c.bringBack(all.last().second[0])
        t.looks()
        assertFalse(t.cloud.barShown)
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        assertEquals(all.map { (a, b) -> ids(b[0], a[0]) }, t.shown())
        c.vault.lock()
    }

    /** What is only in Recently deleted, or a note, makes no bar. */
    @Test
    fun theBarIsForWhatTheListsHave() {
        val c = CloudVault()
        val (a, b) = List(2) { c.add() }
        val note = c.add(ItemV2.MEDIA_NOTE)
        c.send(a, note)
        val t = Tabs(c)
        assertTrue(t.cloud.barShown)
        assertFalse(t.cloud.isInCloud(note.id), "always on the phone (rule 9)")
        c.vault.moveToRecentlyDeleted(listOf(a.id), c.ms)
        t.looks()
        assertFalse(t.cloud.barShown)
        assertEquals(ids(b), t.photos.items.map { it.id })
        c.vault.undoDelete(listOf(a.id), c.ms)
        t.refresh()
        assertEquals(ids(b), t.photos.items.map { it.id }.filter { !t.cloud.isInCloud(it) }, "and it does not pass for one of this phone meanwhile")
        t.looks()
        assertEquals(ids(b), t.photos.items.map { it.id })
        assertEquals(1, t.photos.shelfPage.more)
        c.vault.lock()
    }

    /** Rule 5, and rule 10: covers and counts stay those of the whole album. */
    @Test
    fun cloudLooksInEveryAlbum() {
        val c = CloudVault()
        val all = c.fill(here = 1, away = 2)
        val album = c.vault.createAlbum("A", 1)
        val folder = c.vault.createAlbum("F", 1, forFiles = true)
        c.vault.addToAlbum(album.id, all[0].let { (a, b) -> listOf(a[0].id, b[0].id) })
        c.vault.addToAlbum(folder.id, all[1].let { (a, b) -> listOf(a[0].id, b[0].id) })
        val t = Tabs(c)
        assertEquals(listOf(emptyList(), emptyList(), ids(all[2].first[0])), t.shown(), "loose ones on this phone")
        assertFalse(t.photos.everythingInAlbums || t.files.everythingInFolders, "one that is loose is in the cloud")
        val tiles = t.photos.albums
        assertEquals(all.map { (_, b) -> ids(b[1], b[0]) }, t.on(Shelf.CLOUD))
        assertFalse(t.photos.looseOnly || t.files.showFolders)
        assertEquals(tiles, t.photos.albums)
        assertEquals(2, t.files.folders.single().count)
        // All together is the main list as ever: what is in an album is in its album.
        assertEquals(listOf(ids(all[0].second[1]), ids(all[1].second[1]), all[2].let { (a, b) -> ids(b[1], b[0], a[0]) }), t.on(Shelf.ALL))
        t.on(Shelf.CLOUD)
        t.photos.openAlbum(album.id)
        t.files.openFolder(folder.id)
        assertEquals(listOf(ids(all[0].second[0]), ids(all[1].second[0])), t.shown().take(2), "with one open, that one's")
        c.vault.lock()
    }

    /** Rule 7. */
    @Test
    fun cloudHasItsOwnOrder() {
        val c = CloudVault()
        val sizes = listOf(3_000, 200_000, 70_000)
        val all = kinds.map { kind -> sizes.map { c.add(kind, size = it) }.also { c.send(*it.toTypedArray()) } }
        val t = Tabs(c)
        t.photos.setSort(GallerySort.TAKEN_OLDEST)
        t.files.setSort(com.cairnlabs.core.files.FilesSort.NAME)
        t.audio.setSort(com.cairnlabs.core.audio.AudioSort.LONGEST)
        assertEquals(all.map { (a, b, d) -> ids(d, b, a) }, t.on(Shelf.CLOUD), "newest first")
        assertTrue(t.photos.arranged.headed)
        t.photos.setCloudSort(CloudSort.LARGEST)
        assertEquals(all.map { (a, b, d) -> ids(b, d, a) }, t.shown())
        val grid = t.photos.arranged
        assertFalse(grid.headed)
        assertEquals(listOf(0 to 3), grid.sections.map { it.start to it.count }, "the grid still draws all of it")
        assertNull(t.photos.sectionAt(1))
        assertEquals("", t.audio.groups.single().label)
        t.on(Shelf.ALL)
        assertEquals(GallerySort.TAKEN_OLDEST, t.photos.sort)
        assertEquals(ids(all[0][0], all[0][1], all[0][2]), t.photos.items.map { it.id }, "the other lists keep theirs")
        c.vault.lock()
    }

    /** What photo search found goes by the same shelf as the words, and is counted the same (the smart features, joined 2026-12-27). */
    @Test
    fun whatIsFoundInPhotosGoesByTheShelfToo() {
        val c = CloudVault()
        val here = List(3) { c.add() }
        val away = List(4) { c.add() }
        c.vault.setCaption(here[0].id, "dog")
        c.vault.setCaption(away[0].id, "dog")
        c.send(*away.toTypedArray())
        val t = Tabs(c)
        try {
            t.search("dog")
            ItemSearch.meaning = MeaningHits(ItemSearch.terms("dog"), listOf(away[1].id, here[1].id), listOf(here[2].id, away[2].id))
            t.refresh()
            assertEquals(ids(here[0], here[1]), t.photos.items.map { it.id })
            assertEquals(1, t.photos.arranged.lessHidden)
            assertEquals(2, t.photos.shelfPage.more)
            assertEquals(ids(away[0], away[1]), t.on(Shelf.CLOUD)[0], "as many as were said")
            assertEquals(1, t.photos.arranged.lessHidden)
            assertEquals(2, t.photos.shelfPage.cloudItems)
            assertEquals(ids(away[0], here[0], away[1], here[1]), t.on(Shelf.ALL)[0])
            t.on(Shelf.PHONE)
            t.photos.showLessLikely()
            assertEquals(ids(here[0], here[1], here[2]), t.photos.items.map { it.id })
            assertEquals(3, t.photos.shelfPage.more)
        } finally {
            ItemSearch.meaning = null
        }
        c.vault.lock()
    }

    /** A category or a person opens as an album does, so it goes by the shelf as well. */
    @Test
    fun aCategoryGoesByTheShelf() {
        val c = CloudVault()
        val here = List(2) { c.add() }
        val away = List(2) { c.add() }
        val album = c.vault.createAlbum("A", 1)
        c.vault.addToAlbum(album.id, listOf(here[0].id, away[0].id))
        c.vault.setPhotoSearchOn(true)
        c.vault.setSmartCategories(listOf(SmartCategory("Pets", "a dog")))
        c.send(*away.toTypedArray())
        val t = Tabs(c)
        t.photos.openAlbum(OpenAlbum.Category("Pets", setOf(here[0].id, away[0].id, away[1].id)))
        assertEquals(ids(here[0]), t.photos.items.map { it.id })
        assertEquals(1, t.photos.inScope)
        assertEquals(2, t.photos.shelfPage.more)
        assertEquals(ids(away[1], away[0]), t.on(Shelf.CLOUD)[0])
        assertEquals(ids(away[1], away[0], here[0]), t.on(Shelf.ALL)[0])
        t.locked()
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        assertNull(t.photos.open)
        c.vault.lock()
    }

    @Test
    fun largestFirstOnThisPhoneLeavesTheCloudsOwnOrderAlone() {
        val c = CloudVault()
        val here = listOf(3_000, 200_000).map { c.add(size = it) }
        val away = listOf(200_000, 3_000).map { c.add(size = it) }
        c.send(*away.toTypedArray())
        val t = Tabs(c)
        t.photos.setSort(GallerySort.LARGEST)
        assertEquals(ids(here[1], here[0]), t.photos.items.map { it.id })
        assertTrue(t.photos.arranged.sections.all { it.section is SizeBand })
        assertEquals(ids(away[1], away[0]), t.on(Shelf.CLOUD)[0], "newest first")
        assertTrue(t.photos.arranged.sections.all { it.section is MonthKey })
        c.vault.lock()
    }

    @Test
    fun eachKindOfEmptyIsTold() {
        val c = CloudVault()
        val t = Tabs(c)
        fun empties() = t.pages().map { it.empty }
        assertEquals(List(3) { ShelfEmpty.NOTHING }, empties())
        val photo = c.add()
        val file = c.add(ItemV2.MEDIA_FILE, caption = "tax")
        c.add(ItemV2.MEDIA_FILE)
        c.send(photo, file)
        t.looks()
        assertEquals(listOf(ShelfEmpty.ONLY_IN_CLOUD, null, ShelfEmpty.NOTHING), empties())
        assertEquals(1, t.photos.shelfPage.more)
        t.search("tax")
        assertEquals(listOf(ShelfEmpty.NO_MATCH, ShelfEmpty.NO_MATCH_HERE, ShelfEmpty.NOTHING), empties())
        assertEquals(1, t.files.shelfPage.more)
        t.on(Shelf.CLOUD)
        assertEquals(listOf(ShelfEmpty.NO_MATCH, null, ShelfEmpty.NOTHING_IN_CLOUD), empties())
        t.search("nowhere")
        t.on(Shelf.ALL)
        assertEquals(listOf(ShelfEmpty.NO_MATCH, ShelfEmpty.NO_MATCH, ShelfEmpty.NOTHING), empties())
        c.vault.lock()
    }

    @Test
    fun theChoiceGoesWithTheShelf() {
        val c = CloudVault()
        val all = c.fill(here = 2, away = 2)
        val t = Tabs(c)
        t.photos.selectAll()
        t.files.choice.all(t.files.rows.map { it.item.id })
        t.audio.selectAll()
        assertEquals(all.map { (a, _) -> a.map { it.id }.toSet() }, listOf(t.photos.selection, t.files.choice.ids, t.audio.choice.ids), "all that shows, and no more")
        t.audio.setShelf(Shelf.CLOUD) // from any tab
        assertEquals(List(3) { emptySet<ObjectId>() }, listOf(t.photos.selection, t.files.choice.ids, t.audio.choice.ids))
        t.photos.selectAll()
        t.photos.setCloudSort(CloudSort.LARGEST)
        assertEquals(2, t.photos.selection.size, "an order takes nothing away")
        // One comes back, and is chosen no more: it does not show here now.
        c.bringBack(all[0].second[0])
        t.looks()
        assertEquals(setOf(all[0].second[1].id), t.photos.selection)
        // What plays ends with the row that it had.
        t.audio.tap(all[2].second[0])
        t.files.setShelf(Shelf.ALL)
        assertEquals(all[2].second[0].id, t.audio.open?.id)
        t.files.setShelf(Shelf.PHONE)
        assertNull(t.audio.open)
        c.vault.lock()
    }

    /** 3.13: after a restore with a choice "On this phone" would be empty, and the vault would look lost. Once, and only for that unlock. */
    @Test
    fun afterARestoreWithAChoiceTheVaultOpensWithAll() {
        val c = CloudVault()
        c.fill(here = 0, away = 2)
        val told = c.whereabouts(true).also { it.look() }.places
        val v = CloudView()
        v.startWithAll()
        v.tell(com.cairnlabs.core.backup.auto.Places(emptyMap(), any = true, backupOn = true, known = false))
        assertEquals(Shelf.ALL, v.showing, "nothing is left out while it is not known where things are")
        assertFalse(v.barShown)
        v.tell(told)
        assertEquals(Shelf.ALL to true, v.shelf to v.barShown)
        // The owner's own choice, and what comes after it, is not turned back.
        v.choose(Shelf.PHONE)
        v.tell(told!!.copy(any = true))
        assertEquals(Shelf.PHONE, v.shelf)
        v.choose(Shelf.CLOUD)

        // The next unlock is as ever, also with the same object.
        v.locked()
        v.tell(told)
        assertEquals(Shelf.PHONE, v.shelf)
        // Asked for when it is known already: at once.
        v.startWithAll()
        assertEquals(Shelf.ALL, v.shelf)
        v.locked()
        v.startWithAll()
        v.locked()
        v.tell(told)
        assertEquals(Shelf.PHONE, v.shelf, "a lock before the first look ends it")

        // Nothing is in the cloud after all: something put there an hour later does not turn the lists over.
        v.locked()
        v.startWithAll()
        v.tell(com.cairnlabs.core.backup.auto.Places(emptyMap(), any = false, backupOn = true))
        v.tell(told)
        assertEquals(Shelf.PHONE, v.shelf)
        c.vault.lock()
    }

    @Test
    fun aLockGoesBackToThisPhone() {
        val c = CloudVault()
        c.fill(here = 1, away = 1)
        val t = Tabs(c)
        t.on(Shelf.CLOUD)
        t.photos.setCloudSort(CloudSort.LARGEST)
        c.vault.lock()
        t.where.locked()
        t.locked()
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        assertEquals(CloudSort.NEWEST, t.cloud.sort)
        assertNull(t.cloud.places)
        c.reopen()
        assertEquals(Shelf.PHONE, Tabs(c).cloud.shelf)
        c.vault.lock()
    }

    /** Right after an unlock: nothing of the cloud among what is on this phone, and nothing said about a backup. */
    @Test
    fun nothingOfTheCloudShowsUpForAMoment() {
        val c = CloudVault()
        val all = c.fill(here = 1, away = 1)
        val w = c.whereabouts()
        val view = GalleryView()
        val m = GalleryModel(c.vault, NoPictures, { it() }, { it() }, { _, _ -> false }, now = c.now, view = view).also { it.cloud.tell(w.places) }
        assertEquals(ids(all[0].first[0]), m.items.map { it.id })
        assertEquals(ShelfPage(), m.shelfPage)
        c.vault.moveToRecentlyDeleted(ids(all[0].first[0]), c.ms)
        m.refresh()
        assertEquals(ShelfPage(), m.shelfPage, "not even that it is empty")
        c.vault.lock()
    }

    @Test
    fun withoutWhereaboutsNothingChanges() {
        val c = CloudVault()
        c.fill(here = 3, away = 3)
        val album = c.vault.createAlbum("A", 1)
        c.vault.addToAlbum(album.id, c.vault.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO }.take(4).map { it.id })
        val t = Tabs(c, on = false)
        assertNull(t.cloud.places)
        assertEquals(c.vault.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO && it.albumIds.isEmpty() }.map { it.id }.reversed(), t.shown()[0])
        assertEquals(c.vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }.map { it.id }.reversed(), t.shown()[1])
        assertEquals(c.vault.items.filter { it.mediaType == ItemV2.MEDIA_AUDIO }.map { it.id }.reversed(), t.shown()[2])
        assertEquals(2, t.photos.inScope)
        assertEquals(4, t.photos.inAlbumsCount)
        t.on(Shelf.CLOUD)
        assertEquals(Shelf.PHONE, t.cloud.shelf)
        assertTrue(t.pages().all { it == ShelfPage() })
        c.vault.lock()
    }

    /** The first risk of the plan: an item in neither place. Every mix of kind, place, album, filter and search. */
    @Test
    fun noItemIsEverInNeitherPlace() {
        for (seed in 1..12) {
            val r = Random(seed)
            val c = CloudVault()
            val album = c.vault.createAlbum("A", 1)
            val folder = c.vault.createAlbum("F", 1, forFiles = true)
            repeat(30) {
                val kind = kinds.random(r)
                val item = c.add(kind, caption = listOf("", "pier", "tax").random(r))
                if (r.nextBoolean() && kind != ItemV2.MEDIA_AUDIO) c.vault.addToAlbum(if (kind == ItemV2.MEDIA_FILE) folder.id else album.id, listOf(item.id))
                if (r.nextInt(3) == 0) c.vault.setFavourite(listOf(item.id), true)
                when (r.nextInt(5)) {
                    0, 1 -> c.send(item)
                    2 -> c.disk.under.delete(c.path(item.id))
                    3 -> c.send(item, gone = false)
                }
            }
            val t = Tabs(c)
            val plain = Tabs(c, on = false)
            assertTrue(t.cloud.barShown)
            repeat(12) { turn ->
                val why = "seed $seed, turn $turn"
                val inAlbum = r.nextInt(3) == 0
                val favourites = r.nextInt(3) == 0
                val words = listOf("", "", "pier").random(r)
                for (x in listOf(t, plain)) {
                    if (inAlbum) { x.photos.openAlbum(album.id); x.files.openFolder(folder.id) } else { x.photos.closeAlbum(); x.files.closeFolder() }
                    x.photos.setFavouritesOnly(favourites)
                    x.files.setFavouritesOnly(favourites)
                    x.audio.setFavouritesOnly(favourites)
                    x.search(words)
                }
                val everywhere = inAlbum || favourites || words != ""
                val phone = t.on(Shelf.PHONE)
                val said = t.pages()
                val cloud = t.on(Shelf.CLOUD)
                val both = t.on(Shelf.ALL)
                assertEquals(plain.shown(), both, "$why: All is the list as it always was")
                for (i in kinds.indices) {
                    assertEquals(both[i].filter { !t.cloud.isInCloud(it) }, phone[i], why)
                    assertTrue(phone[i].none { it in cloud[i] } && cloud[i].all(t.cloud::isInCloud), why)
                    assertTrue(cloud[i].containsAll(both[i] - phone[i].toSet()), why)
                    if (everywhere && (inAlbum || i != 0)) assertEquals(both[i].toSet(), phone[i].toSet() + cloud[i], why)
                    assertEquals(cloud[i].size, said[i].more, why)
                    assertEquals(phone[i].isEmpty(), said[i].empty != null, why)
                }
            }
            c.vault.lock()
        }
    }
}

package com.cairnlabs.core.ui

import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.audio.AudioShow
import com.cairnlabs.core.audio.AudioSort
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.files.FilesShow
import com.cairnlabs.core.files.FilesSort
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryKind
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.gallery.GalleryView
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The filter sheet of Photos, Audio and Files (Owner 2026-12-27): what it counts is what the list then shows. */
class FilterSheetTest {
    private lateinit var vault: UnlockedVaultV2

    // 1 January 2026, and months of 31 days from there: always well inside the month meant.
    private val jan = 1_767_225_600_000L
    private fun month(n: Int, year: Int = 2026) = jan + ((year - 2026) * 365L + (n - 1) * 30L + 10) * 86_400_000L
    private fun key(n: Int, year: Int = 2026) = MonthKey(year, n)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(type: Long, mime: String, at: Long, name: String = "", taken: Long = at): ItemV2 =
        vault.addItem(NewItemV2(type, mime, createdAt = taken, addedAt = at, originalName = name), AppVaults.source(AppVaults.content(200)), null)

    private fun photo(at: Long, taken: Long = at) = add(ItemV2.MEDIA_PHOTO, "image/jpeg", at, taken = taken)
    private fun video(at: Long) = add(ItemV2.MEDIA_VIDEO, "video/mp4", at)
    private fun gallery(view: GalleryView = GalleryView()) =
        GalleryModel(vault, NoThumbs, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { month(12) }, view = view)

    // ---- Months ----

    @Test
    fun aRangeOfMonthsSaysItself() {
        assertNull(MonthRange().label)
        assertEquals("Oct 2026", MonthRange(key(10), key(10)).label)
        assertEquals("Oct to Dec 2026", MonthRange(key(10), key(12)).label)
        assertEquals("Nov 2026 to Jan 2027", MonthRange(key(11), key(1, 2027)).label)
        assertEquals("From Oct 2026", MonthRange(from = key(10)).label)
        assertEquals("To Dec 2026", MonthRange(to = key(12)).label)
    }

    @Test
    fun eitherEndMayBeOpenAndTheTwoArePutInOrder() {
        assertTrue(MonthRange().any && MonthRange().admits(key(1)))
        val from = MonthRange(from = key(3))
        assertTrue(from.admits(key(3)) && from.admits(key(1, 2027)) && !from.admits(key(2)))
        assertEquals(MonthRange(key(3), key(9)), MonthRange(key(9), key(3)).inOrder())
        assertEquals(MonthRange(key(2), key(5)), MonthRange(from = key(5)).withEnd(FilterText.TO, key(2)))
        assertEquals(MonthRange(to = key(5)), MonthRange(key(2), key(5)).withEnd(FilterText.FROM, null))
    }

    @Test
    fun theYearsGoAsFarBackAsThereIsSomething() {
        assertNull(filterYears(emptyList(), MonthRange()))
        assertEquals(2019..2026, filterYears(listOf(key(4, 2019), key(1)), MonthRange()))
        assertEquals(2019..2027, filterYears(listOf(key(4, 2019), key(1)), MonthRange(to = key(1, 2027))), "what is chosen can be reached")
    }

    // ---- Words and places ----

    @Test
    fun theButtonSaysHowManyAndNothingWhenNoneFit() {
        assertEquals("Show 1,204 items", FilterText.done(1204))
        assertEquals("Show 1 item", FilterText.done(1))
        assertEquals("Nothing fits", FilterText.done(0))
        assertEquals("Show all", FilterText.done(0, everything = true), "the way back when every photo is in an album")
    }

    @Test
    fun whatIsChosenStandsAsSmallButtonsKindFirst() {
        var off = ""
        val chosen = chosenFilters("Videos", MonthRange(from = key(10)), { off += "kind" }, { off += "dates" })
        assertEquals(listOf("Videos", "From Oct 2026"), chosen.map { it.words })
        chosen.last().onRemove()
        assertEquals("dates", off)
        assertEquals(emptyList(), chosenFilters(null, MonthRange(), {}, {}))
        assertEquals("Remove Videos", FilterText.remove("Videos"))
    }

    @Test
    fun theButtonStandsOnTheFirstHeaderOnlyWhileNothingIsChosen() {
        assertTrue(filterOnHeader(chosen = false, searching = false, selecting = false, headers = 3))
        assertFalse(filterOnHeader(chosen = true, searching = false, selecting = false, headers = 3))
        assertFalse(filterOnHeader(chosen = false, searching = true, selecting = false, headers = 3))
        assertFalse(filterOnHeader(chosen = false, searching = false, selecting = true, headers = 3))
        assertFalse(filterOnHeader(chosen = false, searching = false, selecting = false, headers = 0), "nothing to stand on")
    }

    // ---- Photos ----

    @Test
    fun onPhotosTheCountIsWhatThenShows() {
        for (m in 1..6) photo(month(m))
        video(month(5)); video(month(6))
        val m = gallery()
        for (filter in listOf(GalleryFilter(), GalleryFilter(kind = GalleryKind.VIDEOS), GalleryFilter().within(MonthRange(key(4), key(5))), GalleryFilter(favouritesOnly = true))) {
            for (sort in GallerySort.entries) {
                val before = m.items.size
                val told = m.countWith(filter, sort)
                assertEquals(before, m.items.size, "counting changes nothing")
                m.setLook(filter, sort)
                assertEquals(told, m.items.size, "$filter $sort")
                m.setLook(GalleryFilter(), GallerySort.DEFAULT)
            }
        }
        assertEquals(3, m.countWith(GalleryFilter().within(MonthRange(key(4), key(5))), GallerySort.DEFAULT))
    }

    @Test
    fun onPhotosFavouritesInAlbumsCountTooAndLooseOnesOtherwise() {
        val inAlbum = photo(month(1))
        photo(month(2))
        val album = vault.createAlbum("Trip", 1)
        vault.addToAlbum(album.id, listOf(inAlbum.id))
        vault.setFavourite(listOf(inAlbum.id), true)
        val m = gallery()
        assertEquals(1, m.countWith(GalleryFilter(), GallerySort.DEFAULT), "as the grid: photos in albums are in their albums")
        assertEquals(1, m.countWith(GalleryFilter(favouritesOnly = true), GallerySort.DEFAULT))
        assertEquals(2, m.countWith(GalleryFilter(), GallerySort.LARGEST), "the size order looks everywhere")
        assertEquals(listOf(key(1), key(2)), m.monthsWith(GallerySort.DEFAULT))
    }

    @Test
    fun theMonthsAreOfTheChosenOrdersDate() {
        photo(month(6), taken = month(2))
        val m = gallery()
        val february = GalleryFilter().within(MonthRange(key(2), key(2)))
        assertEquals(listOf(key(6)), m.monthsWith(GallerySort.ADDED_NEWEST))
        assertEquals(listOf(key(2)), m.monthsWith(GallerySort.TAKEN_NEWEST))
        assertEquals(0, m.countWith(february, GallerySort.ADDED_NEWEST))
        assertEquals(1, m.countWith(february, GallerySort.TAKEN_NEWEST))
    }

    @Test
    fun theSmallButtonsOnPhotosTakeOffOneThingEach() {
        for (m in 1..3) { photo(month(m)); video(month(m)) }
        val m = gallery()
        m.setLook(GalleryFilter(kind = GalleryKind.VIDEOS).within(MonthRange(from = key(2))), GallerySort.DEFAULT)
        assertEquals(listOf("Videos", "From Feb 2026"), chosenOnPhotos(m).map { it.words })
        assertEquals(2, m.items.size)
        chosenOnPhotos(m).first().onRemove()
        assertEquals(listOf("From Feb 2026"), chosenOnPhotos(m).map { it.words }, "the dates stay")
        assertEquals(4, m.items.size)
        chosenOnPhotos(m).single().onRemove()
        assertEquals(6, m.items.size)
    }

    // ---- Audio and Files ----

    @Test
    fun onAudioTheCountIsWhatThenShows() {
        val recordings = (1..4).map { add(ItemV2.MEDIA_AUDIO, "audio/mp4", month(it), "take $it") }
        vault.setFavourite(listOf(recordings[0].id, recordings[3].id), true)
        val lib = AudioLibrary(vault, now = { month(12) })
        assertEquals((1..4).map { key(it) }, lib.monthsHere())
        for (show in AudioShow.entries) for (range in listOf(MonthRange(), MonthRange(from = key(3)))) {
            val told = lib.countWith(show, range)
            lib.setLook(show, range, AudioSort.NAME)
            assertEquals(told, lib.shown, "$show $range")
        }
        lib.setLook(AudioShow.FAVOURITES, MonthRange(from = key(3)), AudioSort.NEWEST)
        assertTrue(lib.filtered)
        assertEquals(1, lib.shown)
        lib.setSearch(ItemSearch.terms("take 1"))
        assertEquals(0, lib.countWith(AudioShow.FAVOURITES, lib.range), "the search counts too")
        lib.setSearch(emptyList())
        lib.clearFilter()
        assertFalse(lib.filtered)
        assertEquals(4, lib.shown)
    }

    @Test
    fun onFilesTheCountIsWhatThenShowsInAndOutOfFolders() {
        val files = (1..4).map { add(ItemV2.MEDIA_FILE, "application/pdf", month(it), "paper $it.pdf") }
        val folder = vault.createAlbum("Papers", 1, forFiles = true)
        vault.addToAlbum(folder.id, listOf(files[0].id, files[3].id))
        vault.setFavourite(listOf(files[0].id), true)
        val lib = FilesLibrary(vault, { month(12) })
        assertEquals((1..4).map { key(it) }, lib.monthsHere())
        for (open in listOf(false, true)) {
            if (open) lib.openFolder(folder.id)
            for (show in FilesShow.entries) for (range in listOf(MonthRange(), MonthRange(to = key(2)))) {
                val told = lib.countWith(show, range)
                lib.setLook(show, range, FilesSort.OLDEST)
                assertEquals(told, lib.rows.size, "$show $range open=$open")
            }
            lib.clearFilter()
            assertEquals(2, lib.rows.size)
        }
    }

    @Test
    fun aLockedVaultCountsNothing() {
        photo(month(1)); add(ItemV2.MEDIA_AUDIO, "audio/mp4", month(1)); add(ItemV2.MEDIA_FILE, "application/pdf", month(1))
        val m = gallery()
        val audio = AudioLibrary(vault, now = { month(12) })
        val files = FilesLibrary(vault, { month(12) })
        vault.close()
        assertEquals(0, m.countWith(GalleryFilter(), GallerySort.DEFAULT) + audio.countWith(AudioShow.ALL, MonthRange()) + files.countWith(FilesShow.ALL, MonthRange()))
        assertEquals(emptyList(), m.monthsWith(GallerySort.DEFAULT) + audio.monthsHere() + files.monthsHere())
    }

    // ---- The two pages ----

    @Test
    fun facesAndCategoriesStandAsManyAcrossAsFit() {
        assertEquals(listOf(3, 3, 4), listOf(288f, 380f, 608f).map { facesAcross(it, large = false) })
        assertEquals(listOf(2, 2), listOf(288f, 380f).map { facesAcross(it, large = true) })
        assertEquals(listOf(2, 2, 4), listOf(288f, 380f, 808f).map { categoriesAcross(it, large = false) })
        assertEquals(listOf(1, 1, 2), listOf(288f, 380f, 500f).map { categoriesAcross(it, large = true) })
    }

    private object NoThumbs : ThumbnailSource<String> {
        override fun leaseIfCached(id: ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
        override fun lease(id: ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}

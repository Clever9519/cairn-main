package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.FindShow
import com.cairnlabs.core.ui.findShowFilter
import com.cairnlabs.core.ui.findShowOf
import com.cairnlabs.core.ui.findShows
import com.cairnlabs.core.ui.gridIndexOf
import com.cairnlabs.core.ui.sectionSelectLabel
import com.cairnlabs.core.ui.sortChipLabel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.4: sort, filter, month headers and select all, with a real vault in memory. */
class GalleryFindTest {

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(createdAt: Long, addedAt: Long, video: Boolean = false, size: Int = 200): ItemV2 =
        vault.addItem(
            NewItemV2(
                if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO,
                if (video) "video/mp4" else "image/jpeg",
                createdAt = createdAt, addedAt = addedAt,
            ),
            AppVaults.source(AppVaults.content(size, seed = (createdAt xor addedAt).toInt())),
            null,
        )

    @Test
    fun filesAreNotOnThePhotosTab() {
        val photo = add(1_000, 1_000)
        val file = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 2_000, addedAt = 2_000, originalName = "a.pdf"),
            AppVaults.source(AppVaults.content(200)),
            null,
        )
        val shown = GalleryArrange.arrange(vault.manifest.items, null, GallerySort.TAKEN_NEWEST, GalleryFilter()) { 0 }
        assertEquals(listOf(photo.id), shown.map { it.id })
        assertFalse(file.id in shown.map { it.id })
    }

    /** A view on date taken, newest first: the default before P32.6, which these month and range tests are about. */
    private fun taken() = GalleryView().apply { sort = GallerySort.TAKEN_NEWEST }

    private fun model(view: GalleryView = GalleryView(), offset: (Long) -> Int = { 0 }) = GalleryModel(
        vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { 1L }, view = view, zoneOffsetMs = offset,
    )

    // UTC midnight on the first of a month, and days after it.
    private fun utc(year: Int, month: Int, day: Int = 1, hour: Int = 0): Long {
        var days = 0L
        for (y in 1970 until year) days += if (leap(y)) 366 else 365
        for (y in year until 1970) days -= if (leap(y)) 366 else 365
        val lengths = intArrayOf(31, if (leap(year)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        for (m in 1 until month) days += lengths[m - 1]
        days += day - 1
        return days * 86_400_000L + hour * 3_600_000L
    }

    private fun leap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

    // ---- Search in Photos ------------------------------------------------------------

    @Test
    fun aNewSearchStartsAtAllWithNoLessLikelyShown() {
        val a = add(1_000, 1_000)
        val b = add(2_000, 2_000)
        val weak = add(3_000, 3_000)
        val model = model()
        ItemSearch.meaning = com.cairnlabs.core.smart.photo.MeaningHits(listOf("beach"), listOf(a.id, b.id), listOf(weak.id))
        model.search.openSearch()
        model.search.query = "beach"
        model.setSearch(model.search.terms)
        assertEquals(listOf(a.id, b.id), model.items.map { it.id }) // best first, not newest first
        assertEquals(1, model.arranged.lessHidden)
        model.setSearchKind(com.cairnlabs.core.find.SearchKind.THINGS)
        model.showLessLikely()
        assertEquals(listOf(a.id, b.id, weak.id), model.items.map { it.id })
        assertEquals(listOf("Best matches", "Less likely"), model.sections.map { it.section.label })
        model.selectAll()
        assertEquals(3, model.selection.size)
        model.clearSelection()

        // The words edited: the chip stays, less likely is asked again.
        model.setSearch(listOf("beac"))
        assertEquals(com.cairnlabs.core.find.SearchKind.THINGS, model.searchKind)
        model.setSearch(listOf("beach"))
        assertEquals(1, model.arranged.lessHidden)
        // Emptied: All again, and months are back.
        model.setSearch(emptyList())
        assertEquals(com.cairnlabs.core.find.SearchKind.ALL, model.searchKind)
        assertTrue(model.sections.single().section is MonthKey)
        assertEquals(listOf(weak.id, b.id, a.id), model.items.map { it.id })
        ItemSearch.meaning = null
    }

    @Test
    fun theSearchByWhatIsInPhotosIsPendingUntilItAnswers() {
        add(1_000, 1_000)
        val model = model()
        model.setSearch(listOf("beach"))
        assertTrue(model.arranged.meaningPending)
        model.meaningAnswered(listOf("beach"))
        assertFalse(model.arranged.meaningPending)
    }

    @Test
    fun filtersStillNarrowASearch() {
        val photo = add(1_000, 1_000)
        val video = add(2_000, 2_000, video = true)
        ItemSearch.meaning = com.cairnlabs.core.smart.photo.MeaningHits(listOf("beach"), listOf(photo.id, video.id))
        val model = model()
        model.setSearch(listOf("beach"))
        model.setKind(GalleryKind.VIDEOS)
        assertEquals(listOf(video.id), model.items.map { it.id })
        ItemSearch.meaning = null
    }

    // ---- A Smart feature that goes off, or whose results are deleted (review fix 2026-12-26) ----

    private fun GalleryModel<String>.search(words: String) {
        search.openSearch()
        search.query = words
        setSearch(search.terms)
    }

    @Test
    fun aTypedSearchLosesWhatPhotoSearchFoundAndAsksAgain() {
        val beach = add(1_000, 1_000)
        val view = GalleryView()
        val model = model(view)
        try {
            model.search("beach")
            val asked = ItemSearch.askMeaning()
            assertTrue(ItemSearch.answerMeaning(asked, com.cairnlabs.core.smart.photo.MeaningHits(listOf("beach"), listOf(beach.id))))
            model.meaningAnswered(listOf("beach"))
            assertEquals(listOf(beach.id), model.items.map { it.id })
            val late = ItemSearch.askMeaning()

            view.resultsGone(SmartShard.KIND_IMAGE_VECTORS)
            model.refresh()
            assertTrue(model.items.isEmpty())
            assertTrue(model.search.open && model.search.query == "beach", "the words stay")
            assertEquals(1, model.smartChanges, "the search is asked again, so waiting ends")
            assertFalse(ItemSearch.answerMeaning(late, com.cairnlabs.core.smart.photo.MeaningHits(listOf("beach"), listOf(beach.id))), "in flight")
            model.meaningAnswered(listOf("beach"))
            assertFalse(model.arranged.meaningPending)

            // Closed and opened again, and in a gallery made anew.
            model.search.close()
            model.setSearch(model.search.terms)
            assertEquals(1, model.items.size)
            model.search("beach")
            assertTrue(model.items.isEmpty())
            assertTrue(model(view).items.isEmpty())
        } finally {
            ItemSearch.meaning = null
        }
    }

    // ---- Months ----------------------------------------------------------------------

    @Test
    fun monthsComeFromCivilDatesAcrossLeapYearsAndBefore1970() {
        assertEquals(MonthKey(1970, 1), MonthKey.fromEpochDay(0))
        assertEquals(MonthKey(1969, 12), MonthKey.fromEpochDay(-1))
        assertEquals(MonthKey(2000, 2), MonthKey.of(utc(2000, 2, 29, 23), 0), "a leap day")
        assertEquals(MonthKey(2000, 3), MonthKey.of(utc(2000, 3, 1), 0))
        assertEquals(MonthKey(2026, 11), MonthKey.of(utc(2026, 11, 14, 12), 0))
        assertEquals(MonthKey(1955, 6), MonthKey.of(utc(1955, 6, 15), 0), "pre-1970 EXIF dates survive (spec §6.3)")
        // Every day for ten years lands in the month the slow way says.
        var day = utc(2019, 1) / 86_400_000L
        for (y in 2019..2028) for (m in 1..12) {
            val first = utc(y, m) / 86_400_000L
            assertEquals(MonthKey(y, m), MonthKey.fromEpochDay(first))
            assertEquals(if (m == 1) MonthKey(y - 1, 12) else MonthKey(y, m - 1), MonthKey.fromEpochDay(first - 1))
            day = first
        }
        assertTrue(day > 0)
    }

    @Test
    fun theMonthFollowsThePhonesZoneNotUtc() {
        val lateOctoberUtc = utc(2026, 10, 31, 20) // 01:30 on 1 November in India
        assertEquals(MonthKey(2026, 10), MonthKey.of(lateOctoberUtc, 0))
        assertEquals(MonthKey(2026, 11), MonthKey.of(lateOctoberUtc, 19_800_000))
        assertEquals(MonthKey(2026, 10), MonthKey.of(utc(2026, 11, 1, 3), -5 * 3_600_000), "behind UTC")
    }

    @Test
    fun monthLabelsAndOrder() {
        assertEquals("November 2026", MonthKey(2026, 11).label)
        assertEquals("Nov 2026", MonthKey(2026, 11).shortLabel)
        assertTrue(MonthKey(2025, 12) < MonthKey(2026, 1))
        assertFailsWith<IllegalArgumentException> { MonthKey(2026, 13) }
    }

    // ---- Sort ------------------------------------------------------------------------

    @Test
    fun theDefaultOrderIsDateAddedNewestFirst() {
        val items = listOf(add(utc(2026, 3), utc(2026, 5)), add(0, utc(2026, 4)), add(utc(2026, 3), utc(2026, 6)), add(utc(2025, 1), utc(2026, 1)))
        val m = model()
        assertEquals(GallerySort.ADDED_NEWEST, m.sort, "P32.6")
        assertEquals(vault.manifest.items.sortedByDescending { it.addedAt }.map { it.id }, m.items.map { it.id })
        assertEquals("Newest", sortChipLabel(m.sort))
        assertEquals(4, items.size)
    }

    @Test
    fun eachSortOrdersByItsOwnDate() {
        val old = add(createdAt = utc(2020, 1), addedAt = utc(2026, 9))
        val noDate = add(createdAt = 0, addedAt = utc(2026, 5)) // taken date unknown: uses the date added
        val recent = add(createdAt = utc(2026, 8), addedAt = utc(2026, 8))
        val m = model()
        m.setSort(GallerySort.TAKEN_NEWEST)
        assertEquals(listOf(recent, noDate, old).map { it.id }, m.items.map { it.id })
        m.setSort(GallerySort.TAKEN_OLDEST)
        assertEquals(listOf(old, noDate, recent).map { it.id }, m.items.map { it.id })
        m.setSort(GallerySort.ADDED_NEWEST)
        assertEquals(listOf(old, recent, noDate).map { it.id }, m.items.map { it.id }, "the 2020 photo was added last")
        m.setSort(GallerySort.ADDED_OLDEST)
        assertEquals(listOf(noDate, recent, old).map { it.id }, m.items.map { it.id })
        assertEquals("Oldest", sortChipLabel(m.sort))
        m.setSort(GallerySort.TAKEN_NEWEST)
        assertEquals("Newest taken", sortChipLabel(m.sort))
    }

    // ---- Filter ----------------------------------------------------------------------

    @Test
    fun photosAndVideosFilterAndCountsSayHowManyAreHidden() {
        add(utc(2026, 1), utc(2026, 1))
        val video = add(utc(2026, 2), utc(2026, 2), video = true)
        add(utc(2026, 3), utc(2026, 3))
        val m = model()
        m.setKind(GalleryKind.VIDEOS)
        assertEquals(listOf(video.id), m.items.map { it.id })
        assertEquals(3, m.inScope, "the vault still holds three")
        assertTrue(m.filter.active)
        m.setKind(GalleryKind.PHOTOS)
        assertEquals(2, m.items.size)
        m.clearFilter()
        assertEquals(3, m.items.size)
        assertFalse(m.filter.active)
    }

    @Test
    fun aMonthRangeIsInclusiveOpenAtEitherEndAndPutRightWayRound() {
        add(utc(2026, 1, 15), 1)
        add(utc(2026, 3, 31, 23), 2)
        add(utc(2026, 4, 1), 3)
        add(utc(2026, 7, 9), 4)
        val m = model(taken())
        m.setRange(MonthKey(2026, 3), MonthKey(2026, 4))
        assertEquals(2, m.items.size)
        m.setRange(MonthKey(2026, 4), MonthKey(2026, 3))
        assertEquals(MonthKey(2026, 3), m.filter.from, "a reversed range is swapped")
        assertEquals("Mar to Apr 2026", m.filter.range.label)
        m.setRange(MonthKey(2026, 4), null)
        assertEquals(2, m.items.size)
        assertEquals("From Apr 2026", m.filter.range.label)
        m.setRange(null, MonthKey(2026, 1))
        assertEquals(1, m.items.size)
        m.setRange(MonthKey(2026, 7), MonthKey(2026, 7))
        assertEquals("Jul 2026", m.filter.range.label)
        assertEquals(listOf(MonthKey(2026, 1), MonthKey(2026, 3), MonthKey(2026, 4), MonthKey(2026, 7)), m.monthsAvailable)
    }

    @Test
    fun switchingBetweenTakenAndAddedClearsTheRangeSinceItMeantTheOtherDate() {
        add(utc(2026, 1), utc(2026, 9))
        val m = model(taken())
        m.setRange(MonthKey(2026, 1), MonthKey(2026, 1))
        m.setSort(GallerySort.TAKEN_OLDEST)
        assertTrue(m.filter.hasRange, "both sort by date taken: kept")
        m.setSort(GallerySort.ADDED_NEWEST)
        assertFalse(m.filter.hasRange)
        assertEquals(listOf(MonthKey(2026, 9)), m.monthsAvailable, "the dialog now lists months added")
    }

    @Test
    fun theFilterAppliesInsideAnAlbumAndInScopeCountsTheAlbum() {
        val a = add(utc(2026, 1), 1)
        add(utc(2026, 2), 2, video = true)
        val v = add(utc(2026, 3), 3, video = true)
        val album = vault.createAlbum("Trip", 10)
        vault.addToAlbum(album.id, listOf(a.id, v.id))
        val m = model()
        m.openAlbum(album.id)
        m.setKind(GalleryKind.VIDEOS)
        assertEquals(listOf(v.id), m.items.map { it.id })
        assertEquals(2, m.inScope)
        m.closeAlbum()
        assertEquals(1, m.items.size, "the filter stays when leaving the album; the main grid shows items in no album")
        assertEquals(1, m.inScope)
    }

    @Test
    fun nothingMatchingIsToldApartFromAnEmptyVault() {
        add(utc(2026, 1), 1)
        val m = model()
        m.setKind(GalleryKind.VIDEOS)
        assertTrue(m.items.isEmpty())
        assertEquals(1, m.inScope)
    }

    @Test
    fun theSortAndFilterOutliveTheModelButNotANewView() {
        add(utc(2026, 1), 1)
        add(utc(2026, 2), 2, video = true)
        val view = GalleryView()
        model(view).setKind(GalleryKind.VIDEOS)
        assertEquals(1, model(view).items.size, "back from Settings: a new model, the same view")
        assertEquals(2, model(GalleryView()).items.size, "after a lock the app makes a new view")
    }

    // ---- Months in the grid ----------------------------------------------------------

    @Test
    fun theGridIsCutIntoMonthsAcrossYears() {
        add(utc(2025, 12, 31, 12), 1)
        add(utc(2026, 1, 1, 1), 2)
        add(utc(2026, 1, 20), 3)
        add(utc(2026, 3, 5), 4)
        val m = model(taken())
        assertEquals(
            listOf(SectionGroup(MonthKey(2026, 3), 0, 1), SectionGroup(MonthKey(2026, 1), 1, 2), SectionGroup(MonthKey(2025, 12), 3, 1)),
            m.sections,
        )
        assertEquals(MonthKey(2026, 1), m.sectionAt(2))
        assertEquals(MonthKey(2025, 12), m.sectionAt(3))
        // In India the 31 Dec 12:00 UTC photo is still December, the 1 Jan 01:00 UTC one January.
        assertEquals(3, model(taken(), offset = { 19_800_000 }).sections.size)
        // Grid positions: two leading rows, then a header before each month.
        assertEquals(3, gridIndexOf(0, leading = 2, sections = m.sections))
        assertEquals(5, gridIndexOf(1, leading = 2, sections = m.sections))
        assertEquals(8, gridIndexOf(3, leading = 2, sections = m.sections))
    }

    // ---- Select ----------------------------------------------------------------------

    @Test
    fun selectAllTakesWhatTheGridShowsOnly() {
        add(utc(2026, 1), 1)
        val v1 = add(utc(2026, 2), 2, video = true)
        val v2 = add(utc(2026, 3), 3, video = true)
        val m = model()
        m.setKind(GalleryKind.VIDEOS)
        m.selectAll()
        assertEquals(setOf(v1.id, v2.id), m.selection)
        m.clearFilter()
        assertEquals(setOf(v1.id, v2.id), m.selection, "widening the filter keeps the selection")
        m.setKind(GalleryKind.PHOTOS)
        assertTrue(m.selection.isEmpty(), "a hidden item cannot stay selected")
    }

    @Test
    fun aMonthsHeaderSelectsItsItemsThenTakesThemOut() {
        val jan1 = add(utc(2026, 1, 3), 1)
        val jan2 = add(utc(2026, 1, 20), 2)
        val feb = add(utc(2026, 2, 2), 3)
        val m = model(taken())
        m.toggle(jan1.id)
        assertFalse(m.sectionSelected(MonthKey(2026, 1)))
        m.toggleSection(MonthKey(2026, 1))
        assertEquals(setOf(jan1.id, jan2.id), m.selection)
        assertTrue(m.sectionSelected(MonthKey(2026, 1)))
        m.toggle(feb.id)
        m.toggleSection(MonthKey(2026, 1))
        assertEquals(setOf(feb.id), m.selection, "all were selected, so the month comes out")
        m.toggleSection(MonthKey(2024, 5))
        assertEquals(setOf(feb.id), m.selection, "a month not shown does nothing")
        assertNull(m.sections.firstOrNull { it.section == MonthKey(2024, 5) })
    }


    // ---- Favourites and search (P16.3) ----------------------------------------------

    @Test
    fun favouritesChipShowsFavouritesOnly() {
        val p1 = add(1_000, 1); val p2 = add(2_000, 2)
        vault.setFavourite(listOf(p2.id), true)
        val m = model()
        assertEquals(2, m.items.size)
        m.setFavouritesOnly(true)
        assertEquals(listOf(p2.id), m.items.map { it.id })
        assertTrue(m.filter.active)
        assertFalse(p1.id in m.items.map { it.id })
    }

    @Test
    fun favouritesCombineWithKind() {
        val photo = add(1_000, 1); val video = add(2_000, 2, video = true)
        vault.setFavourite(listOf(photo.id, video.id), true)
        val m = model()
        m.setFavouritesOnly(true); m.setKind(GalleryKind.PHOTOS)
        assertEquals(listOf(photo.id), m.items.map { it.id })
    }

    @Test
    fun theShowMenuSetsKindAndFavouritesTogether() {
        val photo = add(1_000, 1); val video = add(2_000, 2, video = true); add(3_000, 3)
        vault.setFavourite(listOf(photo.id, video.id), true)
        val m = model()
        m.setShow(GalleryFilter(kind = GalleryKind.VIDEOS))
        assertEquals(listOf(video.id), m.items.map { it.id })
        m.setShow(GalleryFilter(favouritesOnly = true))
        assertEquals(setOf(photo.id, video.id), m.items.map { it.id }.toSet(), "Favourites: every favourite, photo or video")
        m.setShow(GalleryFilter())
        assertEquals(3, m.items.size)
        assertFalse(m.filter.active)
    }

    @Test
    fun largestFirstLooksInAlbumsAndHeadsBySize() {
        val small = add(utc(2026, 3), 1, size = 900); val big = add(utc(2026, 1), 2, video = true, size = 1_500_000)
        val twin = add(utc(2026, 2), 3, size = 900)
        val album = vault.createAlbum("Trip", createdAt = 1); vault.addToAlbum(album.id, listOf(big.id))
        val m = model()
        assertEquals(2, m.items.size, "by date, the album's video is in its album")
        m.setSort(GallerySort.LARGEST)
        assertEquals(listOf(big.id, twin.id, small.id), m.items.map { it.id }, "a tie goes to the last added")
        assertEquals(listOf(SectionGroup(SizeBand.SMALL, 0, 1), SectionGroup(SizeBand.TINY, 1, 2)), m.sections)
        assertFalse(m.looseOnly); assertFalse(m.filter.active)
        m.toggleSection(SizeBand.TINY)
        assertEquals(setOf(small.id, twin.id), m.selection)
        assertEquals("Largest", sortChipLabel(m.sort))
        assertEquals("Select all", sectionSelectLabel(month = false, all = false))
        m.setSort(GallerySort.DEFAULT)
        assertEquals(2, m.items.size)
    }

    @Test
    fun sizeBandsMeetWithoutAGap() {
        assertEquals(SizeBand.TINY, SizeBand.of(0)); assertEquals(SizeBand.TINY, SizeBand.of((1L shl 20) - 1))
        for (band in SizeBand.entries) assertEquals(band, SizeBand.of(band.from), band.label)
        assertEquals(SizeBand.HUGE, SizeBand.of(Long.MAX_VALUE))
        assertEquals(SizeBand.entries.size, SizeBand.entries.map { it.gridKey }.toSet().size)
        assertEquals(SizeBand.entries.sortedByDescending { it.from }, SizeBand.entries)
    }

    @Test
    fun withANoteAndOnATimerAreOfferedOnlyWhenThereIsOne() {
        val a = add(1_000, 1); val b = add(2_000, 2); add(3_000, 3)
        val m = model()
        val plain = listOf(FindShow.ALL, FindShow.PHOTOS, FindShow.VIDEOS, FindShow.FAVOURITES)
        assertEquals(plain, findShows(FindShow.ALL, m.anyWithNote, m.anyOnTimer))
        vault.setCaption(a.id, "pier"); vault.setDeleteAfter(listOf(b.id), 9_000_000_000_000)
        val album = vault.createAlbum("Trip", createdAt = 1); vault.addToAlbum(album.id, listOf(a.id, b.id))
        m.refresh()
        assertEquals(FindShow.entries.toList(), findShows(FindShow.ALL, m.anyWithNote, m.anyOnTimer))
        val fresh = model()
        assertTrue(fresh.anyWithNote && fresh.anyOnTimer, "a gallery just opened offers them before any refresh")
        m.setShow(findShowFilter(FindShow.WITH_NOTE))
        assertEquals(listOf(a.id), m.items.map { it.id }, "looked for in the albums too")
        m.setShow(findShowFilter(FindShow.ON_TIMER))
        assertEquals(listOf(b.id), m.items.map { it.id })
        vault.setDeleteAfter(listOf(b.id), 0); m.refresh()
        assertTrue(m.items.isEmpty())
        assertTrue(FindShow.ON_TIMER in findShows(findShowOf(m.filter), m.anyWithNote, m.anyOnTimer), "the choice in use stays in the menu")
    }

    @Test
    fun storagesLargestShowsTheWholeVault() {
        val a = add(1_000, 1, size = 300); val b = add(2_000, 2, size = 500)
        val album = vault.createAlbum("Trip", createdAt = 1); vault.addToAlbum(album.id, listOf(b.id))
        val m = model()
        m.openAlbum(album.id); m.setKind(GalleryKind.VIDEOS); m.search.openSearch(); m.search.query = "pier"; m.setSearch(m.search.terms)
        m.showLargest()
        assertEquals(listOf(b.id, a.id), m.items.map { it.id })
        assertNull(m.openAlbumId); assertFalse(m.filter.active); assertFalse(m.search.open); assertEquals(GallerySort.LARGEST, m.sort)
    }

    @Test
    fun clearLeavesTheSearch() {
        val p1 = add(1_000, 1); add(2_000, 2)
        vault.setCaption(p1.id, "pier")
        val m = model()
        m.setFavouritesOnly(true); m.setSearch(ItemSearch.terms("pier")); m.clearFilter()
        assertFalse(m.filter.favouritesOnly)
        assertEquals(listOf(p1.id), m.items.map { it.id })
    }

    @Test
    fun searchFiltersByNote() {
        val p1 = add(1_000, 1); add(2_000, 2)
        vault.setCaption(p1.id, "Pier at dusk")
        val m = model()
        m.setSearch(ItemSearch.terms("dusk"))
        assertEquals(listOf(p1.id), m.items.map { it.id })
    }

    @Test
    fun blankSearchIsNoSearch() {
        add(1_000, 1); add(2_000, 2)
        val m = model()
        m.setSearch(ItemSearch.terms("   "))
        assertEquals(m.inScope, m.items.size)
    }

    @Test
    fun starMixedSelectionMakesAllFavourites() {
        val p1 = add(1_000, 1); val p2 = add(2_000, 2)
        vault.setFavourite(listOf(p1.id), true)
        val m = model()
        m.toggle(p1.id); m.toggle(p2.id)
        assertFalse(m.selectionAllFavourite)
        m.setFavourite(m.selection, true)
        assertTrue(vault.items.filter { it.id in setOf(p1.id, p2.id) }.all { it.favourite })
        assertTrue(m.selection.isEmpty())
    }

    @Test
    fun selectionAllFavouriteWhenEveryOneIs() {
        val p1 = add(1_000, 1); val p2 = add(2_000, 2)
        vault.setFavourite(listOf(p1.id, p2.id), true)
        val m = model()
        assertFalse(m.selectionAllFavourite, "nothing selected")
        m.toggle(p1.id); m.toggle(p2.id)
        assertTrue(m.selectionAllFavourite)
    }

    @Test
    fun unstarringUnderFavouritesChipDropsIt() {
        val p1 = add(1_000, 1); val p2 = add(2_000, 2)
        vault.setFavourite(listOf(p1.id, p2.id), true)
        val m = model()
        m.setFavouritesOnly(true)
        m.setFavourite(listOf(p1.id), false)
        assertEquals(listOf(p2.id), m.items.map { it.id })
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}

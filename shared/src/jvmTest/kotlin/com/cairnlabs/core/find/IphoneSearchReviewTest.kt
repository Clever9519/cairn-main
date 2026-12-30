package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.smart.photo.MeaningHits
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the second review of the iPhone's Search page found (2026-12-29), in its Kotlin. */
class IphoneSearchReviewTest {
    private lateinit var c: CloudVault

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        c = CloudVault()
    }

    @AfterTest
    fun tearDown() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        c.vault.lock()
    }

    private fun page() = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { emptyList() },
        toTap = { emptyList() },
        features = { emptyMap() },
        anySmartOn = { false },
        later = { _, _ -> },
        meaning = { _, _ -> },
        noteText = { _, _ -> },
        is24Hour = { true },
    )

    /** As the grid (`GalleryModel.setSort`): the months of one date would mean something else under the other. */
    @Test
    fun aRangeOfMonthsGoesWhenTheOrdersDateChanges() {
        val photo = c.add(caption = "red")
        c.save { m -> m.copy(items = m.items.map { if (it.id == photo.id) it.copy(createdAt = 1_000L) else it }) }
        val page = page()
        page.type("red")
        val added = MonthKey.of(photo.addedAt, 0)
        page.holdTo(MonthRange(added, added))
        assertEquals(1, page.everyPhoto(4).size)
        page.chooseSort(IphoneSearchSort.OLDEST.ordinal)
        page.chooseSort(IphoneSearchSort.NAME.ordinal)
        assertEquals(MonthRange(added, added), page.range, "still by the date added")
        page.chooseSort(IphoneSearchSort.TAKEN_NEWEST.ordinal)
        assertTrue(page.range.any)
        assertEquals(1, page.everyPhoto(4).size, "nothing has vanished")
        val taken = MonthKey.of(1_000L, 0)
        page.holdTo(MonthRange(taken, taken))
        page.chooseSort(IphoneSearchSort.TAKEN_OLDEST.ordinal)
        assertEquals(MonthRange(taken, taken), page.range)
        page.chooseSort(IphoneSearchSort.LARGEST.ordinal)
        assertTrue(page.range.any)
    }

    @Test
    fun theJournalsCalendarIsOfferedWithAttachmentsToo() {
        val photo = c.add()
        val note = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        c.save { m ->
            m.copy(items = m.items.map { if (it.id == note.id) it.copy(noteKind = NoteKind.JOURNAL, journalDay = 20_000, linkedIds = listOf(photo.id)) else it })
        }
        val page = page()
        page.type("red")
        fun offered() = page.sections(4).singleOrNull()?.journal == true
        assertTrue(offered())
        assertFalse(page.journalWithAttachments)
        page.chooseKind(IphoneSearchKind.WITH_ATTACHMENTS.ordinal)
        assertTrue(offered())
        assertTrue(page.journalWithAttachments)
        page.chooseKind(IphoneSearchKind.NOTES.ordinal)
        assertTrue(offered(), "every entry is a note")
        // The calendar cannot be narrowed by these.
        page.showWithNoteOnly(true)
        assertFalse(offered())
    }

    /** Select All takes what the page shows; in See All that is the whole group, as on the tabs. */
    @Test
    fun inSeeAllSelectAllTakesTheWholeGroup() {
        repeat(9) { c.add(caption = "red") }
        val things = List(20) { c.add() }
        repeat(5) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf") }
        repeat(4) { c.add(ItemV2.MEDIA_AUDIO, name = "red talk") }
        repeat(3) { c.add(ItemV2.MEDIA_NOTE, caption = "red") }
        ItemSearch.meaning = MeaningHits(listOf("red"), things.take(12).map { it.id }, things.drop(12).map { it.id })
        val page = page()
        page.type("red")
        page.select(true)
        val groups = page.sections(4).filter { it.seeAll }
        assertEquals(listOf("objects", "name", "notes", "files", "audio"), groups.map { it.key })
        for (group in groups) {
            page.seeAll(group.key)
            page.selectAll(4)
            assertEquals(group.count, page.chosenKeys(4).size, group.key)
            page.leaveAll()
        }
        page.showLessLikely()
        page.selectAll(4)
        assertEquals(20, page.chosenKeys(4).size, "with the less likely ones")
        // Select None: choosing goes on.
        page.select(true)
        assertTrue(page.selecting && page.chosenKeys(4).isEmpty())
    }
}

package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P18.4: the Journal's days, its month grids, and an entry's day through writing, a zone change and a move. */
class JournalModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2

    /** 2026-11-20 22:30 UTC. */
    private var now = JournalDays.epochDay(2026, 11, 20) * 86_400_000L + 81_000_000L
    private var offset = 0

    @Test
    fun theNewEntryButtonWritesForTheChosenDay() {
        // S25 check P18.4 #3 (2026-11-24): an earlier day could only be reached by moving an entry afterwards.
        val today = day(2026, 11, 20)
        assertEquals("Today", com.cairnlabs.core.ui.journalButtonLabel(today, today))
        assertEquals("Write for Friday 13 November", com.cairnlabs.core.ui.journalButtonLabel(day(2026, 11, 13), today))
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun editor(item: ItemV2? = null, kind: Long = NoteKind.JOURNAL) = NoteEditorModel(
        vault, item, kind, worker = { it() }, main = { it() }, clock = { now }, zoneOffsetMs = { offset },
    )

    private fun library() = JournalLibrary(vault, now = { now }, zoneOffsetMs = { offset })

    private fun write(text: String, at: Long = now): ItemV2 {
        now = at
        val e = editor()
        e.body = text
        e.close {}
        return JournalLibrary.journalOf(vault.items).first { it.preview == text }
    }

    private fun day(y: Int, m: Int, d: Int) = JournalDays.epochDay(y, m, d)

    private fun hours(h: Int) = h * 3_600_000

    // ---- calendar arithmetic ----

    @Test
    fun epochDaysRoundTripAndKnownDatesAreRight() {
        assertEquals(0, day(1970, 1, 1))
        assertEquals(20_406, day(2025, 11, 14), "the sample vault's journal day")
        assertEquals(-1, day(1969, 12, 31))
        for (d in listOf(-800_000, -1, 0, 59, 60, 365, 11_016, 20_406, 47_540, 2_932_896)) {
            val (y, m, dd) = JournalDays.civil(d)
            assertEquals(d, day(y, m, dd), "day $d")
        }
    }

    @Test
    fun leapYearsFollowTheGregorianRule() {
        assertTrue(JournalDays.isLeap(2024))
        assertTrue(JournalDays.isLeap(2000))
        assertFalse(JournalDays.isLeap(1900))
        assertFalse(JournalDays.isLeap(2100))
        assertFalse(JournalDays.isLeap(2026))
        assertEquals(29, JournalDays.daysInMonth(2024, 2))
        assertEquals(28, JournalDays.daysInMonth(2026, 2))
        assertEquals(28, JournalDays.daysInMonth(1900, 2))
        assertEquals(29, JournalDays.daysInMonth(2000, 2))
        // The day after 28 Feb exists only in a leap year.
        assertEquals(day(2024, 2, 29), day(2024, 2, 28) + 1)
        assertEquals(day(2024, 3, 1), day(2024, 2, 29) + 1)
        assertEquals(day(2026, 3, 1), day(2026, 2, 28) + 1)
        assertEquals(Triple(2024, 2, 29), JournalDays.civil(day(2024, 2, 29)))
        // A leap February's grid holds 29 days, and the next month starts the day after.
        assertEquals(29, JournalDays.grid(YearMonth(2024, 2)).count { it != null })
        assertEquals(28, JournalDays.grid(YearMonth(2026, 2)).count { it != null })
        assertEquals(30, JournalDays.daysInMonth(2026, 11))
        assertEquals(31, JournalDays.daysInMonth(2026, 12))
    }

    @Test
    fun weekdaysAreMondayFirstAndKnown() {
        assertEquals(3, JournalDays.weekday(0), "1970-01-01 was a Thursday")
        assertEquals(0, JournalDays.weekday(day(2026, 11, 16)), "a Monday")
        assertEquals(4, JournalDays.weekday(day(2026, 11, 20)), "a Friday")
        assertEquals(6, JournalDays.weekday(day(2026, 11, 22)), "a Sunday")
        assertEquals(5, JournalDays.weekday(-5), "negative days still land on the right weekday")
        assertEquals("Friday 20 November 2026", JournalDays.longLabel(day(2026, 11, 20)))
    }

    @Test
    fun aMonthGridStartsOnEachWeekdayWithTheRightBlanks() {
        // First of the month on Monday .. Sunday: 2025-09 is a Monday, and each next month below moves it on.
        val firsts = listOf(
            YearMonth(2025, 9) to 0, // Monday
            YearMonth(2025, 4) to 1, // Tuesday
            YearMonth(2025, 10) to 2, // Wednesday
            YearMonth(2025, 5) to 3, // Thursday
            YearMonth(2025, 8) to 4, // Friday
            YearMonth(2025, 11) to 5, // Saturday
            YearMonth(2025, 6) to 6, // Sunday
        )
        for ((month, weekday) in firsts) {
            val grid = JournalDays.grid(month)
            assertEquals(weekday, JournalDays.weekday(day(month.year, month.month, 1)), "$month starts on weekday $weekday")
            assertEquals(0, grid.size % 7, "whole weeks")
            assertEquals(weekday, grid.takeWhile { it == null }.size, "$month: blanks before the 1st")
            val days = grid.filterNotNull()
            assertEquals(JournalDays.daysInMonth(month.year, month.month), days.size)
            assertEquals(day(month.year, month.month, 1), days.first())
            assertEquals(days.first() + days.size - 1, days.last(), "consecutive")
            assertTrue(grid.size <= 42)
            // The blanks after the last day finish the week and no more.
            assertTrue(grid.takeLastWhile { it == null }.size < 7)
        }
        // The shortest grid: a 28-day February starting on Monday fills exactly 4 weeks (Feb 2027).
        assertEquals(28, JournalDays.grid(YearMonth(2027, 2)).size)
        // The longest: a 31-day month starting on Saturday or Sunday needs 6 weeks (Aug 2026 starts on a Saturday).
        assertEquals(42, JournalDays.grid(YearMonth(2026, 8)).size)
    }

    @Test
    fun monthsStepAcrossYearsInBothDirections() {
        assertEquals(YearMonth(2027, 1), YearMonth(2026, 12).plus(1))
        assertEquals(YearMonth(2025, 12), YearMonth(2026, 1).plus(-1))
        assertEquals(YearMonth(2026, 11), YearMonth(2026, 11).plus(0))
        assertEquals(YearMonth(2024, 2), YearMonth(2026, 2).plus(-24))
        assertEquals("February 2024", YearMonth(2024, 2).label)
    }

    // ---- writing, grouping, zones, moving ----

    @Test
    fun aNewEntryTakesTodayInThePhonesZoneAtTheMomentItIsStarted() {
        // 22:30 UTC on the 20th is already the 21st at UTC+3 and still the 20th at UTC-5.
        offset = hours(3)
        assertEquals(day(2026, 11, 21), editor().journalDay)
        offset = hours(-5)
        assertEquals(day(2026, 11, 20), editor().journalDay)
        // Midnight is the boundary: 00:00 local is the new day, 23:59:59.999 the old one.
        offset = 0
        now = day(2026, 11, 21) * 86_400_000L
        assertEquals(day(2026, 11, 21), editor().journalDay)
        now -= 1
        assertEquals(day(2026, 11, 20), editor().journalDay)
        // A note that is not a journal entry has no day.
        assertEquals(0, editor(kind = NoteKind.TEXT).journalDay)
    }

    @Test
    fun anEntryKeepsItsDayWhenTheZoneAndTheClockChangeAndWhenItIsEdited() {
        offset = hours(10) // 22:30 UTC is 08:30 on the 21st
        val entry = write("in Sydney")
        assertEquals(day(2026, 11, 21), entry.journalDay)
        // The phone moves to another zone and days pass; the entry stays where it was written.
        offset = hours(-8)
        now += 5 * 86_400_000L
        assertEquals(day(2026, 11, 21), JournalLibrary.byDay(vault.items).keys.single())
        // An edit writes a new container and keeps the day, in the index and the payload.
        val again = editor(entry)
        assertEquals(day(2026, 11, 21), again.journalDay)
        again.body = "in Sydney, edited"
        again.close {}
        val edited = JournalLibrary.journalOf(vault.items).single()
        assertEquals(day(2026, 11, 21), edited.journalDay)
        assertEquals(day(2026, 11, 21), editor(edited).also { assertEquals("in Sydney, edited", it.body) }.journalDay)
        // A new entry today, in the new zone, lands on today's day there.
        assertEquals(JournalDays.dayOf(now, offset), editor().journalDay)
    }

    @Test
    fun entriesAreGroupedByDayNewestEditFirstAndOnlyJournalEntriesCount() {
        val a = write("a1", now)
        write("a2", now + 60_000)
        // Two on another day, by moving.
        val b = write("b", now + 120_000)
        val mover = editor(b)
        mover.moveToDay(day(2026, 11, 3))
        mover.close {}
        // A plain note and a checklist are not journal entries.
        val plain = editor(kind = NoteKind.TEXT)
        plain.body = "plain"
        plain.close {}
        val groups = JournalLibrary.byDay(vault.items)
        assertEquals(setOf(a.journalDay, day(2026, 11, 3)), groups.keys)
        assertEquals(listOf("a2", "a1"), groups.getValue(a.journalDay).map { it.preview }, "newest edit first")
        assertEquals(listOf("b"), groups.getValue(day(2026, 11, 3)).map { it.preview })
        assertEquals(3, JournalLibrary.journalOf(vault.items).size)
        assertEquals(1, NotesLibrary.notesOf(vault.items).size, "P18.10: journal entries are only in Journal, not in Notes")
        assertTrue(NotesLibrary.notesOf(vault.items).none { it.noteKind == NoteKind.JOURNAL })
    }

    @Test
    fun movingAnEntryWritesANewContainerOnTheNewDayAndKeepsItsTextAndOrigin() {
        val entry = write("remember the keys")
        val before = fs.list("vault/files").size
        val e = editor(entry)
        assertFalse(e.changed, "opening changes nothing")
        e.moveToDay(day(2026, 11, 1))
        assertTrue(e.changed, "a move alone is a change")
        e.close {}
        val moved = JournalLibrary.journalOf(vault.items).single()
        assertEquals(day(2026, 11, 1), moved.journalDay)
        assertEquals("remember the keys", moved.preview)
        assertTrue(moved.id != entry.id, "a new container, as every edit is")
        assertEquals(entry.createdAt, moved.createdAt)
        assertEquals(before, fs.list("vault/files").size, "the old container is gone")
        assertEquals(day(2026, 11, 1), editor(moved).journalDay, "the payload carries it too")
        // Moving it back to the same day is not a change.
        val same = editor(moved)
        same.moveToDay(day(2026, 11, 1))
        assertFalse(same.changed)
        // A text note ignores a move.
        val note = editor(kind = NoteKind.TEXT)
        note.moveToDay(5)
        assertEquals(0, note.journalDay)
    }

    @Test
    fun anEmptyNewEntryIsNotKeptEvenWithADay() {
        val e = editor()
        e.moveToDay(day(2026, 1, 1))
        var closed = false
        e.close { closed = true }
        assertTrue(closed)
        assertTrue(JournalLibrary.journalOf(vault.items).isEmpty())
    }

    @Test
    fun theLibraryFindsDotsEntriesAndTodayFromTheIndexAlone() {
        offset = hours(2)
        val lib = library()
        assertEquals(day(2026, 11, 21), lib.today())
        assertEquals(YearMonth(2026, 11), lib.month)
        assertEquals(0, lib.total)
        write("today")
        write("earlier", now - 3 * 86_400_000L)
        lib.refresh()
        assertEquals(2, lib.total)
        assertTrue(lib.hasEntries(day(2026, 11, 21)))
        assertTrue(lib.hasEntries(day(2026, 11, 18)))
        assertFalse(lib.hasEntries(day(2026, 11, 19)))
        assertEquals(listOf("today"), lib.entriesOn(day(2026, 11, 21)).map { it.preview })
        lib.select(day(2026, 10, 30))
        assertEquals(YearMonth(2026, 10), lib.month, "choosing a day shows its month")
        lib.showMonth(YearMonth(2027, 2))
        assertEquals(YearMonth(2027, 2), lib.month)
        assertEquals(day(2026, 10, 30), lib.selected, "paging the calendar keeps the chosen day")
    }

    @Test
    fun hiddenUnlockHistoryItemsNeverShowInTheJournalOrAllNotes() {
        write("mine")
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = 1, addedAt = 1, source = ItemV2.SOURCE_INBOX),
            AppVaults.source(ByteArray(18)), null,
        )
        assertEquals(1, JournalLibrary.byDay(vault.items).values.sumOf { it.size })
        assertEquals(0, NotesLibrary.notesOf(vault.items).size, "the journal entry is not in Notes (P18.10), and the history item never is")
        assertEquals(1, library().total)
    }

    // ---- P18.10: every entry on one page ----

    @Test
    fun theOnePageJournalListsDaysNewestFirstEachWithItsEntries() {
        val lib = library()
        assertTrue(lib.days.isEmpty())
        val base = now
        write("old", base - 10 * 86_400_000L)
        write("mid", base - 2 * 86_400_000L)
        write("today 1", base)
        write("today 2", base + 60_000)
        lib.refresh()
        val days = lib.days
        assertEquals(listOf(day(2026, 11, 20), day(2026, 11, 18), day(2026, 11, 10)), days.map { it.first }, "newest day first, only days with entries")
        assertEquals(listOf("today 2", "today 1"), days.first().second.map { it.preview }, "a day's entries newest edit first")
        assertEquals(4, days.sumOf { it.second.size })
    }

    @Test
    fun dayHeadingsSayTodayYesterdayOrTheDate() {
        val today = day(2026, 11, 20)
        assertEquals("Today", com.cairnlabs.core.ui.journalDayHeading(today, today))
        assertEquals("Yesterday", com.cairnlabs.core.ui.journalDayHeading(today - 1, today))
        assertEquals("Friday 13 November 2026", com.cairnlabs.core.ui.journalDayHeading(day(2026, 11, 13), today))
    }

    /** Owner, iPhone 12, build 17: the Journal's menu has Sort and Show, as Notes has. */
    @Test
    fun theJournalTurnsRoundAndShowsOnlyEntriesWithAttachments() {
        write("early", day(2026, 11, 18) * 86_400_000L + 3_600_000L)
        write("first", day(2026, 11, 20) * 86_400_000L + 3_600_000L)
        val photo = vault.addItem(AppVaults.photo(addedAt = 5), AppVaults.source(AppVaults.content(60, 5)), null)
        now = day(2026, 11, 20) * 86_400_000L + 7_200_000L
        val e = editor()
        e.body = "with a photo"
        e.attach(listOf(photo.id))
        e.close {}
        val days = library().days
        fun words(oldest: Boolean, attached: Boolean) =
            JournalLibrary.arranged(days, oldest, attached).map { (day, entries) -> day to entries.map { it.preview } }
        val late = day(2026, 11, 20)
        val early = day(2026, 11, 18)
        assertEquals(listOf(late to listOf("with a photo", "first"), early to listOf("early")), words(oldest = false, attached = false))
        assertEquals(listOf(early to listOf("early"), late to listOf("first", "with a photo")), words(oldest = true, attached = false))
        assertEquals(listOf(late to listOf("with a photo")), words(oldest = false, attached = true), "a day with nothing to show goes")
        assertEquals(listOf(late to listOf("with a photo")), words(oldest = true, attached = true))
    }

    /** P26.6 (L6): a search narrows the calendar to the entries that match; the total stays the journal's own. */
    @Test
    fun aSearchNarrowsTheCalendarButNotTheTotal() {
        write("red door", day(2026, 11, 18) * 86_400_000L + 3_600_000L)
        write("blue sea", day(2026, 11, 19) * 86_400_000L + 3_600_000L)
        val library = library()
        assertEquals(2, library.total)
        assertEquals(2, library.shown)
        library.setSearch(listOf("sea"))
        assertEquals(2, library.total, "no entries yet is a fact about the journal")
        assertEquals(1, library.shown)
        assertTrue(library.hasEntries(day(2026, 11, 19)))
        assertFalse(library.hasEntries(day(2026, 11, 18)))
        library.setSearch(emptyList())
        assertEquals(2, library.shown)
    }
}

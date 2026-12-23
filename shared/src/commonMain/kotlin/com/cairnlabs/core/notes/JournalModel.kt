package com.cairnlabs.core.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.v2.ItemV2

/** A month on the calendar: [year] and [month] 1..12. */
data class YearMonth(val year: Int, val month: Int) {
    init {
        require(month in 1..12) { "month" }
    }

    fun plus(months: Int): YearMonth {
        val index = year * 12 + (month - 1) + months
        return YearMonth(index.floorDiv(12), index.mod(12) + 1)
    }

    /** "November 2026". */
    val label: String get() = "${JournalDays.MONTH_NAMES[month - 1]} $year"
}

/**
 * The calendar arithmetic of the Journal (P18.4), on whole days since
 * 1970-01-01 in the phone's zone (the spec's `journal_day`, §8.3 field 24).
 * No library: the Gregorian rules are written out, and tested on leap years
 * and on months starting on each weekday.
 */
object JournalDays {
    private const val DAY_MS = 86_400_000L
    val MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    /** Monday first: the column headings of the grid. */
    val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    /** The day [epochMs] falls on in a zone [offsetMs] ahead of UTC (the offset at that moment). */
    fun dayOf(epochMs: Long, offsetMs: Int): Int = (epochMs + offsetMs).floorDiv(DAY_MS).toInt()

    fun isLeap(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (isLeap(year)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days since 1970-01-01 of a civil date (H. Hinnant's algorithm). */
    fun epochDay(year: Int, month: Int, day: Int): Int {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = y.floorDiv(400L)
        val yoe = y - era * 400
        val mp = (month + if (month > 2) -3 else 9).toLong()
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return (era * 146_097 + doe - 719_468).toInt()
    }

    /** Year, month and day from days since 1970-01-01. */
    fun civil(epochDay: Int): Triple<Int, Int, Int> {
        val z = epochDay.toLong() + 719_468
        val era = z.floorDiv(146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        return Triple(y, m, d)
    }

    fun monthOf(epochDay: Int): YearMonth = civil(epochDay).let { YearMonth(it.first, it.second) }

    /** 0 for Monday .. 6 for Sunday (1970-01-01 was a Thursday). */
    fun weekday(epochDay: Int): Int = (epochDay + 3).mod(7)

    /**
     * The month's grid, Monday first: whole weeks of 7 cells, each the day's
     * epoch day, or null for the blanks before the 1st and after the last.
     */
    fun grid(month: YearMonth): List<Int?> {
        val first = epochDay(month.year, month.month, 1)
        val cells = ArrayList<Int?>()
        repeat(weekday(first)) { cells += null }
        for (d in 0 until daysInMonth(month.year, month.month)) cells += first + d
        while (cells.size % 7 != 0) cells += null
        return cells
    }

    /** "Thursday 20 November 2026". */
    fun longLabel(epochDay: Int): String {
        val (y, m, d) = civil(epochDay)
        val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        return "${names[weekday(epochDay)]} $d ${MONTH_NAMES[m - 1]} $y"
    }
}

/**
 * The Journal view of Notes (P18.4, F2): journal entries (`note_kind` 3)
 * grouped by `journal_day`, a month at a time. **The day comes from the
 * index** (`journal_day`, §8.3 field 24, written with every save beside the
 * payload's own copy), so no note is opened or decrypted to draw the
 * calendar and nothing is cached: there is nothing to wipe on lock. An entry
 * keeps its day for good; only a move changes it. Main thread.
 */
class JournalLibrary(
    private val vault: UnlockedVaultV2,
    /** Milliseconds since the epoch. */
    private val now: () -> Long,
    /** The phone's zone offset at a moment, in ms. */
    private val zoneOffsetMs: (Long) -> Int,
) {
    var month by mutableStateOf(JournalDays.monthOf(today()))
        private set
    var selected by mutableStateOf(today())
        private set
    private var entries by mutableStateOf<Map<Int, List<ItemV2>>>(emptyMap())

    /** Every entry, whatever the search says: "no entries yet" is a fact about the journal, not about a search (P26.6, L6). */
    private var everyEntry by mutableStateOf(0)

    /** How many entries the journal holds, whatever the search says (P26.10, B8: tells "no match" from "no entries"). */
    val entryCount: Int get() = everyEntry

    /** The words the search asks for ([ItemSearch.terms]); empty: every entry. */
    private var terms: List<String> = emptyList()

    init {
        refresh()
    }

    /** Narrows the calendar and the page to the entries that match [terms]; empty clears it (P26.6, L6). */
    fun setSearch(terms: List<String>) {
        if (this.terms == terms) return
        this.terms = terms
        refresh()
    }

    /** The day today is, in the phone's zone now. */
    fun today(): Int = JournalDays.dayOf(now(), zoneOffsetMs(now()))

    fun refresh() {
        if (vault.isLocked) return
        val all = vault.items
        everyEntry = journalOf(all).size
        entries = byDay(if (terms.isEmpty()) all else all.filter { ItemSearch.matches(it, terms) })
    }

    fun showMonth(target: YearMonth) {
        month = target
    }

    fun select(day: Int) {
        selected = day
        month = JournalDays.monthOf(day)
    }

    /** True if the day has an entry (a dot on the calendar). */
    fun hasEntries(day: Int): Boolean = entries[day]?.isNotEmpty() == true

    /** The selected day's entries, newest edit first. */
    fun entriesOn(day: Int): List<ItemV2> = entries[day].orEmpty()

    /** Every journal entry, for the "no entries yet" test. */
    val total: Int get() = everyEntry

    /** How many entries match the search now (all of them with none). */
    val shown: Int get() = entries.values.sumOf { it.size }

    /** P18.10: the days that have entries, newest first, each with its entries (newest edit first): the one-page journal. */
    val days: List<Pair<Int, List<ItemV2>>> get() = entries.entries.sortedByDescending { it.key }.map { it.key to it.value }

    companion object {
        /** Journal entries only. */
        fun journalOf(items: List<ItemV2>): List<ItemV2> =
            items.filter { it.mediaType == ItemV2.MEDIA_NOTE && it.noteKind == NoteKind.JOURNAL }

        /** Entries by day, each day's newest edit first. A hidden history item is never a note, so it never gets here. */
        fun byDay(items: List<ItemV2>): Map<Int, List<ItemV2>> =
            NotesLibrary.newestFirst(journalOf(items)).groupBy { it.journalDay }

        /**
         * [days] (newest first, as [JournalLibrary.days]) as the iPhone's Journal menu asks: turned round, days and the
         * entries in them, when [oldestFirst]; only entries that keep something, and only days that have one, when
         * [withAttachments].
         */
        fun arranged(days: List<Pair<Int, List<ItemV2>>>, oldestFirst: Boolean, withAttachments: Boolean): List<Pair<Int, List<ItemV2>>> {
            val kept = if (!withAttachments) {
                days
            } else {
                days.map { (day, entries) -> day to entries.filter { it.linkedIds.isNotEmpty() } }.filter { it.second.isNotEmpty() }
            }
            return if (oldestFirst) kept.asReversed().map { (day, entries) -> day to entries.asReversed() } else kept
        }
    }
}

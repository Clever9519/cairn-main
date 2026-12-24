package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId

/**
 * How the grid is ordered (P16.4). "Taken" uses the capture date, or the date
 * added when there is none (P6.1 decision 2); "added" uses the date added.
 */
enum class GallerySort(val label: String) {
    TAKEN_NEWEST("Date taken, newest first"),
    TAKEN_OLDEST("Date taken, oldest first"),
    ADDED_NEWEST("Date added, newest first"),
    ADDED_OLDEST("Date added, oldest first"),
    ;

    val byAdded: Boolean get() = this == ADDED_NEWEST || this == ADDED_OLDEST
    val newestFirst: Boolean get() = this == TAKEN_NEWEST || this == ADDED_NEWEST

    /** The date this order sorts, groups and filters by. */
    fun dateOf(item: ItemV2): Long = if (byAdded) item.addedAt else GalleryOrder.dateOf(item)

    companion object {
        /** The order each unlock starts with: date added, newest first (P32.6, Owner; was date taken, P16.4). */
        val DEFAULT = ADDED_NEWEST
    }
}

/** Which items the grid shows by kind (P16.4). Files and favourites wait for format v2. */
enum class GalleryKind(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    ;

    fun admits(item: ItemV2): Boolean = when (this) {
        ALL -> true
        PHOTOS -> item.mediaType == ItemV2.MEDIA_PHOTO
        VIDEOS -> item.mediaType == ItemV2.MEDIA_VIDEO
    }
}

/**
 * A calendar month in the phone's time zone. [ordinal] = year × 12 + month − 1,
 * so months compare and count by plain arithmetic.
 */
data class MonthKey(val year: Int, val month: Int) : Comparable<MonthKey> {
    init {
        require(month in 1..12) { "month out of range" }
    }

    val ordinal: Int get() = year * 12 + (month - 1)

    override fun compareTo(other: MonthKey): Int = ordinal.compareTo(other.ordinal)

    /** "November 2026". */
    val label: String get() = "${NAMES[month - 1]} $year"

    /** "Nov 2026", for chips. */
    val shortLabel: String get() = "${NAMES[month - 1].take(3)} $year"

    companion object {
        private val NAMES = listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December",
        )

        /**
         * The month [epochMs] falls in, where the phone's clock is [offsetMs]
         * ahead of UTC at that moment. Stored times stay UTC (spec §6.3); only
         * the grouping uses the zone.
         */
        fun of(epochMs: Long, offsetMs: Int): MonthKey {
            val days = floorDiv(epochMs + offsetMs, 86_400_000L)
            return fromEpochDay(days)
        }

        /** Civil date from days since 1970-01-01 (H. Hinnant's algorithm), year and month only. */
        internal fun fromEpochDay(epochDay: Long): MonthKey {
            val z = epochDay + 719_468
            val era = floorDiv(z, 146_097L)
            val doe = z - era * 146_097
            val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val m = if (mp < 10) mp + 3 else mp - 9
            val y = yoe + era * 400 + if (m <= 2) 1 else 0
            return MonthKey(y.toInt(), m.toInt())
        }

        private fun floorDiv(a: Long, b: Long): Long {
            val q = a / b
            return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q
        }
    }
}

/**
 * A filter on the grid (P16.4): a kind, an inclusive month range (either end
 * open), and favourites only (P16.3). The search is not part of it, so Clear
 * leaves it.
 */
data class GalleryFilter(
    val kind: GalleryKind = GalleryKind.ALL,
    val from: MonthKey? = null,
    val to: MonthKey? = null,
    val favouritesOnly: Boolean = false,
) {
    val active: Boolean get() = kind != GalleryKind.ALL || from != null || to != null || favouritesOnly
    val hasRange: Boolean get() = from != null || to != null

    /** "Nov 2026", "Mar – Nov 2026"-style text for the dates chip; null with no range. */
    val rangeLabel: String?
        get() = when {
            from == null && to == null -> null
            from != null && to != null && from == to -> from.shortLabel
            from != null && to != null -> "${from.shortLabel} – ${to.shortLabel}"
            from != null -> "From ${from.shortLabel}"
            else -> "Until ${to!!.shortLabel}"
        }
}

/** One month's run of the grid: [count] items from [start] in the arranged list. */
data class MonthGroup(val month: MonthKey, val start: Int, val count: Int)

/**
 * The grid's sort and filter while the vault is open (P16.4, overnight plan
 * decision 7). Not saved: saving needs a settings field (spec), so they reset
 * at each unlock. The app keeps one per open vault, so they survive a visit to
 * Settings.
 */
class GalleryView {
    var sort by mutableStateOf(GallerySort.DEFAULT)
    var filter by mutableStateOf(GalleryFilter())

    /**
     * The search text and whether its field is open (P16.3), shared by the four
     * tabs. Held here because this object lives as long as the vault is open
     * (a visit to Settings keeps it) and is replaced at every lock (decision 7).
     */
    val search = com.cairnlabs.core.find.VaultSearch()

    /** P36.7: the order and filters of Audio, Files and Notes, kept and forgotten with the grid's own. */
    val audio = com.cairnlabs.core.audio.AudioView()
    val files = com.cairnlabs.core.files.FilesView()
    val notes = com.cairnlabs.core.notes.NotesView()

    /** The words the grid is filtered by (P16.3): [search]'s words, as the app passes them on. Empty: no search. */
    var searchTerms by mutableStateOf<List<String>>(emptyList())

    /**
     * The backup reminder card was closed (P10.4). Closing lasts until the next
     * unlock: this object survives a visit to Settings and is replaced at every lock.
     */
    var backupReminderClosed by mutableStateOf(false)

    /** The trouble card was closed (P10.9): as [backupReminderClosed], until the next unlock. */
    var backupTroubleClosed by mutableStateOf(false)

    /** P23.6: Get started is open. It opens closed after every unlock, since this object is replaced at every lock. */
    var guideOpen by mutableStateOf(false)

    /** P23.6: the task whose line is showing in the open list. */
    var guideAbout by mutableStateOf<com.cairnlabs.core.guide.GuideTask?>(null)

    /** P36.11: Get started was touched since it opened by itself, so it does not fold by itself. */
    var guideTouched = false

    /** P36.11: "You're all set" is showing. Memory only: a lock ends it, and it does not come again. */
    var guideAllSet by mutableStateOf(false)
}

/** The rules behind the grid's order, filter and month headers (P16.4), apart from the screen. */
object GalleryArrange {
    /**
     * [all] in [albumId] (null: the whole vault), passing [filter], in [sort]'s
     * order. Ties break on the date added and then the id, so the order is the
     * same every time.
     */
    fun arrange(
        all: List<ItemV2>,
        albumId: ObjectId?,
        sort: GallerySort,
        filter: GalleryFilter,
        terms: List<String> = emptyList(),
        looseOnly: Boolean = false,
        offsetMs: (Long) -> Int,
    ): List<ItemV2> {
        val shown = scope(all, albumId, looseOnly).filter { item ->
            filter.kind.admits(item) && (!filter.favouritesOnly || item.favourite) && ItemSearch.matches(item, terms) && inRange(MonthKey.of(sort.dateOf(item), offsetMs(sort.dateOf(item))), filter)
        }
        val order = compareBy<ItemV2> { sort.dateOf(it) }.thenBy { it.addedAt }.thenByDescending { it.id.toHex() }
        return shown.sortedWith(if (sort.newestFirst) order.reversed() else order)
    }

    /**
     * [all] in [albumId], before any filter. Sound recordings, notes and files are
     * never on the Photos tab: they have the Audio (P18.1), Notes (P18.3) and Files (P16.5) tabs.
     * With [looseOnly] and no album open, only items in no album (albums rework: albums work like folders).
     */
    fun scope(all: List<ItemV2>, albumId: ObjectId?, looseOnly: Boolean = false): List<ItemV2> =
        all.filter {
            it.mediaType != ItemV2.MEDIA_AUDIO && it.mediaType != ItemV2.MEDIA_NOTE && it.mediaType != ItemV2.MEDIA_FILE &&
                (albumId == null || albumId in it.albumIds) && !(looseOnly && albumId == null && it.albumIds.isNotEmpty())
        }

    private fun inRange(month: MonthKey, filter: GalleryFilter): Boolean =
        (filter.from == null || month >= filter.from) && (filter.to == null || month <= filter.to)

    /** [arranged] (already in [sort]'s order) cut into runs of one month each. */
    fun months(arranged: List<ItemV2>, sort: GallerySort, offsetMs: (Long) -> Int): List<MonthGroup> {
        val groups = ArrayList<MonthGroup>()
        var start = 0
        var current: MonthKey? = null
        arranged.forEachIndexed { i, item ->
            val date = sort.dateOf(item)
            val month = MonthKey.of(date, offsetMs(date))
            if (month != current) {
                current?.let { groups += MonthGroup(it, start, i - start) }
                current = month
                start = i
            }
        }
        current?.let { groups += MonthGroup(it, start, arranged.size - start) }
        return groups
    }

    /** Every month that holds an item of [items] by [sort]'s date, oldest first; for the date range dialog. */
    fun monthsPresent(items: List<ItemV2>, sort: GallerySort, offsetMs: (Long) -> Int): List<MonthKey> =
        items.map { val d = sort.dateOf(it); MonthKey.of(d, offsetMs(d)) }.distinct().sorted()
}

package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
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

    /** By the size of the item itself; under size headers in place of months (private gallery, 2026-12-23). */
    LARGEST("Size, largest first"),
    ;

    val byAdded: Boolean get() = this == ADDED_NEWEST || this == ADDED_OLDEST || this == LARGEST
    val newestFirst: Boolean get() = this == TAKEN_NEWEST || this == ADDED_NEWEST || this == LARGEST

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

/** What a header of the grid stands for: a month, or a size while the grid is ordered by size. */
sealed interface GridSection {
    val label: String
    val shortLabel: String

    /** Its key in the lazy grid. */
    val gridKey: String
}

/** The headers of the size order, largest first; [from] bytes and up. The app writes sizes in 1024s ("MB"), so these do too. */
enum class SizeBand(override val label: String, val from: Long) : GridSection {
    HUGE("Over 1 GB", 1L shl 30),
    LARGE("100 MB to 1 GB", 100L shl 20),
    MEDIUM("10 to 100 MB", 10L shl 20),
    SMALL("1 to 10 MB", 1L shl 20),
    TINY("Under 1 MB", 0L),
    ;

    override val shortLabel: String get() = label
    override val gridKey: String get() = "size-$name"

    companion object {
        fun of(bytes: Long): SizeBand = entries.firstOrNull { bytes >= it.from } ?: TINY
    }
}

/** The header of a run of search results, which stand in place of months while there is search text. */
data class ResultSection(val key: String, override val label: String) : GridSection {
    override val shortLabel: String get() = label
    override val gridKey: String get() = "result-$key"
}

/**
 * A calendar month in the phone's time zone. [ordinal] = year × 12 + month − 1,
 * so months compare and count by plain arithmetic.
 */
data class MonthKey(val year: Int, val month: Int) : Comparable<MonthKey>, GridSection {
    init {
        require(month in 1..12) { "month out of range" }
    }

    val ordinal: Int get() = year * 12 + (month - 1)

    override fun compareTo(other: MonthKey): Int = ordinal.compareTo(other.ordinal)

    /** "November 2026". */
    override val label: String get() = "${NAMES[month - 1]} $year"

    /** "Nov 2026", for chips. */
    override val shortLabel: String get() = "${NAMES[month - 1].take(3)} $year"

    override val gridKey: String get() = "month-$ordinal"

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

/** The months a list shows, inclusive; either end may be open. Photos, Audio and Files each have their own. */
data class MonthRange(val from: MonthKey? = null, val to: MonthKey? = null) {
    val any: Boolean get() = from == null && to == null

    fun admits(month: MonthKey): Boolean = (from == null || month >= from) && (to == null || month <= to)

    /** With both ends in their order. */
    fun inOrder(): MonthRange = if (from != null && to != null && from > to) MonthRange(to, from) else this

    /** "Nov 2026", "Oct to Dec 2026", "Nov 2026 to Jan 2027", "From Oct 2026", "To Dec 2026"; null for any time. */
    val label: String?
        get() = when {
            from == null && to == null -> null
            from == null -> "To ${to!!.shortLabel}"
            to == null -> "From ${from.shortLabel}"
            from == to -> from.shortLabel
            from.year == to.year -> "${from.shortLabel.substringBefore(' ')} to ${to.shortLabel}"
            else -> "${from.shortLabel} to ${to.shortLabel}"
        }
}

/**
 * A filter on the grid (P16.4): a kind, an inclusive month range (either end
 * open), and one of favourites only (P16.3), items with a note only, or items on a
 * timer only (private gallery, 2026-12-23). The search is not part of it, so
 * Clear leaves it.
 */
data class GalleryFilter(
    val kind: GalleryKind = GalleryKind.ALL,
    val from: MonthKey? = null,
    val to: MonthKey? = null,
    val favouritesOnly: Boolean = false,
    val withNoteOnly: Boolean = false,
    val onTimerOnly: Boolean = false,
) {
    val active: Boolean get() = kind != GalleryKind.ALL || hasRange || looksEverywhere

    /** Favourites, notes and timers are looked for in the albums too, not only among the loose items. */
    val looksEverywhere: Boolean get() = favouritesOnly || withNoteOnly || onTimerOnly
    val hasRange: Boolean get() = from != null || to != null

    val range: MonthRange get() = MonthRange(from, to)

    fun within(range: MonthRange): GalleryFilter = range.inOrder().let { copy(from = it.from, to = it.to) }
}

/** One header's run of the grid: [count] items from [start] in the arranged list. */
data class SectionGroup(val section: GridSection, val start: Int, val count: Int)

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

    /** docs/PLAN_CLOUD_3.md: On this phone, Cloud or All, one for Photos, Audio and Files. */
    val cloud = CloudView()

    /** The categories and people that show as albums. */
    val smart = SmartAlbums()

    /** P36.7: the order and filters of Audio, Files and Notes, kept and forgotten with the grid's own. */
    val audio = com.cairnlabs.core.audio.AudioView(cloud)
    val files = com.cairnlabs.core.files.FilesView(cloud)
    val notes = com.cairnlabs.core.notes.NotesView()

    /** The words the grid is filtered by (P16.3): [search]'s words, as the app passes them on. Empty: no search. */
    var searchTerms by mutableStateOf<List<String>>(emptyList())

    /** The chip chosen under the search field; All at every new search. Memory only, like the rest of this object. */
    var searchKind by mutableStateOf(com.cairnlabs.core.find.SearchKind.ALL)

    /** "Show less likely" was pressed for these search words. */
    var lessShown by mutableStateOf(false)

    /** The words the search by what is in photos last answered for, so nothing-found does not show before it has. */
    var meaningAnswered: List<String>? = null

    /** Raised when an open search has to look in photos again, because a Smart feature changed. */
    var smartChanges by mutableStateOf(0)
        private set

    /** What a typed search found by what is in photos no longer holds: it is asked again. */
    fun searchAgain() {
        ItemSearch.meaning = null
        meaningAnswered = null
        smartChanges++
    }

    /**
     * The feature of [kind] (`SmartShard.KIND_`) went off or its results were deleted: what it found leaves the search and
     * the Albums row at once, and a category or a person of it closes, going nowhere. What the other feature opened stays.
     * Main thread; the grid is read again after it.
     */
    fun resultsGone(kind: Long) {
        smart.resultsGone(kind)
        // The others are words alone: the host wipes them where the search reads them.
        if (kind == SmartShard.KIND_IMAGE_VECTORS || kind == SmartShard.KIND_FACES) searchAgain()
    }

    /**
     * The backup reminder card was closed (P10.4). Closing lasts until the next
     * unlock: this object survives a visit to Settings and is replaced at every lock.
     */
    var backupReminderClosed by mutableStateOf(false)

    /** The trouble card was closed (P10.9): as [backupReminderClosed], until the next unlock. */
    var backupTroubleClosed by mutableStateOf(false)

    /** The card on Photos that the backup is paused was closed: until the next unlock. Its place is not taken by another card about the backup. */
    var backupPausedClosed by mutableStateOf(false)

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
        only: Set<ObjectId>? = null,
        offsetMs: (Long) -> Int,
    ): List<ItemV2> {
        val shown = scope(all, albumId, looseOnly, only).filter { item ->
            filter.kind.admits(item) && (!filter.favouritesOnly || item.favourite) &&
                (!filter.withNoteOnly || item.caption.isNotBlank()) && (!filter.onTimerOnly || item.hasTimer) && ItemSearch.matches(item, terms) && inRange(MonthKey.of(sort.dateOf(item), offsetMs(sort.dateOf(item))), filter)
        }
        val order = compareBy<ItemV2> { if (sort == GallerySort.LARGEST) it.plaintextSize else sort.dateOf(it) }.thenBy { it.addedAt }.thenByDescending { it.id.toHex() }
        return shown.sortedWith(if (sort.newestFirst) order.reversed() else order)
    }

    /**
     * [all] in [albumId], before any filter. Sound recordings, notes and files are
     * never on the Photos tab: they have the Audio (P18.1), Notes (P18.3) and Files (P16.5) tabs.
     * With [looseOnly] and no album open, only items in no album (albums rework: albums work like folders).
     * [only]: the photos of the open category or person, wherever they are.
     */
    fun scope(all: List<ItemV2>, albumId: ObjectId?, looseOnly: Boolean = false, only: Set<ObjectId>? = null): List<ItemV2> =
        all.filter {
            it.mediaType != ItemV2.MEDIA_AUDIO && it.mediaType != ItemV2.MEDIA_NOTE && it.mediaType != ItemV2.MEDIA_FILE &&
                (albumId == null || albumId in it.albumIds) && !(looseOnly && albumId == null && it.albumIds.isNotEmpty()) &&
                (only == null || it.id in only)
        }

    private fun inRange(month: MonthKey, filter: GalleryFilter): Boolean =
        (filter.from == null || month >= filter.from) && (filter.to == null || month <= filter.to)

    /** [arranged] (already in [sort]'s order) cut into runs of one month each, or of one [SizeBand] in the size order. */
    fun sections(arranged: List<ItemV2>, sort: GallerySort, offsetMs: (Long) -> Int): List<SectionGroup> {
        val groups = ArrayList<SectionGroup>()
        var start = 0
        var current: GridSection? = null
        arranged.forEachIndexed { i, item ->
            val date = sort.dateOf(item)
            val section = if (sort == GallerySort.LARGEST) SizeBand.of(item.plaintextSize) else MonthKey.of(date, offsetMs(date))
            if (section != current) {
                current?.let { groups += SectionGroup(it, start, i - start) }
                current = section
                start = i
            }
        }
        current?.let { groups += SectionGroup(it, start, arranged.size - start) }
        return groups
    }

    /** Every month that holds an item of [items] by [sort]'s date, oldest first; for the date range dialog. */
    fun monthsPresent(items: List<ItemV2>, sort: GallerySort, offsetMs: (Long) -> Int): List<MonthKey> =
        items.map { val d = sort.dateOf(it); MonthKey.of(d, offsetMs(d)) }.distinct().sorted()
}

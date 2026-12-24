package com.cairnlabs.core.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ItemChoice
import com.cairnlabs.core.gallery.ItemNotes

/** The Audio tab's order (P36.7). [label] is the menu's line, [short] the word on the button. */
enum class AudioSort(val label: String, val short: String) {
    NEWEST("Newest first", "Newest"),
    OLDEST("Oldest first", "Oldest"),
    LONGEST("Longest first", "Longest"),
    NAME("Name, A to Z", "Name"),
    ;

    /** The two orders by date keep the day headings; the others are one list. */
    val byDate: Boolean get() = this == NEWEST || this == OLDEST
}

/** What the Audio tab shows (P36.7), one at a time, as on Photos. */
enum class AudioShow(val label: String) {
    ALL("All recordings"),
    FAVOURITES("Favourites"),
    WITH_NOTE("With a note"),
    ;

    fun admits(item: ItemV2): Boolean = when (this) {
        ALL -> true
        FAVOURITES -> item.favourite
        WITH_NOTE -> item.caption.isNotBlank()
    }
}

/**
 * The Audio tab's order and filter while the vault is open (P36.7). **Memory only**: never in the index, a setting or a
 * file. The app keeps it in `GalleryView`, which is made again at every lock, so each unlock starts fresh.
 */
class AudioView {
    var sort by mutableStateOf(AudioSort.NEWEST)
    var show by mutableStateOf(AudioShow.ALL)

    fun reset() {
        sort = AudioSort.NEWEST
        show = AudioShow.ALL
    }
}

/** One heading of the Audio tab and its recordings, in the tab's order. An empty [label] has no heading (by length, by name). */
data class AudioGroup(val label: String, val items: List<ItemV2>)

/**
 * The Audio tab's list (P18.1): every recording in the vault, newest first,
 * under Today, Yesterday and Earlier (DESIGN.md). Main thread. Thumbnails and
 * deletes go through the gallery's model, which already does both for any
 * item.
 */
class AudioLibrary(
    private val vault: UnlockedVaultV2,
    private val now: () -> Long,
    /** How far the phone's clock is ahead of UTC at a moment, in ms. */
    private val zoneOffsetMs: (Long) -> Int = { 0 },
    /** Runs a vault change off the main thread (the phone's vault worker); tests run it at once. */
    private val worker: (() -> Unit) -> Unit = { it() },
    /** Runs a block on the main thread. */
    private val main: (() -> Unit) -> Unit = { it() },
    /** The order and the filter (P36.7); the app keeps one per open vault. */
    private val view: AudioView = AudioView(),
) {
    /** The recording that is open and playing (P18.1); one at a time. Its player is the screen's, and ends when this is null. */
    var open by mutableStateOf<ItemV2?>(null)
        private set

    /** What is chosen (P36.7). Choosing closes the open recording first, so nothing that plays can be deleted under its player. */
    val choice = ItemChoice(onChoosing = { open = null })

    /** The chosen recordings, in the list's order. */
    val chosenItems: List<ItemV2> get() = groups.flatMap { it.items }.filter { it.id in choice }

    /** Every chosen recording is a favourite: the bar then offers to remove them. False with none chosen. */
    val allChosenFavourite: Boolean get() = chosenItems.let { c -> c.isNotEmpty() && c.all { it.favourite } }

    fun selectAll() = choice.all(groups.flatMap { g -> g.items.map { it.id } })

    /** A tap on a row: while choosing it goes in or out of the choice, otherwise it opens and plays, or closes. */
    fun tap(item: ItemV2) {
        if (choice.choosing) choice.toggle(item.id) else open = if (open?.id == item.id) null else item
    }

    /** Closes the open recording: it is being deleted, or the tab is left. */
    fun closeOpen() {
        open = null
    }

    var groups by mutableStateOf<List<AudioGroup>>(emptyList())
        private set

    /** How many recordings there are before the chip and the search: tells "none yet" from "nothing matches". */
    var count by mutableStateOf(0)
        private set

    /** How many are shown after the chip and the search (P16.3). */
    var shown by mutableStateOf(0)
        private set

    /** The order (P36.7). It holds in a search too, as on Photos. */
    val sort: AudioSort get() = view.sort

    /** The filter (P36.7). */
    val show: AudioShow get() = view.show

    /** Only favourites are shown (P16.3). Not saved: a lock forgets it. */
    val favouritesOnly: Boolean get() = view.show == AudioShow.FAVOURITES

    private var terms: List<String> = emptyList()

    fun setSort(sort: AudioSort) {
        if (view.sort == sort) return
        view.sort = sort
        refresh()
    }

    fun setShow(show: AudioShow) {
        if (view.show == show) return
        view.show = show
        refresh()
    }

    fun setFavouritesOnly(on: Boolean) {
        if (favouritesOnly != on) setShow(if (on) AudioShow.FAVOURITES else AudioShow.ALL)
    }

    /** The vault locked (P36.7): the choice, the order, the filter and the open recording go at once. */
    fun locked() {
        open = null
        choice.clear()
        view.reset()
    }

    /** Searches names and notes by [terms] (from [ItemSearch.terms]); empty ends the search (P16.3). */
    fun setSearch(terms: List<String>) {
        if (this.terms == terms) return
        this.terms = terms
        refresh()
    }

    /** The last rename did not work; the screen says so until the next one. */
    var renameFailed by mutableStateOf(false)
        private set

    fun dismissRenameFailed() {
        renameFailed = false
    }

    /** The last star or note change did not work (P16.3); the screen says so until dismissed. */
    var changeFailed by mutableStateOf(false)
        private set

    fun dismissChangeFailed() {
        changeFailed = false
    }

    /** Stars or un-stars [item]. */
    fun setFavourite(item: ItemV2, favourite: Boolean) = change { vault.setFavourite(item.id, favourite) }

    /** Stars or un-stars [ids] (the choice) in one commit (P36.7); a success ends the choosing, a failure changes none of them. */
    fun setFavourite(ids: Collection<ObjectId>, favourite: Boolean) {
        val list = ids.toList()
        if (list.isEmpty()) return
        change(onDone = choice::clear) { vault.setFavourite(list, favourite) }
    }

    /** Sets [item]'s note to [text] as [ItemNotes.clean] makes it; blank removes it. */
    fun setNote(item: ItemV2, text: String) {
        val clean = ItemNotes.clean(text)
        change { vault.setCaption(item.id, clean) }
    }

    private fun change(onDone: () -> Unit = {}, work: () -> Unit) {
        changeFailed = false
        worker {
            val ok = runCatching(work).isSuccess
            main {
                if (vault.isLocked) return@main
                if (ok) onDone() else changeFailed = true
                refresh()
            }
        }
    }

    /**
     * Gives [item] the name [name] (a rename touches the index only, not the sound). A blank [name]
     * goes back to the automatic name.
     */
    fun rename(item: ItemV2, name: String) {
        val clean = AudioDays.cleanName(name)
        renameFailed = false
        worker {
            val ok = runCatching { vault.renameItem(item.id, clean) }.isSuccess
            main {
                if (vault.isLocked) return@main
                if (!ok) renameFailed = true
                refresh()
            }
        }
    }

    init {
        refresh()
    }

    fun refresh() {
        if (vault.isLocked) return
        val recordings = AudioDays.recordings(vault.items)
        count = recordings.size
        // A recording gone from the vault (another phone's sync) does not play on without its row.
        if (open != null && recordings.none { it.id == open?.id }) open = null
        val wanted = recordings.filter { view.show.admits(it) && ItemSearch.matches(it, terms, label(it)) }
        shown = wanted.size
        groups = when {
            wanted.isEmpty() -> emptyList()
            view.sort == AudioSort.NEWEST -> AudioDays.group(wanted, now(), zoneOffsetMs)
            view.sort == AudioSort.OLDEST ->
                AudioDays.group(wanted, now(), zoneOffsetMs).asReversed().map { AudioGroup(it.label, it.items.asReversed()) }
            // Sorted from newest first, and the sort is stable: equal lengths and names stay newest first.
            view.sort == AudioSort.LONGEST -> listOf(AudioGroup("", wanted.sortedByDescending { it.durationMs }))
            else -> listOf(AudioGroup("", wanted.sortedBy { label(it).lowercase() }))
        }
        choice.keepOnly(wanted.mapTo(HashSet()) { it.id })
    }

    /** The automatic name, "Recording 14 Nov, 21:14", whatever the item is called now. */
    fun automaticName(item: ItemV2): String = AudioDays.label(item.createdAt, zoneOffsetMs(item.createdAt))

    /** When it was recorded, "14 Nov 2026, 21:14": shown under the name, which a rename never touches (P18.1b). */
    fun recordedAt(item: ItemV2): String = AudioDays.stamp(item.createdAt, zoneOffsetMs(item.createdAt))

    /** A row's short date, "Today, 21:14" or "14 Nov, 21:14", with the year when it is not this one (P36.7). */
    fun shortRecordedAt(item: ItemV2): String =
        AudioDays.dayLabel(item.createdAt, now(), zoneOffsetMs) + ", " + recordedAt(item).substringAfterLast(", ")

    /** "Recording 14 Nov, 21:14"; a recording that was named, or a sound file added from the phone, shows that name. */
    fun label(item: ItemV2): String = AudioDays.nameOf(item.originalName, item.createdAt, zoneOffsetMs(item.createdAt))
}

/** Pure helpers behind [AudioLibrary], tested on their own. */
object AudioDays {
    private const val DAY_MS = 86_400_000L
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** Recordings only, newest first by when they were made. */
    fun recordings(items: List<ItemV2>): List<ItemV2> =
        items.filter { it.mediaType == ItemV2.MEDIA_AUDIO }
            .sortedWith(compareByDescending<ItemV2> { it.createdAt }.thenByDescending { it.id.toHex() })

    /** [newestFirst] under Today, Yesterday and Earlier, in the phone's time zone; empty groups left out. */
    fun group(newestFirst: List<ItemV2>, nowMs: Long, offsetMs: (Long) -> Int): List<AudioGroup> {
        val today = day(nowMs, offsetMs(nowMs))
        val byLabel = newestFirst.groupBy { item ->
            when (today - day(item.createdAt, offsetMs(item.createdAt))) {
                0L -> TODAY
                1L -> YESTERDAY
                else -> if (item.createdAt > nowMs) TODAY else EARLIER // a clock set back: keep it at the top
            }
        }
        return listOf(TODAY, YESTERDAY, EARLIER).mapNotNull { label -> byLabel[label]?.let { AudioGroup(label, it) } }
    }

    /** The longest name taken for a recording. */
    const val MAX_NAME_CHARS = 120

    /**
     * A name as it is kept: trimmed, with no control or bidi characters, at most 255 characters;
     * empty stays empty, which means the automatic name.
     */
    fun cleanName(raw: String): String =
        if (raw.isBlank()) "" else com.cairnlabs.core.files.displayName(raw).trim()

    /** A sound file added from the phone keeps its own name; a recording has the automatic one. */
    fun nameOf(originalName: String, createdAt: Long, offsetMs: Int): String =
        originalName.trim().ifEmpty { null } ?: label(createdAt, offsetMs)

    /** "14 Nov 2026, 21:14": the date and time with the year, in the phone's time zone (P18.1b). */
    fun stamp(createdAt: Long, offsetMs: Int): String {
        val local = createdAt + offsetMs
        val days = floorDiv(local, DAY_MS)
        val minuteOfDay = (local - days * DAY_MS) / 60_000
        val (year, month, dayOfMonth) = civil(days)
        val hh = (minuteOfDay / 60).toString().padStart(2, '0')
        val mm = (minuteOfDay % 60).toString().padStart(2, '0')
        return "$dayOfMonth ${MONTHS[month - 1]} $year, $hh:$mm"
    }

    /** The automatic name (DESIGN.md): "Recording 14 Nov, 21:14", in the phone's time zone. */
    fun label(createdAt: Long, offsetMs: Int): String {
        val local = createdAt + offsetMs
        val days = floorDiv(local, DAY_MS)
        val minuteOfDay = (local - days * DAY_MS) / 60_000
        val (_, month, dayOfMonth) = civil(days)
        val hh = (minuteOfDay / 60).toString().padStart(2, '0')
        val mm = (minuteOfDay % 60).toString().padStart(2, '0')
        return "Recording $dayOfMonth ${MONTHS[month - 1]}, $hh:$mm"
    }

    /** "Today", "Yesterday", else "12 Nov", with the year ("12 Nov 2025") when it is not this year; the phone's time zone. */
    fun dayLabel(epochMs: Long, nowMs: Long, offsetMs: (Long) -> Int): String {
        val days = day(epochMs, offsetMs(epochMs))
        val today = day(nowMs, offsetMs(nowMs))
        if (days == today || days > today) return TODAY
        if (days == today - 1) return YESTERDAY
        val (year, month, dayOfMonth) = civil(days)
        val thisYear = civil(today).first
        return "$dayOfMonth ${MONTHS[month - 1]}" + if (year == thisYear) "" else " $year"
    }

    /** "1:05", or "1:02:05" from an hour. */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) + 500) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val ss = s.toString().padStart(2, '0')
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
    }

    const val TODAY = "Today"
    const val YESTERDAY = "Yesterday"
    const val EARLIER = "Earlier"

    private fun day(epochMs: Long, offsetMs: Int): Long = floorDiv(epochMs + offsetMs, DAY_MS)

    private fun floorDiv(a: Long, b: Long): Long {
        val q = a / b
        return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q
    }

    /** Year, month 1..12 and day 1..31 from days since 1970-01-01 (H. Hinnant's algorithm). */
    private fun civil(epochDay: Long): Triple<Long, Int, Int> {
        val z = epochDay + 719_468
        val era = floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = yoe + era * 400 + if (m <= 2) 1 else 0
        return Triple(y, m, d)
    }
}

/** A recording's loudness as a fixed number of bars, for its waveform picture and the live meter. */
object WaveformBars {
    const val COUNT = 80

    /** [levels] (0..1, in time order) as [count] bars: the loudest reading in each stretch. */
    fun of(levels: FloatArray, count: Int = COUNT): FloatArray {
        val bars = FloatArray(count)
        if (levels.isEmpty()) return bars
        for (i in 0 until count) {
            val from = (i.toLong() * levels.size / count).toInt()
            val to = maxOf(from + 1, ((i + 1).toLong() * levels.size / count).toInt()).coerceAtMost(levels.size)
            var max = 0f
            for (j in from until to) if (levels[j] > max) max = levels[j]
            bars[i] = if (from < levels.size) max.coerceIn(0f, 1f) else 0f
        }
        return bars
    }
}

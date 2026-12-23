package com.cairnlabs.core.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ItemNotes

/** One heading of the Audio tab and its recordings, newest first. */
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
) {
    var groups by mutableStateOf<List<AudioGroup>>(emptyList())
        private set

    /** How many recordings there are before the chip and the search: tells "none yet" from "nothing matches". */
    var count by mutableStateOf(0)
        private set

    /** How many are shown after the chip and the search (P16.3). */
    var shown by mutableStateOf(0)
        private set

    /** Only favourites are shown (P16.3). Not saved: a lock forgets it. */
    private var favouritesOnlyState by mutableStateOf(false)

    val favouritesOnly: Boolean get() = favouritesOnlyState

    private var terms: List<String> = emptyList()

    fun setFavouritesOnly(on: Boolean) {
        if (favouritesOnlyState == on) return
        favouritesOnlyState = on
        refresh()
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

    /** Sets [item]'s note to [text] as [ItemNotes.clean] makes it; blank removes it. */
    fun setNote(item: ItemV2, text: String) {
        val clean = ItemNotes.clean(text)
        change { vault.setCaption(item.id, clean) }
    }

    private fun change(work: () -> Unit) {
        changeFailed = false
        worker {
            val ok = runCatching(work).isSuccess
            main {
                if (vault.isLocked) return@main
                if (!ok) changeFailed = true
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
        val wanted = recordings.filter { (!favouritesOnlyState || it.favourite) && ItemSearch.matches(it, terms, label(it)) }
        shown = wanted.size
        groups = AudioDays.group(wanted, now(), zoneOffsetMs)
    }

    /** The automatic name, "Recording 14 Nov, 21:14", whatever the item is called now. */
    fun automaticName(item: ItemV2): String = AudioDays.label(item.createdAt, zoneOffsetMs(item.createdAt))

    /** When it was recorded, "14 Nov 2026, 21:14": shown under the name, which a rename never touches (P18.1b). */
    fun recordedAt(item: ItemV2): String = AudioDays.stamp(item.createdAt, zoneOffsetMs(item.createdAt))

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

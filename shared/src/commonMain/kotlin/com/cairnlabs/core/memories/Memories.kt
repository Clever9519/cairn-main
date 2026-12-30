/*
 * SPDX-FileCopyrightText: 2026 IacobIacob01
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted for Cairn, 2026, from ReFra Gallery's MemoryEntries.kt
 * (github.com/IacobIonut01/Gallery, commit c2cdef9). Changes: vault items in place
 * of MediaStore media, no photo-server memories, no java.time, items with no
 * capture date, intruder photos and scans left out, and an "On this day" photo from the other side of New
 * Year belongs to the year of the day it recalls. Licence: docs/licenses/Gallery-Apache-2.0.txt.
 */
package com.cairnlabs.core.memories

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.JournalDays
import kotlin.math.abs

enum class MemoryKind { ON_THIS_DAY, YEAR }

/** One memory: [total] photos and videos of [year], of which [highlights] are shown, newest first. */
data class Memory(val kind: MemoryKind, val year: Int, val total: Int, val highlights: List<ItemV2>)

/**
 * Memories from one area's items, worked out in memory from fields the index already
 * holds, so nothing is stored. A decoy sees only its own items, because it is given only those.
 */
object Memories {
    /** "On this day" widens to this many days either side when the exact day has too few. */
    const val WINDOW_DAYS = 3
    const val ON_THIS_DAY_MIN_ITEMS = 3

    /** A past year needs this many to become a memory. */
    const val YEAR_MIN_ITEMS = 5
    const val HIGHLIGHTS = 20

    private const val DAY_MS = 86_400_000L

    private class Dated(val item: ItemV2, val day: Int, val year: Int, val month: Int, val dayOfMonth: Int)

    /**
     * "On this day" for each past year, newest first, then a recap of each past year, newest first.
     * [offsetMs] is how far the phone's clock is ahead of UTC at a moment.
     */
    fun of(items: List<ItemV2>, now: Long, offsetMs: (Long) -> Int): List<Memory> {
        fun dayOf(ms: Long): Int = (ms + offsetMs(ms)).floorDiv(DAY_MS).toInt()
        val (thisYear, month, dayOfMonth) = JournalDays.civil(dayOf(now))

        val past = items
            .filter { admits(it, now) }
            .sortedWith(
                compareByDescending<ItemV2> { it.createdAt }.thenByDescending { it.addedAt }.thenBy { it.id.toHex() },
            )
            .map { item ->
                val day = dayOf(item.createdAt)
                val (y, m, d) = JournalDays.civil(day)
                Dated(item, day, y, m, d)
            }

        var onThisDay = past
            .filter { it.year < thisYear && it.month == month && it.dayOfMonth == dayOfMonth }
            .map { it.year to it }
        if (onThisDay.size < ON_THIS_DAY_MIN_ITEMS) {
            onThisDay = past.mapNotNull { dated ->
                // The anniversary nearest the photo: a 30 December photo can recall a 1 January.
                val (year, distance) = (dated.year - 1..dated.year + 1)
                    .map { it to abs(dated.day - JournalDays.epochDay(it, month, dayOfMonth)) }
                    .minBy { it.second }
                if (year < thisYear && distance <= WINDOW_DAYS) year to dated else null
            }
        }

        val recaps = past.filter { it.year < thisYear }.map { it.year to it }
        return groups(onThisDay, MemoryKind.ON_THIS_DAY, minItems = 1) + groups(recaps, MemoryKind.YEAR, YEAR_MIN_ITEMS)
    }

    /**
     * Photos and videos with a capture date. The date added is no stand-in: it would
     * turn the day of a big import into a memory. Not a picture taken of someone who tried to
     * get in, and not a scanned page: neither is one the owner would like to be shown.
     */
    private fun admits(item: ItemV2, now: Long): Boolean =
        (item.mediaType == ItemV2.MEDIA_PHOTO || item.mediaType == ItemV2.MEDIA_VIDEO) &&
            item.source != ItemV2.SOURCE_INBOX && item.source != ItemV2.SOURCE_SCANNER &&
            item.createdAt != 0L && item.deletedAt == 0L && !item.isTimerDue(now)

    private fun groups(dated: List<Pair<Int, Dated>>, kind: MemoryKind, minItems: Int): List<Memory> =
        dated.groupBy({ it.first }, { it.second.item })
            .filterValues { it.size >= minItems }
            .entries
            .sortedByDescending { it.key }
            .map { (year, items) -> Memory(kind, year, items.size, spread(items, HIGHLIGHTS)) }

    /** Up to [count] (at least 2) of [items], spread evenly from the first to the last, in order. */
    internal fun <T> spread(items: List<T>, count: Int): List<T> {
        if (items.size <= count) return items
        return List(count) { i -> items[(i.toLong() * (items.size - 1) / (count - 1)).toInt()] }
    }
}

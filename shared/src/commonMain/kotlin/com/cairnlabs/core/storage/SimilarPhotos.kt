package com.cairnlabs.core.storage

import com.cairnlabs.core.format.v2.ItemV2
import kotlin.math.abs

/**
 * A photo's thumbnail as brightness only, one byte a pixel, row by row. It is a small picture of a vault photo, so
 * whoever holds it zeroes it ([wipe]) as soon as it has been read.
 */
class LumaPicture(val width: Int, val height: Int, val luma: ByteArray) {
    init {
        require(width > 0 && height > 0 && luma.size == width * height)
    }

    fun wipe() = luma.fill(0)
}

/**
 * Photos that look alike, for a later "Similar photos" list on the Storage page (private gallery, 2026-12-23).
 *
 * **Not reachable from any screen yet.** The screen waits for Owner's yes, and the two distances ([NEAR_BITS],
 * [ANY_TIME_BITS]) are provisional: they have been tried on made-up pictures only, not on real photos.
 *
 * - **Nothing is kept:** the prints are worked out in memory each time, never written, and zeroed at the end, also
 *   when the owner stops it or a picture cannot be read. Each thumbnail's pixels are zeroed as soon as it is read.
 * - **A print** is a 64-bit difference hash: the picture is averaged to 9 x 8 cells and each bit says whether a cell is
 *   brighter than the one to its right. No model, no library, nothing learned from other people's photos.
 * - **No chains:** a photo is compared with the *first* photo of a group only, and joins one group at most, so a slow
 *   pan never becomes one long group whose ends have nothing in common.
 * - **A thumbnail is a centre crop,** so photos that differ only at the edges look the same here. The screen must let
 *   the owner open each photo in full, choose none in advance, and only ever move to Recently deleted.
 */
object SimilarPhotos {

    /** The most bits that may differ between photos taken within [NEAR_MS] of each other. Provisional. */
    const val NEAR_BITS = 6

    /** The most bits that may differ at any time apart, for photos of the same shape. Provisional. */
    const val ANY_TIME_BITS = 2

    const val NEAR_MS = 5L * 60 * 1000

    private const val COLUMNS = 9
    private const val ROWS = 8

    /** A picture whose cells all lie within this many of 255 steps is flat: a black frame, a blank page. */
    private const val FLAT_RANGE = 24

    /** Two cells differ clearly from this many steps; a print needs [CLEAR_PAIRS] such pairs of its 64. */
    private const val CLEAR_STEP = 4
    private const val CLEAR_PAIRS = 16

    /**
     * Whether [item] is looked at: photos only. Not scans (pages all look alike), not the pictures of someone trying to
     * get in (`source` 7: those are evidence), and not PNG (mostly screenshots).
     */
    fun candidate(item: ItemV2): Boolean =
        item.mediaType == ItemV2.MEDIA_PHOTO && item.deletedAt == 0L &&
            item.source != ItemV2.SOURCE_SCANNER && item.source != ItemV2.SOURCE_INBOX && item.mimeType != "image/png"

    /** The print of [picture], or null when it is too flat, or too small, to say anything. Does not wipe [picture]. */
    fun print(picture: LumaPicture): Long? {
        if (picture.width < COLUMNS || picture.height < ROWS) return null
        val cells = IntArray(COLUMNS * ROWS)
        try {
            for (row in 0 until ROWS) for (column in 0 until COLUMNS) cells[row * COLUMNS + column] = average(picture, column, row)
            if (cells.max() - cells.min() < FLAT_RANGE) return null
            var bits = 0L
            var clear = 0
            for (row in 0 until ROWS) for (column in 0 until COLUMNS - 1) {
                val step = cells[row * COLUMNS + column] - cells[row * COLUMNS + column + 1]
                bits = (bits shl 1) or (if (step > 0) 1L else 0L)
                if (abs(step) >= CLEAR_STEP) clear++
            }
            return bits.takeIf { clear >= CLEAR_PAIRS }
        } finally {
            cells.fill(0)
        }
    }

    private fun average(p: LumaPicture, column: Int, row: Int): Int {
        val left = column * p.width / COLUMNS
        val right = (column + 1) * p.width / COLUMNS
        val top = row * p.height / ROWS
        val bottom = (row + 1) * p.height / ROWS
        var sum = 0L
        for (y in top until bottom) for (x in left until right) sum += p.luma[y * p.width + x].toInt() and 0xFF
        return (sum / ((right - left).toLong() * (bottom - top))).toInt()
    }

    /** Whether two photos with prints [a] and [b] are shown as alike. */
    fun alike(first: ItemV2, a: Long, second: ItemV2, b: Long): Boolean {
        val apart = (a xor b).countOneBits()
        val near = first.createdAt > 0 && second.createdAt > 0 && abs(first.createdAt - second.createdAt) <= NEAR_MS
        return (near && apart <= NEAR_BITS) || (apart <= ANY_TIME_BITS && sameShape(first, second))
    }

    /** Width to height within 2% of each other; unknown sizes are never the same shape. */
    private fun sameShape(a: ItemV2, b: ItemV2): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return false
        val left = a.width.toDouble() * b.height
        val right = b.width.toDouble() * a.height
        return abs(left - right) <= 0.02 * maxOf(left, right)
    }

    /**
     * The groups of two or more alike among [items], oldest photo first in each and the group with the oldest first
     * photo first. [read] gives a photo's thumbnail as brightness, or null when it has none that opens; each picture
     * is zeroed here. [stopped] is asked before every photo; once true the answer is empty and nothing is left behind.
     */
    fun find(
        items: List<ItemV2>,
        read: (ItemV2) -> LumaPicture?,
        stopped: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<List<ItemV2>> {
        val looked = items.filter(::candidate).sortedWith(compareBy<ItemV2> { if (it.createdAt > 0) it.createdAt else it.addedAt }.thenBy { it.id.toHex() })
        val groups = ArrayList<MutableList<ItemV2>>()
        // The print of each group's first photo, in step with [groups].
        val firsts = LongArray(looked.size)
        try {
            looked.forEachIndexed { i, item ->
                if (stopped()) return emptyList()
                val picture = read(item)
                val print = try {
                    picture?.let(::print)
                } finally {
                    picture?.wipe()
                }
                if (print != null) {
                    val group = groups.indices.firstOrNull { alike(groups[it][0], firsts[it], item, print) }
                    if (group != null) {
                        groups[group] += item
                    } else {
                        firsts[groups.size] = print
                        groups += mutableListOf(item)
                    }
                }
                onProgress(i + 1, looked.size)
            }
            return groups.filter { it.size > 1 }
        } finally {
            firsts.fill(0L)
        }
    }

    /** The one photo of [group] with more pixels than every other, for the word "Largest"; null when none stands out. */
    fun largest(group: List<ItemV2>): ItemV2? {
        fun pixels(item: ItemV2) = item.width * item.height
        val most = group.maxOfOrNull(::pixels) ?: return null
        return group.singleOrNull { pixels(it) == most }
    }
}

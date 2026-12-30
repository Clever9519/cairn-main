package com.cairnlabs.core.media

import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/**
 * MP4, QuickTime and 3GPP videos for sharing (P9.1). Nothing moves, so every
 * offset in the sample tables holds and the copy plays as the original does:
 *
 * - every `udta`, `meta` and `uuid` box at the top level, in `moov` and in
 *   each `trak` is renamed `free` and zeroed, and so is any top-level box
 *   this does not know;
 * - the creation and modification times in `mvhd`, `tkhd` and `mdhd` are
 *   set to zero;
 * - the import's location removal ([IsoBmffLocation]) runs too, for
 *   anything it finds outside those boxes;
 * - bytes after the last box (a trailer some phones append) are left off.
 *
 * A timed metadata track (handler `meta`) is refused: its samples, where GPS
 * per frame is kept, are in `mdat`, which this does not rewrite.
 */
internal object VideoClean {

    /** Top-level boxes kept as they are; any other is blanked. */
    private val KEPT_TOP = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "moof", "mfra", "sidx", "ssix", "styp", "prft", "pdin")
    private val BLANKED = setOf("udta", "meta", "uuid")

    const val TIMED_METADATA = "it has a data track that can hold location"

    /** One in-place change: [length] bytes at [offset] become [bytes], or zeros when [bytes] is null. */
    internal class Change(val offset: Long, val length: Long, val bytes: ByteArray?) {
        val end: Long get() = offset + length
    }

    fun clean(source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit) {
        val (end, changes) = try {
            FileView(source).use { view -> plan(view) }
        } catch (e: LocationNotRemovedException) {
            throw NotCleanedException("its structure would not parse")
        }
        try {
            var at = 0L
            for (c in changes) {
                copyRange(source, at, c.offset, sink) { progress(it) }
                if (c.bytes != null) sink.write(c.bytes, 0, c.bytes.size) else writeZeros(sink, c.length)
                at = c.end
            }
            copyRange(source, at, end, sink) { progress(it) }
            progress(source.size)
        } finally {
            for (c in changes) c.bytes?.let(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
    }

    private fun writeZeros(sink: ByteSink, length: Long) {
        val zeros = ByteArray(minOf(length, Bytes.WINDOW.toLong()).toInt())
        var left = length
        while (left > 0) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            sink.write(zeros, 0, n)
            left -= n
        }
    }

    /** Where the copy ends, and the changes to make before it: sorted, none overlapping. */
    internal fun plan(view: FileView): Pair<Long, List<Change>> {
        val cleaning = ArrayList<Change>()
        val end = Walk(view, cleaning).top()
        // The import's scan, for location this walk did not already blank.
        val location = IsoBmffLocation.scan(view)
        val extra = location
            .filter { p -> p.end <= end && cleaning.none { it.offset < p.end && p.offset < it.end } }
            .map { Change(it.offset, it.original.size.toLong(), it.replacement.copyOf()) }
        location.forEach(LocationPatch::wipe)
        val all = (cleaning + extra).sortedBy { it.offset }
        for (i in 1 until all.size) check(all[i].offset >= all[i - 1].end) { "changes overlap" }
        return end to all
    }

    private class Box(val type: String, val start: Long, val payload: Long, val end: Long, val headerEnd: Long)

    private class Walk(val view: FileView, val out: MutableList<Change>) {

        fun fail(why: String): Nothing = throw NotCleanedException(why)

        fun header(at: Long, parentEnd: Long, top: Boolean): Box? {
            if (parentEnd - at < 8) return null
            val size32 = view.u32(at)
            val type = (0 until 4).map { view.u8(at + 4 + it).toChar() }.joinToString("")
            var headerEnd = at + 8
            val size = when (size32) {
                1L -> {
                    if (parentEnd - at < 16) return null
                    headerEnd = at + 16
                    view.u64(at + 8)
                }
                0L -> if (top) parentEnd - at else return null
                else -> size32
            }
            if (size < headerEnd - at || at + size > parentEnd) return null
            val payload = if (type == "uuid") headerEnd + 16 else headerEnd
            if (payload > at + size) return null
            return Box(type, at, payload, at + size, headerEnd)
        }

        /** Walks the top level; returns where the last box ends. */
        fun top(): Long {
            var at = 0L
            var sawMovie = false
            var sawData = false
            var boxes = 0
            while (at < view.size) {
                val box = header(at, view.size, top = true)
                if (box == null) {
                    if (sawMovie) return at // a trailer: left off the copy
                    fail("it is not made of boxes")
                }
                if (++boxes > MAX_BOXES) fail("it has too many boxes")
                when {
                    box.type == "moov" -> { movie(box); sawMovie = true }
                    box.type == "mdat" -> sawData = true
                    box.type in KEPT_TOP -> {}
                    else -> blank(box)
                }
                at = box.end
            }
            if (!sawMovie || !sawData) fail("no movie was found in it")
            return at
        }

        inline fun children(box: Box, each: (Box) -> Unit) {
            var at = box.payload
            var n = 0
            while (at < box.end) {
                val child = header(at, box.end, top = false)
                if (child == null) {
                    val rest = box.end - at
                    if (rest < 8 && (0 until rest).all { view.u8(at + it) == 0 }) return
                    fail("a box does not fit inside its parent")
                }
                if (++n > MAX_BOXES) fail("it has too many boxes")
                each(child)
                at = child.end
            }
        }

        fun movie(box: Box) = children(box) { c ->
            when (c.type) {
                "mvhd" -> zeroTimes(c)
                "trak" -> track(c)
                in BLANKED -> blank(c)
            }
        }

        fun track(box: Box) = children(box) { c ->
            when (c.type) {
                "tkhd" -> zeroTimes(c)
                "mdia" -> media(c)
                in BLANKED -> blank(c)
            }
        }

        fun media(box: Box) = children(box) { c ->
            when (c.type) {
                "mdhd" -> zeroTimes(c)
                "hdlr" -> if (c.end - c.payload >= 12 && (0 until 4).map { view.u8(c.payload + 8 + it).toChar() }.joinToString("") == "meta") {
                    fail(TIMED_METADATA)
                }
                in BLANKED -> blank(c)
            }
        }

        /** A full box's creation and modification times: 4 bytes each in version 0, 8 in version 1. */
        fun zeroTimes(box: Box) {
            val width = when (view.u8(box.payload)) {
                0 -> 4L
                1 -> 8L
                else -> fail("a header box has a version this app does not know")
            }
            if (box.payload + 4 + 2 * width > box.end) fail("a header box is too short")
            out += Change(box.payload + 4, 2 * width, null)
        }

        /** Renames [box] to `free` and zeroes everything after its header (a 64-bit size stays as it is). */
        fun blank(box: Box) {
            out += Change(box.start + 4, 4, byteArrayOf(0x66, 0x72, 0x65, 0x65)) // "free"
            out += Change(box.headerEnd, box.end - box.headerEnd, null)
        }
    }

    private const val MAX_BOXES = 100_000
}

package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.RandomAccessSource

/**
 * A picked file whose location could not be removed (P6.2b decision 3): its
 * structure would not parse, its metadata was too large to hold, or it changed
 * between the two reads. The item is refused. The message is a fixed reason,
 * never anything read from the file.
 */
class LocationNotRemovedException(reason: String) : Exception(reason)

/**
 * One in-place change to a picked file (P6.2b decision 2): the [original]
 * bytes at [offset] become [replacement], the same length, so nothing in the
 * file moves. [original] is kept to check that the second read sees the same
 * file; it may hold location, so [wipe] it after use.
 */
class LocationPatch(val offset: Long, val original: ByteArray, val replacement: ByteArray) {
    init {
        require(offset >= 0 && original.size == replacement.size && original.isNotEmpty()) { "a patch replaces bytes one for one" }
    }

    val end: Long get() = offset + original.size

    fun wipe() {
        VaultCrypto.wipe(original)
        VaultCrypto.wipe(replacement)
    }
}

/** What the first read found: the file's [size] and where location must be overwritten. */
class LocationPlan(val size: Long, val patches: List<LocationPatch>) {
    val changes: Boolean get() = patches.isNotEmpty()

    fun wipe() = patches.forEach(LocationPatch::wipe)
}

/**
 * The second read (P6.2b decision 2): [raw] with each patch applied as it
 * streams past. Before a patch is applied, the bytes there must match what
 * the first read saw, and the stream must end exactly at the planned size;
 * otherwise the file changed between the reads and this throws
 * [LocationNotRemovedException], so the half-written item is discarded.
 */
class PatchedSource(private val raw: ByteSource, private val plan: LocationPlan) : ByteSource {
    private val patches = plan.patches.sortedBy { it.offset }
    private var position = 0L
    private var first = 0

    override fun read(into: ByteArray): Int {
        val n = raw.read(into)
        if (n < 0) {
            if (position != plan.size) throw LocationNotRemovedException("the file changed between the two reads")
            return -1
        }
        val start = position
        val end = start + n
        if (end > plan.size) throw LocationNotRemovedException("the file changed between the two reads")
        while (first < patches.size && patches[first].end <= start) first++
        // Check every patch in this chunk against the bytes as read, then apply them.
        var i = first
        while (i < patches.size && patches[i].offset < end) {
            val p = patches[i]
            val from = maxOf(p.offset, start)
            val to = minOf(p.end, end)
            for (at in from until to) {
                if (into[(at - start).toInt()] != p.original[(at - p.offset).toInt()]) {
                    throw LocationNotRemovedException("the file changed between the two reads")
                }
            }
            i++
        }
        i = first
        while (i < patches.size && patches[i].offset < end) {
            val p = patches[i]
            val from = maxOf(p.offset, start)
            val to = minOf(p.end, end)
            for (at in from until to) into[(at - start).toInt()] = p.replacement[(at - p.offset).toInt()]
            i++
        }
        position = end
        return n
    }
}

/**
 * The first read: random access to the picked file through a small page
 * cache, so walking a structure byte by byte stays cheap. Reads outside the
 * file throw [LocationNotRemovedException]. [close] wipes the cache.
 */
internal class FileView(private val file: RandomAccessSource) : AutoCloseable {
    val size: Long = file.size
    /** Least recently used first: a page used again goes to the end. (Java's access-ordered map does not exist on iPhone.) */
    private val pages = LinkedHashMap<Long, ByteArray>()

    /** The page used last, so reading a page byte by byte does not reorder the map each time. Never the one evicted. */
    private var lastIndex = -1L
    private var last: ByteArray? = null

    private fun page(index: Long): ByteArray {
        last?.let { if (index == lastIndex) return it }
        return load(index).also {
            lastIndex = index
            last = it
        }
    }

    private fun load(index: Long): ByteArray {
        pages.remove(index)?.let {
            pages[index] = it
            return it
        }
        val from = index * PAGE
        val length = minOf(PAGE.toLong(), size - from).toInt()
        val bytes = ByteArray(length)
        file.readFully(from, bytes, 0, length)
        if (pages.size >= MAX_PAGES) {
            val eldest = pages.entries.iterator().next()
            VaultCrypto.wipe(eldest.value)
            pages.remove(eldest.key)
        }
        pages[index] = bytes
        return bytes
    }

    fun u8(at: Long): Int {
        if (at < 0 || at >= size) throw LocationNotRemovedException("a structure points outside the file")
        return page(at / PAGE)[(at % PAGE).toInt()].toInt() and 0xFF
    }

    fun u16(at: Long): Int = (u8(at) shl 8) or u8(at + 1)
    fun u32(at: Long): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
    fun u64(at: Long): Long {
        val high = u32(at)
        if (high > Int.MAX_VALUE) throw LocationNotRemovedException("a size is too large")
        return (high shl 32) or u32(at + 4)
    }

    fun u16le(at: Long): Int = u8(at) or (u8(at + 1) shl 8)
    fun u32le(at: Long): Long = u16le(at).toLong() or (u16le(at + 2).toLong() shl 16)

    /** A big-endian unsigned value of 0, 4 or 8 bytes (ISO-BMFF's variable-width fields). */
    fun sized(at: Long, width: Int): Long = when (width) {
        0 -> 0
        4 -> u32(at)
        8 -> u64(at)
        else -> throw LocationNotRemovedException("an unsupported field width")
    }

    fun ascii(at: Long, text: String): Boolean = at >= 0 && at + text.length <= size && text.indices.all { u8(at + it) == text[it].code }

    /** A copy of [length] bytes at [at], at most [MAX_BLOCK]. The caller wipes it. */
    fun bytes(at: Long, length: Long): ByteArray {
        if (length < 0 || length > MAX_BLOCK) throw LocationNotRemovedException("metadata too large to hold")
        if (at < 0 || at + length > size) throw LocationNotRemovedException("a structure points outside the file")
        val out = ByteArray(length.toInt())
        file.readFully(at, out, 0, out.size)
        return out
    }

    override fun close() {
        for (p in pages.values) VaultCrypto.wipe(p)
        pages.clear()
        last = null
        lastIndex = -1L
    }

    companion object {
        const val PAGE = 4096
        const val MAX_PAGES = 64

        /** The most metadata held at once: an EXIF block or an XMP packet. Real ones are far smaller. */
        const val MAX_BLOCK = 16L shl 20
    }
}

/** Collects patches while a scanner walks a file. */
internal class PatchList(private val view: FileView) {
    val patches = ArrayList<LocationPatch>()

    /** Overwrites [length] bytes at [at] with [value]. */
    fun fill(at: Long, length: Long, value: Byte) {
        if (length <= 0) return
        val original = view.bytes(at, length)
        patches += LocationPatch(at, original, ByteArray(original.size) { value })
    }

    fun put(at: Long, replacement: ByteArray) {
        val original = view.bytes(at, replacement.size.toLong())
        if (original.contentEquals(replacement)) {
            VaultCrypto.wipe(original)
            VaultCrypto.wipe(replacement)
            return
        }
        patches += LocationPatch(at, original, replacement)
    }

    /**
     * Patches for a block that was read whole into [original] and changed into
     * [changed]: one per run of changed bytes. [extents] say where the block's
     * bytes lie in the file, in order (one extent for most blocks; a HEIF item
     * may have several). Both arrays are wiped.
     */
    fun diff(original: ByteArray, changed: ByteArray, extents: List<Pair<Long, Long>>) {
        var blockAt = 0L
        for ((fileAt, length) in extents) {
            var i = 0L
            while (i < length) {
                val b = (blockAt + i).toInt()
                if (original[b] == changed[b]) { i++; continue }
                var j = i
                while (j < length && original[(blockAt + j).toInt()] != changed[(blockAt + j).toInt()]) j++
                val from = (blockAt + i).toInt()
                val to = (blockAt + j).toInt()
                patches += LocationPatch(fileAt + i, original.copyOfRange(from, to), changed.copyOfRange(from, to))
                i = j
            }
            blockAt += length
        }
        VaultCrypto.wipe(original)
        VaultCrypto.wipe(changed)
    }
}

internal val GPS_TEXT = "GPS".encodeToByteArray()

internal fun ByteArray.mentions(needle: ByteArray, from: Int = 0, to: Int = size): Boolean {
    outer@ for (i in from..to - needle.size) {
        for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
        return true
    }
    return false
}

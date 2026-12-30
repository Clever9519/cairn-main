package com.cairnlabs.core.media

/**
 * Clears location from a TIFF structure (P6.2, generalised in P6.2b): the
 * EXIF inside a JPEG, HEIF, PNG or WebP, or a whole TIFF or DNG file.
 *
 * Every IFD in the main chain (IFD0, IFD1, …) is read:
 * - **GPS:** each GPS block an IFD points to has every entry zeroed, with
 *   any data it points to, and its entry count set to 0, so the pointer leads
 *   to an empty, valid block. Nothing else changes (orientation and dates
 *   stay). Nothing moves.
 * - **XMP** (tag 700) that mentions `GPS` is overwritten with spaces.
 *
 * Works on [TiffBytes], so the same walk serves a block held in memory and a
 * file read through [FileView].
 */
internal object TiffGps {

    /**
     * True if anything was cleared, false if there was no location, null if
     * the structure would not parse (the caller then drops or blanks the whole
     * block, or refuses the file).
     */
    fun clear(b: TiffBytes, tiff: Long): Boolean? = try {
        walk(b, tiff)
    } catch (e: Malformed) {
        null
    } catch (e: LocationNotRemovedException) {
        null
    }

    private class Malformed : Exception()

    private fun walk(b: TiffBytes, tiff: Long): Boolean {
        if (b.size < tiff + 8) throw Malformed()
        val little = when {
            b.u8(tiff) == 0x49 && b.u8(tiff + 1) == 0x49 -> true
            b.u8(tiff) == 0x4D && b.u8(tiff + 1) == 0x4D -> false
            else -> throw Malformed()
        }
        fun u16(at: Long): Long {
            if (at < 0 || at + 2 > b.size) throw Malformed()
            val x = b.u8(at).toLong()
            val y = b.u8(at + 1).toLong()
            return if (little) x or (y shl 8) else (x shl 8) or y
        }
        fun u32(at: Long): Long = if (little) u16(at) or (u16(at + 2) shl 16) else (u16(at) shl 16) or u16(at + 2)
        fun offset(at: Long): Long {
            val o = tiff + u32(at)
            if (o >= b.size) throw Malformed()
            return o
        }

        if (u16(tiff + 2) != 42L) throw Malformed() // 43 is BigTIFF: not read, so not checked
        var changed = false
        val gpsBlocks = LinkedHashSet<Long>()
        val seen = HashSet<Long>()
        var ifd = offset(tiff + 4)
        while (true) {
            if (!seen.add(ifd) || seen.size > MAX_IFDS) throw Malformed()
            val count = u16(ifd)
            if (ifd + 2 + 12 * count + 4 > b.size) throw Malformed()
            for (i in 0 until count) {
                val entry = ifd + 2 + 12 * i
                when (u16(entry)) {
                    GPS_IFD_TAG -> gpsBlocks += offset(entry + 8)
                    XMP_TAG -> {
                        val (at, size) = data(b, entry, ::u16, ::u32, tiff)
                        if (size > 0 && b.mentions(at, size, GPS_TEXT)) {
                            b.fill(at, size, SPACE)
                            changed = true
                        }
                    }
                }
            }
            val next = u32(ifd + 2 + 12 * count)
            if (next == 0L) break
            ifd = offset(ifd + 2 + 12 * count)
        }
        for (gps in gpsBlocks) {
            val count = u16(gps)
            if (gps + 2 + 12 * count > b.size) throw Malformed()
            for (i in 0 until count) {
                val entry = gps + 2 + 12 * i
                val (at, size) = data(b, entry, ::u16, ::u32, tiff)
                if (size > 4) b.fill(at, size, 0)
                b.fill(entry, 12, 0)
            }
            if (count > 0) {
                b.fill(gps, 2, 0)
                changed = true
            }
        }
        return changed
    }

    /** Where an entry's value lies and how long it is: inline (the last 4 bytes of the entry) or out of line. */
    private fun data(b: TiffBytes, entry: Long, u16: (Long) -> Long, u32: (Long) -> Long, tiff: Long): Pair<Long, Long> {
        val type = u16(entry + 2).toInt()
        val size = (TYPE_SIZES.getOrNull(type) ?: throw Malformed()) * u32(entry + 4)
        if (size <= 4) return Pair(entry + 8, size)
        val at = tiff + u32(entry + 8)
        if (size > b.size || at + size > b.size) throw Malformed()
        return Pair(at, size)
    }

    private const val GPS_IFD_TAG = 0x8825L
    private const val XMP_TAG = 700L
    private const val MAX_IFDS = 64
    private const val SPACE: Byte = 0x20

    /** Bytes per value of each TIFF type, by type number; 0 is not a type. */
    private val TYPE_SIZES = listOf(0L, 1L, 1L, 2L, 4L, 8L, 1L, 1L, 2L, 4L, 8L, 4L, 8L)
}

/** Bytes a TIFF walk can read and overwrite. */
internal interface TiffBytes {
    val size: Long
    fun u8(at: Long): Int
    fun fill(at: Long, length: Long, value: Byte)

    fun mentions(at: Long, length: Long, needle: ByteArray): Boolean {
        outer@ for (i in at..at + length - needle.size) {
            for (j in needle.indices) if (u8(i + j) != (needle[j].toInt() and 0xFF)) continue@outer
            return true
        }
        return false
    }
}

/** A block held in memory, changed in place. */
internal class ArrayTiffBytes(private val a: ByteArray) : TiffBytes {
    override val size: Long get() = a.size.toLong()
    override fun u8(at: Long): Int = a[at.toInt()].toInt() and 0xFF
    override fun fill(at: Long, length: Long, value: Byte) = a.fill(value, at.toInt(), (at + length).toInt())
    override fun mentions(at: Long, length: Long, needle: ByteArray) = a.mentions(needle, at.toInt(), (at + length).toInt())
}

/** A whole file read through [view]; each overwrite becomes a patch. */
internal class FileTiffBytes(private val view: FileView, private val patches: PatchList) : TiffBytes {
    override val size: Long get() = view.size
    override fun u8(at: Long): Int = view.u8(at)
    override fun fill(at: Long, length: Long, value: Byte) = patches.fill(at, length, value)
}

package com.cairnlabs.core.media

/**
 * Mirrors a JPEG left to right as it is shown, by changing its EXIF
 * orientation in place (P8.10): the front camera's photo then looks as its
 * preview did. The pixels, the size of the file and every other byte stay as
 * they were: nothing is decoded or re-encoded. GrapheneOS Camera does the
 * same ("save image as previewed").
 *
 * The orientation says how the stored image is turned for display (EXIF
 * tag 0x0112). Mirroring the displayed image composes a left-right flip after
 * that turn: 1 ↔ 2, 3 ↔ 4, 6 ↔ 5, 8 ↔ 7, and 0 (undefined, shown as 1) → 2
 * ([mirrored]).
 */
object JpegMirror {

    /**
     * Flips [jpeg]'s orientation in place. False, and [jpeg] unchanged, if it
     * has no EXIF orientation to flip (one cannot be added without moving
     * bytes) or does not parse.
     */
    fun flipHorizontally(jpeg: ByteArray): Boolean {
        val at = orientationOffset(jpeg) ?: return false
        val (offset, little) = at
        val value = if (little) jpeg.u8(offset) or (jpeg.u8(offset + 1) shl 8) else (jpeg.u8(offset) shl 8) or jpeg.u8(offset + 1)
        val flipped = mirrored(value) ?: return false
        if (little) {
            jpeg[offset] = flipped.toByte()
            jpeg[offset + 1] = 0
        } else {
            jpeg[offset] = 0
            jpeg[offset + 1] = flipped.toByte()
        }
        return true
    }

    /**
     * The orientation that shows [orientation]'s image mirrored left to right;
     * null for a value outside 0..8. 0 ("undefined") is shown as stored, like 1:
     * the OnePlus's front camera turns the pixels itself and writes 0.
     */
    fun mirrored(orientation: Int): Int? = when (orientation) {
        0, 1 -> 2
        2 -> 1
        3 -> 4
        4 -> 3
        5 -> 6
        6 -> 5
        7 -> 8
        8 -> 7
        else -> null
    }

    /** The orientation entry's value: its offset in [jpeg] and whether the TIFF is little-endian. */
    internal fun orientationOffset(jpeg: ByteArray): Pair<Int, Boolean>? {
        if (jpeg.size < 4 || jpeg.u8(0) != 0xFF || jpeg.u8(1) != 0xD8) return null
        var p = 2
        while (p + 4 <= jpeg.size) {
            if (jpeg.u8(p) != 0xFF) return null
            val marker = jpeg.u8(p + 1)
            if (marker == 0xFF) {
                p++
                continue
            }
            // Start of scan or end of image: no EXIF before the picture data.
            if (marker == 0xDA || marker == 0xD9) return null
            if (marker in 0xD0..0xD7 || marker == 0x01) {
                p += 2
                continue
            }
            val length = (jpeg.u8(p + 2) shl 8) or jpeg.u8(p + 3)
            if (length < 2 || p + 2 + length > jpeg.size) return null
            val payload = p + 4
            val end = p + 2 + length
            if (marker == 0xE1 && end - payload >= 14 && isExif(jpeg, payload)) {
                inIfd0(jpeg, payload + 6, end)?.let { return it }
            }
            p = end
        }
        return null
    }

    private fun isExif(b: ByteArray, at: Int): Boolean =
        b[at] == 'E'.code.toByte() && b[at + 1] == 'x'.code.toByte() && b[at + 2] == 'i'.code.toByte() &&
            b[at + 3] == 'f'.code.toByte() && b[at + 4] == 0.toByte() && b[at + 5] == 0.toByte()

    private fun inIfd0(b: ByteArray, tiff: Int, end: Int): Pair<Int, Boolean>? {
        if (tiff + 8 > end) return null
        val little = when {
            b.u8(tiff) == 0x49 && b.u8(tiff + 1) == 0x49 -> true
            b.u8(tiff) == 0x4D && b.u8(tiff + 1) == 0x4D -> false
            else -> return null
        }
        fun u16(at: Int) = if (little) b.u8(at) or (b.u8(at + 1) shl 8) else (b.u8(at) shl 8) or b.u8(at + 1)
        fun u32(at: Int): Long = if (little) {
            (b.u8(at).toLong()) or (b.u8(at + 1).toLong() shl 8) or (b.u8(at + 2).toLong() shl 16) or (b.u8(at + 3).toLong() shl 24)
        } else {
            (b.u8(at).toLong() shl 24) or (b.u8(at + 1).toLong() shl 16) or (b.u8(at + 2).toLong() shl 8) or b.u8(at + 3).toLong()
        }
        if (u16(tiff + 2) != 42) return null
        val ifd = tiff + u32(tiff + 4)
        if (ifd < tiff + 8 || ifd + 2 > end) return null
        val count = u16(ifd.toInt())
        for (i in 0 until count) {
            val entry = ifd.toInt() + 2 + 12 * i
            if (entry + 12 > end) return null
            // Tag 0x0112, type SHORT, count 1: the value sits in the entry itself.
            if (u16(entry) == 0x0112 && u16(entry + 2) == 3 && u32(entry + 4) == 1L) return (entry + 8) to little
        }
        return null
    }

    private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF
}

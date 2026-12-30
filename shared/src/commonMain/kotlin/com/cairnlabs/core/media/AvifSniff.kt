package com.cairnlabs.core.media

/**
 * §26.10.1: tells an AVIF (an ISO BMFF file whose `ftyp` names the `avif` or `avis` brand) from anything else, and
 * reads its size from the first `ispe` box, without a decoder. Reads bytes through [at] (0 to 255), so it works on an
 * array or a direct buffer alike, and copies nothing.
 */
object AvifSniff {
    /** How far into a file the `ispe` box is looked for: it sits in `meta`, at the start. */
    const val LOOK_BYTES = 64 * 1024

    fun isAvif(bytes: ByteArray): Boolean = isAvif(bytes.size) { bytes[it].toInt() and 0xFF }

    /** [size] bytes, the [at]th of which is `at(i)`. */
    fun isAvif(size: Int, at: (Int) -> Int): Boolean {
        if (size < 16 || !word(at, 4, "ftyp")) return false
        val box = u32(at, 0)
        if (box < 16 || box > size) return false
        if (brand(at, 8)) return true // major brand
        var i = 16 // after major brand and minor version, the compatible brands
        while (i + 4 <= box) {
            if (brand(at, i)) return true
            i += 4
        }
        return false
    }

    fun size(bytes: ByteArray): Pair<Int, Int>? = size(bytes.size) { bytes[it].toInt() and 0xFF }

    /**
     * Width and height from the largest `ispe` box in the file's first [LOOK_BYTES] (a file this app makes has one), or
     * null when there is none or one is out of range. The largest, not the first: a thumbnail or a tile has one too, and
     * a size limit must hold for the whole image.
     */
    fun size(size: Int, at: (Int) -> Int): Pair<Int, Int>? {
        val end = minOf(size, LOOK_BYTES) - 16 // the type, flags, width and height
        var best: Pair<Int, Int>? = null
        var i = 4
        while (i <= end) {
            if (word(at, i, "ispe")) {
                val w = u32(at, i + 8)
                val h = u32(at, i + 12)
                if (w !in 1..MAX_SIDE || h !in 1..MAX_SIDE) return null
                if (best == null || w * h > best.first.toLong() * best.second) best = w.toInt() to h.toInt()
            }
            i++
        }
        return best
    }

    private const val MAX_SIDE = 65_535L

    private fun brand(at: (Int) -> Int, i: Int) = word(at, i, "avif") || word(at, i, "avis")

    private fun word(at: (Int) -> Int, i: Int, w: String): Boolean = (0 until 4).all { at(i + it) == w[it].code }

    private fun u32(at: (Int) -> Int, i: Int): Long =
        (at(i).toLong() shl 24) or (at(i + 1).toLong() shl 16) or (at(i + 2).toLong() shl 8) or at(i + 3).toLong()
}

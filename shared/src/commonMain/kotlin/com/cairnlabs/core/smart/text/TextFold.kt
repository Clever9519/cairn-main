package com.cairnlabs.core.smart.text

/**
 * Search over words read from pictures with no `String` made of them (§27.3, the private gallery plan's "Searching").
 * UTF-8 bytes are read one character at a time, lower-cased with [Char.lowercaseChar], and written back as UTF-8; a comma
 * between two digits is dropped, so "2316" finds "2,316" (as Marble Scan's search). A search word is folded the same way,
 * so both sides agree even where this differs from `String.lowercase()`.
 */
object TextFold {
    /** [utf8] folded, into a new array the caller wipes. Bytes that are not well-formed UTF-8 are kept as they are. */
    fun fold(utf8: ByteArray): ByteArray {
        val out = ByteArray(utf8.size + 8)
        var o = 0
        var buf = out
        var i = 0
        var prevDigit = false
        while (i < utf8.size) {
            val b0 = utf8[i].toInt() and 0xFF
            val len = when {
                b0 < 0x80 -> 1
                b0 in 0xC2..0xDF -> 2
                b0 in 0xE0..0xEF -> 3
                else -> 0 // four-byte or broken: copied as it is, one byte at a time
            }
            if (len == 0 || i + len > utf8.size || (1 until len).any { (utf8[i + it].toInt() and 0xC0) != 0x80 }) {
                buf = room(buf, o, 1)
                buf[o++] = utf8[i++]
                prevDigit = false
                continue
            }
            val cp = when (len) {
                1 -> b0
                2 -> ((b0 and 0x1F) shl 6) or (utf8[i + 1].toInt() and 0x3F)
                else -> ((b0 and 0x0F) shl 12) or ((utf8[i + 1].toInt() and 0x3F) shl 6) or (utf8[i + 2].toInt() and 0x3F)
            }
            val digit = cp in '0'.code..'9'.code
            if (cp == ','.code && prevDigit && i + 1 < utf8.size && (utf8[i + 1].toInt() and 0xFF) in '0'.code..'9'.code) {
                i += 1
                continue
            }
            val lower = if (cp in 0xD800..0xDFFF) cp else cp.toChar().lowercaseChar().code
            buf = room(buf, o, 3)
            o = put(buf, o, lower)
            prevDigit = digit
            i += len
        }
        val result = buf.copyOf(o)
        buf.fill(0)
        if (buf !== out) out.fill(0)
        return result
    }

    /** True when [needle] (folded) is inside [haystack] (folded). Empty needle: true. */
    fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        val last = haystack.size - needle.size
        var i = 0
        while (i <= last) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return true
            i++
        }
        return false
    }

    private fun room(buf: ByteArray, at: Int, need: Int): ByteArray {
        if (at + need <= buf.size) return buf
        val bigger = buf.copyOf(maxOf(buf.size * 2, at + need))
        buf.fill(0)
        return bigger
    }

    private fun put(buf: ByteArray, at: Int, cp: Int): Int = when {
        cp < 0x80 -> { buf[at] = cp.toByte(); at + 1 }
        cp < 0x800 -> {
            buf[at] = (0xC0 or (cp shr 6)).toByte()
            buf[at + 1] = (0x80 or (cp and 0x3F)).toByte()
            at + 2
        }
        else -> {
            buf[at] = (0xE0 or (cp shr 12)).toByte()
            buf[at + 1] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
            buf[at + 2] = (0x80 or (cp and 0x3F)).toByte()
            at + 3
        }
    }
}

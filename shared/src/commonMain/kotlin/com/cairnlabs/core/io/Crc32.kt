package com.cairnlabs.core.io

/**
 * CRC32, IEEE 802.3 polynomial (reflected 0xEDB88320), exactly what
 * `java.util.zip.CRC32` computes. docs/VAULT_FORMAT.md §0.
 *
 * **Not a security control.** The format uses it only to tell a corrupted
 * header from a wrong pattern before any key exists (§2.1, §10). Written here
 * rather than taken from `java.util.zip` so that common code, and a future iOS
 * build, have the same implementation; `Crc32Test` checks it against the JDK.
 */
object Crc32 {

    private val table = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
        c
    }

    /** CRC32 of `bytes[offset until offset + length]`, as an unsigned value in a Long. */
    fun of(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Long {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "range out of bounds" }
        var crc = -1
        for (i in offset until offset + length) {
            crc = table[(crc xor bytes[i].toInt()) and 0xFF] xor (crc ushr 8)
        }
        return (crc.inv()).toLong() and 0xFFFF_FFFFL
    }
}

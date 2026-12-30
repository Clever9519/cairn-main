package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSource

/**
 * Removes location from a JPEG in memory as it is imported (P6.2 decision 1,
 * spec §4), so no plaintext ever touches the disk: Android's `ExifInterface`
 * can only rewrite a file.
 *
 * Only the header is read and rewritten: the segments before the image data
 * (the start-of-scan marker), at most [MAX_HEADER] bytes. The rest streams
 * through untouched.
 *
 * - **EXIF:** every entry of the GPS block is zeroed, with any data it points
 *   to, and the block's entry count set to 0, so IFD0's pointer to it leads to
 *   an empty, valid block. Nothing else in the EXIF changes (orientation and
 *   dates stay).
 * - **XMP:** a segment that mentions `GPS` anywhere is dropped whole.
 * - **EXIF it cannot parse** is dropped whole: that fails towards privacy.
 *
 * A header that cannot be walked to the image data (not a JPEG, cut short,
 * a bad marker, or larger than [MAX_HEADER]) throws
 * [LocationNotRemovedException] and the item is refused (P6.2b decision 3).
 * Android does not strip location from files the photo picker hands over
 * (seen on API 36), so this is the only line.
 */
object JpegLocation {

    /** EXIF and XMP segments are 64 KiB at most each; a megabyte holds any real header. */
    const val MAX_HEADER = 1 shl 20

    class Result(
        /** The JPEG with location removed: the rewritten header, then the rest of the input. */
        val source: ByteSource,
        /** True if anything was removed; the manifest records it as `modified_on_import`. */
        val changed: Boolean,
    )

    fun strip(input: ByteSource): Result {
        val reader = HeadReader(input)
        if (!reader.ensure(2) || reader.u8(0) != 0xFF || reader.u8(1) != 0xD8) refuse(reader)

        val kept = ArrayList<ByteArray>()
        var changed = false
        var pos = 2
        while (true) {
            if (pos > MAX_HEADER || !reader.ensure(pos + 2)) refuse(reader, kept)
            if (reader.u8(pos) != 0xFF) refuse(reader, kept)
            val marker = reader.u8(pos + 1)
            when {
                marker == 0xFF -> { pos++; continue } // fill byte
                marker == 0xDA || marker == 0xD9 -> break // start of scan, or a stream with no image
                marker in 0xD0..0xD7 || marker == 0x01 -> {
                    kept += reader.copy(pos, 2)
                    pos += 2
                    continue
                }
            }
            if (!reader.ensure(pos + 4)) refuse(reader, kept)
            val length = (reader.u8(pos + 2) shl 8) or reader.u8(pos + 3)
            if (length < 2 || pos + 2 + length > MAX_HEADER || !reader.ensure(pos + 2 + length)) refuse(reader, kept)
            val segment = reader.copy(pos, 2 + length)
            pos += 2 + length
            if (marker == 0xE1) {
                when (app1(segment)) {
                    App1.KEEP -> kept += segment
                    App1.CLEARED -> { kept += segment; changed = true }
                    App1.DROP -> { VaultCrypto.wipe(segment); changed = true }
                }
            } else {
                kept += segment
            }
        }

        if (!changed) {
            for (s in kept) VaultCrypto.wipe(s)
            return Result(reader.rest(0), false)
        }
        val header = ByteArray(2 + kept.sumOf { it.size })
        header[0] = 0xFF.toByte()
        header[1] = 0xD8.toByte()
        var at = 2
        for (s in kept) {
            s.copyInto(header, at)
            at += s.size
            VaultCrypto.wipe(s)
        }
        return Result(Concat(header, reader.rest(pos)), true)
    }

    private fun refuse(reader: HeadReader, kept: List<ByteArray> = emptyList()): Nothing {
        reader.wipe()
        for (k in kept) VaultCrypto.wipe(k)
        throw LocationNotRemovedException("the JPEG header could not be walked")
    }

    private enum class App1 { KEEP, CLEARED, DROP }

    private val EXIF = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) // "Exif\0\0"
    private val XMP = "http://ns.adobe.com/xap/1.0/".encodeToByteArray()
    private val XMP_EXTENSION = "http://ns.adobe.com/xmp/extension/".encodeToByteArray()

    /** [segment] is the whole APP1 segment, marker and length included. */
    private fun app1(segment: ByteArray): App1 {
        val payload = 4
        return when {
            startsWith(segment, payload, EXIF) -> when (clearGps(segment, payload + EXIF.size)) {
                true -> App1.CLEARED
                false -> App1.KEEP
                null -> App1.DROP
            }
            (startsWith(segment, payload, XMP) || startsWith(segment, payload, XMP_EXTENSION)) && segment.mentions(GPS_TEXT) -> App1.DROP
            else -> App1.KEEP
        }
    }

    /** True if a GPS block was cleared, false if there was none, null if the EXIF would not parse. */
    private fun clearGps(seg: ByteArray, tiff: Int): Boolean? = TiffGps.clear(ArrayTiffBytes(seg), tiff.toLong())

    private fun startsWith(a: ByteArray, at: Int, prefix: ByteArray): Boolean =
        a.size >= at + prefix.size && prefix.indices.all { a[at + it] == prefix[it] }

    /** Buffers the start of [input] so the header can be read, then hands back the rest from any point. */
    private class HeadReader(private val input: ByteSource) {
        private var buffer = ByteArray(16 * 1024)
        private var size = 0
        private var ended = false

        fun ensure(n: Int): Boolean {
            while (size < n && !ended) {
                if (size == buffer.size) {
                    val bigger = buffer.copyOf(buffer.size * 2)
                    VaultCrypto.wipe(buffer)
                    buffer = bigger
                }
                val chunk = ByteArray(minOf(64 * 1024, buffer.size - size))
                val r = input.read(chunk)
                if (r < 0) ended = true else chunk.copyInto(buffer, size, 0, r)
                if (r > 0) size += r
                VaultCrypto.wipe(chunk)
            }
            return size >= n
        }

        fun u8(at: Int): Int = buffer[at].toInt() and 0xFF

        fun wipe() = VaultCrypto.wipe(buffer)

        fun copy(at: Int, length: Int): ByteArray = buffer.copyOfRange(at, at + length)

        /** Everything from [from] on: what is buffered, then the rest of the input. The buffer is wiped once served. */
        fun rest(from: Int): ByteSource {
            val buffered = buffer.copyOfRange(from.coerceAtMost(size), size)
            VaultCrypto.wipe(buffer)
            return Concat(buffered, input)
        }
    }

    /** [first], wiped once served, then [then]. */
    private class Concat(private val first: ByteArray, private val then: ByteSource? = null) : ByteSource {
        private var pos = 0
        private var wiped = false

        override fun read(into: ByteArray): Int {
            if (pos < first.size) {
                val n = minOf(into.size, first.size - pos)
                first.copyInto(into, 0, pos, pos + n)
                pos += n
                return n
            }
            if (!wiped) {
                VaultCrypto.wipe(first)
                wiped = true
            }
            return then?.read(into) ?: -1
        }
    }
}

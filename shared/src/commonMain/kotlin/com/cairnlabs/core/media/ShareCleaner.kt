package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/**
 * An item that could not be cleaned for sharing (P9.1). The message is a
 * fixed reason written for the screen, never anything read from the file.
 */
class NotCleanedException(reason: String) : Exception(reason)

/**
 * Makes the copy of an item that leaves the phone (P9.1, docs/DECISIONS.md):
 * the picture or video as it is, without location, camera details or dates.
 * Reads the plaintext with random access (on the phone, a [DecryptingReader])
 * and writes the clean copy to [ByteSink] as it goes, so a large video is
 * never whole in memory. The original in the vault is not touched.
 */
object ShareCleaner {

    enum class Method { JPEG, PNG, WEBP, VIDEO, ADTS, REENCODE, REFUSED }

    fun methodFor(mimeType: String): Method = when (mimeType.lowercase()) {
        "image/jpeg", "image/jpg", "image/pjpeg" -> Method.JPEG
        "image/png" -> Method.PNG
        "image/webp" -> Method.WEBP
        "video/mp4", "video/quicktime", "video/3gpp" -> Method.VIDEO
        "audio/aac", "audio/aacp" -> Method.ADTS
        "image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence", "image/avif" -> Method.REENCODE
        else -> Method.REFUSED
    }

    /** The shared copy's type and file extension: a HEIC is shared as a JPEG. */
    fun sharedType(mimeType: String): Pair<String, String> = when (methodFor(mimeType)) {
        Method.JPEG, Method.REENCODE -> "image/jpeg" to "jpg"
        Method.PNG -> "image/png" to "png"
        Method.WEBP -> "image/webp" to "webp"
        Method.VIDEO -> when (mimeType.lowercase()) {
            "video/quicktime" -> "video/quicktime" to "mov"
            "video/3gpp" -> "video/3gpp" to "3gp"
            else -> "video/mp4" to "mp4"
        }
        Method.ADTS -> "audio/aac" to "aac"
        Method.REFUSED -> mimeType to "bin"
    }

    const val REFUSED_TYPE = "this kind of file cannot be cleaned yet"

    /**
     * Writes the clean copy of [source] to [sink]. [progress] gets the bytes
     * of [source] dealt with so far. Throws [NotCleanedException] (or
     * [LocationNotRemovedException], from the import's location scan) when
     * the file cannot be checked; whatever was written must then be deleted.
     */
    fun clean(mimeType: String, source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit = {}) {
        when (methodFor(mimeType)) {
            Method.JPEG -> JpegClean.clean(source, sink, progress)
            Method.PNG -> PngClean.clean(source, sink, progress)
            Method.WEBP -> WebpClean.clean(source, sink, progress)
            Method.VIDEO -> VideoClean.clean(source, sink, progress)
            Method.ADTS -> AdtsClean.clean(source, sink, progress)
            Method.REENCODE -> throw IllegalArgumentException("a HEIC is re-encoded by the platform")
            Method.REFUSED -> throw NotCleanedException(REFUSED_TYPE)
        }
    }
}

/**
 * A sound recording (P18.1): ADTS frames back to back, which carry no
 * metadata at all. The copy is the recording as it is, but only once every
 * byte has been seen to be part of an ADTS frame: anything else (an ID3 tag,
 * trailing bytes) and nothing is shared.
 */
internal object AdtsClean {
    const val NOT_ADTS = "this recording could not be checked"

    fun clean(source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit) {
        val header = ByteArray(com.cairnlabs.core.audio.Adts.HEADER_BYTES)
        var at = 0L
        while (at < source.size) {
            if (source.size - at < header.size) throw NotCleanedException(NOT_ADTS)
            source.readFully(at, header, 0, header.size)
            val length = com.cairnlabs.core.audio.Adts.frameLength(header)
            if (length < header.size || at + length > source.size) throw NotCleanedException(NOT_ADTS)
            at += length
        }
        if (source.size == 0L) throw NotCleanedException(NOT_ADTS)
        copyRange(source, 0, source.size, sink, progress)
    }
}

/** Sequential byte reads at any position, through a 64 KiB window. [close] wipes it. */
internal class Bytes(val source: RandomAccessSource) : AutoCloseable {
    val size: Long = source.size
    private val window = ByteArray(WINDOW)
    private var windowAt = -1L
    private var windowLength = 0

    fun u8(at: Long): Int {
        if (at < 0 || at >= size) throw NotCleanedException("the file is cut short")
        if (windowAt < 0 || at < windowAt || at >= windowAt + windowLength) {
            windowLength = minOf(WINDOW.toLong(), size - at).toInt()
            source.readFully(at, window, 0, windowLength)
            windowAt = at
        }
        return window[(at - windowAt).toInt()].toInt() and 0xFF
    }

    fun u16(at: Long): Int = (u8(at) shl 8) or u8(at + 1)
    fun u32(at: Long): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
    fun u32le(at: Long): Long = u8(at).toLong() or (u8(at + 1).toLong() shl 8) or (u8(at + 2).toLong() shl 16) or (u8(at + 3).toLong() shl 24)
    fun ascii(at: Long, text: String): Boolean = at >= 0 && at + text.length <= size && text.indices.all { u8(at + it) == text[it].code }
    fun fourCc(at: Long): String = (0 until 4).map { u8(at + it).toChar() }.joinToString("")

    /** A copy of [length] bytes at [at]; for small structures only. The caller wipes it. */
    fun copy(at: Long, length: Int): ByteArray {
        if (at < 0 || length < 0 || at + length > size) throw NotCleanedException("the file is cut short")
        return ByteArray(length).also { source.readFully(at, it, 0, length) }
    }

    override fun close() = VaultCrypto.wipe(window)

    companion object {
        const val WINDOW = 64 * 1024
    }
}

/** Copies [from, to) of [source] to [sink] in 64 KiB pieces, wiping the buffer after. */
internal fun copyRange(source: RandomAccessSource, from: Long, to: Long, sink: ByteSink, progress: (Long) -> Unit = {}) {
    if (to <= from) return
    val buffer = ByteArray(Bytes.WINDOW)
    try {
        var at = from
        while (at < to) {
            val n = minOf(buffer.size.toLong(), to - at).toInt()
            source.readFully(at, buffer, 0, n)
            sink.write(buffer, 0, n)
            at += n
            progress(at)
        }
    } finally {
        VaultCrypto.wipe(buffer)
    }
}

/**
 * JPEG (P9.1): keeps the image data and what is needed to show it right (the
 * tables, a JFIF header without a thumbnail, the ICC profile, Adobe's APP14)
 * and the orientation as the only EXIF tag. Everything else before, between
 * and after the scans goes, and the copy ends at the main image's EOI.
 */
internal object JpegClean {

    private val EXIF = "Exif\u0000\u0000"
    private val ICC = "ICC_PROFILE\u0000"
    private val JFIF = "JFIF\u0000"
    private val ADOBE = "Adobe"

    fun clean(source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit) = Bytes(source).use { b ->
        if (b.size < 4 || b.u8(0) != 0xFF || b.u8(1) != 0xD8) throw NotCleanedException("it is not a JPEG")
        val jfif = ArrayList<LongRange>()
        val kept = ArrayList<LongRange>()
        var orientation = 1
        var pos = 2L
        // The header: every segment before the first start of scan.
        while (true) {
            val (marker, at) = nextMarker(b, pos)
            when {
                marker == 0xD9 -> throw NotCleanedException("the JPEG has no image")
                marker == 0xDA -> { pos = at; break }
                marker in 0xD0..0xD7 || marker == 0x01 -> { pos = at + 2; continue }
            }
            val end = at + 2 + b.u16(at + 2)
            if (b.u16(at + 2) < 2 || end > b.size) throw NotCleanedException("a JPEG segment does not fit")
            val payload = at + 4
            when (marker) {
                0xE0 -> if (b.ascii(payload, JFIF) && end - payload >= 14 && b.u8(payload + 12) == 0 && b.u8(payload + 13) == 0) jfif += at until end
                0xE1 -> if (b.ascii(payload, EXIF)) orientation = readOrientation(b, payload + 6, end) ?: orientation
                0xE2 -> if (b.ascii(payload, ICC)) kept += at until end
                0xEE -> if (b.ascii(payload, ADOBE)) kept += at until end
                in 0xE3..0xEF, 0xFE -> {} // other APPn and comments: dropped
                else -> kept += at until end // tables, frame header, restart interval
            }
            pos = end
        }

        var written = 0L
        val counting = ByteSink { bytes, offset, length ->
            sink.write(bytes, offset, length)
            written += length
        }
        counting.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), 0, 2)
        for (r in jfif) copyRange(source, r.first, r.last + 1, counting)
        if (orientation in 2..8) {
            val app1 = orientationOnlyExif(orientation)
            counting.write(app1, 0, app1.size)
        }
        for (r in kept) copyRange(source, r.first, r.last + 1, counting)

        // The scans, up to and including the main image's end marker.
        while (true) {
            val (marker, at) = nextMarker(b, pos)
            if (marker == 0xD9) {
                counting.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()), 0, 2)
                progress(b.size)
                return@use
            }
            if (marker in 0xD0..0xD7 || marker == 0x01) throw NotCleanedException("the JPEG has a marker out of place")
            val length = b.u16(at + 2)
            val end = at + 2 + length
            if (length < 2 || end > b.size) throw NotCleanedException("a JPEG segment does not fit")
            val drop = marker in 0xE0..0xEF || marker == 0xFE
            if (!drop) copyRange(source, at, end, counting)
            pos = end
            if (marker == 0xDA) {
                val dataEnd = entropyEnd(b, end)
                copyRange(source, end, dataEnd, counting) { progress(it) }
                pos = dataEnd
            }
        }
    }

    /** The next marker at or after [at] (fill bytes skipped), as (marker, its position). */
    private fun nextMarker(b: Bytes, at: Long): Pair<Int, Long> {
        if (b.u8(at) != 0xFF) throw NotCleanedException("the JPEG structure would not parse")
        var p = at
        while (b.u8(p + 1) == 0xFF) p++
        return b.u8(p + 1) to p
    }

    /** Where the entropy-coded data starting at [from] ends: at the first real marker (not a stuffed 0xFF00 or a restart). */
    private fun entropyEnd(b: Bytes, from: Long): Long {
        var p = from
        while (true) {
            if (p + 1 >= b.size) throw NotCleanedException("the JPEG is cut short")
            if (b.u8(p) == 0xFF) {
                val next = b.u8(p + 1)
                if (next != 0x00 && next !in 0xD0..0xD7 && next != 0xFF) return p
                if (next == 0xFF) { p++; continue }
                p += 2
            } else {
                p++
            }
        }
    }

    /** IFD0's orientation (tag 0x0112) from the TIFF structure at [tiff], or null if it is not there or will not parse. */
    internal fun readOrientation(b: Bytes, tiff: Long, end: Long): Int? = runCatching {
        val little = when {
            b.ascii(tiff, "II") -> true
            b.ascii(tiff, "MM") -> false
            else -> return null
        }
        fun u16(at: Long) = if (little) b.u8(at) or (b.u8(at + 1) shl 8) else b.u16(at)
        fun u32(at: Long) = if (little) b.u32le(at) else b.u32(at)
        if (u16(tiff + 2) != 42) return null
        val ifd = tiff + u32(tiff + 4)
        if (ifd + 2 > end) return null
        val count = u16(ifd)
        for (i in 0 until count) {
            val entry = ifd + 2 + 12L * i
            if (entry + 12 > end) return null
            if (u16(entry) == 0x0112 && u16(entry + 2) == 3) return u16(entry + 8).takeIf { it in 1..8 }
        }
        null
    }.getOrNull()

    /** An APP1 holding one EXIF entry, the orientation: "Exif\0\0", a big-endian TIFF header, IFD0 with one entry. */
    internal fun orientationOnlyExif(orientation: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xE1.toByte(), 0x00, 0x22,
        0x45, 0x78, 0x69, 0x66, 0x00, 0x00, // Exif\0\0
        0x4D, 0x4D, 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08, // MM, 42, IFD0 at 8
        0x00, 0x01, // one entry
        0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, orientation.toByte(), 0x00, 0x00, // orientation, SHORT, 1
        0x00, 0x00, 0x00, 0x00, // no next IFD
    )
}

/** PNG (P9.1): only the chunks needed to draw the image; nothing after `IEND`. */
internal object PngClean {

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    val KEPT = setOf(
        "IHDR", "PLTE", "IDAT", "IEND",
        "tRNS", "cHRM", "gAMA", "iCCP", "sBIT", "sRGB", "cICP", "mDCV", "cLLI", "mDCv", "cLLi",
        "bKGD", "hIST", "pHYs", "sPLT",
        "acTL", "fcTL", "fdAT",
    )

    fun clean(source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit) = Bytes(source).use { b ->
        if (b.size < 8 || SIGNATURE.indices.any { b.u8(it.toLong()) != (SIGNATURE[it].toInt() and 0xFF) }) {
            throw NotCleanedException("it is not a PNG")
        }
        sink.write(SIGNATURE, 0, SIGNATURE.size)
        var at = 8L
        while (true) {
            if (at + 12 > b.size) throw NotCleanedException("the PNG ends before its last chunk")
            val length = b.u32(at)
            val end = at + 12 + length
            if (length > Int.MAX_VALUE || end > b.size) throw NotCleanedException("a PNG chunk does not fit")
            val type = b.fourCc(at + 4)
            val critical = type[0].isUpperCase()
            when {
                type in KEPT -> copyRange(source, at, end, sink) { progress(it) }
                critical -> throw NotCleanedException("the PNG has a part this app does not know")
            }
            if (type == "IEND") {
                progress(b.size)
                return@use
            }
            at = end
        }
    }
}

/** WebP (P9.1): only the image chunks and the ICC profile; `VP8X`'s EXIF and XMP flags cleared, the RIFF size rewritten. */
internal object WebpClean {

    val KEPT = setOf("VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP")

    fun clean(source: RandomAccessSource, sink: ByteSink, progress: (Long) -> Unit) = Bytes(source).use { b ->
        if (!b.ascii(0, "RIFF") || !b.ascii(8, "WEBP")) throw NotCleanedException("it is not a WebP")
        val end = 8 + b.u32le(4)
        if (end > b.size || end < 12) throw NotCleanedException("the WebP is cut short")
        val kept = ArrayList<Pair<Long, Long>>() // chunk start, chunk end with padding
        var at = 12L
        while (at + 8 <= end) {
            val size = b.u32le(at + 4)
            val chunkEnd = at + 8 + size + (size and 1)
            if (at + 8 + size > end) throw NotCleanedException("a WebP chunk does not fit")
            if (b.fourCc(at) in KEPT) kept += at to minOf(chunkEnd, end)
            at = chunkEnd
        }
        if (kept.isEmpty()) throw NotCleanedException("the WebP has no image")
        val riffSize = 4 + kept.sumOf { it.second - it.first }
        if (riffSize > 0xFFFF_FFFFL) throw NotCleanedException("the WebP is too large")
        val header = byteArrayOf(
            0x52, 0x49, 0x46, 0x46,
            riffSize.toByte(), (riffSize shr 8).toByte(), (riffSize shr 16).toByte(), (riffSize shr 24).toByte(),
            0x57, 0x45, 0x42, 0x50,
        )
        sink.write(header, 0, header.size)
        for ((from, to) in kept) {
            if (b.ascii(from, "VP8X") && to - from >= 9) {
                val head = b.copy(from, 9)
                head[8] = (head[8].toInt() and 0x08.inv() and 0x04.inv()).toByte() // EXIF, XMP flags off
                sink.write(head, 0, head.size)
                copyRange(source, from + 9, to, sink) { progress(it) }
            } else {
                copyRange(source, from, to, sink) { progress(it) }
            }
        }
        progress(b.size)
    }
}

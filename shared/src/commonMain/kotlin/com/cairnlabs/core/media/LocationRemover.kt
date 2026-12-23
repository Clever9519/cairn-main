package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.RandomAccessSource

/**
 * The first of the two reads of a picked file (P6.2b decision 2): finds where
 * its location is, so the second read can overwrite it in place while the
 * file streams into the vault ([PatchedSource]).
 *
 * JPEG is not here: [JpegLocation] rewrites its header while streaming. GIF
 * has no location field. Throws [LocationNotRemovedException] when a file
 * cannot be checked; the item is then refused (decision 3).
 */
object LocationRemover {

    private val inPlace = setOf(
        "image/heic", "image/heic-sequence", "image/heif", "image/avif",
        "video/mp4", "video/quicktime", "video/3gpp",
        "image/png", "image/webp", "image/tiff",
    )

    /** True for the types [plan] reads; anything else streams through as it is. */
    fun scans(mimeType: String): Boolean = mimeType in inPlace

    /**
     * True for the photo and video types whose location the import can remove (P21.20): JPEG ([JpegLocation]), the
     * types [scans], and GIF, which has no location field. False for MKV and WebM, whose tags are not read: with
     * "Remove location when adding" on they are refused, never let in with their location.
     */
    fun checks(mimeType: String): Boolean = mimeType == "image/jpeg" || mimeType == "image/gif" || scans(mimeType)

    fun plan(mimeType: String, file: RandomAccessSource): LocationPlan = FileView(file).use { view ->
        val patches = when (mimeType) {
            "image/png" -> PngLocation.scan(view)
            "image/webp" -> WebpLocation.scan(view)
            "image/tiff" -> {
                val out = PatchList(view)
                TiffGps.clear(FileTiffBytes(view, out), 0) ?: run {
                    out.patches.forEach(LocationPatch::wipe)
                    throw LocationNotRemovedException("the TIFF structure would not parse")
                }
                out.patches
            }
            in inPlace -> IsoBmffLocation.scan(view)
            else -> emptyList()
        }
        LocationPlan(view.size, patches)
    }
}

/**
 * PNG (P6.2b): the GPS block inside an `eXIf` chunk is cleared in place and
 * the chunk's checksum recomputed. XMP in an `iTXt`/`tEXt`/`zTXt` chunk that
 * mentions GPS, or is compressed so it cannot be read, and ImageMagick's
 * hex-encoded "Raw profile type" chunks, are blanked: renamed to a private
 * chunk type every decoder skips (`blNk`) and zeroed. An `eXIf` that will not
 * parse is blanked the same way. Bytes after `IEND` are not read.
 */
internal object PngLocation {

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val BLANK_TYPE = "blNk".encodeToByteArray() // ancillary, private, safe to copy
    private const val XMP_KEYWORD = "XML:com.adobe.xmp"

    fun scan(view: FileView): List<LocationPatch> {
        if (view.size < 8 || (0 until 8).any { view.u8(it.toLong()) != (SIGNATURE[it].toInt() and 0xFF) }) {
            throw LocationNotRemovedException("not a PNG")
        }
        val out = PatchList(view)
        var at = 8L
        while (true) {
            if (at + 12 > view.size) throw LocationNotRemovedException("the PNG ends before IEND")
            val length = view.u32(at)
            if (length > Int.MAX_VALUE || at + 12 + length > view.size) throw LocationNotRemovedException("a PNG chunk does not fit")
            val type = (0 until 4).map { view.u8(at + 4 + it).toChar() }.joinToString("")
            val data = at + 8
            when (type) {
                "IEND" -> return out.patches
                "eXIf" -> exif(view, out, at, length)
                "iTXt", "tEXt", "zTXt" -> text(view, out, at, type, length)
            }
            at = data + length + 4
        }
    }

    private fun exif(view: FileView, out: PatchList, chunk: Long, length: Long) {
        val original = view.bytes(chunk + 4, 4 + length) // type and data: what the checksum covers
        val changed = original.copyOf()
        val tiff = if (original.size >= 10 && original.decodeToString(4, 8) == "Exif" && original[8] == 0.toByte()) 10L else 4L
        when (TiffGps.clear(ArrayTiffBytes(changed), tiff)) {
            false -> { VaultCrypto.wipe(original); VaultCrypto.wipe(changed); return }
            true -> {}
            null -> { BLANK_TYPE.copyInto(changed, 0); changed.fill(0, 4) }
        }
        rewrite(view, out, chunk, original, changed)
    }

    private fun text(view: FileView, out: PatchList, chunk: Long, type: String, length: Long) {
        val original = view.bytes(chunk + 4, 4 + length)
        var keywordEnd = 4
        while (keywordEnd < original.size && original[keywordEnd] != 0.toByte()) keywordEnd++
        val keyword = original.decodeToString(4, minOf(keywordEnd, 4 + 80))
        val blank = when {
            keyword.startsWith("Raw profile type") -> true
            keyword != XMP_KEYWORD -> false
            type == "zTXt" -> true
            type == "iTXt" -> original.getOrNull(keywordEnd + 1)?.toInt() != 0 || original.mentions(GPS_TEXT, keywordEnd)
            else -> original.mentions(GPS_TEXT, keywordEnd)
        }
        if (!blank) {
            VaultCrypto.wipe(original)
            return
        }
        val changed = original.copyOf()
        BLANK_TYPE.copyInto(changed, 0)
        changed.fill(0, 4)
        rewrite(view, out, chunk, original, changed)
    }

    /** Patches the chunk's type and data from [original] to [changed] and gives it the checksum [changed] needs. */
    private fun rewrite(view: FileView, out: PatchList, chunk: Long, original: ByteArray, changed: ByteArray) {
        val crc = Crc32.of(changed)
        val crcAt = chunk + 4 + original.size
        out.diff(original, changed, listOf(Pair(chunk + 4, original.size.toLong())))
        out.put(crcAt, byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte()))
    }
}

/**
 * WebP (P6.2b): the GPS block inside the `EXIF` chunk is cleared in place (an
 * EXIF that will not parse is zeroed whole), and an `XMP ` chunk that mentions
 * GPS is overwritten with spaces. RIFF has no checksums and nothing moves, so
 * no size changes. Bytes after the RIFF are not read.
 */
internal object WebpLocation {

    fun scan(view: FileView): List<LocationPatch> {
        if (!view.ascii(0, "RIFF") || !view.ascii(8, "WEBP")) throw LocationNotRemovedException("not a WebP")
        val end = 8 + view.u32le(4)
        if (end > view.size) throw LocationNotRemovedException("the WebP is cut short")
        val out = PatchList(view)
        var at = 12L
        while (at + 8 <= end) {
            val size = view.u32le(at + 4)
            val data = at + 8
            if (data + size > end) throw LocationNotRemovedException("a WebP chunk does not fit")
            when {
                view.ascii(at, "EXIF") -> {
                    val original = view.bytes(data, size)
                    val changed = original.copyOf()
                    val tiff = if (original.size >= 6 && original.decodeToString(0, 4) == "Exif" && original[4] == 0.toByte()) 6L else 0L
                    if (TiffGps.clear(ArrayTiffBytes(changed), tiff) == null) changed.fill(0)
                    out.diff(original, changed, listOf(Pair(data, size)))
                }
                view.ascii(at, "XMP ") -> {
                    val original = view.bytes(data, size)
                    if (original.mentions(GPS_TEXT)) {
                        out.diff(original, ByteArray(original.size) { 0x20 }, listOf(Pair(data, size)))
                    } else {
                        VaultCrypto.wipe(original)
                    }
                }
            }
            at = data + size + (size and 1)
        }
        return out.patches
    }
}

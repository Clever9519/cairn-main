package com.cairnlabs.core.quality

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * P36.18, §26.10: whether a photo may become a smaller JPEG for Drive, by its own bytes: its type alone does not tell a
 * moving or a see-through picture from a plain one, and a JPEG would lose both without a word.
 */
enum class CopyAnswer {
    /** A still picture with nothing see-through. */
    COPY,

    /** It can have see-through pixels: they have to be looked at. Many screenshots can, and have none. */
    LOOK_AT_PIXELS,

    /** It moves, has a see-through part, or is nothing this app compresses. */
    AS_IT_IS,
}

/** Reads the headers of a photo; decodes nothing. */
object PhotoBytes {

    /** [read] gives the bytes from a place on, fewer than asked at the end of the file. Never throws for damaged bytes. */
    fun answerFor(size: Long, read: (at: Long, length: Int) -> ByteArray): CopyAnswer = try {
        val head = read(0, 32)
        when {
            head.size >= 3 && head.u8(0) == 0xFF && head.u8(1) == 0xD8 && head.u8(2) == 0xFF -> CopyAnswer.COPY
            head.size >= 26 && head.u8(0) == 0x89 && head.ascii(1, 3) == "PNG" -> png(size, head, read)
            head.size >= 25 && head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WEBP" -> webp(head)
            head.size >= 16 && head.ascii(4, 4) == "ftyp" -> heif(size, read)
            else -> CopyAnswer.AS_IT_IS // GIF, TIFF and camera RAW too
        }
    } catch (e: Exception) {
        CopyAnswer.AS_IT_IS
    }

    /** Chunks up to the picture's data: `acTL` there makes it an animation, `tRNS` gives a palette or a colour that is see-through. */
    private fun png(size: Long, head: ByteArray, read: (Long, Int) -> ByteArray): CopyAnswer {
        val colour = head.u8(25)
        var alpha = colour == 4 || colour == 6
        var at = 8L
        while (at + 8 <= size) {
            val chunk = read(at, 8)
            if (chunk.size < 8) break
            when (chunk.ascii(4, 4)) {
                "acTL" -> return CopyAnswer.AS_IT_IS
                "tRNS" -> alpha = true
                "IDAT" -> return if (alpha) CopyAnswer.LOOK_AT_PIXELS else CopyAnswer.COPY
            }
            at += 12 + chunk.u32(0)
        }
        return CopyAnswer.AS_IT_IS
    }

    private fun webp(head: ByteArray): CopyAnswer = when (head.ascii(12, 4)) {
        "VP8 " -> CopyAnswer.COPY
        "VP8L" -> if (head.u8(24) and 0x10 != 0) CopyAnswer.LOOK_AT_PIXELS else CopyAnswer.COPY
        "VP8X" -> when {
            head.u8(20) and 0x02 != 0 -> CopyAnswer.AS_IT_IS
            head.u8(20) and 0x10 != 0 -> CopyAnswer.LOOK_AT_PIXELS
            else -> CopyAnswer.COPY
        }
        else -> CopyAnswer.AS_IT_IS
    }

    /**
     * HEIC, HEIF and AVIF. A sequence has a movie box or a sequence's brand. The clip of a motion photo is a file of its own
     * behind the picture, in an `mpvd` box or from a second `ftyp` on: the picture before it counts (Owner, 2026-12-24).
     * An alpha picture inside is see-through as a rule, and not every Android shows it, so such a photo goes as it is.
     */
    private fun heif(size: Long, read: (Long, Int) -> ByteArray): CopyAnswer {
        val brand = read(8, 4).ascii(0, 4)
        if (brand !in STILL) return CopyAnswer.AS_IT_IS
        var picture = false
        var at = 0L
        while (at + 8 <= size) {
            val box = read(at, 16)
            if (box.size < 8) break
            val type = box.ascii(4, 4)
            if (at > 0 && (type == "ftyp" || type == "mpvd")) break
            if (type == "moov") return CopyAnswer.AS_IT_IS
            val length = when (val short = box.u32(0)) {
                0L -> size - at
                1L -> if (box.size < 16) return CopyAnswer.AS_IT_IS else (box.u32(8) shl 32) or box.u32(12)
                else -> short
            }
            if (length < 8) return CopyAnswer.AS_IT_IS
            if (type == "meta") {
                if (length > META_MAX) return CopyAnswer.AS_IT_IS
                val meta = read(at, length.toInt())
                if (ALPHA.any { meta.has(it) }) return CopyAnswer.AS_IT_IS
                picture = true
            }
            if (length > size - at) break
            at += length
        }
        return if (picture) CopyAnswer.COPY else CopyAnswer.AS_IT_IS
    }

    private val STILL = setOf("heic", "heix", "heim", "heis", "mif1", "avif")
    private val ALPHA = listOf("urn:mpeg:mpegB:cicp:systems:auxiliary:alpha", "urn:mpeg:hevc:2015:auxid:1").map { it.encodeToByteArray() }

    /** The box that lists what a HEIF holds; a photo of hundreds of tiles needs some 20 KB. */
    private const val META_MAX = 4L * 1024 * 1024

    private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF
    private fun ByteArray.u32(at: Int): Long = (0 until 4).fold(0L) { n, i -> (n shl 8) or u8(at + i).toLong() }
    private fun ByteArray.ascii(at: Int, length: Int): String =
        if (at + length > size) "" else CharArray(length) { u8(at + it).toChar() }.concatToString()

    private fun ByteArray.has(text: ByteArray): Boolean {
        for (i in 0..size - text.size) {
            var n = 0
            while (n < text.size && this[i + n] == text[n]) n++
            if (n == text.size) return true
        }
        return false
    }
}

/** P36.18: [item] as Drive would get it at [quality], or null when it goes as it is. On a worker; the caller wipes the JPEG. */
fun atQuality(maker: PhotoJpegMaker, vault: UnlockedVaultV2, item: ItemV2, quality: PhotoQuality): EditedPhoto? {
    if (quality == PhotoQuality.ORIGINAL || item.mediaType != ItemV2.MEDIA_PHOTO || !PhotoQuality.copies(item.mimeType)) return null
    val made = try {
        maker.jpeg(vault, item, NormRect.FULL, quality.longEdgeFor(item.width.toInt(), item.height.toInt()), quality.jpegQuality)
    } catch (e: VaultLockedException) {
        return null
    } catch (e: Throwable) {
        return null // as a sync finds it: too big for the memory, or nothing this phone decodes
    }
    made.thumbnail?.let { VaultCrypto.wipe(it) }
    if (made.jpeg.size.toLong() < item.plaintextSize) return made
    VaultCrypto.wipe(made.jpeg)
    return null
}

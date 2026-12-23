package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * How a thumbnail is sized (P4.6, approved): a square centre crop, 384 × 384,
 * JPEG at quality 80. It must fit a v2 thumbnail container, 65,520 bytes
 * (spec v2 §7; v1 allowed one 64 KiB chunk), so a noisy picture steps the
 * quality down, then the size, until it does.
 */
object ThumbnailFit {

    /** The edge of the square, in pixels, when it fits at full size. */
    const val EDGE = 384

    /** A v2 thumbnail container's fixed plaintext size (spec v2 §7, P14.7). */
    const val MAX_BYTES = com.cairnlabs.core.format.v2.V2.THUMB_PLAINTEXT_BYTES

    /** The (edge, quality) pairs tried, in order. */
    val ATTEMPTS: List<Pair<Int, Int>> = listOf(
        384 to 80, 384 to 70, 384 to 60, 384 to 50,
        320 to 50,
        256 to 50,
    )

    /**
     * Encodes with [encode] at each attempt until one fits [MAX_BYTES], and
     * returns it. Every encoding that did not fit is wiped, since it is
     * plaintext. Null if none fits, which a 256 × 256 JPEG at quality 50
     * never fails to in practice.
     */
    fun fit(encode: (edge: Int, quality: Int) -> ByteArray): ByteArray? {
        for ((edge, quality) in ATTEMPTS) {
            val bytes = encode(edge, quality)
            if (bytes.size <= MAX_BYTES) return bytes
            VaultCrypto.wipe(bytes)
        }
        return null
    }

    /**
     * The size to decode a [width] × [height] picture at so that its shorter
     * side is at least [EDGE] — or the picture's own size if it is smaller;
     * pictures are never enlarged.
     */
    fun decodeSize(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0) { "a picture has a size" }
        val short = minOf(width, height)
        if (short <= EDGE) return width to height
        val scale = EDGE.toDouble() / short
        return maxOf(EDGE, (width * scale).toInt()) to maxOf(EDGE, (height * scale).toInt())
    }
}

/**
 * What a picture or video says about itself, read when it is imported or
 * captured (P4.6, approved): for the manifest (spec §6.3). **GPS is never
 * read.** Zero means unknown, as §6.3 allows.
 *
 * @property width pixels, after the picture's rotation is applied.
 * @property height pixels, after the rotation is applied.
 * @property durationMs a video's length; 0 for a photo.
 * @property createdAt when it was taken, milliseconds since the epoch, UTC.
 */
data class MediaDetails(
    val width: Long,
    val height: Long,
    val durationMs: Long,
    val createdAt: Long,
)

/**
 * A thumbnail ready for `UnlockedVaultV2.addItem` (or the locked inbox, P17.3), or null if the picture would not
 * decode; and the details. Made by the platform (on Android, `AndroidThumbnails`); moved here from androidMain in
 * P17.3a so the import pipeline ([com.cairnlabs.core.imports.ItemPipeline]) is common code.
 */
class MadeThumbnail(val jpeg: ByteArray?, val details: MediaDetails)

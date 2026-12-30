package com.cairnlabs.core.share

import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.ShareCleaner
import kotlin.math.roundToInt

/** How large a shared photo is (P9.3, overnight plan decision 11). Videos are always sent as they are. */
enum class ShareSize(val label: String, val detail: String, val longEdge: Int?, val quality: Int) {
    ORIGINAL("Original", "Full size", null, 0),
    SMALLER("Smaller", "Longest side 2048 pixels", 2048, 85),
    SMALLEST("Smallest", "Longest side 1280 pixels", 1280, 80),
}

/**
 * What to do to shared photos before they leave (P9.3). [crop] is in the photo
 * as normally shown, then the result is turned [rotation] clockwise; both are
 * offered only when a single photo is shared.
 */
data class ShareOptions(
    val size: ShareSize = ShareSize.ORIGINAL,
    val crop: NormRect? = null,
    val rotation: Int = 0,
    /** Private gallery: boxes drawn over the shared copy, measured on the copy itself (CoverMath.inCrop). */
    val covers: List<com.cairnlabs.core.edit.Cover> = emptyList(),
) {
    /** Something to do beyond P9.1's cleaning. */
    val transforms: Boolean get() = size != ShareSize.ORIGINAL || crop != null || rotation != 0 || covers.isNotEmpty()

    /** Whether [item] gets a fresh JPEG made for it (a photo P9.1 can share), rather than the cleaned original. */
    fun appliesTo(item: ItemV2): Boolean =
        transforms && item.mediaType == ItemV2.MEDIA_PHOTO && ShareCleaner.methodFor(item.mimeType) != ShareCleaner.Method.REFUSED
}

/** The size arithmetic for smaller copies (P9.3), apart from any image. */
object ShareSizing {
    /** [width] × [height] fitted to [longEdge] on its longest side, never enlarged, at least 1 × 1. */
    fun fit(width: Int, height: Int, longEdge: Int?): Pair<Int, Int> {
        if (longEdge == null || maxOf(width, height) <= longEdge) return width to height
        val scale = longEdge.toDouble() / maxOf(width, height)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    /**
     * The largest power-of-two decode step that still leaves the longest side
     * at [longEdge] or more, so the decoder does most of the shrinking and the
     * last step only scales down. 1 for full size.
     */
    fun sampleFor(width: Int, height: Int, longEdge: Int?): Int {
        if (longEdge == null) return 1
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= longEdge) sample *= 2
        return sample
    }

    /** One band of a picture too large to decode at once: the rows [dstTop] to [dstBottom] of the result, made of the rows [srcTop] to [srcBottom]. */
    data class Band(val dstTop: Int, val dstBottom: Int, val srcTop: Int, val srcBottom: Int)

    /**
     * P36.18: the bands that make a [dstWidth] × [dstHeight] picture of one [srcWidth] × [srcHeight], each decoded at [sample]
     * into no more than about [maxPixels]. Every row of the result is in exactly one band. A band's source reaches a few
     * rows past both its ends, so that smoothing sees the same neighbours on both sides of a seam.
     */
    fun bands(srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int, sample: Int, maxPixels: Long): List<Band> {
        require(srcWidth > 0 && srcHeight > 0 && dstWidth > 0 && dstHeight > 0 && sample > 0 && maxPixels > 0) { "sizes" }
        val perRow = (srcWidth / sample).coerceAtLeast(1).toLong()
        val srcRows = (maxPixels / perRow).coerceAtLeast(1) * sample
        val rows = (srcRows * dstHeight / srcHeight).coerceIn(1, dstHeight.toLong()).toInt()
        val margin = 4 * sample
        return (0 until dstHeight step rows).map { top ->
            val bottom = minOf(dstHeight, top + rows)
            val from = top.toLong() * srcHeight / dstHeight
            val to = (bottom.toLong() * srcHeight + dstHeight - 1) / dstHeight
            // On a step's edge, so the decoder's own grid is the same in every band.
            val start = (from - margin).coerceAtLeast(0) / sample * sample
            Band(top, bottom, start.toInt(), (to + margin).coerceAtMost(srcHeight.toLong()).toInt())
        }
    }
}

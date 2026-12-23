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
) {
    /** Something to do beyond P9.1's cleaning. */
    val transforms: Boolean get() = size != ShareSize.ORIGINAL || crop != null || rotation != 0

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
}

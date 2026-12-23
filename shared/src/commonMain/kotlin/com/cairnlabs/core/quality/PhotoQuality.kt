package com.cairnlabs.core.quality

import com.cairnlabs.core.format.v2.SyncMeta
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * P34.6, §26.10: how photos go to Google Drive. [level] is the set's
 * `backup_quality`. Videos and other files always go as they are; so does a
 * photo whose copy would not be smaller than the original.
 */
enum class PhotoQuality(val level: Int, val label: String, val detail: String, val jpegQuality: Int) {
    ORIGINAL(SyncMeta.QUALITY_ORIGINAL, "Original", "Every photo goes to Drive exactly as it is", 100),
    HIGH(SyncMeta.QUALITY_HIGH, "High quality", "Up to 16 MP. Hard to tell apart on a phone, takes less Drive space", 90),
    SAVER(SyncMeta.QUALITY_SAVER, "Saver", "2048 pixels on the long side. Smallest, fine for a phone screen", 85),
    ;

    /**
     * The long side of this level's copy of a photo [width] × [height]
     * (oriented, in pixels), or null when the copy keeps the photo's size.
     * High keeps at most 16 000 000 pixels; Saver at most 2048 on the long side.
     */
    fun longEdgeFor(width: Int, height: Int): Int? {
        if (width <= 0 || height <= 0) return if (this == SAVER) SAVER_LONG_EDGE else null
        val long = maxOf(width, height)
        return when (this) {
            ORIGINAL -> null
            HIGH -> {
                val pixels = width.toLong() * height
                if (pixels <= HIGH_MAX_PIXELS) null
                else floor(long * sqrt(HIGH_MAX_PIXELS.toDouble() / pixels)).toInt().coerceAtLeast(1)
            }
            SAVER -> if (long <= SAVER_LONG_EDGE) null else SAVER_LONG_EDGE
        }
    }

    companion object {
        const val HIGH_MAX_PIXELS = 16_000_000L
        const val SAVER_LONG_EDGE = 2048

        /** 0 and unknown levels are Original (§26.5). */
        fun of(level: Int): PhotoQuality = entries.firstOrNull { it.level == level } ?: ORIGINAL

        /**
         * Which photos get a copy: a JPEG, HEIC or WebP photo. A PNG keeps its
         * sharp edges and transparency, and a GIF its motion, so both go as they are.
         */
        fun copies(mimeType: String): Boolean = when (mimeType.lowercase()) {
            "image/jpeg", "image/jpg", "image/heic", "image/heif", "image/webp" -> true
            else -> false
        }
    }
}

package com.cairnlabs.core.quality

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34.6, §26.10: the size of each level's copy. */
class PhotoQualityTest {

    @Test
    fun originalKeepsEveryPhotoAsItIs() {
        assertNull(PhotoQuality.ORIGINAL.longEdgeFor(8000, 6000))
        assertNull(PhotoQuality.ORIGINAL.longEdgeFor(0, 0))
    }

    @Test
    fun highKeepsAt16MegapixelsOrFewer() {
        // 12 MP stays its size.
        assertNull(PhotoQuality.HIGH.longEdgeFor(4000, 3000))
        // Exactly 16 MP stays.
        assertNull(PhotoQuality.HIGH.longEdgeFor(4000, 4000))
        // 48 MP (8000 × 6000) comes down to at most 16 MP, keeping its shape.
        val edge = PhotoQuality.HIGH.longEdgeFor(8000, 6000)!!
        val short = edge * 6000L / 8000
        assertTrue(edge.toLong() * short <= PhotoQuality.HIGH_MAX_PIXELS)
        assertTrue((edge + 2).toLong() * ((edge + 2) * 6000L / 8000) > PhotoQuality.HIGH_MAX_PIXELS)
        // A tall photo is measured the same way.
        assertEquals(edge, PhotoQuality.HIGH.longEdgeFor(6000, 8000))
        // Unknown size: made at the photo's own size.
        assertNull(PhotoQuality.HIGH.longEdgeFor(0, 3000))
    }

    @Test
    fun saverIs2048OnTheLongSide() {
        assertEquals(2048, PhotoQuality.SAVER.longEdgeFor(4000, 3000))
        assertEquals(2048, PhotoQuality.SAVER.longEdgeFor(3000, 4000))
        assertNull(PhotoQuality.SAVER.longEdgeFor(2048, 1536))
        assertNull(PhotoQuality.SAVER.longEdgeFor(1200, 900))
        assertEquals(2048, PhotoQuality.SAVER.longEdgeFor(0, 0))
    }

    @Test
    fun levelsAreTheSetsNumbersAndUnknownIsOriginal() {
        assertEquals(PhotoQuality.ORIGINAL, PhotoQuality.of(0))
        assertEquals(PhotoQuality.ORIGINAL, PhotoQuality.of(1))
        assertEquals(PhotoQuality.HIGH, PhotoQuality.of(2))
        assertEquals(PhotoQuality.SAVER, PhotoQuality.of(3))
        assertEquals(PhotoQuality.ORIGINAL, PhotoQuality.of(99))
    }

    @Test
    fun onlyStillPhotosOfKnownTypesGetCopies() {
        assertTrue(PhotoQuality.copies("image/jpeg"))
        assertTrue(PhotoQuality.copies("IMAGE/HEIC"))
        assertTrue(PhotoQuality.copies("image/webp"))
        assertTrue(PhotoQuality.copies("image/png"))
        assertTrue(PhotoQuality.copies("image/avif"))
        assertFalse(PhotoQuality.copies("image/tiff"))
        assertFalse(PhotoQuality.copies("image/gif"))
        assertFalse(PhotoQuality.copies("video/mp4"))
    }
}

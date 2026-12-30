package com.cairnlabs.core.media

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P8.10: front-camera photos mirrored by their EXIF orientation, nothing else touched. */
class JpegMirrorTest {

    /** SOI, an APP0, an APP1 with a TIFF whose IFD0 has a width tag then the orientation, then SOS and EOI. */
    private fun jpeg(orientation: Int, little: Boolean, orientationCount: Int = 1, withApp0: Boolean = true): ByteArray {
        fun u16(v: Int) = if (little) byteArrayOf(v.toByte(), (v ushr 8).toByte()) else byteArrayOf((v ushr 8).toByte(), v.toByte())
        fun u32(v: Int) = if (little) {
            byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
        } else {
            byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        }
        val tiff = (if (little) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D)) + u16(42) + u32(8) +
            u16(2) +
            u16(0x0100) + u16(3) + u32(1) + u16(4000) + u16(0) + // ImageWidth
            u16(0x0112) + u16(3) + u32(orientationCount) + u16(orientation) + u16(0) +
            u32(0)
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((exif.size + 2) ushr 8).toByte(), (exif.size + 2).toByte()) + exif
        val app0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 7, 0x4A, 0x46, 0x49, 0x46, 0)
        val sos = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2, 9, 9, 9, 0xFF.toByte(), 0xD9.toByte())
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + (if (withApp0) app0 else byteArrayOf()) + app1 + sos
    }

    private fun orientationOf(b: ByteArray): Int {
        val (at, little) = JpegMirror.orientationOffset(b)!!
        return if (little) (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) else ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    }

    @Test
    fun eachOrientationFlipsToItsMirrorAndBack() {
        val expected = mapOf(1 to 2, 2 to 1, 3 to 4, 4 to 3, 5 to 6, 6 to 5, 7 to 8, 8 to 7)
        for (little in listOf(true, false)) for ((from, to) in expected) {
            val original = jpeg(from, little)
            val b = original.copyOf()
            assertTrue(JpegMirror.flipHorizontally(b), "$from, little=$little")
            assertEquals(to, orientationOf(b), "$from, little=$little")
            assertEquals(original.size, b.size)
            val changed = b.indices.filter { b[it] != original[it] }
            assertTrue(changed.size <= 2, "only the orientation's bytes change: $changed")
            assertTrue(JpegMirror.flipHorizontally(b))
            assertContentEquals(original, b, "twice is the original")
        }
    }

    @Test
    fun theUsualCameraOrientationsMirrorAsThePreviewShows() {
        // Portrait selfie: the sensor's image turned 270°; mirrored, it is turned 90° after a flip.
        assertEquals(7, JpegMirror.mirrored(8))
        // Landscape: no turn; mirrored is a plain flip.
        assertEquals(2, JpegMirror.mirrored(1))
        // The OnePlus's front camera turns the pixels and writes 0, "undefined", shown as stored.
        assertEquals(2, JpegMirror.mirrored(0))
        assertEquals(null, JpegMirror.mirrored(9))
    }

    @Test
    fun anUndefinedOrientationBecomesAPlainFlip() {
        for (little in listOf(true, false)) {
            val b = jpeg(0, little)
            assertTrue(JpegMirror.flipHorizontally(b))
            assertEquals(2, orientationOf(b))
        }
    }

    @Test
    fun withoutAnApp0ToSkipItStillFindsTheExif() {
        val b = jpeg(6, little = false, withApp0 = false)
        assertTrue(JpegMirror.flipHorizontally(b))
        assertEquals(5, orientationOf(b))
    }

    @Test
    fun aJpegWithNoOrientationIsLeftAlone() {
        val noExif = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte())
        val copy = noExif.copyOf()
        assertFalse(JpegMirror.flipHorizontally(copy))
        assertContentEquals(noExif, copy)

        val oddCount = jpeg(6, little = true, orientationCount = 2)
        val before = oddCount.copyOf()
        assertFalse(JpegMirror.flipHorizontally(oddCount), "an orientation that is not one SHORT is not ours to touch")
        assertContentEquals(before, oddCount)

        val outOfRange = jpeg(9, little = true)
        assertFalse(JpegMirror.flipHorizontally(outOfRange))
    }

    @Test
    fun truncatedOrGarbageInputNeverThrows() {
        val good = jpeg(6, little = true)
        for (n in 0 until good.size) {
            val cut = good.copyOf(n)
            JpegMirror.flipHorizontally(cut)
        }
        assertFalse(JpegMirror.flipHorizontally(ByteArray(64) { 0x5A }))
    }
}

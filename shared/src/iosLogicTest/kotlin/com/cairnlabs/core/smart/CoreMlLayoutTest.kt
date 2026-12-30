package com.cairnlabs.core.smart

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Reading Core ML's float16 outputs by their strides on iPhone (2026-12-25), and the sound kind AudioFile is told. */
class CoreMlLayoutTest {
    @Test
    fun halfPrecisionNumbers() {
        assertEquals(0f, CoreMlLayout.halfToFloat(0x0000))
        assertEquals(-0f, CoreMlLayout.halfToFloat(0x8000))
        assertTrue(1f / CoreMlLayout.halfToFloat(0x8000) < 0, "negative zero keeps its sign")
        assertEquals(1f, CoreMlLayout.halfToFloat(0x3C00))
        assertEquals(-2f, CoreMlLayout.halfToFloat(0xC000))
        assertEquals(0.5f, CoreMlLayout.halfToFloat(0x3800))
        assertEquals(65504f, CoreMlLayout.halfToFloat(0x7BFF))
        assertEquals(1.0009766f, CoreMlLayout.halfToFloat(0x3C01))
        // Subnormals: the smallest, and the largest.
        assertEquals(5.9604645E-8f, CoreMlLayout.halfToFloat(0x0001))
        assertEquals(6.097555E-5f, CoreMlLayout.halfToFloat(0x03FF))
        assertEquals(6.1035156E-5f, CoreMlLayout.halfToFloat(0x0400))
        assertEquals(Float.POSITIVE_INFINITY, CoreMlLayout.halfToFloat(0x7C00))
        assertEquals(Float.NEGATIVE_INFINITY, CoreMlLayout.halfToFloat(0xFC00))
        assertTrue(CoreMlLayout.halfToFloat(0x7E00).isNaN())
        // Only the low 16 bits count (a sign-extended Short read).
        assertEquals(-2f, CoreMlLayout.halfToFloat(0xC000.toShort().toInt()))
    }

    @Test
    fun everyHalfRoundTripsThroughFloat() {
        // Each finite half is a float exactly; going back by the usual rounding gives the same bits.
        for (bits in 0 until 0x10000) {
            val f = CoreMlLayout.halfToFloat(bits)
            if (f.isNaN() || f.isInfinite()) continue
            assertEquals(bits, toHalf(f), "half ${bits.toString(16)}")
        }
    }

    /** Float to half for exact values only (the test above). */
    private fun toHalf(f: Float): Int {
        val b = f.toRawBits()
        val sign = (b ushr 16) and 0x8000
        val exp = ((b ushr 23) and 0xFF) - 127 + 15
        val mant = b and 0x7FFFFF
        return when {
            (b and 0x7FFFFFFF) == 0 -> sign
            exp <= 0 -> sign or ((mant or 0x800000) ushr (14 - exp))
            else -> sign or (exp shl 10) or (mant ushr 13)
        }
    }

    @Test
    fun cOrderFollowsTheStrides() {
        // A [1, 3, 4] array whose last row is padded to 8 (as the Neural Engine may lay out float16).
        val shape = intArrayOf(1, 3, 4)
        val strides = intArrayOf(24, 8, 1)
        val memory = FloatArray(24) { -1f }
        for (r in 0 until 3) for (c in 0 until 4) memory[r * 8 + c] = (r * 4 + c).toFloat()
        val out = FloatArray(12)
        CoreMlLayout.cOrder(shape, strides, out) { memory[it] }
        assertContentEquals(FloatArray(12) { it.toFloat() }, out)
        assertEquals(20L, CoreMlLayout.span(shape, strides))
        assertEquals(12L, CoreMlLayout.count(shape))
    }

    @Test
    fun anArrayInAPixelBufferIsReadByItsPaddedRows() {
        // [1, 2, 2, 3] in a buffer 3 wide, 4 high, its rows 8 apart (the hardware pads them).
        val strides = CoreMlLayout.pixelStrides(intArrayOf(1, 2, 2, 3), 3, 4, 8)!!
        assertContentEquals(intArrayOf(32, 16, 8, 1), strides)
        val memory = FloatArray(32) { -1f }
        for (r in 0 until 4) for (c in 0 until 3) memory[r * 8 + c] = (r * 3 + c).toFloat()
        val out = FloatArray(12)
        CoreMlLayout.cOrder(intArrayOf(1, 2, 2, 3), strides, out) { memory[it] }
        assertContentEquals(FloatArray(12) { it.toFloat() }, out)
        assertContentEquals(intArrayOf(1), CoreMlLayout.pixelStrides(intArrayOf(5), 5, 1, 64))
        // A buffer of another shape is not read this way.
        for ((w, h, row) in listOf(Triple(4, 4, 8), Triple(3, 5, 8), Triple(3, 4, 2))) assertEquals(null, CoreMlLayout.pixelStrides(intArrayOf(1, 2, 2, 3), w, h, row))
        assertEquals(null, CoreMlLayout.pixelStrides(IntArray(0), 1, 1, 1))
        assertEquals(null, CoreMlLayout.pixelStrides(intArrayOf(0, 3), 3, 0, 8))
        assertEquals(null, CoreMlLayout.pixelStrides(intArrayOf(1 shl 20, 1 shl 10), 1 shl 10, 1 shl 20, 1 shl 12), "past what an index holds")
    }

    @Test
    fun cOrderOfPlainAndTransposedLayouts() {
        val plain = FloatArray(6)
        CoreMlLayout.cOrder(intArrayOf(2, 3), intArrayOf(3, 1), plain) { it.toFloat() }
        assertContentEquals(floatArrayOf(0f, 1f, 2f, 3f, 4f, 5f), plain)
        // Stored column first: C order still reads rows.
        val turned = FloatArray(6)
        CoreMlLayout.cOrder(intArrayOf(2, 3), intArrayOf(1, 2), turned) { it.toFloat() }
        assertContentEquals(floatArrayOf(0f, 2f, 4f, 1f, 3f, 5f), turned)
        val one = FloatArray(4)
        CoreMlLayout.cOrder(intArrayOf(4), intArrayOf(1), one) { 10f + it }
        assertContentEquals(floatArrayOf(10f, 11f, 12f, 13f), one)
        // YuNet's [1, 6400, 10] with Core ML's plain strides.
        val kps = FloatArray(64_000)
        CoreMlLayout.cOrder(intArrayOf(1, 6400, 10), intArrayOf(64_000, 10, 1), kps) { it.toFloat() }
        assertTrue(kps.withIndex().all { (i, v) -> v == i.toFloat() })
        assertFailsWith<IllegalArgumentException> { CoreMlLayout.cOrder(intArrayOf(2, 3), intArrayOf(3, 1), FloatArray(5)) { 0f } }
    }

    @Test
    fun theSoundKindAudioFileIsTold() {
        val adts = ByteArray(7)
        com.cairnlabs.core.audio.Adts.header(300, adts)
        assertEquals(IosSoundKind.ADTS, IosSoundKind.hint(adts, 7, "application/octet-stream"), "the app's own recordings, by their header")
        assertEquals(IosSoundKind.ADTS, IosSoundKind.hint(adts, 7, ""))
        val other = ByteArray(7) { 0x49 }
        assertEquals(IosSoundKind.MP3, IosSoundKind.hint(other, 7, "audio/mpeg"))
        assertEquals(IosSoundKind.M4A, IosSoundKind.hint(other, 7, "audio/mp4; codecs=mp4a"))
        assertEquals(IosSoundKind.WAVE, IosSoundKind.hint(other, 7, "AUDIO/WAV"))
        assertEquals(0, IosSoundKind.hint(other, 7, "audio/ogg"), "AudioFile looks for itself")
        assertEquals(0, IosSoundKind.hint(adts, 3, "audio/ogg"), "too short to be a header")
        // The four-letter ids, as Apple defines them.
        assertEquals("adts", fourCc(IosSoundKind.ADTS))
        assertEquals("MPG3", fourCc(IosSoundKind.MP3))
        assertEquals("m4af", fourCc(IosSoundKind.M4A))
        assertEquals("WAVE", fourCc(IosSoundKind.WAVE))
        assertEquals("flac", fourCc(IosSoundKind.FLAC))
        assertEquals("caff", fourCc(IosSoundKind.CAF))
    }

    private fun fourCc(v: Int) = CharArray(4) { ((v ushr (24 - 8 * it)) and 0xFF).toChar() }.concatToString()
}

package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P6.2 decision 1: location removed from a JPEG's header in memory, the rest untouched. */
class JpegLocationTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- A tiny JPEG, built by hand -------------------------------------------------

    private class Tiff(val little: Boolean) {
        val out = ArrayList<Byte>()
        fun u8(v: Int) { out += v.toByte() }
        fun u16(v: Int) = if (little) { u8(v); u8(v shr 8) } else { u8(v shr 8); u8(v) }
        fun u32(v: Int) = if (little) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) }
    }

    /** EXIF with Orientation = 6 and, if [gps], a GPS block: LatitudeRef "N" inline, Latitude 3 rationals out of line. */
    private fun exif(little: Boolean = true, gps: Boolean = true): ByteArray {
        val t = Tiff(little)
        if (little) { t.u8(0x49); t.u8(0x49) } else { t.u8(0x4D); t.u8(0x4D) }
        t.u16(42)
        t.u32(8) // IFD0 right after the header
        val entries = if (gps) 2 else 1
        t.u16(entries)
        t.u16(0x0112); t.u16(3); t.u32(1); t.u16(6); t.u16(0) // Orientation, SHORT, 6
        val gpsIfd = 8 + 2 + 12 * entries + 4
        if (gps) { t.u16(0x8825); t.u16(4); t.u32(1); t.u32(gpsIfd) }
        t.u32(0) // no IFD1
        if (gps) {
            val data = gpsIfd + 2 + 12 * 2 + 4
            t.u16(2)
            t.u16(1); t.u16(2); t.u32(2); t.u8('N'.code); t.u8(0); t.u16(0) // GPSLatitudeRef "N"
            t.u16(2); t.u16(5); t.u32(3); t.u32(data) // GPSLatitude, 3 rationals at `data`
            t.u32(0)
            for (v in intArrayOf(51, 1, 30, 1, 1234, 100)) t.u32(v) // 51° 30' 12.34"
        }
        return "Exif".encodeToByteArray() + byteArrayOf(0, 0) + t.out.toByteArray()
    }

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    private val xmpWithGps = "http://ns.adobe.com/xap/1.0/".encodeToByteArray() + byteArrayOf(0) +
        "<x:xmpmeta><rdf:Description exif:GPSLatitude=\"51,30.2N\"/></x:xmpmeta>".encodeToByteArray()
    private val xmpWithout = "http://ns.adobe.com/xap/1.0/".encodeToByteArray() + byteArrayOf(0) +
        "<x:xmpmeta><rdf:Description xmp:Rating=\"5\"/></x:xmpmeta>".encodeToByteArray()

    /** Start of scan, some "image data", end of image: must come through byte for byte. */
    private val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(200_000) { (it * 7).toByte() } +
        byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    private fun jpeg(vararg segments: ByteArray) =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + segments.fold(ByteArray(0)) { a, b -> a + b } + scan

    private val dqt = segment(0xDB, ByteArray(65) { it.toByte() })

    private fun source(bytes: ByteArray): ByteSource {
        var pos = 0
        return ByteSource { into ->
            if (pos >= bytes.size) return@ByteSource -1
            val n = minOf(into.size, bytes.size - pos, 7_777) // uneven reads
            bytes.copyInto(into, 0, pos, pos + n)
            pos += n
            n
        }
    }

    private fun drain(s: ByteSource): ByteArray {
        val out = ArrayList<Byte>()
        val buf = ByteArray(10_000)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            for (i in 0 until n) out += buf[i]
        }
        return out.toByteArray()
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private val latitude = Tiff(true).apply { for (v in intArrayOf(51, 1, 30, 1, 1234, 100)) u32(v) }.out.toByteArray()

    // ---- Tests -------------------------------------------------------------------

    @Test
    fun theGpsBlockIsClearedAndTheImageDataIsUntouched() {
        val input = jpeg(segment(0xE1, exif()), dqt)
        assertTrue(input.indexOf(latitude) > 0, "precondition")
        val result = JpegLocation.strip(source(input))
        val out = drain(result.source)
        assertTrue(result.changed)
        assertEquals(-1, out.indexOf(latitude), "the latitude is gone")
        assertEquals(input.size, out.size, "cleared in place: nothing moved")
        assertContentEquals(scan, out.copyOfRange(out.size - scan.size, out.size), "everything from the scan on is byte for byte")
        assertTrue(out.indexOf(dqt) > 0, "other segments kept")
    }

    @Test
    fun theOrientationSurvives() {
        val out = drain(JpegLocation.strip(source(jpeg(segment(0xE1, exif())))).source)
        val orientationEntry = byteArrayOf(0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0)
        assertTrue(out.indexOf(orientationEntry) > 0)
    }

    @Test
    fun bigEndianExifToo() {
        val input = jpeg(segment(0xE1, exif(little = false)))
        val beLatitude = Tiff(false).apply { for (v in intArrayOf(51, 1, 30, 1, 1234, 100)) u32(v) }.out.toByteArray()
        assertTrue(input.indexOf(beLatitude) > 0)
        val result = JpegLocation.strip(source(input))
        assertTrue(result.changed)
        assertEquals(-1, drain(result.source).indexOf(beLatitude))
    }

    @Test
    fun exifWithoutGpsIsLeftExactlyAsItWas() {
        val input = jpeg(segment(0xE1, exif(gps = false)), dqt)
        val result = JpegLocation.strip(source(input))
        assertFalse(result.changed)
        assertContentEquals(input, drain(result.source))
    }

    @Test
    fun xmpThatMentionsGpsIsDroppedAndOtherXmpKept() {
        val input = jpeg(segment(0xE1, xmpWithGps), segment(0xE1, xmpWithout))
        val result = JpegLocation.strip(source(input))
        val out = drain(result.source)
        assertTrue(result.changed)
        assertEquals(-1, out.indexOf("GPSLatitude".encodeToByteArray()))
        assertTrue(out.indexOf("xmp:Rating".encodeToByteArray()) > 0)
        assertContentEquals(scan, out.copyOfRange(out.size - scan.size, out.size))
    }

    @Test
    fun exifThatWillNotParseIsDroppedWhole() {
        val bad = exif().also { it[6] = 0x58; it[7] = 0x58 } // "XX" is no byte order
        val input = jpeg(segment(0xE1, bad), dqt)
        val result = JpegLocation.strip(source(input))
        val out = drain(result.source)
        assertTrue(result.changed)
        assertEquals(-1, out.indexOf("Exif".encodeToByteArray()))
        assertEquals(-1, out.indexOf(latitude))
        assertTrue(out.indexOf(dqt) > 0)
    }

    @Test
    fun aGpsPointerOutOfRangeDropsTheExif() {
        val bad = exif()
        // IFD0's second entry is GPSInfo; point it far outside the segment.
        val pointer = 6 + 8 + 2 + 12 + 8
        bad[pointer] = 0x7F; bad[pointer + 1] = 0x7F; bad[pointer + 2] = 0; bad[pointer + 3] = 0
        val result = JpegLocation.strip(source(jpeg(segment(0xE1, bad))))
        assertTrue(result.changed)
        assertEquals(-1, drain(result.source).indexOf(latitude))
    }

    @Test
    fun aHeaderThatCannotBeWalkedIsRefused() {
        // P6.2b decision 3: not a JPEG, cut short, a bad marker, or nothing at all.
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(50_000) { it.toByte() }
        val cut = jpeg(segment(0xE1, exif())).copyOf(40)
        val badMarker = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x12, 0x34) + scan
        for (input in listOf(png, cut, badMarker, ByteArray(0))) {
            assertFailsWith<LocationNotRemovedException> { JpegLocation.strip(source(input)) }
        }
    }

    @Test
    fun aHeaderLargerThanAMegabyteIsRefused() {
        val segments = Array(17) { segment(0xE2, ByteArray(65_000)) }
        assertFailsWith<LocationNotRemovedException> { JpegLocation.strip(source(jpeg(*segments))) }
    }
}

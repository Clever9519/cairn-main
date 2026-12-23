package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P9.1: the copies made for sharing, on files built here by hand. Every case
 * checks that what identifies the photo, the camera, the place or the time is
 * gone, and that the picture or video data comes through byte for byte.
 */
class ShareCleanerTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- Building blocks -----------------------------------------------------------

    private class B(val little: Boolean = false) {
        val out = ArrayList<Byte>()
        fun u8(v: Int) = apply { out += v.toByte() }
        fun u16(v: Int) = apply { if (little) { u8(v); u8(v shr 8) } else { u8(v shr 8); u8(v) } }
        fun u32(v: Int) = apply { if (little) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) } }
        fun u32le(v: Long) = apply { u8(v.toInt()); u8((v shr 8).toInt()); u8((v shr 16).toInt()); u8((v shr 24).toInt()) }
        fun raw(b: ByteArray) = apply { out.addAll(b.toList()) }
        fun text(s: String) = raw(s.encodeToByteArray())
        fun bytes() = out.toByteArray()
    }

    private fun clean(mime: String, input: ByteArray): ByteArray {
        val sink = MemorySink()
        ShareCleaner.clean(mime, MemorySource(input), sink)
        return sink.toByteArray()
    }

    private fun ByteArray.find(needle: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun ByteArray.has(text: String) = find(text.encodeToByteArray()) >= 0

    private fun assertCarried(out: ByteArray, part: ByteArray) = assertTrue(out.find(part) >= 0, "carried through byte for byte")

    // ---- JPEG ------------------------------------------------------------------------

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    /** EXIF with Orientation [orientation], a camera make, a date and the S25's ImageUniqueID, and a GPS pointer. */
    private fun exif(orientation: Int = 6, little: Boolean = true): ByteArray {
        val t = B(little)
        if (little) t.u8(0x49).u8(0x49) else t.u8(0x4D).u8(0x4D)
        t.u16(42).u32(8)
        val entries = 4
        t.u16(entries)
        val dataAt = 8 + 2 + 12 * entries + 4
        val make = "samsung\u0000".encodeToByteArray()
        val date = "2026:11:12 07:51:00\u0000".encodeToByteArray()
        val uid = "ZQ1A2B3C4D5E6F7G8H9I0J1K2L3M4N5\u0000".encodeToByteArray()
        t.u16(0x010F).u16(2).u32(make.size).u32(dataAt) // Make
        t.u16(0x0112).u16(3).u32(1).u16(orientation).u16(0) // Orientation
        t.u16(0x0132).u16(2).u32(date.size).u32(dataAt + make.size) // DateTime
        t.u16(0xA420).u16(2).u32(uid.size).u32(dataAt + make.size + date.size) // ImageUniqueID
        t.u32(0)
        t.raw(make).raw(date).raw(uid)
        return "Exif".encodeToByteArray() + byteArrayOf(0, 0) + t.bytes()
    }

    /** Entropy-coded data with stuffed 0xFF00 bytes and a restart marker, never a real marker. */
    private val entropy = ByteArray(120_000) { (it % 255).toByte() }.also {
        it[1000] = 0xFF.toByte(); it[1001] = 0x00
        it[5000] = 0xFF.toByte(); it[5001] = 0xD3.toByte()
    }

    private val sos = segment(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0))
    private val dqt = segment(0xDB, ByteArray(65) { it.toByte() })
    private val sof = segment(0xC0, byteArrayOf(8, 0, 16, 0, 16, 1, 1, 0x11, 0))
    private val dht = segment(0xC4, ByteArray(30) { (it + 1).toByte() })
    private val icc = segment(0xE2, "ICC_PROFILE".encodeToByteArray() + byteArrayOf(0, 1, 1) + ByteArray(40) { 7 })
    private val adobe = segment(0xEE, "Adobe".encodeToByteArray() + ByteArray(7) { 1 })
    private val jfif = segment(0xE0, "JFIF".encodeToByteArray() + byteArrayOf(0, 1, 2, 0, 0, 1, 0, 1, 0, 0))
    private val jfifThumb = segment(0xE0, "JFIF".encodeToByteArray() + byteArrayOf(0, 1, 2, 0, 0, 1, 0, 1, 2, 2) + ByteArray(12) { 9 })
    private val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta exif:GPSLatitude=\"51,30.2N\"/>".encodeToByteArray())
    private val mpf = segment(0xE2, "MPF".encodeToByteArray() + byteArrayOf(0) + ByteArray(30) { 3 })
    private val vendor = segment(0xE6, "VENDORSECRET".encodeToByteArray())
    private val comment = segment(0xFE, "taken at home".encodeToByteArray())
    private val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val eoi = byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    private fun jpeg(vararg header: ByteArray, after: ByteArray = ByteArray(0)) =
        soi + header.fold(ByteArray(0)) { a, b -> a + b } + sos + entropy + eoi + after

    @Test
    fun aJpegKeepsOnlyTheOrientationAndTheColourProfile() {
        val input = jpeg(jfif, segment(0xE1, exif()), xmp, icc, mpf, adobe, vendor, comment, dqt, sof, dht)
        val out = clean("image/jpeg", input)
        for (gone in listOf("samsung", "2026:11:12", "ZQ1A2B3C", "GPSLatitude", "MPF", "VENDORSECRET", "taken at home", "xap")) {
            assertFalse(out.has(gone), "$gone is removed")
        }
        // The only EXIF: orientation 6.
        assertCarried(out, JpegClean.orientationOnlyExif(6))
        assertEquals(1, out.indices.count { i -> i + 6 <= out.size && out.copyOfRange(i, i + 6).decodeToString() == "Exif\u0000\u0000" })
        for (kept in listOf(jfif, icc, adobe, dqt, sof, dht, sos)) assertCarried(out, kept)
        assertCarried(out, entropy)
        assertContentEquals(soi, out.copyOfRange(0, 2))
        assertContentEquals(eoi, out.copyOfRange(out.size - 2, out.size))
        // JFIF comes first, then the EXIF.
        assertEquals(2, out.find(jfif))
        assertEquals(2 + jfif.size, out.find(JpegClean.orientationOnlyExif(6)))
    }

    @Test
    fun theS25sImageUniqueIdNeverLeavesThePhone() {
        val input = jpeg(segment(0xE1, exif(orientation = 1, little = false)), dqt, sof, dht)
        val out = clean("image/jpeg", input)
        assertFalse(out.has("ZQ1A2B3C4D5E6F7G8H9I0J1K2L3M4N5"))
        assertFalse(out.has("Exif"), "orientation 1 needs no EXIF at all")
    }

    @Test
    fun aJfifThumbnailIsDropped() {
        val out = clean("image/jpeg", jpeg(jfifThumb, dqt, sof, dht))
        assertFalse(out.has("JFIF"))
    }

    @Test
    fun whatFollowsTheMainImageIsLeftOff() {
        // A motion photo's video, a gain map, Samsung's trailer: all after the first EOI.
        val trailer = soi + segment(0xE1, exif()) + "ftypmp42 MOTIONVIDEO SEFH".encodeToByteArray() + eoi
        val out = clean("image/jpeg", jpeg(dqt, sof, dht, after = trailer))
        assertFalse(out.has("MOTIONVIDEO"))
        assertFalse(out.has("samsung"))
        assertEquals(out.size - 2, out.find(eoi, 2), "the copy ends at the first end marker")
    }

    @Test
    fun segmentsBetweenProgressiveScansAreFilteredToo() {
        val secondScan = dht + comment + segment(0xE1, exif()) + sos + entropy
        val input = soi + dqt + sof + dht + sos + entropy + secondScan + eoi
        val out = clean("image/jpeg", input)
        assertFalse(out.has("taken at home"))
        assertFalse(out.has("samsung"))
        assertEquals(2, out.indices.count { out.find(sos, it) == it }, "both scans kept")
    }

    @Test
    fun aJpegWithoutAnEndIsRefused() {
        val input = soi + dqt + sof + dht + sos + entropy
        assertFailsWith<NotCleanedException> { clean("image/jpeg", input) }
        assertFailsWith<NotCleanedException> { clean("image/jpeg", "not a jpeg".encodeToByteArray()) }
    }

    @Test
    fun orientationIsReadInEitherByteOrderAndIgnoredWhenBroken() {
        for (little in listOf(true, false)) {
            val e = exif(orientation = 8, little = little)
            Bytes(MemorySource(e)).use { assertEquals(8, JpegClean.readOrientation(it, 6, e.size.toLong())) }
        }
        val broken = "Exif".encodeToByteArray() + byteArrayOf(0, 0, 0x49, 0x49, 0, 0)
        Bytes(MemorySource(broken)).use { assertNull(JpegClean.readOrientation(it, 6, broken.size.toLong())) }
        // Broken EXIF: the photo is still shared, without any EXIF.
        val out = clean("image/jpeg", jpeg(segment(0xE1, broken), dqt, sof, dht))
        assertFalse(out.has("Exif"))
    }

    // ---- PNG -------------------------------------------------------------------------

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.encodeToByteArray()
        val crc = com.cairnlabs.core.io.Crc32.of(typeBytes + data)
        return B().u32(data.size).raw(typeBytes).raw(data).u32(crc.toInt()).bytes()
    }

    private val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ihdr = chunk("IHDR", ByteArray(13) { 1 })
    private val idat = chunk("IDAT", ByteArray(90_000) { (it * 3).toByte() })
    private val iend = chunk("IEND", ByteArray(0))
    private val iccp = chunk("iCCP", "icc\u0000\u0000".encodeToByteArray() + ByteArray(20))

    @Test
    fun aPngKeepsOnlyWhatDrawsIt() {
        val input = pngSig + ihdr + chunk("tEXt", "Author\u0000Owner".encodeToByteArray()) + iccp +
            chunk("eXIf", exif().copyOfRange(6, exif().size)) + chunk("tIME", ByteArray(7) { 1 }) +
            chunk("iTXt", "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000<gps/>".encodeToByteArray()) +
            chunk("caBX", "content credentials".encodeToByteArray()) + idat + iend + "after the end".encodeToByteArray()
        val out = clean("image/png", input)
        assertContentEquals(pngSig + ihdr + iccp + idat + iend, out)
    }

    @Test
    fun aPngWithAnUnknownCriticalChunkIsRefused() {
        assertFailsWith<NotCleanedException> { clean("image/png", pngSig + ihdr + chunk("XXXX", ByteArray(4)) + idat + iend) }
        assertFailsWith<NotCleanedException> { clean("image/png", pngSig + ihdr + idat) } // no IEND
    }

    // ---- WebP ------------------------------------------------------------------------

    private fun riff(type: String, data: ByteArray): ByteArray =
        B().text(type).u32le(data.size.toLong()).raw(data).raw(if (data.size % 2 == 1) byteArrayOf(0) else ByteArray(0)).bytes()

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { a, b -> a + b }
        return B().text("RIFF").u32le(4L + body.size).text("WEBP").raw(body).bytes()
    }

    @Test
    fun aWebpLosesExifAndXmpAndItsFlags() {
        val vp8x = riff("VP8X", byteArrayOf(0x2C, 0, 0, 0, 9, 0, 0, 9, 0, 0)) // ICC + EXIF + XMP flags
        val image = riff("VP8 ", ByteArray(40_001) { (it * 5).toByte() })
        val iccChunk = riff("ICCP", ByteArray(24) { 4 })
        val input = webp(vp8x, iccChunk, image, riff("EXIF", exif()), riff("XMP ", "<gps/>".encodeToByteArray()))
        val out = clean("image/webp", input)
        assertFalse(out.has("samsung"))
        assertFalse(out.has("XMP "))
        assertFalse(out.has("EXIF"))
        assertEquals(0x20, out[20].toInt(), "only the ICC flag is left")
        assertCarried(out, image)
        assertCarried(out, iccChunk)
        val riffSize = (out[4].toLong() and 0xFF) or ((out[5].toLong() and 0xFF) shl 8) or ((out[6].toLong() and 0xFF) shl 16) or ((out[7].toLong() and 0xFF) shl 24)
        assertEquals(out.size - 8L, riffSize)
    }

    // ---- Video -----------------------------------------------------------------------

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = parts.fold(ByteArray(0)) { a, b -> a + b }
        val typeBytes = if (type[0] == '©') byteArrayOf(0xA9.toByte()) + type.substring(1).encodeToByteArray() else type.encodeToByteArray()
        return B().u32(8 + payload.size).raw(typeBytes).raw(payload).bytes()
    }

    /** A version-0 header box (mvhd, tkhd, mdhd): creation and modification times, then [rest]. */
    private fun timed(type: String, version: Int = 0, rest: Int = 80): ByteArray {
        val times = if (version == 0) B().u32(0x7A_BC_DE_F0).u32(0x7A_BC_DE_F1).bytes() else B().u32(0).u32(0x7A_BC_DE_F0).u32(0).u32(0x7A_BC_DE_F1).bytes()
        return box(type, byteArrayOf(version.toByte(), 0, 0, 0), times, ByteArray(rest) { 0x11 })
    }

    private fun hdlr(handler: String) = box("hdlr", ByteArray(8), handler.encodeToByteArray(), ByteArray(12), "VideoHandle\u0000".encodeToByteArray())

    /** Apple's `keys`: version and flags, a count, then each key as size, namespace `mdta`, name. */
    private fun appleKeys(name: String): ByteArray {
        val n = name.encodeToByteArray()
        return box("keys", ByteArray(4), B().u32(1).u32(8 + n.size).text("mdta").raw(n).bytes())
    }

    private val samples = ByteArray(150_000) { (it * 13 + 7).toByte() }
    private val iso6709 = "+51.5074-000.1278+011.000/".encodeToByteArray()

    private fun track(handler: String = "vide", version: Int = 0) =
        box("trak", timed("tkhd", version), box("mdia", timed("mdhd", version, rest = 12), hdlr(handler), box("minf", ByteArray(40) { 0x22 })),
            box("udta", box("smta", "SAMSUNGTRACK".encodeToByteArray())))

    private fun video(vararg extra: ByteArray, trailer: ByteArray = ByteArray(0), version: Int = 0): ByteArray {
        val moov = box("moov", timed("mvhd", version), track(version = version),
            box("udta", box("©xyz", B().u16(iso6709.size).u16(0x15C7).raw(iso6709).bytes()), box("©mak", "samsung".encodeToByteArray())),
            box("meta", ByteArray(4), appleKeys("com.apple.quicktime.make")))
        return box("ftyp", "isom".encodeToByteArray(), ByteArray(4), "isom".encodeToByteArray()) + box("mdat", samples) + moov +
            extra.fold(ByteArray(0)) { a, b -> a + b } + trailer
    }

    @Test
    fun aVideoLosesItsMetadataBoxesAndTimesAndKeepsEveryOffset() {
        val xmp = box("uuid", ByteArray(16) { 0xBE.toByte() }, "<x:xmpmeta GPSLatitude/>".encodeToByteArray())
        val input = video(xmp)
        val out = clean("video/mp4", input)
        assertEquals(input.size, out.size, "nothing moves")
        assertCarried(out, samples)
        for (gone in listOf("samsung", "SAMSUNGTRACK", "com.apple.quicktime", "GPSLatitude")) assertFalse(out.has(gone), "$gone is removed")
        assertEquals(-1, out.find(iso6709))
        assertFalse(out.has("udta"))
        assertFalse(out.has("uuid"))
        assertFalse(out.has("meta"))
        // No creation or modification time is left.
        assertEquals(-1, out.find(B().u32(0x7A_BC_DE_F0).bytes()))
        assertEquals(-1, out.find(B().u32(0x7A_BC_DE_F1).bytes()))
        // What the player needs is untouched: the track's media info and handler.
        assertCarried(out, box("minf", ByteArray(40) { 0x22 }))
        assertCarried(out, hdlr("vide"))
    }

    @Test
    fun version1TimesAreZeroedToo() {
        val out = clean("video/mp4", video(version = 1))
        assertEquals(-1, out.find(B().u32(0x7A_BC_DE_F0).bytes()))
    }

    @Test
    fun aTrailerAfterTheLastBoxIsLeftOff() {
        val trailer = "SEFHsamsung trailer SEFT".encodeToByteArray()
        val input = video(trailer = trailer)
        val out = clean("video/mp4", input)
        assertEquals(input.size - trailer.size, out.size)
        assertFalse(out.has("SEFH"))
    }

    @Test
    fun anUnknownTopLevelBoxIsBlanked() {
        val out = clean("video/mp4", video(box("abcd", "vendor stuff".encodeToByteArray())))
        assertFalse(out.has("vendor stuff"))
        assertFalse(out.has("abcd"))
    }

    @Test
    fun aTimedMetadataTrackIsRefused() {
        val moov = box("moov", timed("mvhd"), track(), track(handler = "meta"))
        val input = box("ftyp", "isom".encodeToByteArray(), ByteArray(8)) + box("mdat", samples) + moov
        val e = assertFailsWith<NotCleanedException> { clean("video/mp4", input) }
        assertEquals(VideoClean.TIMED_METADATA, e.message)
    }

    @Test
    fun aBrokenVideoIsRefused() {
        assertFailsWith<NotCleanedException> { clean("video/mp4", "not boxes at all".encodeToByteArray()) }
        val noMovie = box("ftyp", ByteArray(8)) + box("mdat", samples)
        assertFailsWith<NotCleanedException> { clean("video/mp4", noMovie) }
        val badChild = box("ftyp", ByteArray(8)) + box("mdat", samples) + box("moov", B().u32(500).text("trak").bytes())
        assertFailsWith<NotCleanedException> { clean("video/mp4", badChild) }
    }

    // ---- Types -----------------------------------------------------------------------

    @Test
    fun typesThatCannotBeCleanedAreRefusedAndHeicIsSharedAsJpeg() {
        assertFailsWith<NotCleanedException> { clean("image/gif", "GIF89a".encodeToByteArray()) }
        assertFailsWith<NotCleanedException> { clean("image/tiff", ByteArray(10)) }
        assertEquals(ShareCleaner.Method.REENCODE, ShareCleaner.methodFor("image/heic"))
        assertEquals("image/jpeg" to "jpg", ShareCleaner.sharedType("image/heic"))
        assertEquals("video/quicktime" to "mov", ShareCleaner.sharedType("video/quicktime"))
        assertEquals(ShareCleaner.Method.JPEG, ShareCleaner.methodFor("IMAGE/JPEG"))
    }
}

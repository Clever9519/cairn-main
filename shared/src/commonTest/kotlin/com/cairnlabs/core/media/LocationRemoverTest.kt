package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.Crc32
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P6.2b: location removed in place from HEIC, MP4/QuickTime, PNG, WebP and
 * TIFF, on files built here by hand. Every case checks that the file kept its
 * size and that the picture or video data came through byte for byte.
 */
class LocationRemoverTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- Building blocks -----------------------------------------------------------

    private class Bytes(val little: Boolean = false) {
        val out = ArrayList<Byte>()
        fun u8(v: Int) = apply { out += v.toByte() }
        fun u16(v: Int) = apply { if (little) { u8(v); u8(v shr 8) } else { u8(v shr 8); u8(v) } }
        fun u32(v: Int) = apply { if (little) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) } }
        fun raw(b: ByteArray) = apply { out.addAll(b.toList()) }
        fun text(s: String) = raw(s.encodeToByteArray())
        fun bytes() = out.toByteArray()
    }

    /** 51° 30' 12.34", the latitude in every GPS block here. */
    private fun latitude(little: Boolean) = Bytes(little).apply { for (v in intArrayOf(51, 1, 30, 1, 1234, 100)) u32(v) }.bytes()

    /** A TIFF header and IFD0 (Orientation 6, GPS pointer), its GPS block (LatitudeRef, Latitude), then [tail]. */
    private fun tiff(little: Boolean = true, gps: Boolean = true, tail: ByteArray = ByteArray(0)): ByteArray {
        val t = Bytes(little)
        if (little) t.u8(0x49).u8(0x49) else t.u8(0x4D).u8(0x4D)
        t.u16(42).u32(8)
        val entries = if (gps) 2 else 1
        t.u16(entries)
        t.u16(0x0112).u16(3).u32(1).u16(6).u16(0)
        val gpsIfd = 8 + 2 + 12 * entries + 4
        if (gps) t.u16(0x8825).u16(4).u32(1).u32(gpsIfd)
        t.u32(0)
        if (gps) {
            val data = gpsIfd + 2 + 12 * 2 + 4
            t.u16(2)
            t.u16(1).u16(2).u32(2).u8('N'.code).u8(0).u16(0)
            t.u16(2).u16(5).u32(3).u32(data)
            t.u32(0)
            t.raw(latitude(little))
        }
        return t.raw(tail).bytes()
    }

    private val orientationLe = byteArrayOf(0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0)

    /** Stand-in picture or video data: must come through untouched. */
    private val pixels = ByteArray(150_000) { (it * 13 + 7).toByte() }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = parts.fold(ByteArray(0)) { a, b -> a + b }
        return Bytes().u32(8 + payload.size).raw(fourcc(type)).raw(payload).bytes()
    }

    private fun fourcc(type: String): ByteArray =
        if (type.length == 4 && type[0] == '©') byteArrayOf(0xA9.toByte()) + type.substring(1).encodeToByteArray() else type.encodeToByteArray()

    private fun fullBox(type: String, version: Int, vararg parts: ByteArray) = box(type, byteArrayOf(version.toByte(), 0, 0, 0), *parts)

    private fun ftyp(brand: String) = box("ftyp", brand.encodeToByteArray(), ByteArray(4), brand.encodeToByteArray())

    private val iso6709 = "+51.5074-000.1278+011.000/".encodeToByteArray()

    private fun xyz() = box("©xyz", Bytes().u16(iso6709.size).u16(0x15C7).raw(iso6709).bytes())

    private fun xmp(gps: Boolean) = ("<x:xmpmeta><rdf:Description " + (if (gps) "exif:GPSLatitude=\"51,30.2N\"" else "xmp:Rating=\"5\"") + "/></x:xmpmeta>").encodeToByteArray()

    // ---- Running a file through both reads ------------------------------------------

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

    private class Cleaned(val bytes: ByteArray, val changed: Boolean)

    /** Plans on [input], then streams [second] (the same file unless a test changes it) through the patches. */
    private fun clean(mime: String, input: ByteArray, second: ByteArray = input): Cleaned {
        val plan = LocationRemover.plan(mime, MemorySource(input))
        try {
            val out = drain(PatchedSource(source(second), plan))
            assertEquals(input.size, out.size, "cleaned in place: the size never changes")
            return Cleaned(out, plan.changes)
        } finally {
            plan.wipe()
        }
    }

    private fun ByteArray.find(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun assertUntouched(input: ByteArray, out: ByteArray, part: ByteArray) {
        val at = input.find(part)
        assertTrue(at >= 0, "precondition")
        assertContentEquals(part, out.copyOfRange(at, at + part.size), "the data is byte for byte, at the same offset")
    }

    // ---- Videos ------------------------------------------------------------------------

    private fun video(vararg moovChildren: ByteArray, moovFirst: Boolean = false): ByteArray {
        val moov = box("moov", box("mvhd", ByteArray(100)), *moovChildren)
        val mdat = box("mdat", pixels)
        return ftyp("isom") + if (moovFirst) moov + mdat else mdat + moov
    }

    @Test
    fun androidsLocationBoxIsRenamedFreeAndZeroed() {
        val input = video(box("udta", xyz()), box("trak", box("tkhd", ByteArray(80)), box("mdia", ByteArray(40))))
        val out = clean("video/mp4", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(iso6709), "the coordinates are gone")
        assertEquals(-1, out.bytes.find(fourcc("©xyz")))
        assertTrue(out.bytes.find("free".encodeToByteArray()) > 0)
        assertUntouched(input, out.bytes, pixels)
        assertUntouched(input, out.bytes, box("trak", box("tkhd", ByteArray(80)), box("mdia", ByteArray(40))))
    }

    @Test
    fun aMovieAtTheStartWorksToo() {
        val out = clean("video/mp4", video(box("udta", xyz()), moovFirst = true))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(iso6709))
    }

    @Test
    fun aTracksLociBoxIsBlanked() {
        val loci = fullBox("loci", 0, Bytes().u16(0x15C7).text("Home").u8(0).u8(0).u32(0x12345678).u32(0x0ABCDEF0).u32(0).text("Earth").u8(0).u8(0).bytes())
        val input = video(box("trak", box("tkhd", ByteArray(80)), box("udta", loci)))
        val out = clean("video/3gpp", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(byteArrayOf(0x12, 0x34, 0x56, 0x78)))
        assertEquals(-1, out.bytes.find("Home".encodeToByteArray()))
    }

    @Test
    fun applesLocationValuesAreZeroedAndOtherValuesKept() {
        val keys = fullBox(
            "keys", 0, Bytes().u32(2).bytes(),
            Bytes().u32(8 + 36).text("mdta").text("com.apple.quicktime.location.ISO6709").bytes(),
            Bytes().u32(8 + 24).text("mdta").text("com.apple.quicktime.make").bytes(),
        )
        fun value(index: Int, v: ByteArray) = Bytes().u32(8 + 16 + v.size).u32(index)
            .raw(box("data", Bytes().u32(1).u32(0).raw(v).bytes())).bytes()
        val ilst = box("ilst", value(1, iso6709), value(2, "Apple".encodeToByteArray()))
        val meta = box("meta", fullBox("hdlr", 0, ByteArray(4), "mdta".encodeToByteArray(), ByteArray(13)), keys, ilst)
        val out = clean("video/quicktime", video(meta))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(iso6709))
        assertTrue(out.bytes.find("Apple".encodeToByteArray()) > 0, "the make is not location")
    }

    @Test
    fun xmpThatMentionsGpsIsBlankedAndOtherXmpKept() {
        val out = clean("video/mp4", video(box("udta", box("XMP_", xmp(gps = true)), box("XMP_", xmp(gps = false)))))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find("GPSLatitude".encodeToByteArray()))
        assertTrue(out.bytes.find("xmp:Rating".encodeToByteArray()) > 0)
    }

    @Test
    fun adobesXmpUuidBoxIsBlankedWhenItMentionsGps() {
        val id = byteArrayOf(
            0xBE.toByte(), 0x7A, 0xCF.toByte(), 0xCB.toByte(), 0x97.toByte(), 0xA9.toByte(), 0x42, 0xE8.toByte(),
            0x9C.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xE3.toByte(), 0xAF.toByte(), 0xAC.toByte(),
        )
        val out = clean("video/mp4", video() + box("uuid", id, xmp(gps = true)))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find("GPSLatitude".encodeToByteArray()))
    }

    @Test
    fun aVideoWithoutLocationComesThroughByteForByte() {
        val input = video(box("udta", box("©nam", ByteArray(12))))
        val out = clean("video/mp4", input)
        assertFalse(out.changed)
        assertContentEquals(input, out.bytes)
    }

    @Test
    fun quickTimesZeroTerminatedUserDataIsFine() {
        val udta = Bytes().u32(8 + xyz().size + 4).text("udta").raw(xyz()).u32(0).bytes()
        val out = clean("video/quicktime", video(udta))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(iso6709))
    }

    @Test
    fun aLargeSizedMediaDataBoxIsWalkedPast() {
        val mdat = Bytes().u32(1).text("mdat").u32(0).u32(16 + pixels.size).raw(pixels).bytes()
        val input = ftyp("isom") + mdat + box("moov", box("udta", xyz()))
        val out = clean("video/mp4", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(iso6709))
    }

    @Test
    fun aTrailerAfterTheMovieIsLeftAlone() {
        val trailer = "SEFH".encodeToByteArray() + ByteArray(3) + "SEFT".encodeToByteArray()
        val out = clean("video/mp4", video(box("udta", xyz())) + trailer)
        assertTrue(out.changed)
    }

    @Test
    fun aBoxThatOverflowsItsParentIsRefused() {
        val udta = box("udta", xyz()).also { it[3] = (it[3] + 40).toByte() } // claims more than moov holds
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", video(udta)) }
    }

    @Test
    fun somethingThatIsNotBoxesIsRefused() {
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", ByteArray(5_000) { 0x41 }) }
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", ftyp("isom") + box("mdat", pixels)) }
    }

    // ---- HEIC ----------------------------------------------------------------------------

    /** A HEIC with an Exif item and an XMP item in `mdat`, found through `iinf` and `iloc` version 0. */
    private fun heic(exifPayload: ByteArray, xmp: ByteArray, withExifLocation: Boolean = true): ByteArray {
        fun infe(id: Int, type: String, contentType: String? = null) = fullBox(
            "infe", 2,
            Bytes().u16(id).u16(0).text(type).u8(0).apply { if (contentType != null) text(contentType).u8(0) }.bytes(),
        )
        val iinf = fullBox("iinf", 0, Bytes().u16(3).bytes(), infe(1, "hvc1"), infe(2, "Exif"), infe(3, "mime", "application/rdf+xml"))
        fun iloc(exifAt: Int, xmpAt: Int): ByteArray {
            val b = Bytes().u8(0x44).u8(0x00).u16(if (withExifLocation) 2 else 1)
            if (withExifLocation) b.u16(2).u16(0).u16(1).u32(exifAt).u32(exifPayload.size)
            b.u16(3).u16(0).u16(1).u32(xmpAt).u32(xmp.size)
            return fullBox("iloc", 0, b.bytes())
        }
        val hdlr = fullBox("hdlr", 0, ByteArray(4), "pict".encodeToByteArray(), ByteArray(13))
        val head = ftyp("heic")
        val metaSize = fullBox("meta", 0, hdlr, iinf, iloc(0, 0)).size
        val mdatStart = head.size + metaSize + 8
        val meta = fullBox("meta", 0, hdlr, iinf, iloc(mdatStart, mdatStart + exifPayload.size))
        return head + meta + box("mdat", exifPayload, xmp, pixels)
    }

    private fun exifItem(tiff: ByteArray) = Bytes().u32(6).text("Exif").u16(0).raw(tiff).bytes()

    @Test
    fun aHeicsExifGpsIsClearedAndItsXmpBlanked() {
        val input = heic(exifItem(tiff()), xmp(gps = true))
        val out = clean("image/heic", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(true)), "the latitude is gone")
        assertTrue(out.bytes.find(orientationLe) > 0, "the orientation stays")
        assertEquals(-1, out.bytes.find("GPSLatitude".encodeToByteArray()))
        assertUntouched(input, out.bytes, pixels)
    }

    @Test
    fun aHeicWithoutLocationComesThroughByteForByte() {
        val input = heic(exifItem(tiff(gps = false)), xmp(gps = false))
        val out = clean("image/heic", input)
        assertFalse(out.changed)
        assertContentEquals(input, out.bytes)
    }

    @Test
    fun aHeicExifThatWillNotParseIsZeroedWhole() {
        val bad = exifItem(tiff()).also { it[10] = 0x58; it[11] = 0x58 }
        val input = heic(bad, xmp(gps = false))
        val out = clean("image/heic", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(true)))
        val at = input.find(bad)
        assertTrue(out.bytes.copyOfRange(at, at + bad.size).all { it == 0.toByte() }, "the whole item is zeroed")
    }

    @Test
    fun anExifItemWithNoLocationEntryIsRefused() {
        assertFailsWith<LocationNotRemovedException> {
            clean("image/heic", heic(exifItem(tiff()), xmp(gps = false), withExifLocation = false))
        }
    }

    @Test
    fun anExifItemInsideIdatIsClearedToo() {
        val exif = exifItem(tiff())
        val idat = box("idat", exif)
        // iloc version 1, construction method 1 (offset into idat).
        val iloc = fullBox("iloc", 1, Bytes().u8(0x44).u8(0x00).u16(1).u16(2).u16(1).u16(0).u16(1).u32(0).u32(exif.size).bytes())
        val iinf = fullBox("iinf", 0, Bytes().u16(1).bytes(), fullBox("infe", 2, Bytes().u16(2).u16(0).text("Exif").u8(0).bytes()))
        val meta = fullBox("meta", 0, fullBox("hdlr", 0, ByteArray(4), "pict".encodeToByteArray(), ByteArray(13)), iinf, iloc, idat)
        val out = clean("image/heic", ftyp("heic") + meta + box("mdat", pixels))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(true)))
        assertTrue(out.bytes.find(orientationLe) > 0)
    }

    // ---- PNG -------------------------------------------------------------------------------

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val td = type.encodeToByteArray() + data
        return Bytes().u32(data.size).raw(td).u32(Crc32.of(td).toInt()).bytes()
    }

    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun png(vararg chunks: ByteArray) =
        pngSignature + chunk("IHDR", ByteArray(13)) + chunks.fold(ByteArray(0)) { a, b -> a + b } + chunk("IDAT", pixels) + chunk("IEND", ByteArray(0))

    /** Every chunk's checksum matches its type and data. */
    private fun assertChecksums(png: ByteArray) {
        var at = 8
        while (at < png.size) {
            val length = ((png[at].toInt() and 0xFF) shl 24) or ((png[at + 1].toInt() and 0xFF) shl 16) or
                ((png[at + 2].toInt() and 0xFF) shl 8) or (png[at + 3].toInt() and 0xFF)
            val crc = Crc32.of(png, at + 4, 4 + length)
            val stored = Bytes().u32(crc.toInt()).bytes()
            assertContentEquals(stored, png.copyOfRange(at + 8 + length, at + 12 + length), "chunk at $at")
            at += 12 + length
        }
    }

    @Test
    fun aPngsExifGpsIsClearedAndItsChecksumStillMatches() {
        val input = png(chunk("eXIf", tiff()))
        val out = clean("image/png", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(true)))
        assertTrue(out.bytes.find(orientationLe) > 0)
        assertChecksums(out.bytes)
        assertUntouched(input, out.bytes, pixels)
    }

    @Test
    fun aPngsXmpWithGpsIsBlankedAndOtherTextKept() {
        val itxt = chunk("iTXt", "XML:com.adobe.xmp".encodeToByteArray() + byteArrayOf(0, 0, 0, 0, 0) + xmp(gps = true))
        val comment = chunk("tEXt", "Comment".encodeToByteArray() + byteArrayOf(0) + "hello".encodeToByteArray())
        val out = clean("image/png", png(itxt, comment))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find("GPSLatitude".encodeToByteArray()))
        assertTrue(out.bytes.find("blNk".encodeToByteArray()) > 0)
        assertTrue(out.bytes.find("hello".encodeToByteArray()) > 0)
        assertChecksums(out.bytes)
    }

    @Test
    fun aPngWithoutLocationComesThroughByteForByte() {
        val input = png(chunk("tEXt", "Comment".encodeToByteArray() + byteArrayOf(0) + "hi".encodeToByteArray()))
        val out = clean("image/png", input)
        assertFalse(out.changed)
        assertContentEquals(input, out.bytes)
    }

    @Test
    fun aPngWithNoEndIsRefused() {
        val cut = png(chunk("eXIf", tiff())).let { it.copyOf(it.size - 12) }
        assertFailsWith<LocationNotRemovedException> { clean("image/png", cut) }
    }

    // ---- WebP ------------------------------------------------------------------------------

    private fun riffChunk(type: String, data: ByteArray): ByteArray =
        Bytes(little = true).text(type).u32(data.size).raw(data).apply { if (data.size % 2 == 1) u8(0) }.bytes()

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = "WEBP".encodeToByteArray() + riffChunk("VP8X", ByteArray(10)) + riffChunk("VP8 ", pixels) + chunks.fold(ByteArray(0)) { a, b -> a + b }
        return Bytes(little = true).text("RIFF").u32(body.size).raw(body).bytes()
    }

    @Test
    fun aWebpsExifGpsIsClearedAndItsXmpBlanked() {
        val input = webp(riffChunk("EXIF", tiff()), riffChunk("XMP ", xmp(gps = true)))
        val out = clean("image/webp", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(true)))
        assertTrue(out.bytes.find(orientationLe) > 0)
        assertEquals(-1, out.bytes.find("GPSLatitude".encodeToByteArray()))
        assertUntouched(input, out.bytes, pixels)
    }

    @Test
    fun aWebpExifWithTheExifPrefixIsReadToo() {
        val out = clean("image/webp", webp(riffChunk("EXIF", "Exif".encodeToByteArray() + byteArrayOf(0, 0) + tiff(little = false))))
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(false)))
    }

    // ---- TIFF and DNG ----------------------------------------------------------------------

    @Test
    fun aTiffFilesGpsIsClearedWhereverItLies() {
        val input = tiff(little = false, tail = pixels)
        val out = clean("image/tiff", input)
        assertTrue(out.changed)
        assertEquals(-1, out.bytes.find(latitude(false)))
        assertUntouched(input, out.bytes, pixels)
    }

    @Test
    fun aBigTiffIsRefused() {
        val big = tiff().also { it[2] = 43 }
        assertFailsWith<LocationNotRemovedException> { clean("image/tiff", big) }
    }

    // ---- The second read checks it is the same file ---------------------------------------

    @Test
    fun aFileThatChangedAtALocationIsRefused() {
        val input = video(box("udta", xyz()))
        val changed = input.copyOf().also { it[input.find(iso6709) + 2] = 0x39 }
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", input, second = changed) }
    }

    @Test
    fun aFileThatGrewOrShrankIsRefused() {
        val input = video(box("udta", xyz()))
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", input, second = input + byteArrayOf(1)) }
        assertFailsWith<LocationNotRemovedException> { clean("video/mp4", input, second = input.copyOf(input.size - 1)) }
    }

    @Test
    fun gifAndJpegAreNotScannedHere() {
        assertFalse(LocationRemover.scans("image/gif"))
        assertFalse(LocationRemover.scans("image/jpeg"), "JpegLocation rewrites JPEG while streaming")
        assertTrue(LocationRemover.scans("image/heic"))
        assertTrue(LocationRemover.scans("video/mp4"))
    }
}

package com.cairnlabs.core.camera

/**
 * Photos as a phone's camera app might write them (P8.6): a JPEG and a HEIC,
 * each with a GPS latitude of 51° 30' 12.34" in its EXIF. Built by hand, the
 * same shapes as JpegLocationTest's and LocationRemoverTest's.
 */
internal object PhoneCameraFixtures {

    private class Bytes(val little: Boolean = false) {
        val out = ArrayList<Byte>()
        fun u8(v: Int) = apply { out += v.toByte() }
        fun u16(v: Int) = apply { if (little) { u8(v); u8(v shr 8) } else { u8(v shr 8); u8(v) } }
        fun u32(v: Int) = apply { if (little) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) } }
        fun raw(b: ByteArray) = apply { out.addAll(b.toList()) }
        fun text(s: String) = raw(s.encodeToByteArray())
        fun bytes() = out.toByteArray()
    }

    /** The latitude's three rationals, little-endian, as they sit in every fixture here. */
    val latitude: ByteArray = Bytes(little = true).apply { for (v in intArrayOf(51, 1, 30, 1, 1234, 100)) u32(v) }.bytes()

    /** Stand-in picture data: must come through untouched. */
    val pixels = ByteArray(60_000) { (it * 13 + 7).toByte() }

    /** A little-endian TIFF: IFD0 with Orientation 6 and a GPS pointer, then LatitudeRef and Latitude. */
    private fun tiff(): ByteArray {
        val t = Bytes(little = true)
        t.u8(0x49).u8(0x49).u16(42).u32(8)
        t.u16(2)
        t.u16(0x0112).u16(3).u32(1).u16(6).u16(0)
        val gpsIfd = 8 + 2 + 12 * 2 + 4
        t.u16(0x8825).u16(4).u32(1).u32(gpsIfd)
        t.u32(0)
        val data = gpsIfd + 2 + 12 * 2 + 4
        t.u16(2)
        t.u16(1).u16(2).u32(2).u8('N'.code).u8(0).u16(0)
        t.u16(2).u16(5).u32(3).u32(data)
        t.u32(0)
        t.raw(latitude)
        return t.bytes()
    }

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    /** SOI, an EXIF APP1 with GPS, [extra] segments, then a scan and EOI. */
    fun jpegWithGps(vararg extra: ByteArray): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            segment(0xE1, "Exif".encodeToByteArray() + byteArrayOf(0, 0) + tiff()) +
            extra.fold(ByteArray(0)) { a, b -> a + b } +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + pixels + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    /** A camera maker's APP6 segment, which the owner's setting removes (P7.4b). */
    val makerSegment: ByteArray = segment(0xE6, ByteArray(8) { 5 })

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = parts.fold(ByteArray(0)) { a, b -> a + b }
        return Bytes().u32(8 + payload.size).text(type).raw(payload).bytes()
    }

    private fun fullBox(type: String, vararg parts: ByteArray) = box(type, byteArrayOf(0, 0, 0, 0), *parts)

    /** A HEIC whose Exif item, found through `iinf` and `iloc`, carries the GPS block. */
    fun heicWithGps(): ByteArray {
        val exif = Bytes().u32(6).text("Exif").u16(0).raw(tiff()).bytes()
        fun infe(id: Int, type: String) = box("infe", byteArrayOf(2, 0, 0, 0), Bytes().u16(id).u16(0).text(type).u8(0).bytes())
        val iinf = fullBox("iinf", Bytes().u16(2).bytes(), infe(1, "hvc1"), infe(2, "Exif"))
        fun iloc(exifAt: Int) = fullBox("iloc", Bytes().u8(0x44).u8(0x00).u16(1).u16(2).u16(0).u16(1).u32(exifAt).u32(exif.size).bytes())
        val hdlr = fullBox("hdlr", ByteArray(4), "pict".encodeToByteArray(), ByteArray(13))
        val head = box("ftyp", "heic".encodeToByteArray(), ByteArray(4), "heic".encodeToByteArray())
        val metaSize = fullBox("meta", hdlr, iinf, iloc(0)).size
        val mdatStart = head.size + metaSize + 8
        return head + fullBox("meta", hdlr, iinf, iloc(mdatStart)) + box("mdat", exif, pixels)
    }

    /** The start of an MP4: a video, which the phone-camera path refuses. */
    fun video(): ByteArray = box("ftyp", "isom".encodeToByteArray(), ByteArray(4), "isom".encodeToByteArray()) + box("mdat", pixels)

    /** Where a phone-camera video says it was recorded (P8.7): ISO 6709 text in Android's `©xyz` box. */
    val coordinates: ByteArray = "+51.5074-000.1278+011.000/".encodeToByteArray()

    /**
     * A whole MP4 as a phone's camera writes one (P8.7): `ftyp`, the media
     * data, then `moov` with the location in `udta/©xyz`. [brand] is the major
     * brand; [location] false leaves the `udta` box out.
     */
    fun videoWithLocation(brand: String = "isom", location: Boolean = true): ByteArray {
        val xyz = Bytes().u32(8 + 4 + coordinates.size).u8(0xA9).text("xyz").u16(coordinates.size).u16(0x15C7).raw(coordinates).bytes()
        val track = box("trak", box("tkhd", ByteArray(80)), box("mdia", ByteArray(40)))
        val moov = if (location) box("moov", box("mvhd", ByteArray(100)), box("udta", xyz), track) else box("moov", box("mvhd", ByteArray(100)), track)
        return box("ftyp", brand.encodeToByteArray(), ByteArray(4), brand.encodeToByteArray()) + box("mdat", pixels) + moov
    }

    fun ByteArray.find(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

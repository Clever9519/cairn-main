package com.cairnlabs.core.quality

import com.cairnlabs.core.engine.v2.PhotoJpegMaker
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.share.ShareSizing
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.18: which photos may become a smaller JPEG for Drive, by their bytes. */
class PhotoBytesTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun answer(bytes: ByteArray) = PhotoBytes.answerFor(bytes.size.toLong()) { at, length ->
        bytes.copyOfRange(minOf(at, bytes.size.toLong()).toInt(), minOf(at + length, bytes.size.toLong()).toInt())
    }

    private fun u32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
    private fun ascii(s: String) = s.encodeToByteArray()

    private fun chunk(type: String, data: ByteArray = ByteArray(4)) = u32(data.size) + ascii(type) + data + ByteArray(4)
    private fun png(colour: Int, vararg before: String) =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", u32(100) + u32(100) + byteArrayOf(8, colour.toByte(), 0, 0, 0)) +
            before.fold(ByteArray(0)) { all, t -> all + chunk(t) } + chunk("IDAT", ByteArray(50)) + chunk("IEND", ByteArray(0))

    private fun webp(kind: String, flags: Int, at: Int = 20) =
        ascii("RIFF") + u32(0) + ascii("WEBP") + ascii(kind) + ByteArray(40).also { it[at - 16] = flags.toByte() }

    private fun box(type: String, data: ByteArray = ByteArray(8)) = u32(8 + data.size) + ascii(type) + data
    private fun iso(brand: String, vararg boxes: ByteArray) =
        boxes.fold(box("ftyp", ascii(brand) + u32(0) + ascii("mif1"))) { all, b -> all + b }
    private val meta = box("meta", ByteArray(60))

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()) + ByteArray(60)
    private val tiff = byteArrayOf(0x49, 0x49, 0x2A, 0) + ByteArray(60)

    /** Every photo type the vault takes in, with what becomes of a plain one. */
    private val answers = mapOf(
        "image/jpeg" to (jpeg to CopyAnswer.COPY),
        "image/png" to (png(2) to CopyAnswer.COPY),
        "image/webp" to (webp("VP8 ", 0) to CopyAnswer.COPY),
        "image/heic" to (iso("heic", meta, box("mdat")) to CopyAnswer.COPY),
        "image/heif" to (iso("mif1", meta, box("mdat")) to CopyAnswer.COPY),
        "image/avif" to (iso("avif", meta, box("mdat")) to CopyAnswer.COPY),
        "image/gif" to (ascii("GIF89a") + ByteArray(60) to CopyAnswer.AS_IT_IS),
        "image/tiff" to (tiff to CopyAnswer.AS_IT_IS), // camera RAW starts like this too
        "image/heic-sequence" to (iso("hevc", meta, box("moov")) to CopyAnswer.AS_IT_IS),
    )

    @Test
    fun everyPhotoTypeTheVaultTakesInHasAnAnswer() {
        val source = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile, "shared/src/commonMain/kotlin/com/cairnlabs/core/format/MediaSniffer.kt").readText()
        val known = Regex("\"(image/[^\"]+)\"").findAll(source).map { it.groupValues[1] }.toSet()
        assertEquals(known, answers.keys, "a photo type was added or removed: say here whether Drive gets a smaller copy of it")
        for ((mime, sample) in answers) {
            val (bytes, expected) = sample
            assertEquals(mime, MediaSniffer.sniff(bytes.copyOf(32)).mimeType)
            assertEquals(expected, answer(bytes), mime)
            // The list by name, used before a photo is opened, never leaves out one that its bytes would let through.
            assertEquals(expected == CopyAnswer.COPY, PhotoQuality.copies(mime), mime)
        }
    }

    @Test
    fun movingPicturesGoAsTheyAre() {
        assertEquals(CopyAnswer.AS_IT_IS, answer(png(6, "acTL")))
        assertEquals(CopyAnswer.AS_IT_IS, answer(webp("VP8X", 0x02)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(webp("VP8X", 0x12)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("msf1", meta)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("avis", meta)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("heic", meta, box("moov"))))
    }

    @Test
    fun whatCanBeSeeThroughIsLookedAt() {
        assertEquals(CopyAnswer.LOOK_AT_PIXELS, answer(png(6)))
        assertEquals(CopyAnswer.LOOK_AT_PIXELS, answer(png(4)))
        assertEquals(CopyAnswer.LOOK_AT_PIXELS, answer(png(3, "PLTE", "tRNS")))
        assertEquals(CopyAnswer.COPY, answer(png(3, "PLTE")))
        assertEquals(CopyAnswer.LOOK_AT_PIXELS, answer(webp("VP8X", 0x10)))
        assertEquals(CopyAnswer.COPY, answer(webp("VP8X", 0x08)))
        assertEquals(CopyAnswer.LOOK_AT_PIXELS, answer(webp("VP8L", 0x10, at = 24)))
        assertEquals(CopyAnswer.COPY, answer(webp("VP8L", 0, at = 24)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("heic", box("meta", ByteArray(20) + ascii("urn:mpeg:hevc:2015:auxid:1") + ByteArray(5)))))
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("avif", box("meta", ascii("urn:mpeg:mpegB:cicp:systems:auxiliary:alpha")))))
    }

    /** Owner, 2026-12-24: a motion photo becomes a copy of its picture. */
    @Test
    fun aMotionPhotosClipDoesNotCount() {
        val clip = iso("mp42", box("moov"), box("mdat"))
        assertEquals(CopyAnswer.COPY, answer(jpeg + clip))
        assertEquals(CopyAnswer.COPY, answer(iso("heic", meta, box("mdat")) + clip))
        assertEquals(CopyAnswer.COPY, answer(iso("heic", meta, box("mdat"), box("mpvd", clip))))
    }

    @Test
    fun damagedOrUnknownBytesGoAsTheyAre() {
        assertEquals(CopyAnswer.AS_IT_IS, answer(ByteArray(0)))
        assertEquals(CopyAnswer.AS_IT_IS, answer(ByteArray(200) { 0x55 }))
        for ((mime, sample) in answers) for (n in 0..sample.first.size) {
            // Whatever it says of a file cut short, it answers and ends.
            answer(sample.first.copyOf(n))
            assertTrue(n > 11 || mime == "image/jpeg" || answer(sample.first.copyOf(n)) == CopyAnswer.AS_IT_IS, "$mime cut at $n")
        }
        assertEquals(CopyAnswer.AS_IT_IS, answer(iso("heic", u32(2) + ascii("free"))))
        assertEquals(CopyAnswer.AS_IT_IS, answer(png(2).copyOf(40)), "no picture in it")
    }

    // ---- 48 to 200 megapixels ----

    @Test
    fun bandsCoverEveryRowOnceAndStaySmall() {
        val sizes = listOf(8000 to 6000, 6000 to 8000, 9280 to 6944, 12_000 to 9000, 16_320 to 12_240, 12_240 to 16_320, 30_000 to 1500, 101 to 99_999)
        for (quality in listOf(PhotoQuality.HIGH, PhotoQuality.SAVER)) for ((w, h) in sizes) {
            val edge = quality.longEdgeFor(w, h) ?: continue
            val (dw, dh) = ShareSizing.fit(w, h, edge)
            assertTrue(dw.toLong() * dh <= PhotoQuality.HIGH_MAX_PIXELS + dw)
            val sample = ShareSizing.sampleFor(w, h, edge)
            val bands = ShareSizing.bands(w, h, dw, dh, sample, 8_000_000)
            var next = 0
            for (b in bands) {
                assertEquals(next, b.dstTop, "$w x $h")
                assertTrue(b.dstBottom > b.dstTop)
                next = b.dstBottom
                assertTrue(b.srcTop >= 0 && b.srcBottom <= h && b.srcTop % sample == 0)
                // All that its rows are made of, and no more than its share of memory with the margins.
                assertTrue(b.srcTop.toLong() * dh <= b.dstTop.toLong() * h && b.srcBottom.toLong() * dh >= b.dstBottom.toLong() * h)
                assertTrue((w / sample).toLong() * ((b.srcBottom - b.srcTop) / sample) <= 8_000_000L + 12L * (w / sample))
            }
            assertEquals(dh, next)
        }
    }

    // ---- One photo at one level, for the page ----

    @Test
    fun aPhotoAtALevelIsTheWholePhotoOrNothing() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(photo(), source(content(20_000, 1)), content(300, 1))
        var asked = ""
        fun maker(size: Int) = PhotoJpegMaker { _, _, crop, edge, quality ->
            asked = "$crop $edge $quality"
            EditedPhoto(ByteArray(size), null, 10, 10)
        }
        assertEquals(5000, assertNotNull(atQuality(maker(5000), v, item, PhotoQuality.SAVER)).jpeg.size)
        assertTrue(asked.startsWith(com.cairnlabs.core.edit.NormRect.FULL.toString()), "not cropped")
        assertNull(atQuality(maker(20_000), v, item, PhotoQuality.SAVER), "not smaller: Drive gets the original")
        assertNull(atQuality(maker(5000), v, item, PhotoQuality.ORIGINAL))
        assertNull(atQuality({ _, _, _, _, _ -> throw OutOfMemoryError() }, v, item, PhotoQuality.HIGH))
    }
}

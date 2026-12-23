package com.cairnlabs.core.scan

import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * B&W pages as 8-bit grey PNG (P34, Sealed Scan's GrayPng): lossless, so the soft edges of the B&W look get none of
 * the blotches JPEG leaves round letters, and small, since most of a page is one white. Written in one plain form
 * (grey, 8 bits, not interlaced, one IDAT), so [ScanPdfWriter] can put the compressed rows into the PDF as they are
 * ([ScanPdfImage.Kind.GRAY8_PNG]) and the same bytes can be saved as a photo. zlib is the platform's own
 * `java.util.zip`, as for [ScanDeflate]; the iPhone will need its own.
 *
 * Plaintext: every working buffer is zeroed here, and the caller wipes the PNG once used. The deflater's own native
 * buffers are freed by [Deflater.end], not wiped (as for [ScanDeflate]).
 */
object ScanPng {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun isPng(b: ByteArray): Boolean = b.size >= 8 && (0 until 8).all { b[it] == SIGNATURE[it] }

    /** The brightness (the blue byte) of each 0xAARRGGBB pixel, which the B&W look leaves grey, as a PNG; null if it would not fit. */
    fun encode(px: IntArray, w: Int, h: Int): ByteArray? {
        require(w > 0 && h > 0 && px.size >= w * h)
        // Every row with the "Up" filter, which turns the long white runs and repeated rows into zeros.
        val raw = ByteArray((w + 1) * h)
        // zlib's worst case is a few bytes per 16 KB block over the input; this leaves far more than that.
        val packed = ByteArray(raw.size + raw.size / 100 + 1024)
        val z = Deflater(6)
        try {
            for (y in 0 until h) {
                val o = y * (w + 1)
                raw[o] = 2
                for (x in 0 until w) {
                    val v = px[y * w + x] and 0xFF
                    val up = if (y == 0) 0 else px[(y - 1) * w + x] and 0xFF
                    raw[o + 1 + x] = (v - up).toByte()
                }
            }
            z.setInput(raw)
            z.finish()
            var length = 0
            while (!z.finished() && length < packed.size) length += z.deflate(packed, length, packed.size - length)
            if (!z.finished()) return null
            return png(w, h, packed, length)
        } finally {
            z.end()
            raw.fill(0)
            packed.fill(0)
        }
    }

    /** [encode] as a page for the PDF writer; the caller wipes its data. */
    fun gray8(px: IntArray, w: Int, h: Int): ScanPdfImage? =
        encode(px, w, h)?.let { ScanPdfImage(ScanPdfImage.Kind.GRAY8_PNG, w, h, it) }

    private fun png(w: Int, h: Int, idat: ByteArray, idatLength: Int): ByteArray {
        // Signature, then IHDR (12 + 13), IDAT (12 + data) and IEND (12): written into one array of the exact size.
        val out = ByteArray(8 + 25 + 12 + idatLength + 12)
        SIGNATURE.copyInto(out, 0)
        var at = 8
        val ihdr = ByteArray(13)
        put32(ihdr, 0, w)
        put32(ihdr, 4, h)
        ihdr[8] = 8 // bits per sample
        ihdr[9] = 0 // grey
        at = chunk(out, at, "IHDR", ihdr, 13)
        at = chunk(out, at, "IDAT", idat, idatLength)
        chunk(out, at, "IEND", ByteArray(0), 0)
        return out
    }

    private fun chunk(out: ByteArray, at: Int, type: String, body: ByteArray, length: Int): Int {
        put32(out, at, length)
        for (i in 0 until 4) out[at + 4 + i] = type[i].code.toByte()
        body.copyInto(out, at + 8, 0, length)
        val crc = CRC32().apply { update(out, at + 4, 4 + length) }
        put32(out, at + 8 + length, crc.value.toInt())
        return at + 12 + length
    }

    private fun put32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v ushr 24).toByte()
        b[o + 1] = (v ushr 16).toByte()
        b[o + 2] = (v ushr 8).toByte()
        b[o + 3] = v.toByte()
    }
}

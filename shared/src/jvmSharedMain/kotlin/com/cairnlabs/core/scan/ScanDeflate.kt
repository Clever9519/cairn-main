package com.cairnlabs.core.scan

import java.util.zip.Deflater

/**
 * A Black and white page's packed bits deflated for the PDF (P32.1), with the platform's own `java.util.zip`
 * (zlib, as `/FlateDecode` wants). The result holds plaintext: the caller wipes [ScanPdfImage.data] after writing.
 * The deflater's own native buffers are freed by [Deflater.end], not wiped (as `PdfDocument`'s were, review M8).
 */
object ScanDeflate {

    /** [packed] deflated, as a [ScanPdfImage] of [width] x [height]; null if it would not fit (it always should). */
    fun gray1(packed: ByteArray, width: Int, height: Int): ScanPdfImage? {
        // zlib's worst case is a few bytes per 16 KB block over the input; this leaves far more than that.
        val out = ByteArray(packed.size + packed.size / 100 + 1024)
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(packed)
            deflater.finish()
            var length = 0
            while (!deflater.finished() && length < out.size) {
                length += deflater.deflate(out, length, out.size - length)
            }
            if (!deflater.finished()) {
                out.fill(0)
                return null
            }
            return ScanPdfImage(ScanPdfImage.Kind.GRAY1_FLATE, width, height, out, 0, length)
        } finally {
            deflater.end()
        }
    }
}

package com.cairnlabs.core.scan

import com.cairnlabs.core.io.ByteSink
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** P34: B&W pages as 8-bit grey PNG (Sealed Scan's GrayPngTest, rewired to Cairn's writer). */
class ScanPngTest {
    private fun page(w: Int, h: Int) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val v = if ((x / 7 + y / 5) % 3 == 0) 0 else if (x % 11 == 0) 128 else 255
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }

    @Test
    fun aGreyPageComesBackExactly() {
        val w = 123
        val h = 77
        val px = page(w, h)
        val png = assertNotNull(ScanPng.encode(px, w, h))
        assertTrue(ScanPng.isPng(png))
        val back = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(w, back.width)
        assertEquals(h, back.height)
        for (y in 0 until h) for (x in 0 until w) assertEquals(px[y * w + x] and 0xFF, back.raster.getSample(x, y, 0), "pixel $x,$y")
    }

    @Test
    fun aPngPageGoesIntoThePdfLosslessly() {
        val w = 64
        val h = 90
        val px = page(w, h)
        val image = assertNotNull(ScanPng.gray8(px, w, h))
        assertEquals(ScanPdfImage.Kind.GRAY8_PNG, image.kind)
        val rows = assertNotNull(ScanPngRows.find(image.data))
        assertEquals(w to h, rows.width to rows.height)
        val out = ByteArrayOutputStream()
        val writer = ScanPdfWriter(ByteSink { b, o, l -> out.write(b, o, l) }, 1)
        writer.begin()
        writer.addPage(image, 64, 90)
        writer.finish()
        val bytes = out.toByteArray()
        val pdf = String(bytes, Charsets.ISO_8859_1)
        assertTrue("/Width 64 /Height 90 /ColorSpace /DeviceGray /BitsPerComponent 8" in pdf)
        assertTrue("/Predictor 15 /Colors 1 /BitsPerComponent 8 /Columns 64" in pdf)
        assertTrue("/DCTDecode" !in pdf)
        // The stream inflates to the PNG's filtered rows, which undo to exactly the page's greys.
        val start = pdf.indexOf("stream\n", pdf.indexOf("/Subtype /Image")) + "stream\n".length
        val length = pdf.substringAfter("/Columns 64 >> /Length ").substringBefore(' ').toInt()
        val inflater = Inflater()
        inflater.setInput(bytes, start, length)
        val raw = ByteArray((w + 1) * h)
        assertEquals(raw.size, inflater.inflate(raw))
        assertTrue(inflater.finished())
        inflater.end()
        val grey = IntArray(w * h)
        for (y in 0 until h) {
            assertEquals(2, raw[y * (w + 1)].toInt(), "row $y uses the Up filter")
            for (x in 0 until w) {
                val up = if (y == 0) 0 else grey[(y - 1) * w + x]
                grey[y * w + x] = (raw[y * (w + 1) + 1 + x] + up) and 0xFF
            }
        }
        assertContentEquals(IntArray(w * h) { px[it] and 0xFF }, grey)
    }
}

package com.cairnlabs.core.scan

import com.cairnlabs.core.io.ByteSink
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P32.1: a real two-page scan PDF from the writer, a JPEG page and (P34) a B&W page as an 8-bit grey PNG, as Android
 * makes them (Android's JPEG encoder is stood in for by the JDK's at the same quality), with a watermark. It is left in
 * `shared/build/scan-pdf-check/scan.pdf` to open in a reader.
 */
class ScanPdfJvmTest {

    /** A page of paper with lines of dark "words" and some sensor noise, 1,654 x 2,339 (High) unless sized. */
    private fun paper(width: Int = 1654, height: Int = 2339): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val random = Random(18)
        val g = image.createGraphics()
        g.color = Color(236, 232, 224)
        g.fillRect(0, 0, width, height)
        g.color = Color(30, 30, 40)
        var y = 160
        while (y < height - 160) {
            var x = 140
            while (x < width - 200) {
                val word = 30 + random.nextInt(120)
                g.fillRect(x, y, word, 22)
                x += word + 18
            }
            y += 48
        }
        g.dispose()
        for (i in 0 until width * height / 8) {
            val px = random.nextInt(width)
            val py = random.nextInt(height)
            val c = image.getRGB(px, py)
            val d = random.nextInt(-6, 7)
            val r = ((c shr 16 and 0xFF) + d).coerceIn(0, 255)
            val gg = ((c shr 8 and 0xFF) + d).coerceIn(0, 255)
            val b = ((c and 0xFF) + d).coerceIn(0, 255)
            image.setRGB(px, py, (r shl 16) or (gg shl 8) or b)
        }
        return image
    }

    private fun jpeg(image: BufferedImage, quality: Int): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            val param = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = quality / 100f
            }
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }

    /** The page with [look] applied, as the phone's render does after flattening. */
    private fun looked(image: BufferedImage, look: CleanUp): IntArray {
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        ScanFilters.apply(look, pixels, image.width, image.height)
        return pixels
    }

    private fun toImage(pixels: IntArray, width: Int, height: Int): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, width, height, pixels, 0, width) }

    /** A page as the PDF stores it: an 8-bit grey PNG for B&W (P34), a JPEG for every other look. */
    private fun encoded(image: BufferedImage, look: CleanUp): Int {
        val pixels = looked(image, look)
        return if (look == CleanUp.BLACK_WHITE) {
            assertNotNull(ScanPng.encode(pixels, image.width, image.height)).size
        } else {
            jpeg(toImage(pixels, image.width, image.height), ScanPdfWriter.JPEG_QUALITY).size
        }
    }

    @Test
    fun twoPagesMakeASmallPdfThatOpens() {
        val page = paper()
        val colour = jpeg(page, ScanPdfWriter.JPEG_QUALITY)
        val gray = assertNotNull(ScanPng.gray8(looked(page, CleanUp.BLACK_WHITE), page.width, page.height))

        val out = ByteArrayOutputStream()
        val writer = ScanPdfWriter(ByteSink { b, o, l -> out.write(b, o, l) }, 2, watermark = "Copy for KYC only")
        writer.begin()
        val (w, h) = 595 to 842
        writer.addPage(ScanPdfImage(ScanPdfImage.Kind.JPEG_RGB, page.width, page.height, colour), w, h)
        writer.addPage(gray, w, h)
        writer.finish()
        val pdf = out.toByteArray()

        val dir = File("build/scan-pdf-check").apply { mkdirs() }
        File(dir, "scan.pdf").writeBytes(pdf)

        // Two pages that PdfDocument stored in megabytes each are well under one together.
        assertTrue(pdf.size < 1_000_000, "the PDF is ${pdf.size} bytes")
        assertTrue(gray.length < ScanEstimate.BLACK_WHITE_PAGE_BYTES, "the B&W page is ${gray.length} bytes")
        assertTrue(colour.size < ScanEstimate.COLOUR_PAGE_BYTES, "the colour page is ${colour.size} bytes")
    }

    /**
     * P34: the estimate stays above the real size for every look at both qualities (B&W is now 8-bit grey, larger
     * than one bit a pixel was). Standard is the page at 1,654 px on its long side, High at 2,339.
     */
    @Test
    fun everyLookAtEitherQualityStaysUnderTheEstimate() {
        val sizes = mapOf(ScanQuality.STANDARD to paper(1170, 1654), ScanQuality.HIGH to paper(1654, 2339))
        val report = StringBuilder()
        for ((quality, page) in sizes) {
            for (look in CleanUp.entries) {
                val bytes = encoded(page, look)
                report.append("$quality $look $bytes\n")
                val estimate = ScanEstimate.bytes(listOf(look), quality)
                assertTrue(bytes < estimate, "$quality $look is $bytes bytes, over the estimate of $estimate")
            }
        }
        // The drawn photos, as the phone holds them (2,339 px on the long side), flattened and cleaned at each size.
        for (photo in listOf(ScanPageFixtures.letter(1754, 2339), ScanPageFixtures.picture(1754, 2339), ScanPageFixtures.pinkForm(2339, 1754))) {
            for (quality in listOf(ScanQuality.STANDARD, ScanQuality.HIGH)) {
                for (look in CleanUp.entries) {
                    val page = ScanRender.render(photo.img, photo.quad, CleanUp.ORIGINAL, quality.longSide)
                    val bytes = encoded(toImage(page.px, page.width, page.height), look)
                    report.append("${photo.name} $quality $look $bytes\n")
                    val estimate = ScanEstimate.bytes(listOf(look), quality)
                    assertTrue(bytes < estimate, "${photo.name} $quality $look is $bytes bytes, over the estimate of $estimate")
                }
            }
        }
        println(report)
    }
}

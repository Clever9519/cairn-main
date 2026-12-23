package com.cairnlabs.core.scan

import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P34: the fallback page finder on drawn frames (Sealed Scan's EdgeDetectorTest, rewired; its geometry test is in ScanGeometryTest). */
class ScanEdgesTest {
    private val w = 640
    private val h = 480

    private fun render(sheet: ScanQuad?, bg: Int, paper: Int, noise: Int = 10, seed: Int = 1, clutter: Boolean = false): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        // A desk with a soft light falloff.
        for (y in 0 until h) {
            val v = (bg + 20 * (y.toFloat() / h - 0.5f)).toInt().coerceIn(0, 255)
            g.color = Color(v, v, v); g.drawLine(0, y, w, y)
        }
        if (clutter) {
            g.color = Color(bg + 30, bg + 30, bg + 30); g.fillOval(520, 20, 90, 80)
            g.color = Color(30, 30, 30); g.stroke = BasicStroke(6f); g.drawLine(40, 440, 200, 400)
        }
        if (sheet != null) {
            val s = sheet.scaled(w.toFloat(), h.toFloat())
            val path = Path2D.Float().apply {
                moveTo(s.topLeft.x, s.topLeft.y); lineTo(s.topRight.x, s.topRight.y); lineTo(s.bottomRight.x, s.bottomRight.y); lineTo(s.bottomLeft.x, s.bottomLeft.y); closePath()
            }
            g.color = Color(paper, paper, paper); g.fill(path)
            // Text lines inside the sheet.
            g.clip = path
            g.color = Color(40, 40, 40)
            val minY = minOf(s.topLeft.y, s.topRight.y).toInt() + 30
            val maxY = maxOf(s.bottomLeft.y, s.bottomRight.y).toInt() - 30
            val minX = minOf(s.topLeft.x, s.bottomLeft.x).toInt(); val maxX = maxOf(s.topRight.x, s.bottomRight.x).toInt()
            val left = minX + (maxX - minX) / 7; val right = maxX - (maxX - minX) / 6
            var y = minY
            var k = 0
            while (y < maxY) { g.fillRect(left, y, right - left - (k % 3) * 40, 4); y += 18; k++ }
            g.clip = null
        }
        g.dispose()
        val r = Random(seed)
        val px = ByteArray(w * h)
        img.raster.getDataElements(0, 0, w, h, px)
        for (i in px.indices) px[i] = ((px[i].toInt() and 0xFF) + r.nextInt(-noise, noise + 1)).coerceIn(0, 255).toByte()
        return px
    }

    private fun assertNear(expected: ScanQuad, got: ScanQuad?, tol: Float = 0.025f) {
        assertNotNull(got, "no sheet found")
        for (i in 0..3) {
            val d = ScanMath.dist(expected.corner(i), got.corner(i))
            assertTrue(d < tol, "corner $i off by $d: expected ${expected.corner(i)}, got ${got.corner(i)}")
        }
    }

    private val tilted = ScanQuad(ScanPoint(0.22f, 0.12f), ScanPoint(0.74f, 0.08f), ScanPoint(0.80f, 0.88f), ScanPoint(0.18f, 0.92f))

    @Test fun findsTiltedSheetOnDarkDesk() {
        assertNear(tilted, ScanEdges.detect(render(tilted, 70, 225), w, h)?.quad)
    }

    @Test fun findsSheetWithClutterAround() {
        assertNear(tilted, ScanEdges.detect(render(tilted, 80, 230, clutter = true), w, h)?.quad)
    }

    @Test fun findsLowContrastSheet() {
        assertNear(tilted, ScanEdges.detect(render(tilted, 150, 205, noise = 6), w, h)?.quad)
    }

    @Test fun findsSheetPastTheFrameEdge() {
        val big = ScanQuad(ScanPoint(0f, 0.05f), ScanPoint(0.85f, 0f), ScanPoint(0.9f, 1f), ScanPoint(0f, 1f))
        val found = ScanEdges.detect(render(big, 60, 220), w, h)?.quad
        assertNear(big, found, 0.04f)
    }

    @Test fun findsSheetInARowStridedBuffer() {
        val px = render(tilted, 70, 225)
        val stride = w + 64
        val padded = ByteArray(stride * h)
        for (y in 0 until h) System.arraycopy(px, y * w, padded, y * stride, w)
        assertNear(tilted, ScanEdges.detect(padded, w, h, stride)?.quad)
    }

    @Test fun findsNothingOnAnEmptyDesk() {
        assertNull(ScanEdges.detect(render(null, 90, 0), w, h))
    }

    @Test fun findsNothingForATinySheet() {
        val tiny = ScanQuad(ScanPoint(0.45f, 0.45f), ScanPoint(0.55f, 0.45f), ScanPoint(0.55f, 0.55f), ScanPoint(0.45f, 0.55f))
        assertNull(ScanEdges.detect(render(tiny, 70, 225), w, h))
    }
}

package com.cairnlabs.core.smart.face

import com.cairnlabs.core.scan.ScanArgb
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Face alignment (faces, 2026-12-25) against a reference: `testvectors/smart-faces/align.txt` holds Grace Hopper's five
 * points (in a 517 × 606 picture) and the transform made from them by Umeyama's method in NumPy; `align-crop.bin` the
 * 112 × 112 RGB crop of a made-up picture under that transform, which matched `cv2.warpAffine` (bilinear, black outside)
 * exactly. The picture is the formula below, so nothing large is stored.
 */
class FaceAlignTest {
    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-faces")

    private fun picture(): ScanArgb {
        val w = 517
        val h = 606
        return ScanArgb(IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val r = (x * 7 + y * 3) % 256; val g = (x * x / 7 + y * 5) % 256; val b = (x * y / 11) % 256
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }, w, h)
    }

    @Test
    fun theTransformAndTheCropMatchTheReference() {
        val lines = File(dir, "align.txt").readLines()
        val points = lines[0].trim().split(' ').map { it.toFloat() }.toFloatArray()
        val want = lines[1].trim().split(' ').map { it.toDouble() }
        val m = FaceAlign.similarity(points)
        for (k in 0 until 6) assertTrue(abs(m[k] - want[k]) < 1e-4 * maxOf(1.0, abs(want[k])), "m[$k] ${m[k]} vs ${want[k]}")
        val got = FaceAlign.sample(picture(), m)
        val ref = File(dir, "align-crop.bin").readBytes()
        assertEquals(FaceAlign.SIZE * FaceAlign.SIZE * 3, ref.size)
        var worst = 0f
        for (i in ref.indices) worst = maxOf(worst, abs(Math.round(got[i]) - (ref[i].toInt() and 0xFF)).toFloat())
        assertTrue(worst <= 1f, "the crop is within one level of the reference everywhere ($worst)")
    }

    @Test
    fun theTemplateMapsOntoItselfAndAScaledTurnedFaceComesBack() {
        val template = FaceAlign.TEMPLATE.map { it.toFloat() }.toFloatArray()
        val id = FaceAlign.similarity(template)
        for ((k, want) in listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0).withIndex()) assertTrue(kotlin.math.abs(id[k] - want) < 1e-4, "id[$k] = ${id[k]}")
        // The template turned 30°, made three times larger and moved: the transform undoes it exactly.
        val c = Math.cos(Math.PI / 6); val s = Math.sin(Math.PI / 6)
        val moved = FloatArray(10) { k ->
            val x = FaceAlign.TEMPLATE[k - k % 2]; val y = FaceAlign.TEMPLATE[k - k % 2 + 1]
            (if (k % 2 == 0) 3 * (c * x - s * y) + 200 else 3 * (s * x + c * y) + 80).toFloat()
        }
        val m = FaceAlign.similarity(moved)
        for (i in 0 until 5) {
            val x = m[0] * moved[2 * i] + m[1] * moved[2 * i + 1] + m[2]
            val y = m[3] * moved[2 * i] + m[4] * moved[2 * i + 1] + m[5]
            assertTrue(hypot(x - FaceAlign.TEMPLATE[2 * i], y - FaceAlign.TEMPLATE[2 * i + 1]) < 1e-3)
        }
    }

    @Test
    fun theCropIsChannelsFirstRgbFromMinusOneToOne() {
        // A white picture: inside is 1 in every channel; a corner far outside is black, so −1.
        val img = ScanArgb(IntArray(200 * 200) { 0xFFFFFFFF.toInt() }, 200, 200)
        val m = doubleArrayOf(1.0, 0.0, -40.0, 0.0, 1.0, -40.0)
        val crop = FaceAlign.crop(img, m)
        val plane = FaceAlign.SIZE * FaceAlign.SIZE
        assertEquals(3 * plane, crop.size)
        assertEquals(1f, crop[50 * FaceAlign.SIZE + 50], 1e-6f)
        assertEquals(1f, crop[2 * plane + 50 * FaceAlign.SIZE + 50], 1e-6f)
        val far = FaceAlign.crop(img, doubleArrayOf(1.0, 0.0, 500.0, 0.0, 1.0, 500.0))
        assertTrue(far.all { it == -1f })
    }

    @Test
    fun aFaceCropIsASquareAroundTheBox() {
        val face = FaceRef(com.cairnlabs.core.format.ObjectId.of(ByteArray(16)), 0, 16384, 16384, 32768, 16384, 95, FloatArray(FaceData.DIM))
        val sq = FaceCrop.square(face, 400, 200)
        // Box 200 × 50 at (100, 50) in a 400 × 200 picture: 300 would not fit, so the shorter side, 200, moved in from the top.
        assertEquals(listOf(100f, 0f, 200f), sq.map { kotlin.math.round(it) })
        // Drawn larger than it is, the edge rows sample just outside the picture: no black there.
        val out = IntArray(512 * 512)
        FaceCrop.draw(ScanArgb(IntArray(400 * 200) { 0xFF102030.toInt() }, 400, 200), sq, out, 512)
        assertTrue(out.all { it == 0xFF102030.toInt() })
    }
}

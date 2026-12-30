package com.cairnlabs.core.smart.face

import com.cairnlabs.core.scan.ScanArgb
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * YuNet's decoding (faces, 2026-12-25) against references: `testvectors/smart-faces/yunet-raw.bin` holds the model's
 * outputs for Grace Hopper and the FudanPed picture (every place scoring 0.3 or more; the rest are zero, which no
 * decoding keeps), and `yunet-expected.txt` the faces OpenCV's `cv2.FaceDetectorYN` 5.1 found in the same inputs, at a
 * score of 0.6 and NMS 0.3 (a script outside the repo; see the README).
 */
class FaceDetectTest {
    private val dir = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-faces")

    private fun outputs(): List<YuNetOutputs> {
        val b = ByteBuffer.wrap(File(dir, "yunet-raw.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return List(b.int) {
            val places = YuNet.STRIDES.map { s -> (YuNet.SIDE / s) * (YuNet.SIDE / s) }
            val cls = places.map { FloatArray(it) }; val obj = places.map { FloatArray(it) }
            val bbox = places.map { FloatArray(it * 4) }; val kps = places.map { FloatArray(it * 10) }
            repeat(b.int) {
                val s = YuNet.STRIDES.indexOf(b.get().toInt() and 0xFF)
                val i = b.int
                cls[s][i] = b.float
                obj[s][i] = b.float
                for (k in 0 until 4) bbox[s][i * 4 + k] = b.float
                for (k in 0 until 10) kps[s][i * 10 + k] = b.float
            }
            YuNetOutputs(cls, obj, bbox, kps)
        }
    }

    @Test
    fun decodingMatchesOpenCv() {
        val expected = File(dir, "yunet-expected.txt").readLines().filter { it.isNotBlank() }.map { l -> l.trim().split(' ').map { it.toDouble() } }
        val outs = outputs()
        for ((n, out) in outs.withIndex()) {
            val want = expected.filter { it[0].toInt() == n }
            val got = YuNet.decode(out, threshold = 0.6f)
            assertEquals(want.size, got.size, "picture $n: faces")
            for ((w, d) in want.zip(got)) {
                assertTrue(abs(w[1] - d.score) < 1e-5, "score ${d.score} vs ${w[1]}")
                val box = listOf(d.x, d.y, d.w, d.h)
                for (k in 0 until 4) assertTrue(abs(w[2 + k] - box[k]) < 2e-3, "box $k: ${box[k]} vs ${w[2 + k]}")
                for (k in 0 until 10) assertTrue(abs(w[6 + k] - d.landmarks[k]) < 2e-3, "point $k")
            }
        }
        // Grace Hopper: one face, her right eye (on the left as seen) first, as ArcFace's template has it.
        val gh = YuNet.decode(outs[0]).single()
        assertTrue(gh.landmarks[0] < gh.landmarks[2] && gh.landmarks[4] in gh.landmarks[0]..gh.landmarks[2])
        // At the app's own 0.8, the far, small pedestrian (0.78) is left out; the others stay.
        assertEquals(3, YuNet.decode(outs[1]).size)
        assertTrue(YuNet.decode(outs[1]).all { it.score >= YuNet.KEEP_SCORE })
    }

    @Test
    fun overlappingFacesKeepTheBest() {
        val places = YuNet.STRIDES.map { s -> (YuNet.SIDE / s) * (YuNet.SIDE / s) }
        val out = YuNetOutputs(places.map { FloatArray(it) }, places.map { FloatArray(it) }, places.map { FloatArray(it * 4) }, places.map { FloatArray(it * 10) })
        // Two neighbours at stride 32 describing the same face, and one far away.
        for ((i, score) in listOf(0 to 0.95f, 1 to 0.9f, 300 to 0.85f)) {
            out.cls[2][i] = score * score
            out.obj[2][i] = 1f
            out.bbox[2][i * 4 + 0] = if (i == 1) -0.5f else 0.5f
            out.bbox[2][i * 4 + 1] = 0.5f
        }
        val got = YuNet.decode(out)
        assertEquals(2, got.size)
        assertEquals(0.95f, got[0].score, 1e-5f)
        assertEquals(0.85f, got[1].score, 1e-5f)
        // A box from stride 32 at place (0, 0), offset 0.5 and log sizes 0: centred at 16, 32 wide, so from 0.
        assertEquals(32f, got[0].w, 1e-4f)
        assertEquals(0f, got[0].x, 1e-4f)
        assertEquals(0f, got[0].y, 1e-4f)
    }

    @Test
    fun theInputIsLetterboxedTopLeftInBgr() {
        // 4 × 2 pixels: left half red, right half blue. Scaled by 160 to 640 × 320, the rest black.
        val img = ScanArgb(IntArray(8) { if (it % 4 < 2) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }, 4, 2)
        val boxed = YuNet.prepare(img)
        assertEquals(160f, boxed.scaleX)
        assertEquals(160f, boxed.scaleY)
        val plane = YuNet.SIDE * YuNet.SIDE
        fun at(c: Int, x: Int, y: Int) = boxed.input[c * plane + y * YuNet.SIDE + x]
        // Channel 0 is blue, channel 2 red (OpenCV's order), from 0 to 255.
        assertEquals(255f, at(2, 10, 10)); assertEquals(0f, at(0, 10, 10))
        assertEquals(255f, at(0, 630, 10)); assertEquals(0f, at(2, 630, 10))
        for (c in 0 until 3) assertEquals(0f, at(c, 320, 400), "below the picture is black")
    }
}

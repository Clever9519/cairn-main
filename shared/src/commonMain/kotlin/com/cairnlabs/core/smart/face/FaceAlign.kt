package com.cairnlabs.core.smart.face

import com.cairnlabs.core.scan.ScanArgb
import kotlin.math.floor

/**
 * A face turned and scaled onto ArcFace's 112 × 112 template, as InsightFace does for AuraFace: the similarity transform
 * (scale, turn, shift; no mirror) that best maps the five points found onto the template's, by least squares (the
 * same as Umeyama's for points in a plane), then bilinear sampling from the decoded picture. A sample that falls
 * outside the picture is black.
 */
object FaceAlign {
    const val SIZE = 112

    /** ArcFace's template: right eye, left eye (as seen), nose tip, mouth corners. */
    val TEMPLATE = doubleArrayOf(38.2946, 51.6963, 73.5318, 51.5014, 56.0252, 71.7366, 41.5493, 92.3655, 70.7299, 92.2041)

    /**
     * The transform from the picture to the template for five points [landmarks] (x, y pairs in the picture), as
     * `[a, -b, tx, b, a, ty]`: template = [[a, -b], [b, a]] × picture + t.
     */
    fun similarity(landmarks: FloatArray): DoubleArray {
        require(landmarks.size == 10)
        var msx = 0.0; var msy = 0.0; var mdx = 0.0; var mdy = 0.0
        for (i in 0 until 5) {
            msx += landmarks[2 * i]; msy += landmarks[2 * i + 1]
            mdx += TEMPLATE[2 * i]; mdy += TEMPLATE[2 * i + 1]
        }
        msx /= 5; msy /= 5; mdx /= 5; mdy /= 5
        var num1 = 0.0; var num2 = 0.0; var den = 0.0
        for (i in 0 until 5) {
            val sx = landmarks[2 * i] - msx; val sy = landmarks[2 * i + 1] - msy
            val dx = TEMPLATE[2 * i] - mdx; val dy = TEMPLATE[2 * i + 1] - mdy
            num1 += sx * dx + sy * dy
            num2 += sx * dy - sy * dx
            den += sx * sx + sy * sy
        }
        if (den <= 0.0) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        val a = num1 / den
        val b = num2 / den
        return doubleArrayOf(a, -b, mdx - (a * msx - b * msy), b, a, mdy - (b * msx + a * msy))
    }

    /** The crop for [m] as AuraFace takes it: 1 × 3 × 112 × 112, RGB, each (v − 127.5) / 127.5. The caller zero-fills it. */
    fun crop(img: ScanArgb, m: DoubleArray): FloatArray {
        val pixels = sample(img, m)
        val out = FloatArray(pixels.size)
        val plane = SIZE * SIZE
        for (i in 0 until plane) for (c in 0 until 3) out[c * plane + i] = (pixels[i * 3 + c] - 127.5f) / 127.5f
        pixels.fill(0f)
        return out
    }

    /** The 112 × 112 picture for [m], RGB, rows first, three numbers per pixel from 0 to 255. */
    fun sample(img: ScanArgb, m: DoubleArray): FloatArray {
        val a = m[0]; val b = m[3]; val tx = m[2]; val ty = m[5]
        val det = a * a + b * b
        val out = FloatArray(SIZE * SIZE * 3)
        if (det <= 0.0) return out
        // The inverse of [[a, -b], [b, a]] is [[a, b], [-b, a]] / det.
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val dx = x - tx; val dy = y - ty
            val sx = (a * dx + b * dy) / det
            val sy = (-b * dx + a * dy) / det
            val x0 = floor(sx).toInt(); val y0 = floor(sy).toInt()
            val fx = (sx - x0).toFloat(); val fy = (sy - y0).toFloat()
            val at = (y * SIZE + x) * 3
            for (c in 0 until 3) {
                val shift = 16 - 8 * c
                fun ch(px: Int, py: Int): Float =
                    if (px < 0 || py < 0 || px >= img.width || py >= img.height) 0f else ((img.px[py * img.width + px] shr shift) and 0xFF).toFloat()
                out[at + c] = (ch(x0, y0) * (1 - fx) + ch(x0 + 1, y0) * fx) * (1 - fy) + (ch(x0, y0 + 1) * (1 - fx) + ch(x0 + 1, y0 + 1) * fx) * fy
            }
        }
        return out
    }
}

package com.cairnlabs.core.smart.face

import com.cairnlabs.core.scan.ScanArgb
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One face YuNet found, in the 640 × 640 input: its box, its five points (eyes, nose tip, mouth corners) and its score. */
class Detection(val score: Float, val x: Float, val y: Float, val w: Float, val h: Float, val landmarks: FloatArray)

/**
 * YuNet's raw outputs for one input, for each stride (8, 16, 32) in that order: `cls` and `obj` one number per place,
 * `bbox` four and `kps` ten. The arrays are the caller's.
 */
class YuNetOutputs(val cls: List<FloatArray>, val obj: List<FloatArray>, val bbox: List<FloatArray>, val kps: List<FloatArray>)

/**
 * The face finder: OpenCV Zoo's YuNet (2023mar, MIT), as OpenCV's `FaceDetectorYN` runs it. The input is fixed at
 * 640 × 640: the picture is scaled so its longer side is 640 and put at the top left, the rest black (as OpenCV pads at
 * the bottom and right), in BGR order from 0 to 255. The decoding is OpenCV's for this model, checked against
 * `cv2.FaceDetectorYN` on the test pictures (FaceDetectTest).
 */
object YuNet {
    const val SIDE = 640
    val STRIDES = intArrayOf(8, 16, 32)

    /** A face is kept from this score; grouping takes only those of [FaceGrouping.MIN_SCORE] or more. */
    const val KEEP_SCORE = 0.8f
    const val NMS = 0.3f
    const val TOP_K = 5000

    /** The input, and the scales from the picture to it (input x = picture x × [scaleX], and so for y). */
    class Letterbox(val input: FloatArray, val scaleX: Float, val scaleY: Float)

    /** [img] as the model's input (1 × 3 × 640 × 640, channels first). Bilinear, sampled at pixel centres. */
    fun prepare(img: ScanArgb): Letterbox {
        val scale = SIDE.toFloat() / maxOf(img.width, img.height)
        val rw = (img.width * scale).roundToInt().coerceIn(1, SIDE)
        val rh = (img.height * scale).roundToInt().coerceIn(1, SIDE)
        val out = FloatArray(3 * SIDE * SIDE)
        val plane = SIDE * SIDE
        val sx = rw.toFloat() / img.width
        val sy = rh.toFloat() / img.height
        for (y in 0 until rh) {
            val fyAt = ((y + 0.5f) / sy - 0.5f).coerceIn(0f, img.height - 1f)
            val y0 = fyAt.toInt(); val y1 = minOf(y0 + 1, img.height - 1); val fy = fyAt - y0
            for (x in 0 until rw) {
                val fxAt = ((x + 0.5f) / sx - 0.5f).coerceIn(0f, img.width - 1f)
                val x0 = fxAt.toInt(); val x1 = minOf(x0 + 1, img.width - 1); val fx = fxAt - x0
                val p00 = img.px[y0 * img.width + x0]; val p01 = img.px[y0 * img.width + x1]
                val p10 = img.px[y1 * img.width + x0]; val p11 = img.px[y1 * img.width + x1]
                // B, G, R: OpenCV's order.
                for (c in 0 until 3) {
                    val shift = 8 * c
                    fun ch(p: Int) = ((p shr shift) and 0xFF).toFloat()
                    out[c * plane + y * SIDE + x] = (ch(p00) * (1 - fx) + ch(p01) * fx) * (1 - fy) + (ch(p10) * (1 - fx) + ch(p11) * fx) * fy
                }
            }
        }
        return Letterbox(out, sx, sy)
    }

    /** The faces in [out] of at least [threshold], after non-maximum suppression at [nms], best first. */
    fun decode(out: YuNetOutputs, threshold: Float = KEEP_SCORE, nms: Float = NMS): List<Detection> {
        val found = ArrayList<Detection>()
        for ((s, stride) in STRIDES.withIndex()) {
            val cols = SIDE / stride
            val cls = out.cls[s]; val obj = out.obj[s]; val bbox = out.bbox[s]; val kps = out.kps[s]
            for (i in cls.indices) {
                val score = sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                if (score < threshold) continue
                val r = i / cols
                val c = i % cols
                val cx = (c + bbox[i * 4]) * stride
                val cy = (r + bbox[i * 4 + 1]) * stride
                val w = exp(bbox[i * 4 + 2]) * stride
                val h = exp(bbox[i * 4 + 3]) * stride
                val lm = FloatArray(10) { k -> ((if (k % 2 == 0) c else r) + kps[i * 10 + k]) * stride }
                found += Detection(score, cx - w / 2, cy - h / 2, w, h, lm)
            }
        }
        val sorted = found.sortedByDescending { it.score }.take(TOP_K)
        val kept = ArrayList<Detection>()
        for (d in sorted) if (kept.all { iou(it, d) <= nms }) kept += d
        return kept
    }

    private fun iou(a: Detection, b: Detection): Float {
        val iw = maxOf(0f, minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x))
        val ih = maxOf(0f, minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y))
        val inter = iw * ih
        val union = a.w * a.h + b.w * b.h - inter
        return if (union > 0f) inter / union else 0f
    }
}

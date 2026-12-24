package com.cairnlabs.core.scan

import kotlin.math.abs

/**
 * Finds the page in a photo or a camera frame (from Sealed Scan's PageFinder, P34):
 *
 * 1. The corner model ([CornerModel], through [net]) looks at the whole picture and says where the four
 *    corners are. It learned from thousands of real photos, so it finds white paper on a
 *    white desk, a sheet held in a hand, or a page on a busy table, where looking for
 *    bright shapes fails.
 * 2. [ScanEdgeSnap] then moves each side onto the paper's real edge on a sharper copy, in
 *    colour as well as brightness, so corners land within a pixel or two instead of the
 *    model's 15 to 30.
 * 3. With no model (none on this phone, not loaded yet, or it failed) the brightness-based
 *    [ScanEdges] gives the rough outline instead, and the same snapping sharpens it. On Android also when the model
 *    sees no page; on iPhone the model's "no page" is the answer ([CornerNet.noPageIsFinal]).
 *
 * Unlike Sealed's global object, this is an instance: the scanner owns its finder and closes the net with [close]
 * when it ends (P34 plan §3.8). Everything runs on the phone; the model is a file in the app and nothing is fetched.
 * Quads in and out are normalised (0..1 of the picture). Every working copy made here is zeroed before it is let go.
 */
class ScanFinder(private val net: CornerNet?) {

    class Found(val quad: ScanQuad, val confidence: Float, val sidesOnEdges: Int)

    /**
     * The page in [img], or null when none is seen. [thorough] is for photos: the model sees
     * the picture mirrored too, and the wider edge searches run. Live frames leave it off.
     */
    fun find(img: ScanArgb, thorough: Boolean = true): Found? {
        if (img.width < 16 || img.height < 16) return null
        val work = Resample.fit(img, if (thorough) PHOTO_SIDE else FRAME_SIDE)
        try {
            return findIn(work, thorough)
        } finally {
            if (work !== img) work.px.fill(0)
        }
    }

    private fun findIn(work: ScanArgb, thorough: Boolean): Found? {
        val w = work.width.toFloat()
        val h = work.height.toFloat()

        var start: FloatArray? = null
        var confidence = 0f
        if (net != null) {
            val g = net.guess(work, mirror = thorough)
            if (g != null && g.confidence >= MIN_CONFIDENCE) {
                start = g.corners
                confidence = g.confidence
            } else if (g != null && net.noPageIsFinal) {
                return null
            }
        }
        if (start == null) {
            val lum = luminance(work)
            val d = try {
                ScanEdges.detect(lum, work.width, work.height)
            } finally {
                lum.fill(0)
            } ?: return null
            start = d.quad.toArray()
            for (i in 0 until 4) {
                start[2 * i] *= w
                start[2 * i + 1] *= h
            }
            confidence = d.score
            if (net != null) confidence *= 0.8f
        }

        val features = ScanEdgeSnap.Features.of(work)
        val snapped = try {
            ScanEdgeSnap.snap(features, start, thorough)
        } finally {
            features.wipe()
        }
        if (net != null && snapped.found < net.sidesNeeded) return null
        val c = snapped.corners
        var quad = ScanMath.order(List(4) { ScanPoint((c[2 * it] / w).coerceIn(0f, 1f), (c[2 * it + 1] / h).coerceIn(0f, 1f)) })
        if (!ScanMath.isUsableNormalised(quad, 0.04f)) {
            quad = ScanMath.order(List(4) { ScanPoint((start[2 * it] / w).coerceIn(0f, 1f), (start[2 * it + 1] / h).coerceIn(0f, 1f)) })
            if (!ScanMath.isUsableNormalised(quad, 0.04f)) return null
        }
        // Sides that sit on a real edge make the outline more trustworthy.
        val sure = (confidence * (0.6f + 0.1f * snapped.found)).coerceIn(0f, 1f)
        return Found(quad, sure, snapped.found)
    }

    /** The same, as the camera's [ScanDetection]. */
    fun detect(img: ScanArgb, thorough: Boolean): ScanDetection? = find(img, thorough)?.let { ScanDetection(it.quad, it.confidence) }

    /**
     * Looks for the page again on the taken photo, which is sharper than the camera's frame (Sealed's
     * `PageRenderer.refine`). Keeps the [live] outline if the new one disagrees a lot (a hand or a second sheet came
     * into view) and falls back to [fallback] when nothing was seen.
     */
    fun refine(img: ScanArgb, live: ScanQuad?, fallback: ScanQuad = ScanQuad.inset(1, 1, 0.02f)): ScanQuad {
        val found = find(img, thorough = true)?.quad
        return when {
            found != null && (live == null || close(found, live)) -> found
            live != null && ScanMath.isUsableNormalised(live) -> live
            found != null -> found
            else -> fallback
        }
    }

    /** The corner model is here (P34.3: the scanner loads it when Doc scan opens). */
    val hasNet: Boolean get() = net != null

    /** Lets the corner model go; later finds use the fallback. */
    fun close() {
        net?.close()
    }

    private fun close(a: ScanQuad, b: ScanQuad): Boolean {
        for (i in 0 until 4) {
            val p = a.corner(i)
            val q = b.corner(i)
            if (abs(p.x - q.x) > 0.08f || abs(p.y - q.y) > 0.08f) return false
        }
        return true
    }

    private fun luminance(img: ScanArgb): ByteArray {
        val out = ByteArray(img.width * img.height)
        for (i in out.indices) {
            val c = img.px[i]
            out[i] = ((((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8).toByte()
        }
        return out
    }

    companion object {
        /** Long side of the copy the edges are snapped on, for photos and for live frames. */
        const val PHOTO_SIDE = 1200
        const val FRAME_SIDE = 640

        /** Below this the model thinks there is no page in view. */
        private const val MIN_CONFIDENCE = 0.35f
    }
}

package com.cairnlabs.core.camera

import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.scan.ScanPoint
import com.cairnlabs.core.scan.ScanQuad

/**
 * One small camera frame for Doc scan's live outline (P34.3, plan §2.3): about 640 x 480 pixels as 0xAARRGGBB, in the
 * sensor's own orientation. Plaintext: [px] is the engine's one reused buffer, valid only during the listener's call
 * and zeroed by the engine when the listener is cleared, so nothing may keep it. Frames are never drawn and never
 * leave memory (rules 4 and 6).
 *
 * [rotation] is how far clockwise (0, 90, 180 or 270) the frame must turn to stand as the preview shows it; [mirrored]
 * is the front camera, whose preview is a mirror. [timeMs] is the engine's clock, for the tracker.
 */
class ScanFrame(val px: IntArray, val width: Int, val height: Int, val rotation: Int, val mirrored: Boolean, val timeMs: Long) {
    /** The pixels as the finder takes them. Shares [px]; the finder zeroes only copies it makes. */
    fun argb(): ScanArgb = ScanArgb(px, width, height)

    /** A normalised quad found on this frame, turned to stand upright as the photo will ([rotation]). */
    fun upright(q: ScanQuad): ScanQuad {
        var out = q
        repeat((rotation / 90) and 3) { out = turnedCw(out) }
        return out
    }

    companion object {
        /** [q] flipped left to right, as the front camera's preview shows it (or back again); corners stay in reading order. */
        fun mirror(q: ScanQuad): ScanQuad {
            fun f(p: ScanPoint) = ScanPoint(1f - p.x, p.y)
            return ScanQuad(f(q.topRight), f(q.topLeft), f(q.bottomLeft), f(q.bottomRight))
        }

        /** The same sheet with its picture turned a quarter clockwise (normalised): the old bottom-left is the new top-left. */
        fun turnedCw(q: ScanQuad): ScanQuad {
            fun r(p: ScanPoint) = ScanPoint(1f - p.y, p.x)
            return ScanQuad(r(q.bottomLeft), r(q.topLeft), r(q.topRight), r(q.bottomRight))
        }
    }
}

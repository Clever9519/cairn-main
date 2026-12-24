package com.cairnlabs.core.scan

import kotlin.math.max

/** What the camera overlay should show for the latest frame. */
data class TrackState(
    /** The smoothed page outline in upright frame coordinates (0..1), or null when no page is seen. */
    val quad: ScanQuad?,
    /** True once the outline has stayed put long enough to trust. */
    val steady: Boolean,
    /** 0..1 progress toward the automatic capture. */
    val progress: Float,
    /** True on the one frame where the automatic capture should fire. */
    val fire: Boolean,
)

/**
 * Smooths the detector's outlines from frame to frame and decides when to capture by itself.
 *
 * - Small jitter is averaged away; a real move follows quickly.
 * - A page that vanishes for a few frames keeps its outline, so the frame doesn't flicker.
 * - The automatic capture fires after the outline has held still for [holdMs].
 * - After a capture it waits until the page moves away or changes, so the same sheet
 *   isn't captured twice while it is still under the camera.
 *
 * From Sealed Scan's QuadTracker (P34). Quads are normalised (0..1 of the frame).
 */
class ScanTracker(private val holdMs: Long = 1150) {
    private var quad: ScanQuad? = null
    private var misses = 0
    private var stillSince = -1L
    private var armed = true
    private var capturedAt: ScanQuad? = null

    fun update(detection: ScanDetection?, nowMs: Long, auto: Boolean): TrackState {
        val prev = quad
        if (detection == null) {
            misses++
            if (misses > MAX_MISSES) {
                quad = null
                stillSince = -1
                if (!armed) armed = true // the page left the view: the next one may be captured
            }
            return TrackState(quad, steady = false, progress = 0f, fire = false)
        }
        misses = 0
        val next = detection.quad
        val move = if (prev == null) 1f else maxCornerMove(prev, next)
        quad = when {
            prev == null -> next
            move > JUMP -> next
            else -> prev.lerp(next, if (move > STILL) 0.6f else 0.3f)
        }
        if (move > STILL || stillSince < 0) stillSince = nowMs
        val captured = capturedAt
        if (!armed && captured != null && maxCornerMove(captured, quad!!) > REARM) armed = true

        val held = nowMs - stillSince
        val steady = held >= STEADY_MS
        val progress = if (auto && armed) ((held - STEADY_MS).toFloat() / (holdMs - STEADY_MS)).coerceIn(0f, 1f) else 0f
        val fire = auto && armed && held >= holdMs
        if (fire) {
            armed = false
            capturedAt = quad
        }
        return TrackState(quad, steady, if (fire) 1f else progress, fire)
    }

    /** Call after a manual capture, so the automatic one doesn't fire on the same sheet. */
    fun captured() {
        armed = false
        capturedAt = quad
    }

    /** No frames for a while (a picker is open): the outline and the hold start over, the sheet already taken stays known. */
    fun pause() {
        quad = null; misses = 0; stillSince = -1
    }

    fun reset() {
        quad = null; misses = 0; stillSince = -1; armed = true; capturedAt = null
    }

    private fun maxCornerMove(a: ScanQuad, b: ScanQuad): Float {
        var m = 0f
        for (i in 0 until 4) m = max(m, ScanMath.dist(a.corner(i), b.corner(i)))
        return m
    }

    companion object {
        const val MAX_MISSES = 5
        const val STILL = 0.025f
        const val JUMP = 0.18f
        const val REARM = 0.12f
        const val STEADY_MS = 250L
    }
}

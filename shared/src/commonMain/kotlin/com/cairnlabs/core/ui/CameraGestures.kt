package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.MakerMode
import com.cairnlabs.core.camera.RecordingStop
import com.cairnlabs.core.scan.ScanSession
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * What the camera's gestures decide, and what its messages say, as plain code (P22.9): the mode track, the one drag on
 * the preview, the focus ring with its exposure line, and the message pill.
 */

// ---- The mode track -----------------------------------------------------------

/**
 * The point of the track that stands over the shutter at [at], a mode's index or between two. [centres] are the
 * labels' middles along the track, in order.
 */
internal fun trackCentre(centres: List<Float>, at: Float): Float {
    if (centres.isEmpty()) return 0f
    val place = at.coerceIn(0f, (centres.size - 1).toFloat())
    val below = place.toInt()
    val above = minOf(below + 1, centres.size - 1)
    return centres[below] + (centres[above] - centres[below]) * (place - below)
}

/** The other way round: the index, or between two, whose point is [x]; never past the first or last mode. */
internal fun trackIndex(centres: List<Float>, x: Float): Float {
    if (centres.size < 2 || x <= centres.first()) return 0f
    if (x >= centres.last()) return (centres.size - 1).toFloat()
    val above = centres.indexOfFirst { it >= x }
    val below = above - 1
    return below + (x - centres[below]) / (centres[above] - centres[below])
}

/** The mode nearest the shutter at [at]: the one a release chooses. */
internal fun nearestMode(at: Float, count: Int): Int = at.roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))

// ---- The one drag on the preview ---------------------------------------------

/** What a one-finger drag on the preview is; decided once, when it passes the touch slop. */
internal enum class PreviewDrag { SWIPE, EXPOSURE }

/**
 * With the exposure line showing, a drag that starts on it, or that is mainly up or down, sets the exposure. Anything
 * else is a swipe between modes (which still has to be long and flat enough, [swipeStep]).
 */
internal fun previewDrag(dx: Float, dy: Float, onLine: Boolean, exposureShows: Boolean): PreviewDrag =
    if (exposureShows && (onLine || abs(dy) > abs(dx))) PreviewDrag.EXPOSURE else PreviewDrag.SWIPE

/** A finished swipe (P8.15): +1 for the next mode to the right, -1 for the left, 0 if too short or too steep. */
internal fun swipeStep(dx: Float, dy: Float, minimum: Float): Int = when {
    abs(dx) <= minimum || abs(dx) <= 2 * abs(dy) -> 0
    dx < 0 -> 1
    else -> -1
}

/**
 * The exposure after the finger has moved [dy] down (negative: up) from where it was [start]; [length] of movement is
 * the whole range from [min] to [max].
 */
internal fun exposureFromDrag(start: Int, dy: Float, length: Float, min: Int, max: Int): Int {
    if (length <= 0f || min >= max) return start
    return (start - (dy / length * (max - min)).roundToInt()).coerceIn(min, max)
}

/** Whether a change of the exposure from [from] to [to] gets a tick: it lands on 0, or passes it. */
internal fun exposureTick(from: Int, to: Int): Boolean = from != to && (to == 0 || (from < 0 && to > 0) || (from > 0 && to < 0))

/** How far down the line the knob sits for [index]: 0 at the top ([max]), 1 at the bottom ([min]). */
internal fun exposureFraction(index: Int, min: Int, max: Int): Float =
    if (min >= max) 0.5f else ((max - index).toFloat() / (max - min)).coerceIn(0f, 1f)

// ---- The focus ring and the exposure line -------------------------------------

/** The sizes of the focus ring and the line beside it, in pixels. */
internal data class FocusSizes(
    val ring: Float,
    /** From the ring's centre to the line. */
    val gap: Float,
    /** The line's length. */
    val line: Float,
    /** The room kept between the ring or the line and an edge. */
    val margin: Float,
)

/** Where the ring and the line are drawn, in the preview's pixels. */
internal data class FocusPlace(val ring: Offset, val lineX: Float, val lineTop: Float, val lineBottom: Float) {
    /** Whether a touch at [at] is on the line, within [reach] of it. */
    fun onLine(at: Offset, reach: Float): Boolean = abs(at.x - lineX) <= reach && at.y >= lineTop - reach && at.y <= lineBottom + reach
}

private fun held(value: Float, low: Float, high: Float): Float = if (low > high) (low + high) / 2 else value.coerceIn(low, high)

/**
 * The ring at the tap [at], kept whole inside the part of a [width] wide preview between [top] and [bottom]; the line
 * to its right, or to its left near the right edge.
 */
internal fun focusPlace(at: Offset, width: Float, top: Float, bottom: Float, sizes: FocusSizes): FocusPlace {
    val half = sizes.ring / 2
    val tall = maxOf(half, sizes.line / 2) + sizes.margin
    val x = held(at.x, half + sizes.margin, width - half - sizes.margin)
    val y = held(at.y, top + tall, bottom - tall)
    val lineX = if (x + sizes.gap <= width - 3 * sizes.margin) x + sizes.gap else x - sizes.gap
    return FocusPlace(Offset(x, y), lineX, y - sizes.line / 2, y + sizes.line / 2)
}

// ---- The messages -------------------------------------------------------------

/** P24.5 (plan F3.7): said once, on the vault camera's first capture after setup. Memory only. */
internal object FirstShotText {
    const val PROOF = "Not in your gallery. Not in your cloud."
    const val OPEN = "Tap to open Photos"

    /** How long the line and the corner's hint stay. */
    const val SHOWN_MS = 6_000L
}

/**
 * The one line the camera has to say, or null. In this order, the first that holds (P7.1 on).
 *
 * @param justSaved the locked camera has just sealed a capture (P17.2).
 * @param scanFull the scan in hand takes no more pages.
 * @param proof the first capture after setup ([FirstShotText.PROOF], P24.5).
 * @param scanNote what the last pick from the gallery could not add (P32.3).
 */
internal fun cameraStatus(model: CameraModel, justSaved: Boolean, scanFull: Boolean, proof: Boolean = false, scanNote: String? = null): String? {
    val saving = model.videoSaving
    val fallback = model.recordingQuality
    return when {
        saving != null -> "Saving video… ${(saving * 100).toInt()}%"
        // P17.2: short, after each locked capture, so it goes before the lines that stay.
        justSaved -> LockedCameraText.SAVED
        proof -> FirstShotText.PROOF
        model.taking && model.makerMode == MakerMode.NIGHT -> "Hold still…"
        model.makerModeFailed -> "That mode isn't available on this camera right now."
        model.recordingNotice == RecordingStop.STORAGE_FULL -> "Recording stopped: the phone is almost full. The video was kept."
        model.recordingNotice == RecordingStop.CAMERA_LOST -> "Recording stopped: the camera stopped working. The video was kept."
        model.mode == CaptureMode.VIDEO && model.withoutSound -> "Recording without sound: the microphone is not allowed."
        model.mode == CaptureMode.VIDEO && !model.recording && fallback != null && fallback != model.videoOptions.quality ->
            "This camera can't record ${model.videoOptions.quality.label}; it records ${fallback.label}."
        // P32.3: what a pick from the gallery left out or could not read; before the limit, which it explains.
        model.scanning && scanNote != null && !model.recording -> scanNote
        model.scanning && scanFull && !model.recording -> ScanSession.LIMIT_TEXT
        model.scanning && model.failed == 1 -> "1 page could not be kept."
        model.scanning && model.failed > 1 -> "${model.failed} pages could not be kept."
        // P21.34: said by the pill on the viewfinder, so the scan's own words do not change as each shot comes in.
        model.saving > 0 && model.scanning -> null
        model.saving > 0 -> "Saving…"
        model.failed == 1 -> "1 photo could not be saved."
        model.failed > 1 -> "${model.failed} photos could not be saved."
        else -> null
    }
}

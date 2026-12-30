package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The viewer's zoom maths (P22.3), as plain functions so they can be tested without a screen.
 *
 * Coordinates: `view` is the box the photo sits in; `fit` is the photo's fitted size in it at 1x (from the bitmap's
 * shape, never the box's); `m` is the box's middle; an offset is the translation of the picture's centre; scale is
 * about that centre.
 */

/** Room a resisted pinch may go past the ends: down to 0.85x, up to 1.15 x [MAX_ZOOM]. */
internal const val ZOOM_GIVE = 0.15f

/** Scale from which the picture counts as zoomed (the pager hand-off and `zoomed` use it). */
internal const val ZOOMED_ABOVE = 1.01f

/** How near the edge, in px, still counts as at it. */
internal const val EDGE_SLACK_PX = 1f

/** The picture's size when fitted in [view] at 1x (ContentScale.Fit). A picture with no size gives zero. */
internal fun fittedSize(view: Size, imageWidth: Int, imageHeight: Int): Size {
    if (imageWidth <= 0 || imageHeight <= 0 || view.width <= 0f || view.height <= 0f) return Size.Zero
    val k = min(view.width / imageWidth, view.height / imageHeight)
    return Size(imageWidth * k, imageHeight * k)
}

/**
 * How far the centre may move each way at [scale]: (maxX, maxY). A side that fits in the view has none, so it is
 * centred; a zoomed landscape photo can never be dragged into the black above and below it.
 */
internal fun panLimits(view: Size, fit: Size, scale: Float): Offset =
    Offset(max(0f, (fit.width * scale - view.width) / 2f), max(0f, (fit.height * scale - view.height) / 2f))

internal fun clampPan(offset: Offset, limits: Offset): Offset =
    Offset(offset.x.coerceIn(-limits.x, limits.x), offset.y.coerceIn(-limits.y, limits.y))

/**
 * The new offset when the scale goes from [from] to [to] about [centroid] (in the view's own coordinates, before
 * the move) while the fingers also move by [pan]: the point under the fingers stays under them.
 * `o' = (c - m) + (o - (c - m)) * (to / from) + pan`.
 */
internal fun zoomAbout(centroid: Offset, view: Size, offset: Offset, from: Float, to: Float, pan: Offset): Offset {
    val c = centroid - Offset(view.width / 2f, view.height / 2f)
    return c + (offset - c) * (to / from) + pan
}

/**
 * What the picture shows for the pinch's raw scale: the same inside 1x to [MAX_ZOOM], and resisted outside it, ever
 * more slowly towards 0.85x and 1.15 x [MAX_ZOOM] (never reaching them).
 */
internal fun resistedScale(raw: Float): Float = when {
    raw < 1f -> 1f - give(1f - raw, ZOOM_GIVE)
    raw > MAX_ZOOM -> MAX_ZOOM + give(raw - MAX_ZOOM, ZOOM_GIVE * MAX_ZOOM)
    else -> raw
}

/** Over-pull [d] shown as at most [limit]: slope 1 to begin with, then flattening. */
private fun give(d: Float, limit: Float): Float = limit * d / (d + limit)

/** The scale a release settles to: the nearest allowed one. */
internal fun restingScale(scale: Float): Float = scale.coerceIn(1f, MAX_ZOOM)

/** Whether a picture counts as zoomed in. */
internal fun isZoomed(scale: Float): Boolean = scale > ZOOMED_ABOVE

/**
 * One finger on a zoomed picture, at the moment it passes the touch slop: should the pager have the gesture?
 * Yes when the move [total] (since the touch began) is mainly sideways and outward, and the picture is already at
 * that edge (within [EDGE_SLACK_PX]). A side that fits has no room, so it is at both edges.
 */
internal fun handsOffToPager(total: Offset, offset: Offset, limits: Offset): Boolean {
    if (abs(total.x) <= abs(total.y)) return false
    return if (total.x > 0f) offset.x >= limits.x - EDGE_SLACK_PX else offset.x <= -limits.x + EDGE_SLACK_PX
}

/** Where a double-tap at [at] goes from [scale]: zoomed in goes to 1x; otherwise [DOUBLE_TAP_ZOOM] about the point. */
internal fun doubleTapTarget(scale: Float, offset: Offset, at: Offset, view: Size, fit: Size): Pair<Float, Offset> {
    if (isZoomed(scale)) return 1f to Offset.Zero
    val to = DOUBLE_TAP_ZOOM
    val o = zoomAbout(at, view, offset, scale, to, Offset.Zero)
    return to to clampPan(o, panLimits(view, fit, to))
}

/** Where a release settles to: the nearest allowed scale about [last], with the offset kept inside its limits. */
internal fun settleTarget(scale: Float, offset: Offset, last: Offset, view: Size, fit: Size): Pair<Float, Offset> {
    val to = restingScale(scale)
    val o = zoomAbout(last, view, offset, scale, to, Offset.Zero)
    return to to clampPan(o, panLimits(view, fit, to))
}

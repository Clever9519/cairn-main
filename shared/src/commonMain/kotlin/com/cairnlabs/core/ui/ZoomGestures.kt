package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.ui.theme.animationsOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * One photo's zoom and pan (P22.3). [scale] and [offset] are read only in the layer phase, so a moving picture never
 * recomposes. Everything that moves it by itself (double-tap, release, fling) is one job, and a touch stops it.
 * The maths is in `ZoomMath.kt`.
 */
internal class ZoomState(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    /** The pinch's own scale before resistance; kept so a pull past either end can be resisted and let go. */
    var raw = 1f

    var view = Size.Zero
    var pictureWidth = 0
    var pictureHeight = 0

    /** False under "Remove animations": things that would move by themselves jump to their end. */
    var animate = true
    var density = Density(1f)
    private var job: Job? = null

    private val fit get() = fittedSize(view, pictureWidth, pictureHeight)
    private fun limits(at: Float) = panLimits(view, fit, at)

    /** A touch stops whatever is moving the picture, where it is. */
    fun stop() {
        job?.cancel()
        job = null
        raw = scale
    }

    /** Back to 1x at once (a page nobody sees). */
    fun reset() {
        stop()
        scale = 1f
        offset = Offset.Zero
        raw = 1f
    }

    /** The box or the picture changed (turning the phone): keep the offset inside the new limits. */
    fun sizeChanged() {
        offset = clampPan(offset, limits(scale))
    }

    /** Zoom about the fingers' centroid [c] (before the move) by [zoomChange], and pan with them. */
    fun pinch(c: Offset, zoomChange: Float, pan: Offset) {
        raw = (raw * zoomChange).coerceIn(0.2f, MAX_ZOOM * 4f)
        val t = resistedScale(raw)
        offset = clampPan(zoomAbout(c, view, offset, scale, t, pan), limits(t))
        scale = t
    }

    fun panBy(delta: Offset) {
        offset = clampPan(offset + delta, limits(scale))
    }

    fun atEdge(total: Offset) = handsOffToPager(total, offset, limits(scale))

    fun doubleTap(at: Offset) {
        val (s, o) = doubleTapTarget(scale, offset, at, view, fit)
        animateTo(s, o)
    }

    /** A pinch let go: back inside 1x to [MAX_ZOOM] about where the fingers last were. */
    fun release(last: Offset) {
        val (s, o) = settleTarget(scale, offset, last, view, fit)
        animateTo(s, o)
    }

    /** One progress, 0 to 1, drives scale and offset together so they cannot drift apart. */
    private fun animateTo(targetScale: Float, targetOffset: Offset) {
        stop()
        if (!animate || (scale == targetScale && offset == targetOffset)) {
            scale = targetScale
            offset = targetOffset
            raw = targetScale
            return
        }
        val s0 = scale
        val o0 = offset
        job = scope.launch {
            Animatable(0f).animateTo(1f, VaultMotion.settle<Float>()) {
                scale = s0 + (targetScale - s0) * value
                offset = lerp(o0, targetOffset, value)
            }
            scale = targetScale
            offset = targetOffset
            raw = targetScale
        }
    }

    /** A pan let go at [velocity] (px/s): the picture coasts and stops at its limits. */
    fun fling(velocity: Offset) {
        stop()
        if (velocity.getDistance() < FLING_MIN_PX_S) return
        val l = limits(scale)
        val decay = splineBasedDecay<Float>(density)
        if (!animate) {
            offset = clampPan(
                Offset(decay.calculateTargetValue(offset.x, velocity.x), decay.calculateTargetValue(offset.y, velocity.y)),
                l,
            )
            return
        }
        job = scope.launch {
            val x = Animatable(offset.x).apply { updateBounds(-l.x, l.x) }
            val y = Animatable(offset.y).apply { updateBounds(-l.y, l.y) }
            coroutineScope {
                launch { x.animateDecay(velocity.x, decay) { offset = Offset(x.value, y.value) } }
                launch { y.animateDecay(velocity.y, decay) { offset = Offset(x.value, y.value) } }
            }
        }
    }
}

/** Slower than this a let-go pan stays where it is. */
private const val FLING_MIN_PX_S = 50f

private enum class ZoomMode { Undecided, Pan, Zoom, Pager, Swipe, Up }

/**
 * The viewer's touch handling, one decision per gesture:
 * - two fingers: zoom and pan; everything is consumed until all are up;
 * - one finger on a zoomed picture: pan; **except** when it starts mainly sideways, outward, at that edge, when
 *   nothing is consumed and the pager turns the page;
 * - one finger at 1x: nothing is consumed (the pager and the tap keep it); **except** when it starts mainly
 *   downward and [swipe] takes it (P22.4): then the page follows the finger and everything is consumed;
 *   or mainly upward when [rise] takes it: Details come up with the finger, and on release open or go back ([opensOnSwipeUp]).
 * Before the touch slop nothing is consumed, so the pager's own drag still works when the gesture is handed to it.
 * A second finger landing turns an undecided or panning gesture into a zoom, never one given to the pager.
 */
internal suspend fun PointerInputScope.zoomGestures(state: ZoomState, swipe: ViewerSwipe? = null, rise: ViewerRise? = null) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        state.stop()
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var mode = ZoomMode.Undecided
        var count = 1
        var drift = Offset.Zero
        var pinchSpan = 0f
        var totalZoom = 1f
        var last = down.position
        var swipeEnded = false
        var riseEnded = false
        val rising = SwipeUpTravel()
        try {
            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.count { it.pressed }
                if (pressed != count) {
                    // A finger landed or lifted: what was gathered towards the slop no longer applies.
                    count = pressed
                    drift = Offset.Zero
                    totalZoom = 1f
                }
                if (mode != ZoomMode.Zoom) event.changes.forEach { tracker.addPointerInputChange(it) }
                when (mode) {
                    ZoomMode.Pager -> Unit
                    ZoomMode.Up -> {
                        val dy = event.calculatePan().y
                        rising.by(dy)
                        rise?.riseBy(dy)
                        event.changes.forEach { it.consume() }
                    }
                    ZoomMode.Swipe -> {
                        swipe?.swipeBy(event.calculatePan())
                        event.changes.forEach { it.consume() }
                    }
                    ZoomMode.Undecided, ZoomMode.Pan -> {
                        if (pressed >= 2) {
                            totalZoom *= event.calculateZoom()
                            drift += event.calculatePan()
                            pinchSpan = event.calculateCentroidSize(useCurrent = false)
                            val moved = abs1(totalZoom) * pinchSpan > slop || drift.getDistance() > slop
                            if (mode == ZoomMode.Pan || moved) {
                                mode = ZoomMode.Zoom
                                state.raw = state.scale
                            }
                        } else if (pressed == 1) {
                            val pan = event.calculatePan()
                            if (mode == ZoomMode.Pan) {
                                state.panBy(pan)
                                event.changes.forEach { it.consume() }
                            } else {
                                drift += pan
                                if (drift.getDistance() > slop) {
                                    mode = when {
                                        !isZoomed(state.scale) ->
                                            if (swipe != null && startsSwipeDown(drift) && swipe.swipeStart()) ZoomMode.Swipe
                                            else if (rise != null && startsSwipeUp(drift) && rise.riseStart()) ZoomMode.Up
                                            else ZoomMode.Pager
                                        state.atEdge(drift) -> ZoomMode.Pager
                                        else -> ZoomMode.Pan
                                    }
                                    if (mode == ZoomMode.Pan) {
                                        state.panBy(pan)
                                        event.changes.forEach { it.consume() }
                                    } else if (mode == ZoomMode.Swipe) {
                                        swipe?.swipeBy(pan)
                                        event.changes.forEach { it.consume() }
                                    } else if (mode == ZoomMode.Up) {
                                        rising.by(drift.y)
                                        rise?.riseBy(pan.y)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                    }
                    ZoomMode.Zoom -> Unit
                }
                if (mode == ZoomMode.Zoom && pressed >= 1) {
                    val c = event.calculateCentroid(useCurrent = false)
                    if (c.isSpecified) {
                        state.pinch(c, event.calculateZoom(), event.calculatePan())
                        last = c
                    }
                }
                if (mode == ZoomMode.Zoom) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            when (mode) {
                ZoomMode.Zoom -> state.release(last)
                ZoomMode.Pan -> {
                    val v = tracker.calculateVelocity()
                    state.fling(Offset(v.x, v.y))
                }
                ZoomMode.Swipe -> {
                    swipeEnded = true
                    val v = tracker.calculateVelocity()
                    swipe?.swipeEnd(Offset(v.x, v.y))
                }
                ZoomMode.Up -> {
                    riseEnded = true
                    val v = tracker.calculateVelocity().y
                    rise?.riseEnd(rising.opens(v, density), v)
                }
                else -> Unit
            }
        } finally {
            // Taken away mid-swipe (the page went): back to rest, never a close.
            if (mode == ZoomMode.Swipe && !swipeEnded) swipe?.swipeCancel()
            if (mode == ZoomMode.Up && !riseEnded) rise?.riseCancel()
        }
    }
}

private fun abs1(zoom: Float): Float = if (zoom >= 1f) zoom - 1f else 1f - zoom

/** One photo that zooms with the fingers, pans, flings and gives at the ends. A video page does not use this. */
@Composable
internal fun ZoomableImage(
    image: ImageBitmap,
    item: ItemV2,
    /** The page the pager is on: only this one reports [onZoomed]. */
    current: Boolean,
    /** The page is on screen (current, or still being settled away from): a page that is not goes back to 1x unseen. */
    seen: Boolean,
    onTap: () -> Unit,
    onZoomed: (Boolean) -> Unit,
    /** P22.4: the viewer's flight, for the swipe down and for where the picture is when it closes. */
    flight: ViewerFlight? = null,
    description: String? = null,
    /** The text view reads the zoom to mark lines on the photo; null: the picture keeps its own. */
    shared: ZoomState? = null,
    /** A tap, where it was on the unzoomed box. */
    onTapAt: ((Offset) -> Unit)? = null,
    onSize: (Size) -> Unit = {},
    /** The viewer in the new look: a swipe up at 1x. Null: upward is left to the pager. */
    rise: ViewerRise? = null,
) {
    // The gestures are keyed by the item; these follow its page as items around it are deleted (P7.4).
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnTapAt by rememberUpdatedState(onTapAt)
    val currentOnZoomed by rememberUpdatedState(onZoomed)
    val isCurrent by rememberUpdatedState(current)
    val scope = rememberCoroutineScope()
    val state = shared ?: remember(item.id) { ZoomState(scope) }
    state.animate = animationsOn()
    state.density = LocalDensity.current
    state.pictureWidth = image.width
    state.pictureHeight = image.height

    LaunchedEffect(state, seen) { if (!seen) state.reset() }
    LaunchedEffect(state) {
        snapshotFlow { isCurrent && isZoomed(state.scale) }.distinctUntilChanged().collect { currentOnZoomed(it) }
    }
    DisposableEffect(state) {
        // A zoomed page that goes (deleted) must not leave the viewer thinking it is still zoomed.
        onDispose { if (isCurrent && isZoomed(state.scale)) currentOnZoomed(false) }
    }
    // The current page tells the flight its zoom, so a close from a zoomed photo flies from where it is.
    if (flight != null) {
        DisposableEffect(flight, state, current) {
            if (current) flight.zoom = state
            onDispose { if (flight.zoom === state) flight.zoom = null }
        }
    }
    Image(
        bitmap = image,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged {
                state.view = Size(it.width.toFloat(), it.height.toFloat())
                state.sizeChanged()
                onSize(state.view)
            }
            .semantics { if (description == null) contentDescription = "Photo" else contentDescription = description }
            .pointerInput(item.id) {
                detectTapGestures(
                    onTap = { at -> currentOnTap(); currentOnTapAt?.invoke(at) },
                    onDoubleTap = { at -> state.doubleTap(at) },
                )
            }
            .pointerInput(state, flight, rise) { zoomGestures(state, flight, rise) }
            .graphicsLayer {
                // P22.4: the swipe down and the Back preview move the current page after its zoom, in this same
                // layer, so the gestures above it keep reading the finger as it is.
                val posed = flight != null && isCurrent
                val k = if (posed) flight!!.pageScale else 1f
                val shift = if (posed) flight!!.pageShift else Offset.Zero
                scaleX = state.scale * k
                scaleY = state.scale * k
                translationX = state.offset.x * k + shift.x
                translationY = state.offset.y * k + shift.y
            },
    )
}

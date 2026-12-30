package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.cairnlabs.core.BackEdge
import com.cairnlabs.core.BackPreview
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.ui.theme.animationsOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * P22.4 (plan B4): opening the viewer, swiping it down and Back are one thing with one state. The photo flies from
 * its tile and back to it; it stays decrypted until the flight ends, then the viewer goes as before and is wiped
 * (Owner's approval 1, 2026-12-01). A lock removes all of it in the same frame: everything here lives in the
 * unlocked vault's composition, and no lock path waits for it.
 */

// ---- The maths (plain functions, tested in ViewerFlightTest) ----

/** A tile's corner; the picture's goes from this to none as it lands. */
internal const val TILE_CORNER_DP = 4f

/** The swipe down reaches its smallest scale and faintest black at this distance. */
internal const val SWIPE_FULL_DP = 400f
internal const val SWIPE_MIN_SCALE = 0.8f
internal const val SWIPE_MIN_BLACK = 0.4f

/** A swipe let go closes if it would land past this ([SWIPE_LOOKAHEAD_S] of its speed ahead). */
internal const val SWIPE_CLOSE_DP = 160f
internal const val SWIPE_LOOKAHEAD_S = 0.15f

/** One haptic tick when the swipe first passes this. */
internal const val SWIPE_TICK_DP = 120f

/**
 * Slower than this upward still counts as not upward: a finger held still before letting go reads a few dp/s
 * either way, and that must not decide a close.
 */
internal const val UPWARD_DP_S = 50f

/** The Back preview at its fullest. */
internal const val PREVIEW_MIN_SCALE = 0.9f
internal const val PREVIEW_MIN_BLACK = 0.6f
internal const val PREVIEW_SHIFT_INSET_DP = 8f

/** With no tile to fly to, the photo shrinks to this and fades. */
internal const val NO_TILE_SCALE = 0.9f

/** P22.15: the longest a photo waits at its tile for its full picture before it flies with its thumbnail. */
internal const val OPEN_WAIT_MS = 200L

/** P22.15: frames the photo stays at its tile once its full picture is drawn there, for the upload to finish. */
internal const val UPLOAD_FRAMES = 3

/** P22.15: frames after landing before the bars come. */
internal const val BARS_AFTER_FRAMES = 2

private val previewEasing = CubicBezierEasing(0f, 0f, 0f, 1f)

/**
 * P30.1: the shape the flight gives [item]'s picture: the decoded photo's ([shown]), else the stored size. A video
 * flies and lands as its square thumbnail, the picture its page shows until it plays; flying it at the video's
 * shape cover-cropped that square into a tall rectangle, a heavy zoom that snapped back on landing.
 */
internal fun flightShape(item: ItemV2, shown: IntSize?): IntSize = when {
    item.mediaType == ItemV2.MEDIA_VIDEO -> IntSize(1, 1)
    shown != null -> shown
    else -> IntSize(item.width.toInt(), item.height.toInt())
}

/** The picture's rectangle in [view] at 1x: fitted, centred. An unknown shape is taken as square. */
internal fun fittedRect(view: Rect, imageWidth: Int, imageHeight: Int): Rect {
    val w = if (imageWidth > 0 && imageHeight > 0) imageWidth else 1
    val h = if (imageWidth > 0 && imageHeight > 0) imageHeight else 1
    val fit = fittedSize(view.size, w, h)
    return Rect(view.center.x - fit.width / 2f, view.center.y - fit.height / 2f, view.center.x + fit.width / 2f, view.center.y + fit.height / 2f)
}

/**
 * The part of an image [imageWidth] x [imageHeight] (pixels) that *covers* a box of [box]'s shape: centred, the
 * whole of one side. A square box takes the square middle; a box of the picture's own shape takes all of it.
 */
internal fun coverSource(imageWidth: Int, imageHeight: Int, box: Size): Rect {
    if (imageWidth <= 0 || imageHeight <= 0 || box.width <= 0f || box.height <= 0f) {
        return Rect(0f, 0f, imageWidth.toFloat(), imageHeight.toFloat())
    }
    val k = max(box.width / imageWidth, box.height / imageHeight)
    val w = min(imageWidth.toFloat(), box.width / k)
    val h = min(imageHeight.toFloat(), box.height / k)
    val left = (imageWidth - w) / 2f
    val top = (imageHeight - h) / 2f
    return Rect(left, top, left + w, top + h)
}

/**
 * Where the picture is on screen: its [fit] rectangle zoomed by [zoom] and moved by [zoomOffset] (the page's zoom,
 * about the middle), then scaled by [scale] and moved by [shift] (the swipe or the Back preview, also about the middle).
 */
internal fun poseRect(fit: Rect, scale: Float, shift: Offset, zoom: Float = 1f, zoomOffset: Offset = Offset.Zero): Rect {
    val c = fit.center
    fun map(p: Offset): Offset = c + ((p - c) * zoom + zoomOffset) * scale + shift
    val a = map(fit.topLeft)
    val b = map(fit.bottomRight)
    return Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
}

/** [r] scaled by [k] about its own middle. */
internal fun scaledAbout(r: Rect, k: Float): Rect {
    val c = r.center
    return Rect(c.x - r.width * k / 2f, c.y - r.height * k / 2f, c.x + r.width * k / 2f, c.y + r.height * k / 2f)
}

private fun swipeFraction(dyDp: Float) = (dyDp / SWIPE_FULL_DP).coerceIn(0f, 1f)

/** The page's scale while swiped down [dyDp]: 1 to [SWIPE_MIN_SCALE] over [SWIPE_FULL_DP]; upward stays 1. */
internal fun swipeScale(dyDp: Float): Float = 1f - (1f - SWIPE_MIN_SCALE) * swipeFraction(dyDp)

/** The black behind the page while swiped down [dyDp]: 1 to [SWIPE_MIN_BLACK], in step with the scale. */
internal fun swipeBlack(dyDp: Float): Float = 1f - (1f - SWIPE_MIN_BLACK) * swipeFraction(dyDp)

/**
 * A swipe down let go at [dyDp], moving at [velocityDpS] (down is positive): close when where it would land is
 * past [SWIPE_CLOSE_DP] and it is not moving up. Otherwise the page goes back.
 */
internal fun closesOnRelease(dyDp: Float, velocityDpS: Float): Boolean =
    velocityDpS >= -UPWARD_DP_S && dyDp + velocityDpS * SWIPE_LOOKAHEAD_S > SWIPE_CLOSE_DP

/** The swipe passed [SWIPE_TICK_DP] going down between two moves. */
internal fun passesTick(beforeDp: Float, nowDp: Float): Boolean = beforeDp < SWIPE_TICK_DP && nowDp >= SWIPE_TICK_DP

/** One finger at 1x past the touch slop: is it the swipe down? Yes when it moved down more than sideways. */
internal fun startsSwipeDown(drift: Offset): Boolean = drift.y > 0f && drift.y > abs(drift.x)

/** The mirror of [startsSwipeDown]: mainly upward, which opens Details. */
internal fun startsSwipeUp(drift: Offset): Boolean = drift.y < 0f && -drift.y > abs(drift.x)

/**
 * A swipe up let go: it opens having gone [upDp] up, or let go upward at [velocityDpS]; not after it came back
 * down [backDp] from its highest point.
 */
internal fun opensOnSwipeUp(upDp: Float, backDp: Float, velocityDpS: Float): Boolean =
    backDp <= SWIPE_UP_BACK_DP && (upDp >= SWIPE_UP_OPEN_DP || (upDp > 0f && velocityDpS >= SWIPE_UP_FLING_DP_S))

private const val SWIPE_UP_OPEN_DP = 48f
private const val SWIPE_UP_FLING_DP_S = 400f
private const val SWIPE_UP_BACK_DP = 16f

/** How far up one finger has gone, in px, and the furthest it got. */
internal class SwipeUpTravel {
    private var up = 0f
    private var furthest = 0f

    fun by(dy: Float) {
        up -= dy
        furthest = maxOf(furthest, up)
    }

    /** [velocityY] in px/s, down being positive. */
    fun opens(velocityY: Float, density: Float): Boolean = opensOnSwipeUp(up / density, (furthest - up) / density, -velocityY / density)
}

/** The Back gesture's [fraction] (0 to 1), eased so most of the movement comes early. */
internal fun previewEase(fraction: Float): Float = previewEasing.transform(fraction.coerceIn(0f, 1f))

internal fun previewScale(fraction: Float): Float = 1f - (1f - PREVIEW_MIN_SCALE) * previewEase(fraction)

internal fun previewBlack(fraction: Float): Float = 1f - (1f - PREVIEW_MIN_BLACK) * previewEase(fraction)

/**
 * How far the page moves, away from the edge the Back gesture came from: at most `width / 20 - 8 dp`, never
 * towards that edge. [edge] NONE (a button, not a swipe) does not move it.
 */
internal fun previewShift(fraction: Float, widthPx: Float, insetPx: Float, edge: BackEdge): Float {
    val most = max(0f, widthPx / 20f - insetPx)
    val sign = when (edge) {
        BackEdge.LEFT -> 1f
        BackEdge.RIGHT -> -1f
        BackEdge.NONE -> 0f
    }
    return sign * most * previewEase(fraction)
}

/** Where a closing photo goes. */
internal enum class CloseTo { TILE, SHRINK }

/**
 * A closing photo flies to its [tile] when it has one on screen, in the grid's [visible] area. None (filtered out,
 * another tab, the camera): it shrinks and fades where it is.
 */
internal fun closeTo(tile: Rect?, visible: Rect?): CloseTo =
    if (tile != null && visible != null && tile.width > 0f && tile.height > 0f && tile.overlaps(visible)) CloseTo.TILE else CloseTo.SHRINK

/** [tile] lies wholly inside [visible], give or take [slack] px. */
internal fun fullyInside(tile: Rect, visible: Rect, slack: Float = 1f): Boolean =
    tile.left >= visible.left - slack && tile.top >= visible.top - slack &&
        tile.right <= visible.right + slack && tile.bottom <= visible.bottom + slack

/** Biggest start speed a flight takes, in progress per second (a hard fling should not make it jump). */
internal const val MAX_FLIGHT_SPEED = 12f

/**
 * A finger's [velocity] (px/s) as the flight's start speed from [from] to [to]: the part along the line between
 * their middles, over its length. Rectangles less than a pixel apart give 0.
 */
internal fun flightSpeed(velocity: Offset, from: Rect, to: Rect): Float {
    val d = to.center - from.center
    val len2 = d.x * d.x + d.y * d.y
    if (len2 < 1f) return 0f
    return ((velocity.x * d.x + velocity.y * d.y) / len2).coerceIn(-MAX_FLIGHT_SPEED, MAX_FLIGHT_SPEED)
}

private fun distance(a: Rect, b: Rect): Float {
    val d = b.center - a.center
    return sqrt(d.x * d.x + d.y * d.y)
}

private fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t

// ---- Where the tiles are ----

/** Where a grid's tiles are on screen, for the flight. Main thread. */
interface TilePlaces {
    /** The tile not drawn while its photo is in the viewer or flying. */
    var hiddenId: ObjectId?

    /** Item [id]'s tile in root coordinates, if it is laid out now. */
    fun rectOf(id: ObjectId): Rect?

    /** The part of the grid not under its bars, in root coordinates; null while no grid is shown. */
    val visibleArea: Rect?

    /** Scrolls the grid, without animation, so item [id]'s tile is fully in [visibleArea], if it is not already. */
    suspend fun bringIntoView(id: ObjectId)
}

/**
 * [TilePlaces] for a `LazyVerticalGrid` (plan B4 step 1): read from its `layoutInfo` when asked, never with a
 * position callback per tile. The grid's screen attaches its state while it is shown and says where it is placed.
 */
@Stable
class TileSpots : TilePlaces {
    override var hiddenId by mutableStateOf<ObjectId?>(null)

    private var grid: LazyGridState? = null
    private var origin = Offset.Zero
    private var size = IntSize.Zero
    private var bottomCover = 0f

    /** The grid's own index of item [id]'s tile (headers and cards above it counted), for scrolling to it. */
    var indexOf: (ObjectId) -> Int? = { null }

    fun attach(state: LazyGridState) {
        grid = state
    }

    fun detach(state: LazyGridState) {
        if (grid === state) {
            grid = null
            indexOf = { null }
        }
    }

    /** The grid was placed at [coordinates]; [bottomCoverPx] of its bottom is under the tab bar and the navigation bar. */
    fun placed(coordinates: LayoutCoordinates, bottomCoverPx: Float) {
        origin = coordinates.positionInRoot()
        size = coordinates.size
        bottomCover = bottomCoverPx
    }

    override val visibleArea: Rect?
        get() = if (grid == null || size == IntSize.Zero) {
            null
        } else {
            Rect(origin.x, origin.y, origin.x + size.width, max(origin.y, origin.y + size.height - bottomCover))
        }

    override fun rectOf(id: ObjectId): Rect? {
        val g = grid ?: return null
        val info = g.layoutInfo
        val hex = id.toHex()
        val item = info.visibleItemsInfo.firstOrNull { tileKeyIs(it.key, hex) } ?: return null
        val left = origin.x + item.offset.x
        val top = origin.y + item.offset.y - info.viewportStartOffset
        return Rect(left, top, left + item.size.width, top + item.size.height)
    }

    override suspend fun bringIntoView(id: ObjectId) {
        val g = grid ?: return
        val area = visibleArea ?: return
        val now = rectOf(id)
        if (now != null && fullyInside(now, area)) return
        val index = indexOf(id) ?: return
        g.scrollToItem(index)
        // Into the middle of what shows, not under the app bar.
        val placed = rectOf(id) ?: return
        g.scrollBy(placed.center.y - area.center.y)
    }
}

/** A grid key names item [hex]'s tile: the Photos grid keys by id and thumbnail, Recently deleted by id. */
internal fun tileKeyIs(key: Any, hex: String): Boolean {
    val k = key as? String ?: return false
    return k == hex || k.startsWith("$hex-")
}

// ---- The swipe ----

/** What the viewer's gestures tell the flight. Main thread. */
interface ViewerSwipe {
    /** A one-finger gesture at 1x went mainly down past the slop. False: not now (it is flying); give it to the pager. */
    fun swipeStart(): Boolean
    fun swipeBy(delta: Offset)

    /** Let go at [velocity] px/s. */
    fun swipeEnd(velocity: Offset)

    /** The gesture was taken away (the page went): back to rest, never a close. */
    fun swipeCancel()
}

/**
 * The swipe down for a page that does not zoom (a video, a photo not yet shown): nothing is consumed before the
 * slop, and a gesture a child already took, or one mainly sideways, is left alone.
 */
internal suspend fun PointerInputScope.swipeDownGestures(
    swipe: ViewerSwipe?,
    /** A swipe up: Details come up with it. Null: upward is left alone. */
    rise: ViewerRise? = null,
    /** This finger went down on a video's controls: it never swipes up. */
    onControls: (PointerId) -> Boolean = { false },
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var drift = Offset.Zero
        var swiping = false
        var ended = false
        var rising: SwipeUpTravel? = null
        var riseEnded = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.none { it.pressed }) break
                event.changes.forEach { tracker.addPointerInputChange(it) }
                val pan = event.calculatePan()
                rising?.let {
                    it.by(pan.y)
                    rise?.riseBy(pan.y)
                    event.changes.forEach { change -> change.consume() }
                }
                if (rising != null) continue
                if (swiping) {
                    swipe?.swipeBy(pan)
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (event.changes.count { it.pressed } > 1 || event.changes.any { it.isConsumed }) return@awaitEachGesture
                drift += pan
                if (drift.getDistance() > slop) {
                    if (startsSwipeDown(drift) && swipe?.swipeStart() == true) {
                        swiping = true
                        swipe.swipeBy(pan)
                    } else if (rise != null && startsSwipeUp(drift) && !onControls(down.id) && rise.riseStart()) {
                        rising = SwipeUpTravel().also { it.by(drift.y) }
                        rise.riseBy(pan.y)
                    } else {
                        return@awaitEachGesture
                    }
                    event.changes.forEach { it.consume() }
                }
            }
            if (swiping) {
                ended = true
                val v = tracker.calculateVelocity()
                swipe?.swipeEnd(Offset(v.x, v.y))
            }
            rising?.let {
                riseEnded = true
                val v = tracker.calculateVelocity().y
                rise?.riseEnd(it.opens(v, density), v)
            }
        } finally {
            if (swiping && !ended) swipe?.swipeCancel()
            if (rising != null && !riseEnded) rise?.riseCancel()
        }
    }
}

// ---- The one state ----

/**
 * The viewer's flight (plan B4): open from the tile, the swipe down, the Back preview, and the close back to the
 * tile, as one state. [onClosed] ends the viewer (`viewing = null`, which disposes and wipes); it runs exactly once
 * for a close, even if the animation is cancelled. [instant]: every close is at once (opened from the camera,
 * which takes its place).
 *
 * The page on screen is drawn by the pager only while [phase] is [Phase.SHOWN]; otherwise one picture is drawn by
 * [ViewerFlightPicture] over the viewer, between [currentRect]'s two ends. Main thread.
 */
@Stable
class ViewerFlight internal constructor(
    private val scope: CoroutineScope,
    private val tiles: TilePlaces?,
    /** The tile the viewer opens from; null opens without a flight (the viewer's own zoom from 0.94). */
    openFrom: Rect?,
    private val instant: Boolean,
    density: Density,
    private val onClosed: () -> Unit,
) : ViewerSwipe, BackPreview {

    enum class Phase { OPENING, SHOWN, CLOSING }

    var phase by mutableStateOf(if (openFrom != null) Phase.OPENING else Phase.SHOWN)
        private set

    /** It opened by flying from its tile, so the viewer does not also zoom in. */
    val fliesIn: Boolean = openFrom != null

    // Set from composition.
    var animate = true
    var density = density
    var hero: AnimationSpec<Float> = spring()
    var fadeIn: AnimationSpec<Float> = spring()
    var fadeOut: AnimationSpec<Float> = spring()
    var onTick: () -> Unit = {}

    /** The item on screen, and its picture's size in pixels (0 if unknown). */
    var current: ItemV2? = null
        private set
    var pictureOf: (ItemV2) -> IntSize = { IntSize(it.width.toInt(), it.height.toInt()) }

    /**
     * P22.15: whether [item]'s picture is ready to fly: its full photo decoded, or the word that there will be none
     * (a video, a photo too large or failed). Set from composition.
     */
    var pictureReady: (ItemV2) -> Boolean = { true }

    /** P22.15: the bars wait a few frames after the photo lands, so they do not start in the frame it hands over. */
    private var barsReady by mutableStateOf(openFrom == null)

    /** The current photo page's zoom, while there is one. */
    internal var zoom: ZoomState? = null

    /** The viewer's rectangle in root coordinates. */
    var view = Rect.Zero

    // The page's pose while shown: the swipe and the Back preview.
    private var dragX by mutableFloatStateOf(0f)
    private var dragY by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
        private set
    private var ticked = false
    private var previewFraction by mutableFloatStateOf(0f)
    private var previewEdge = BackEdge.NONE
    var previewing by mutableStateOf(false)
        private set

    // The flight: progress from [fromRect] to [toRect] (null: the fitted rectangle), with its corner and clip.
    private val travel = Animatable(if (openFrom != null) 0f else 1f)
    private val black = Animatable(if (openFrom != null) 0f else 1f)
    private val alpha = Animatable(1f)
    private var fromRect: Rect? = openFrom
    private var toRect: Rect? = null
    private val tileCornerPx get() = TILE_CORNER_DP * density.density
    private var fromCorner = if (openFrom != null) TILE_CORNER_DP * density.density else 0f
    private var toCorner = 0f
    private var fromClip: Rect? = if (openFrom != null) tiles?.visibleArea else null
    private var toClip: Rect? = null
    private var job: Job? = null

    /** A close is under way: when its animation ends, however it ends, the viewer goes. */
    private var closing = false
    private var closed = false

    /** The picture is drawn by the flight, not by the pager. */
    val flying: Boolean get() = phase != Phase.SHOWN

    /** Nothing is moving the page: the bars may show. */
    val idle: Boolean get() = phase == Phase.SHOWN && !dragging && !previewing && barsReady

    /** The page on screen is [item]; its tile is the hidden one. */
    fun showing(item: ItemV2?) {
        if (closed) return
        current = item
        val t = tiles ?: return
        if (item != null && t.hiddenId != item.id) t.hiddenId = item.id
    }

    /** The viewer went (closed, deleted or locked): its tile shows again. */
    fun disposed() {
        val t = tiles ?: return
        if (t.hiddenId != null && t.hiddenId == current?.id) t.hiddenId = null
    }

    // ---- Opening ----

    /** Starts the flight in from the tile, if it opened with one. */
    fun startOpening() {
        if (phase != Phase.OPENING || closing || closed) return
        job = scope.launch {
            try {
                if (animate) awaitPicture()
                land(hero, 0f)
                repeat(BARS_AFTER_FRAMES) { withFrameNanos { } }
            } finally {
                barsReady = true
            }
        }
    }

    /**
     * P22.15: the photo waits at its tile until its full picture is decoded, at most [OPEN_WAIT_MS]. The flight
     * picture draws it there at once, so it goes to the graphics chip while nothing moves (about 50 ms for a 4096 px
     * photo); [UPLOAD_FRAMES] frames later it flies, the whole way, with no swap and no pause mid-flight. A photo
     * slower than that flies with its thumbnail, as before.
     */
    private suspend fun awaitPicture() {
        var start = -1L
        while (true) {
            val now = withFrameNanos { it }
            if (start < 0) start = now
            if (current?.let(pictureReady) == true) break
            if (now - start >= OPEN_WAIT_MS * 1_000_000L) return
        }
        repeat(UPLOAD_FRAMES) { withFrameNanos { } }
    }

    private suspend fun land(spec: AnimationSpec<Float>, speed: Float) {
        coroutineScope {
            launch { black.animateTo(1f, fadeIn) }
            launch { alpha.animateTo(1f, fadeIn) }
            travel.animateTo(1f, spec, initialVelocity = speed)
            phase = Phase.SHOWN
        }
    }

    // ---- Closing ----

    /**
     * Back, the arrow, or a swipe let go at [velocity]: fly back to the tile (scrolled into view first, under the
     * viewer), or shrink and fade with none. A second close while one runs ends it at once.
     */
    fun close(velocity: Offset = Offset.Zero) {
        if (closed) return
        if (instant || !animate || phase == Phase.CLOSING || view.isEmpty) {
            closeNow()
            return
        }
        val id = current?.id ?: return closeNow()
        val from = currentRect()
        val corner = currentCorner()
        val clip = currentClip()
        val startBlack = backdrop()
        job?.cancel()
        fromRect = from
        toRect = from
        fromCorner = corner
        toCorner = corner
        fromClip = clip
        toClip = clip
        resetPose()
        closing = true
        phase = Phase.CLOSING
        job = scope.launch {
            try {
                travel.snapTo(0f)
                black.snapTo(startBlack)
                val t = tiles
                if (t != null) {
                    t.bringIntoView(id)
                    // One frame for the grid to lay out where it scrolled to.
                    withFrameNanos { }
                }
                val tile = t?.rectOf(id)
                val area = t?.visibleArea
                coroutineScope {
                    launch { black.animateTo(0f, fadeOut) }
                    if (closeTo(tile, area) == CloseTo.TILE && tile != null) {
                        toRect = tile
                        toCorner = tileCornerPx
                        toClip = area
                        travel.animateTo(1f, hero, initialVelocity = max(0f, flightSpeed(velocity, from, tile)))
                    } else {
                        toRect = scaledAbout(from, NO_TILE_SCALE)
                        launch { alpha.animateTo(0f, fadeOut) }
                        travel.animateTo(1f, hero)
                    }
                }
            } finally {
                if (closing) closeNow()
            }
        }
    }

    /** Ends the viewer now, once. */
    fun closeNow() {
        if (closed) return
        closed = true
        closing = false
        job?.cancel()
        // Shown again in the frame the picture goes.
        disposed()
        onClosed()
    }

    /** A touch while closing: back to full from where it is and how fast it was going. */
    fun catch() {
        if (phase != Phase.CLOSING || closed) return
        val r = currentRect()
        val corner = currentCorner()
        val clip = currentClip()
        val oldLength = distance(resolve(fromRect), resolve(toRect))
        val oldSpeed = travel.velocity
        closing = false
        job?.cancel()
        fromRect = r
        toRect = null
        fromCorner = corner
        toCorner = 0f
        fromClip = clip
        toClip = null
        phase = Phase.OPENING
        val newLength = distance(r, fitted())
        val speed = if (newLength > 1f) (-oldSpeed * oldLength / newLength).coerceIn(-MAX_FLIGHT_SPEED, MAX_FLIGHT_SPEED) else 0f
        job = scope.launch {
            travel.snapTo(0f)
            land(VaultMotion.settle(), speed)
            barsReady = true
        }
    }

    // ---- The swipe ----

    override fun swipeStart(): Boolean {
        if (phase != Phase.SHOWN || closed || previewing) return false
        job?.cancel()
        dragging = true
        ticked = false
        return true
    }

    override fun swipeBy(delta: Offset) {
        if (!dragging) return
        val before = dragY / density.density
        dragX += delta.x
        dragY += delta.y
        if (!ticked && passesTick(before, dragY / density.density)) {
            ticked = true
            onTick()
        }
    }

    override fun swipeEnd(velocity: Offset) {
        if (!dragging) return
        dragging = false
        if (closesOnRelease(dragY / density.density, velocity.y / density.density)) close(velocity) else returnPose(velocity)
    }

    override fun swipeCancel() {
        if (!dragging) return
        dragging = false
        returnPose(Offset.Zero)
    }

    private fun returnPose(velocity: Offset) {
        if (!animate) {
            dragX = 0f
            dragY = 0f
            return
        }
        job?.cancel()
        job = scope.launch {
            Animatable(Offset(dragX, dragY), Offset.VectorConverter).animateTo(
                Offset.Zero,
                VaultMotion.settle(Offset(0.5f, 0.5f)),
                initialVelocity = velocity,
            ) {
                dragX = value.x
                dragY = value.y
            }
        }
    }

    // ---- The Back preview (Android 14 and later) ----

    override fun started(edge: BackEdge) {
        if (phase != Phase.SHOWN || closed || dragging) return
        job?.cancel()
        previewEdge = edge
        previewFraction = 0f
        previewing = true
    }

    override fun progress(fraction: Float) {
        if (previewing) previewFraction = fraction.coerceIn(0f, 1f)
    }

    override fun cancelled() {
        if (!previewing) return
        previewing = false
        if (!animate) {
            previewFraction = 0f
            return
        }
        job?.cancel()
        job = scope.launch {
            Animatable(previewFraction).animateTo(0f, VaultMotion.settle(0.001f)) { previewFraction = value }
        }
    }

    private fun resetPose() {
        dragging = false
        previewing = false
        dragX = 0f
        dragY = 0f
        previewFraction = 0f
    }

    // ---- What is drawn ----

    /** The current page's scale (the swipe and the preview). Read it in the layer phase. */
    val pageScale: Float get() = swipeScale(dragY / density.density) * previewScale(previewFraction)

    /** The current page's movement (the swipe and the preview). Read it in the layer phase. */
    val pageShift: Offset
        get() = Offset(
            dragX + previewShift(previewFraction, view.width, PREVIEW_SHIFT_INSET_DP * density.density, previewEdge),
            dragY,
        )

    /** The black behind the viewer, 0 to 1. Read it in the draw phase. */
    fun backdrop(): Float =
        if (phase != Phase.SHOWN) {
            black.value.coerceIn(0f, 1f)
        } else {
            min(swipeBlack(dragY / density.density), previewBlack(previewFraction))
        }

    /** The flying picture's alpha (it fades only when there is no tile). */
    val pictureAlpha: Float get() = alpha.value.coerceIn(0f, 1f)

    /** The picture at 1x, centred in the viewer. */
    fun fitted(): Rect {
        val item = current
        val size = item?.let(pictureOf) ?: IntSize.Zero
        return fittedRect(view, size.width, size.height)
    }

    private fun resolve(r: Rect?) = r ?: fitted()

    /** Where the picture is now, in root coordinates. */
    fun currentRect(): Rect =
        if (phase == Phase.SHOWN) {
            val z = zoom
            poseRect(fitted(), pageScale, pageShift, z?.scale ?: 1f, z?.offset ?: Offset.Zero)
        } else {
            lerp(resolve(fromRect), resolve(toRect), travel.value)
        }

    fun currentCorner(): Float =
        if (phase == Phase.SHOWN) 0f else max(0f, lerpF(fromCorner, toCorner, travel.value))

    /** What the picture is clipped to: the grid's visible area at the tile, the whole viewer when full. */
    fun currentClip(): Rect =
        if (phase == Phase.SHOWN) view else lerp(fromClip ?: view, toClip ?: view, travel.value.coerceIn(0f, 1f))
}

/**
 * The flight for one viewer, remembered with it. Everything it holds goes with the viewer's composition, so a lock
 * removes it in the same frame. [openOn]: the item it opens on, flown from its tile when [tiles] has it on screen.
 */
@Composable
internal fun rememberViewerFlight(
    key: Any,
    tiles: TilePlaces?,
    openOn: ObjectId?,
    instant: Boolean,
    onClosed: () -> Unit,
): ViewerFlight {
    val scope = rememberCoroutineScope()
    val animate = animationsOn()
    val density = LocalDensity.current
    val flight = remember(key) {
        // Read once, without subscribing the viewer to the grid's every layout.
        val tile = if (animate && !instant && openOn != null) Snapshot.withoutReadObservation { tiles?.rectOf(openOn) } else null
        ViewerFlight(scope, tiles, tile?.takeIf { r -> tiles?.visibleArea?.let { closeTo(r, it) == CloseTo.TILE } == true }, instant, density, onClosed)
    }
    val haptic = LocalHapticFeedback.current
    flight.animate = animate
    flight.density = density
    flight.hero = VaultMotion.hero()
    flight.fadeIn = VaultMotion.fadeIn()
    flight.fadeOut = VaultMotion.fadeOut()
    SideEffect { flight.onTick = { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) } }
    LaunchedEffect(flight) { flight.startOpening() }
    DisposableEffect(flight) { onDispose { flight.disposed() } }
    return flight
}

/**
 * The one picture drawn while the photo flies (plan B4 step 2): a rectangle between the tile and the fitted photo,
 * its corner going from the tile's to none, the bitmap drawn to cover it, clipped to the grid's visible area at the
 * tile and to the whole screen when full. The full photo if it is decoded, else the thumbnail, leased for the
 * flight and given back when this leaves, however it leaves. Every touch on it catches a closing photo; none goes
 * to the grid beneath.
 */
@Composable
internal fun ViewerFlightPicture(
    flight: ViewerFlight,
    item: ItemV2,
    full: () -> ImageBitmap?,
    thumbnails: ThumbnailRequests<ImageBitmap>,
) {
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, thumbnails)
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(flight) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    flight.catch()
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        val image = full() ?: thumbnail.image ?: return@Canvas
        val origin = flight.view.topLeft
        val rect = flight.currentRect().translate(-origin)
        val clip = flight.currentClip().translate(-origin)
        if (rect.width <= 0f || rect.height <= 0f) return@Canvas
        val src = coverSource(image.width, image.height, rect.size)
        val srcOffset = IntOffset(src.left.roundToInt(), src.top.roundToInt())
        val srcSize = IntSize(src.width.roundToInt().coerceAtLeast(1), src.height.roundToInt().coerceAtLeast(1))
        clipRect(clip.left, clip.top, clip.right, clip.bottom) {
            val corner = flight.currentCorner()
            val path = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(corner, corner))) }
            clipPath(path) {
                withTransform({
                    translate(rect.left, rect.top)
                    scale(rect.width / srcSize.width, rect.height / srcSize.height, pivot = Offset.Zero)
                }) {
                    drawImage(image, srcOffset = srcOffset, srcSize = srcSize, dstSize = srcSize, alpha = flight.pictureAlpha)
                }
            }
        }
    }
}

/** Tells the flight where the viewer is; put it on the viewer's outermost box. */
internal fun Modifier.viewerPlace(flight: ViewerFlight?): Modifier =
    if (flight == null) this else onPlaced { flight.view = it.boundsInRoot() }

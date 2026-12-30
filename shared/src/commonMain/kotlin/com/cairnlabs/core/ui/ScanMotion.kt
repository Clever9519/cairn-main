package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.ui.theme.animationsOn
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The side a scan step comes in from (P22 B10): a plain function of the step before and this one. Going on
 * comes from the right, going back from the left. The camera shows at once, and so does the first step.
 */
internal fun scanSlide(from: ScanStep?, to: ScanStep): SlideFrom = when {
    from == null || from == to || to == ScanStep.CAMERA -> SlideFrom.NONE
    to.ordinal > from.ordinal -> SlideFrom.RIGHT
    else -> SlideFrom.LEFT
}

/**
 * A short fade in each time [key] changes, from the first frame of the new content; none when it is first shown.
 * For what differs between tools and between camera modes (P36.16).
 */
@Composable
internal fun shortFade(key: Any): Modifier {
    val opening = remember { booleanArrayOf(true) }
    val fade = remember(key) { Animatable(if (opening[0]) 1f else 0f).also { opening[0] = false } }
    LaunchedEffect(fade) { fade.animateTo(1f, com.cairnlabs.core.ui.ember.EmberMotion.quick()) }
    return Modifier.graphicsLayer { alpha = fade.value }
}

/**
 * How far out of its place, in widths, a page of the scanner starts when the one before cannot move out (it is never
 * pictured, A1): near enough that the screen is never seen empty.
 */
private const val PAGE_FROM = 0.35f

/** A page of the scanner comes in from [side] as it is first shown (P36.16); Reduce motion: a short fade. */
@Composable
internal fun pageArrival(side: SlideFrom): Modifier {
    val moving = animationsOn()
    val reduced = com.cairnlabs.core.ui.ember.emberReduced()
    val progress = remember { Animatable(if (moving && side != SlideFrom.NONE) 0f else 1f) }
    val spec = com.cairnlabs.core.ui.ember.EmberMotion.page<Float>(com.cairnlabs.core.ui.ember.EmberMotion.PushMs, calm = reduced)
    LaunchedEffect(Unit) { progress.animateTo(1f, spec) }
    val way = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -side.sign else side.sign
    return Modifier.graphicsLayer {
        if (reduced) alpha = progress.value else translationX = way * (1f - progress.value) * size.width * PAGE_FROM
    }
}

/** A page in the editor's row of pages: [at] is its place, in box widths. */
internal data class StripSlot(val id: Int, val at: Int)

/**
 * The row after page [id] is opened: it takes the place [way] (+1 next, -1 before) of the page last opened. Pages
 * between where the row is now ([position]) and there stay, so it runs over them; the rest go. Never a queue.
 */
internal fun stripAfter(slots: List<StripSlot>, id: Int, way: Int, position: Float): List<StripSlot> {
    val at = slots.last().at + way
    val low = minOf(position, at.toFloat()) - 1f
    val high = maxOf(position, at.toFloat()) + 1f
    return slots.filter { it.at != at && it.at > low && it.at < high } + StripSlot(id, at)
}

/** What may stand for a page while pages move. */
internal enum class PageStill { COVER, PHOTO, NONE }

/**
 * Only the page as it now is, with its marks, else the plain box. In Edges ([edges]) it is the shot, which carries no
 * marks: so never for a marked page. [alive]: the scan still owns the page's pictures.
 */
internal fun pageStill(edges: Boolean, marked: Boolean, coverCurrent: Boolean, alive: Boolean): PageStill = when {
    !alive -> PageStill.NONE
    edges -> if (marked) PageStill.NONE else PageStill.PHOTO
    coverCurrent -> PageStill.COVER
    else -> PageStill.NONE
}

/** Holds the step before this one. */
internal class ScanStepTrail {
    var last: ScanStep? = null
}

/**
 * The turns of a page counted without wrapping, so the drawn page turns the short way: [turns] is 0..3 as the
 * model keeps it, [total] what was drawn before. A quarter turn on goes up one, a quarter back goes down one.
 */
internal fun cumulativeTurns(total: Int, turns: Int): Int {
    val step = (turns - total) and 3
    return if (step == 3) total - 1 else total + step
}

/** A spec that settles at once when "Remove animations" is on. */
@Composable
internal fun <T> FiniteAnimationSpec<T>.orAtOnce(): FiniteAnimationSpec<T> = if (animationsOn()) this else snap()

/** A quarter turn is drawn in this long; taps in quick succession add up and carry on from where the page is. */
internal const val TURN_MS = 400

/** The angle one page is drawn at, in degrees counted without wrapping: it runs to 90 times its turns. */
internal class TurnSpin(turns: Int) {
    var total = turns
    val angle = Animatable(90f * turns)
}

/**
 * A page's turns as an angle that runs to them. [total] is set in the same composition as the turn, so the first frame
 * after a tap still draws the old angle: nothing is seen in its new place before the movement starts.
 */
@Composable
internal fun rememberTurnSpin(turns: Int, key: Any): TurnSpin {
    val spin = remember(key) { TurnSpin(turns) }
    val now = cumulativeTurns(spin.total, turns)
    spin.total = now
    val moving = animationsOn()
    LaunchedEffect(spin, now) {
        if (moving) spin.angle.animateTo(90f * now, com.cairnlabs.core.ui.ember.EmberMotion.ease(TURN_MS)) else spin.angle.snapTo(90f * now)
    }
    return spin
}

/**
 * Draws a picture that was made at [pictureTurns] turned to where [spin] is, scaled so that it fits the box at every
 * angle. [width] and [height] are the picture's own, as it is laid out. Read in the layer only.
 */
internal fun Modifier.turnedPicture(spin: TurnSpin, pictureTurns: Int, width: Int, height: Int): Modifier = graphicsLayer {
    val r = spin.angle.value - 90f * pictureTurns
    rotationZ = r
    val s = turnScale(size.width, size.height, width, height, 0, r)
    scaleX = s
    scaleY = s
}

/**
 * Draws a page that was just turned as still turning: its layout is already the new one, and the layer is turned back
 * and scaled to look like the old one, then released. [width] and [height] are the unturned picture's.
 */
@Composable
internal fun Modifier.turnSettle(turns: Int, width: Int, height: Int, key: Any): Modifier {
    if (!com.cairnlabs.core.ui.ember.emberUi()) return oldTurnSettle(turns, width, height, key)
    val spin = rememberTurnSpin(turns, key)
    val moving = animationsOn()
    return graphicsLayer {
        val r = if (moving) spin.angle.value - 90f * spin.total else 0f
        rotationZ = r
        // The unturned and the turned page fit the box differently: from one fit to the other while it turns.
        val s = turnScale(size.width, size.height, width, height, turns, r)
        scaleX = s
        scaleY = s
    }
}

/** The old look's turn, as it was (P22 B10): released with `settle`. */
@Composable
private fun Modifier.oldTurnSettle(turns: Int, width: Int, height: Int, key: Any): Modifier {
    val residual = remember(key) { Animatable(0f) }
    val last = remember(key) { intArrayOf(Int.MIN_VALUE) }
    val now = if (last[0] == Int.MIN_VALUE) turns else cumulativeTurns(last[0], turns)
    val settle = VaultMotion.settle<Float>().orAtOnce()
    val moving = animationsOn()
    LaunchedEffect(key, now) {
        val before = last[0]
        last[0] = now
        if (before == Int.MIN_VALUE || before == now) return@LaunchedEffect
        if (!moving) {
            residual.snapTo(0f)
            return@LaunchedEffect
        }
        residual.snapTo(residual.value - 90f * (now - before))
        residual.animateTo(0f, settle)
    }
    return graphicsLayer {
        val r = residual.value
        rotationZ = r
        val s = oldTurnScale(size.width, size.height, width, height, turns, r)
        scaleX = s
        scaleY = s
    }
}

private fun oldTurnScale(boxW: Float, boxH: Float, w: Int, h: Int, turns: Int, residual: Float): Float {
    if (residual == 0f || boxW <= 0f || boxH <= 0f) return 1f
    val tw = if (turns % 2 == 0) w else h
    val th = if (turns % 2 == 0) h else w
    val now = min(boxW / tw, boxH / th)
    val before = min(boxW / th, boxH / tw)
    val p = (1f - abs(residual) / 90f).coerceIn(0f, 1f)
    return (before / now) + (1f - before / now) * p
}

/**
 * How much the layer is scaled at [residual] degrees from [turns] quarter turns, so that the page, [w] by [h] unturned,
 * stays whole inside the box all the way round: the fit of the rectangle it spans at that angle.
 */
internal fun turnScale(boxW: Float, boxH: Float, w: Int, h: Int, turns: Int, residual: Float): Float {
    if (residual == 0f || boxW <= 0f || boxH <= 0f || w <= 0 || h <= 0) return 1f
    val angle = (90f * turns + residual) * (PI.toFloat() / 180f)
    val across = abs(sin(angle))
    val along = abs(cos(angle))
    val laid = if (turns % 2 == 0) min(boxW / w, boxH / h) else min(boxW / h, boxH / w)
    return min(boxW / (w * along + h * across), boxH / (w * across + h * along)) / laid
}

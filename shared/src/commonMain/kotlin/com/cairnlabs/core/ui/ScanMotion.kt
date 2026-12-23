package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.ui.theme.animationsOn
import kotlin.math.abs
import kotlin.math.min

/**
 * The side a scan step comes in from (P22 B10): a plain function of the step before and this one. Going on
 * comes from the right, going back from the left. The camera shows at once, and so does the first step.
 */
internal fun scanSlide(from: ScanStep?, to: ScanStep): SlideFrom = when {
    from == null || from == to || to == ScanStep.CAMERA -> SlideFrom.NONE
    to.ordinal > from.ordinal -> SlideFrom.RIGHT
    else -> SlideFrom.LEFT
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

/** Where a turned page is on its way: [residual] is degrees still to turn (negative: it has yet to turn right). */
internal class TurnSpin {
    var total = Int.MIN_VALUE
    val residual = Animatable(0f)
}

/**
 * Draws a page that was just turned as still turning: its layout is already the new one, and the layer
 * is turned back and scaled to look like the old one, then released with `settle` (P22 B10). Read in the layer.
 * [width] and [height] are the unturned picture's.
 */
@Composable
internal fun Modifier.turnSettle(turns: Int, width: Int, height: Int, key: Any): Modifier {
    val spin = remember(key) { TurnSpin() }
    val now = if (spin.total == Int.MIN_VALUE) turns else cumulativeTurns(spin.total, turns)
    val settle = VaultMotion.settle<Float>().orAtOnce()
    val moving = animationsOn()
    LaunchedEffect(now) {
        if (spin.total == Int.MIN_VALUE) {
            spin.total = now
            return@LaunchedEffect
        }
        val delta = now - spin.total
        spin.total = now
        if (delta == 0) return@LaunchedEffect
        if (!moving) {
            spin.residual.snapTo(0f)
            return@LaunchedEffect
        }
        spin.residual.snapTo(spin.residual.value - 90f * delta)
        spin.residual.animateTo(0f, settle)
    }
    return graphicsLayer {
        val r = spin.residual.value
        rotationZ = r
        // From the old fit to the new one while it turns: the unturned and the turned page fit the box differently.
        val s = turnScale(size.width, size.height, width, height, turns, r)
        scaleX = s
        scaleY = s
    }
}

/** How much the layer is scaled at [residual] degrees still to turn, so the page keeps its old fit at the start. */
internal fun turnScale(boxW: Float, boxH: Float, w: Int, h: Int, turns: Int, residual: Float): Float {
    if (residual == 0f || boxW <= 0f || boxH <= 0f) return 1f
    val tw = if (turns % 2 == 0) w else h
    val th = if (turns % 2 == 0) h else w
    val now = min(boxW / tw, boxH / th)
    val before = min(boxW / th, boxH / tw)
    val p = (1f - abs(residual) / 90f).coerceIn(0f, 1f)
    return (before / now) + (1f - before / now) * p
}

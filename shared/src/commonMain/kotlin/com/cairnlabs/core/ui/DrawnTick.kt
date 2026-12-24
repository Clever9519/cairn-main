package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.animationsOn

/** How far a drawn tick is: 0 is the bare ring, 1 the filled disc with its tick. */
internal fun tickFill(progress: Float): Float = progress.coerceIn(0f, 1f)

/** How much of the tick's two strokes is drawn at [progress]: it starts only once the disc is half filled. */
internal fun tickStroke(progress: Float): Float = ((progress.coerceIn(0f, 1f) - 0.4f) / 0.6f).coerceIn(0f, 1f)

/**
 * A ring that fills and whose tick is drawn when [done] turns true (P22 B8, B10, B11). One `snappy`
 * spring read in the draw phase; with "Remove animations" on it is done at once. [ringColor] is the ring
 * while it waits; when done, the disc is [doneColor] and the tick [checkColor]. Decoration: it says nothing.
 */
@Composable
internal fun DrawnTick(
    done: Boolean,
    doneColor: Color,
    ringColor: Color,
    checkColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    /** Without the ring and disc: only the tick, drawn from its first stroke. */
    bare: Boolean = false,
    /** Draws in even when it is done from the first frame (a "Saved" that has just arrived). */
    drawIn: Boolean = false,
    /** A rounded square instead of a circle: a checklist's box. */
    square: Boolean = false,
) {
    val progress = remember { Animatable(if (done && !drawIn) 1f else 0f) }
    val spec = VaultMotion.snappy<Float>()
    val moving = animationsOn()
    LaunchedEffect(done, moving) {
        when {
            !done -> progress.snapTo(0f)
            !moving -> progress.snapTo(1f)
            else -> progress.animateTo(1f, spec)
        }
    }
    val measure = remember { PathMeasure() }
    val tick = remember { Path().apply { moveTo(7f, 12.4f); lineTo(10.4f, 15.8f); lineTo(17f, 8.8f) } }
    val part = remember { Path() }
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val unit = this.size.minDimension / 24f
        val fill = tickFill(progress.value)
        val ring = 1.8f * unit
        val box = Size(18f * unit, 18f * unit)
        val corner = CornerRadius(2.5f * unit)
        if (!bare) {
            if (square) drawRoundRect(ringColor, Offset(3f * unit, 3f * unit), box, corner, Stroke(ring)) else drawCircle(ringColor, radius = 10f * unit, style = Stroke(ring))
        }
        if (fill > 0f) {
            if (!bare) {
                val c = doneColor.copy(alpha = doneColor.alpha * fill)
                if (square) drawRoundRect(c, Offset(3f * unit - ring / 2f, 3f * unit - ring / 2f), Size(box.width + ring, box.height + ring), corner) else drawCircle(c, radius = 10f * unit + ring / 2f)
            }
            val shown = if (bare) fill else tickStroke(progress.value)
            if (shown > 0f) {
                measure.setPath(tick, false)
                part.rewind()
                measure.getSegment(0f, measure.length * shown, part, true)
                val s = this.size.minDimension / 24f
                withTransform({ scale(s, s, Offset.Zero) }) {
                    drawPath(part, checkColor, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/**
 * A checklist's box (P22 B11): Ember fills in and the tick is drawn when it is ticked (`snappy`). Reads as a
 * checkbox to screen readers; the box is only decoration.
 */
@Composable
internal fun VaultCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(
        modifier
            .size(48.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = onCheckedChange),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        if (emberUi()) {
            // Ember: an inverse box with its tick in the canvas colour; the empty box's edge is the toggles' grey.
            val c = Ember.colors
            DrawnTick(
                done = checked,
                doneColor = c.inverse,
                ringColor = if (checked) c.inverse else c.toggleOffEdge,
                checkColor = c.onInverse,
                size = 24.dp,
                square = true,
            )
        } else {
            DrawnTick(
                done = checked,
                doneColor = scheme.primary,
                ringColor = if (checked) scheme.primary else scheme.onSurfaceVariant,
                checkColor = scheme.onPrimary,
                size = 24.dp,
                square = true,
            )
        }
    }
}

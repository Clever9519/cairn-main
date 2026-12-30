package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.theme.Brand
import kotlinx.coroutines.delay

/*
 * P36.12 (Ember only): the cat's ears peek up behind the shutter on opening and on each photo, then tuck away, as the
 * prototype's SHUTTER and peek(). A drawing only: it takes no touch, says nothing to a screen reader and moves no
 * control. It is drawn outside the ring, above it, never over the preview's own surface.
 */

/** No ears with "Remove animations" or Reduce motion ([calm]), nor where [allowed] is false (a disguised locked camera). */
internal fun earsShown(allowed: Boolean, calm: Boolean): Boolean = allowed && !calm

internal const val EARS_MS = 900
/** The camera's opening movement is let finish first. */
private const val EARS_OPENING_WAIT_MS = 380L

/** How far down (in the drawing's units) and how large the ears are. */
internal data class EarPose(val down: Float, val scale: Float)

private val Tucked = EarPose(34f, 0.7f)

/** The pose at [t] of one peek, 0 to 1: up with a little overshoot, held, and down again. */
internal fun earPose(t: Float): EarPose {
    fun mix(a: EarPose, b: EarPose, f: Float): EarPose {
        val e = EmberMotion.Ease.transform(f.coerceIn(0f, 1f))
        return EarPose(a.down + (b.down - a.down) * e, a.scale + (b.scale - a.scale) * e)
    }
    val over = EarPose(-2f, 1.04f)
    val up = EarPose(0f, 1f)
    return when {
        t <= 0f || t >= 1f -> Tucked
        t < 0.22f -> mix(Tucked, over, t / 0.22f)
        t < 0.32f -> mix(over, up, (t - 0.22f) / 0.10f)
        t <= 0.78f -> up
        else -> mix(up, Tucked, (t - 0.78f) / 0.22f)
    }
}

/** The shutter's ring across, which is 88 of the drawing's 100 units, centred on (50, 56). */
private val RingAcross = 76.dp

/** The ears behind the shutter, over the whole of its box. [shots] is the camera's count of photos taken. */
@Composable
internal fun CameraEars(shots: Int, modifier: Modifier = Modifier) {
    val at = remember { Animatable(1f) }
    LaunchedEffect(shots) {
        at.snapTo(0f)
        if (shots == 0) delay(EARS_OPENING_WAIT_MS)
        at.animateTo(1f, EmberMotion.clock(EARS_MS))
    }
    val ears = remember {
        Path().apply {
            moveTo(17f, 42f); lineTo(17f, 2f); quadraticTo(18f, -4f, 24f, 0f); lineTo(46f, 20f); close()
            moveTo(83f, 42f); lineTo(83f, 2f); quadraticTo(82f, -4f, 76f, 0f); lineTo(54f, 20f); close()
        }
    }
    val ring = remember { Path().apply { addOval(Rect(6f, 12f, 94f, 100f)) } }
    Canvas(modifier) {
        val t = at.value
        if (t <= 0f || t >= 1f) return@Canvas
        val unit = RingAcross.toPx() / 88f
        val pose = earPose(t)
        translate(center.x - 50f * unit, center.y - 56f * unit) {
            scale(unit, unit, Offset.Zero) {
                // Never through the ring's own gap: only what stands outside it is drawn.
                clipPath(ring, ClipOp.Difference) {
                    translate(top = pose.down) {
                        scale(pose.scale, pose.scale, Offset(50f, 42f)) {
                            drawPath(ears, Brand.Ember)
                            drawPath(ears, Brand.Ember, style = Stroke(4f, join = StrokeJoin.Round))
                        }
                    }
                }
            }
        }
    }
}

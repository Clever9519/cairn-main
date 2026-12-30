package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.border
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberUi
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** How long the focus ring and the exposure line stay after the last touch on them. */
internal const val FOCUS_MARK_MS = 3_000L

/** The line takes touches this far to each side of it. */
internal val ExposureReach = 24.dp

/** The movement that covers the whole exposure range, dragging anywhere on the preview. */
internal val ExposureAnywhere = 200.dp

internal fun Density.focusSizes() = FocusSizes(ring = 72.dp.toPx(), gap = 56.dp.toPx(), line = 88.dp.toPx(), margin = 4.dp.toPx())

/**
 * How much of the preview's top and bottom lies under the bars, in pixels, written as [CameraFrame] places it. The
 * focus ring and the exposure line stay out of there.
 */
@Stable
internal class PreviewCover {
    var top by mutableIntStateOf(0)
    var bottom by mutableIntStateOf(0)
}

/** The focus ring and exposure line that are showing, if any: where the tap was, and whether a finger holds them. */
@Stable
internal class FocusMark {
    /** The tap, in the preview's pixels; null: nothing shows. */
    var at by mutableStateOf<Offset?>(null)
        private set

    /** Counts the taps, so each one arrives afresh. */
    var taps by mutableIntStateOf(0)
        private set

    /** Counts the touches since, so each one keeps the mark for [FOCUS_MARK_MS] more. */
    var touches by mutableIntStateOf(0)
        private set

    /** A finger is setting the exposure. */
    var dragging by mutableStateOf(false)

    /** A finger rests on the line: the mark stays under it. */
    var holding by mutableStateOf(false)

    fun show(where: Offset) {
        at = where
        taps++
    }

    fun touched() {
        touches++
    }

    /** The finger that held or dragged the line has gone: the time starts again. */
    fun released() {
        if (!dragging && !holding) return
        dragging = false
        holding = false
        touched()
    }

    fun close() {
        at = null
        dragging = false
        holding = false
    }
}

/**
 * The focus ring and, where the camera can set exposure, the line beside it (P22.9): a gold rounded square that comes
 * from 1.4 to 1 and goes after 3 s; a locked focus keeps it. The line shows the exposure, its value while a finger
 * moves it, and is a slider to a screen reader. Drawing only: the preview's one gesture layer does the touching.
 */
@Composable
internal fun FocusOverlay(model: CameraModel, mark: FocusMark, cover: PreviewCover) {
    val at = mark.at ?: return
    val ringScale = remember { Animatable(1.4f) }
    val alpha = remember { Animatable(0f) }
    // Ember (Android only): a white ring that settles on the menu spring, coral while focus is locked; fades on Standard.
    val ember = emberUi()
    val spring: FiniteAnimationSpec<Float> = if (ember) EmberMotion.springMenu() else VaultMotion.snappy()
    val comeIn: FiniteAnimationSpec<Float> = if (ember) EmberMotion.quick() else VaultMotion.fadeIn()
    val goOut: FiniteAnimationSpec<Float> = if (ember) EmberMotion.quick(EmberMotion.ThemeMs) else VaultMotion.fadeOut()
    val ringColor = if (ember) (if (model.focusLocked) Ember.colors.coralText else Color.White) else Brand.Amber
    val knobColor = if (ember) Color.White else Brand.Amber
    LaunchedEffect(mark.taps) {
        ringScale.snapTo(1.4f)
        ringScale.animateTo(1f, spring)
    }
    LaunchedEffect(mark.taps, mark.touches, mark.dragging, mark.holding, model.focusLocked) {
        alpha.animateTo(1f, comeIn)
        if (!mark.dragging && !mark.holding && !model.focusLocked) {
            delay(FOCUS_MARK_MS)
            alpha.animateTo(0f, goOut)
            mark.close()
        }
    }
    val sizes = with(LocalDensity.current) { focusSizes() }
    // Read while laying out and drawing, after the frame has written the cover.
    fun place(width: Int, height: Int) = focusPlace(at, width.toFloat(), cover.top.toFloat(), (height - cover.bottom).toFloat(), sizes)

    Canvas(Modifier.fillMaxSize()) {
        val where = place(size.width.roundToInt(), size.height.roundToInt())
        val shown = alpha.value.coerceIn(0f, 1f)
        val half = sizes.ring / 2
        scale(ringScale.value, where.ring) {
            if (ember) {
                // Ember: small and interactive is a circle (adapting.md, "Shape").
                drawCircle(ringColor, half, where.ring, alpha = shown, style = Stroke(2.dp.toPx()))
            } else {
                drawRoundRect(
                    Brand.Amber,
                    Offset(where.ring.x - half, where.ring.y - half),
                    Size(sizes.ring, sizes.ring),
                    CornerRadius(18.dp.toPx()),
                    style = Stroke(2.dp.toPx()),
                    alpha = shown,
                )
            }
        }
        if (!model.canExpose) return@Canvas
        val line = Color.White.copy(alpha = 0.6f)
        drawLine(line, Offset(where.lineX, where.lineTop), Offset(where.lineX, where.lineBottom), 2.dp.toPx(), StrokeCap.Round, alpha = shown)
        // The mark at 0, where the camera's own exposure is.
        val zero = where.lineTop + sizes.line * exposureFraction(0, model.exposureMin, model.exposureMax)
        drawLine(line, Offset(where.lineX - 6.dp.toPx(), zero), Offset(where.lineX + 6.dp.toPx(), zero), 2.dp.toPx(), StrokeCap.Round, alpha = shown)
        val knob = where.lineTop + sizes.line * exposureFraction(model.exposure, model.exposureMin, model.exposureMax)
        drawCircle(knobColor, 7.dp.toPx(), Offset(where.lineX, knob), alpha = shown)
    }
    if (!model.canExpose) return

    // The slider a screen reader finds: over the line, taking no touch of its own.
    Box(
        Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val where = place(constraints.maxWidth, constraints.maxHeight)
                    placeable.place(IntOffset((where.lineX - placeable.width / 2f).roundToInt(), (where.ring.y - placeable.height / 2f).roundToInt()))
                }
            }
            .size(width = ExposureReach * 2, height = 88.dp + ExposureReach)
            .semantics {
                contentDescription = "Brightness"
                stateDescription = exposureLabel(model.exposure, model.exposureStepEv)
                progressBarRangeInfo = ProgressBarRangeInfo(
                    model.exposure.toFloat(),
                    model.exposureMin.toFloat()..model.exposureMax.toFloat(),
                    (model.exposureMax - model.exposureMin - 1).coerceAtLeast(0),
                )
                setProgress { value ->
                    model.setExposureIndex(value.roundToInt())
                    mark.touched()
                    true
                }
            },
    )
    if (mark.dragging) {
        // The value, on the side of the line away from the ring.
        Text(
            exposureLabel(model.exposure, model.exposureStepEv),
            color = if (ember) Color.White else Brand.Amber,
            style = (if (ember) Ember.type.caption else MaterialTheme.typography.labelMedium).tabular(),
            maxLines = 1,
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        val where = place(constraints.maxWidth, constraints.maxHeight)
                        val aside = 14.dp.roundToPx()
                        val x = if (where.lineX > where.ring.x) where.lineX + aside else where.lineX - aside - placeable.width
                        // Beyond the screen's edge, it goes above the line instead.
                        val fits = x >= 0f && x + placeable.width <= constraints.maxWidth
                        val left = if (fits) x else where.lineX - placeable.width / 2f
                        val knob = where.lineTop + sizes.line * exposureFraction(model.exposure, model.exposureMin, model.exposureMax)
                        val top = if (fits) knob - placeable.height / 2f else where.lineTop - aside - placeable.height
                        placeable.place(left.roundToInt(), top.roundToInt())
                    }
                }
                .background(if (ember) EmberCameraGlass else ZoomGlass, CircleShape)
                .then(if (ember) Modifier.border(1.dp, Ember.colors.hairline, CircleShape) else Modifier)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

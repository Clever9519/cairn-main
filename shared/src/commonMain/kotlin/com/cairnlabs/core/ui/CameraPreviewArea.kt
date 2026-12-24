package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn as alphaIn
import androidx.compose.animation.fadeOut as alphaOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.foundation.border
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberUi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The preview and what is drawn over it (P22.9): the one gesture layer, the grid, the level hint, the countdown, the
 * focus ring with its exposure line, and the shutter blink. It fills the place [CameraFrame] gives it; nothing here
 * changes the preview itself.
 */
@Composable
internal fun PreviewArea(
    model: CameraModel,
    preview: @Composable (CameraModel, Modifier) -> Unit,
    blink: Boolean,
    cover: PreviewCover,
    /** A swipe across the preview: +1 for the next mode to the right, -1 for the left (P8.15). */
    onSwipe: (Int) -> Unit,
) {
    val mark = remember { FocusMark() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    // P22.9: a change of mode closes the ring, and so does the other lens, a preview that stops, and a preview of
    // another shape (ratio, video size, a turned screen), where the ring's place would be wrong.
    LaunchedEffect(
        model.mode, model.makerMode, model.scanning, model.lens,
        model.status == CameraStatus.PREVIEWING,
        model.ratio, model.videoOptions.quality, model.previewWidth, model.previewHeight, area,
    ) { mark.close() }
    val haptic = LocalHapticFeedback.current
    val swipe by rememberUpdatedState(onSwipe)
    Box(Modifier.fillMaxSize().onSizeChanged { area = it }) {
        preview(model, Modifier.fillMaxSize().semantics { contentDescription = "Camera preview" })
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(model, mark) {
                    // One handler for every gesture, so they cannot fight (P8.15): a tap focuses, a long
                    // press locks focus, two fingers zoom, a sideways swipe changes mode, as in GrapheneOS
                    // Camera, and with the exposure line showing an up or down drag sets the exposure
                    // (P22.9). What a drag is, is decided once. A swipe or a pinch is never also a tap.
                    val minimum = 64.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val wide = size.width
                        val tall = size.height
                        val sizes = focusSizes()
                        val showing = mark.at
                        val exposureShows = showing != null && model.canExpose && model.status == CameraStatus.PREVIEWING
                        val onLine = exposureShows &&
                            focusPlace(showing!!, wide.toFloat(), cover.top.toFloat(), (tall - cover.bottom).toFloat(), sizes)
                                .onLine(down.position, ExposureReach.toPx())
                        val downAt = down.uptimeMillis
                        var lastAt = downAt
                        var pan = Offset.Zero
                        var drag: PreviewDrag? = null
                        var multi = false
                        var held = false
                        var exposureFrom = 0
                        var panFrom = 0f
                        // There is no long press on the line, so the mark must not time out under the finger.
                        if (onLine) mark.holding = true
                        try {
                            while (true) {
                                // A finger resting on the line is about to move it, not to lock focus.
                                val waiting = drag == null && !multi && !held && !onLine
                                val event = if (waiting) {
                                    withTimeoutOrNull((viewConfiguration.longPressTimeoutMillis - (lastAt - downAt)).coerceAtLeast(1)) { awaitPointerEvent() }
                                } else {
                                    awaitPointerEvent()
                                }
                                if (event == null) {
                                    held = true
                                    if (wide > 0 && tall > 0) {
                                        model.lockFocusAt(down.position.x / wide, down.position.y / tall)
                                        if (model.status == CameraStatus.PREVIEWING) mark.show(down.position)
                                    }
                                    continue
                                }
                                lastAt = event.changes.first().uptimeMillis
                                val pressed = event.changes.count { it.pressed }
                                // Once it is setting the exposure it stays that, whatever another finger does.
                                if (pressed > 1 && drag != PreviewDrag.EXPOSURE) multi = true
                                if (multi) {
                                    val zoom = event.calculateZoom()
                                    if (zoom != 1f) model.zoomBy(zoom)
                                    event.changes.forEach { it.consume() }
                                } else {
                                    pan += event.calculatePan()
                                    if (drag == null && pan.getDistance() > viewConfiguration.touchSlop) {
                                        // After a long press the gesture is a focus lock and nothing else.
                                        // The mark may have gone since the finger landed.
                                        drag = previewDrag(pan.x, pan.y, onLine, exposureShows && !held && mark.at != null)
                                        if (drag == PreviewDrag.EXPOSURE) {
                                            exposureFrom = model.exposure
                                            panFrom = pan.y
                                            mark.dragging = true
                                        }
                                    }
                                    if (drag != null) event.changes.forEach { it.consume() }
                                    // Nothing is changed that is not drawn: a mark closed meanwhile ends it.
                                    if (drag == PreviewDrag.EXPOSURE && mark.at != null) {
                                        val length = if (onLine) sizes.line else ExposureAnywhere.toPx()
                                        val next = exposureFromDrag(exposureFrom, pan.y - panFrom, length, model.exposureMin, model.exposureMax)
                                        val before = model.exposure
                                        if (next != before) {
                                            model.setExposureIndex(next)
                                            // One tick as it reaches or passes the camera's own exposure.
                                            if (exposureTick(before, model.exposure)) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        }
                                    }
                                }
                                if (pressed == 0) break
                            }
                        } finally {
                            mark.released()
                        }
                        if (!multi && !held) {
                            when (drag) {
                                null -> if (onLine) {
                                    mark.touched()
                                } else if (wide > 0 && tall > 0) {
                                    model.focusAt(down.position.x / wide, down.position.y / tall)
                                    if (model.status == CameraStatus.PREVIEWING) mark.show(down.position)
                                }
                                PreviewDrag.SWIPE -> swipeStep(pan.x, pan.y, minimum).let { if (it != 0) swipe(it) }
                                PreviewDrag.EXPOSURE -> Unit
                            }
                        }
                    }
                },
        )
        if (model.grid != GridKind.OFF) {
            val stops = gridStops(model.grid)
            Canvas(Modifier.fillMaxSize()) {
                val line = Color.White.copy(alpha = 0.45f)
                val w = 1.dp.toPx()
                for (f in stops) {
                    drawLine(line, Offset(this.size.width * f, 0f), Offset(this.size.width * f, this.size.height), w)
                    drawLine(line, Offset(0f, this.size.height * f), Offset(this.size.width, this.size.height * f), w)
                }
            }
        }
        // The level hint (P8.14), as GrapheneOS Camera's: a ring with a line that stays with the horizon.
        if (model.levelShown && model.countdown == null) LevelHint(model.levelRoll, model.levelDegrees, Modifier.align(Alignment.Center))
        model.countdown?.let { left ->
            val inSpec = VaultMotion.fadeIn<Float>()
            val outSpec = VaultMotion.fadeOut<Float>()
            AnimatedContent(
                left,
                transitionSpec = { (alphaIn(inSpec) + scaleIn(VaultMotion.snappy(), initialScale = 1.4f)) togetherWith alphaOut(outSpec) },
                label = "countdown",
                modifier = Modifier.align(Alignment.Center),
            ) { n ->
                Text(
                    "$n",
                    color = Color.White,
                    fontSize = 120.sp,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.semantics { contentDescription = "Photo in $n seconds" },
                )
            }
        }
        FocusOverlay(model, mark, cover)
        // Ember (Android only): the shutter's quick white flash, 80 ms (adapting.md "Camera"); else the old black blink.
        val flash = emberUi()
        val dim by animateFloatAsState(if (blink) 0.7f else 0f, if (flash) EmberMotion.quick(if (blink) 40 else 80) else tween(if (blink) 40 else 160), label = "blink")
        if (dim > 0f) Box(Modifier.fillMaxSize().background((if (flash) Color.White else Color.Black).copy(alpha = if (flash) dim * 0.6f else dim)))
        PreviewCurtain(model)
    }
}

/** The longest the black waits for a new lens, and for the camera to open. */
private const val FLIP_COVER_MS = 800L
private const val OPEN_COVER_MS = 2_500L

/**
 * Black over the preview from the camera's opening (P22.11), and from the moment the lens is switched (P22.9), until
 * the first picture is there; then it fades, so the picture neither jumps in nor shows the old lens's last frame. The
 * preview itself is untouched, and a tap, a shot or a recording under the black works as without it.
 */
@Composable
private fun PreviewCurtain(model: CameraModel) {
    // Null until the first picture after opening.
    var settled by remember { mutableStateOf<Lens?>(null) }
    val cover = remember { Animatable(1f) }
    val fade = VaultMotion.fadeOut<Float>()
    LaunchedEffect(model.lens) {
        // Also when switched back before the cover had gone.
        if (model.lens != settled || cover.value > 0f) {
            cover.snapTo(1f)
            withTimeoutOrNull(if (settled == null) OPEN_COVER_MS else FLIP_COVER_MS) {
                snapshotFlow { model.frameShown && model.status == CameraStatus.PREVIEWING }.first { it }
            }
            settled = model.lens
            cover.animateTo(0f, fade)
        }
    }
    Box(
        Modifier.fillMaxSize().drawBehind {
            // Read while drawing: solid in the very frame the lens changes.
            val alpha = if (model.lens != settled) 1f else cover.value.coerceIn(0f, 1f)
            if (alpha > 0f) drawRect(Color.Black, alpha = alpha)
        },
    )
}

/** "Focus locked", at the top of the picture (P8.4). */
@Composable
internal fun FocusLockedPill(modifier: Modifier = Modifier) {
    if (emberUi()) {
        // Ember: a floating glass pill, the lock in coral (it holds what the camera captures).
        Row(
            modifier
                .background(EmberCameraGlass, CircleShape)
                .border(1.dp, Ember.colors.hairline, CircleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(VaultIcons.Lock, contentDescription = null, tint = Ember.colors.coralText, modifier = Modifier.size(14.dp))
            Spacer(Modifier.size(6.dp))
            Text("Focus locked", color = Color.White, style = Ember.type.caption)
        }
        return
    }
    Row(
        modifier.background(Brand.Ember, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VaultIcons.Lock, contentDescription = null, tint = Brand.OnEmber, modifier = Modifier.size(14.dp))
        Spacer(Modifier.size(6.dp))
        Text("Focus locked", color = Brand.OnEmber, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The level hint (P8.14): a ring with the horizon drawn across it, turned by
 * [roll] so it stays level with the world, the degrees under it. At 0° the
 * line is brass and thicker, with one tap of haptics.
 */
@Composable
private fun LevelHint(roll: Float, degrees: Int, modifier: Modifier) {
    val haptic = LocalHapticFeedback.current
    val level = degrees == 0
    LaunchedEffect(level) { if (level) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    val color = if (level) (if (emberUi()) Ember.colors.coralText else Brand.Ember) else Color.White.copy(alpha = 0.85f)
    Column(modifier.semantics { contentDescription = if (level) "Level" else "Tilted ${abs(degrees)} degrees" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(120.dp)) {
            val r = this.size.minDimension / 2
            drawCircle(Color.White.copy(alpha = 0.6f), radius = r * 0.5f, style = Stroke(width = 1.5.dp.toPx()))
            // Fixed marks at the sides: the phone's own straight.
            drawLine(Color.White.copy(alpha = 0.6f), Offset(0f, center.y), Offset(r * 0.3f, center.y), 2.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.6f), Offset(this.size.width - r * 0.3f, center.y), Offset(this.size.width, center.y), 2.dp.toPx())
            val angle = (if (level) 0f else roll) * (kotlin.math.PI / 180).toFloat()
            val dx = kotlin.math.cos(angle) * r * 0.62f
            val dy = kotlin.math.sin(angle) * r * 0.62f
            drawLine(color, Offset(center.x - dx, center.y - dy), Offset(center.x + dx, center.y + dy), (if (level) 4 else 2).dp.toPx())
        }
        Text("${abs(degrees)}°", color = color, style = MaterialTheme.typography.labelLarge)
    }
}

/** "+0.7", "−1.3", "0": stops, to one decimal. */
internal fun exposureLabel(index: Int, stepEv: Float): String {
    val tenths = (index * stepEv * 10).roundToInt()
    if (tenths == 0) return "0"
    val sign = if (tenths > 0) "+" else "−"
    val a = abs(tenths)
    return "$sign${a / 10}.${a % 10}"
}

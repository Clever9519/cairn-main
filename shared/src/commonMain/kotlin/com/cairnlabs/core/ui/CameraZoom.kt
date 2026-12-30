package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.foundation.border
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import kotlin.math.abs
import kotlin.math.roundToInt

/** One place in the zoom pill, to touch. */
private val ZoomPlace = 48.dp

/**
 * The zoom buttons (P8.4; P22.9): places in a dark pill, the chosen one under a white pill that slides between them.
 * The chosen one is the nearest button at or under the zoom, and shows the zoom itself ("1.4×") while a pinch has it
 * between buttons.
 */
@Composable
internal fun ZoomRow(model: CameraModel) {
    if (emberUi()) {
        EmberZoomRow(model)
        return
    }
    val presets = model.zoomPresets
    val chosen = presets.indexOfLast { it <= model.zoom + 0.01f }.coerceAtLeast(0)
    val slide = animateDpAsState(ZoomPlace * chosen, VaultMotion.snappy(), label = "zoom")
    // A bar of fixed width: each word stands for a button that says it in full.
    CappedText(BAR_FONT_SCALE) {
        Box(Modifier.height(ZoomPlace)) {
            Box(Modifier.matchParentSize().padding(vertical = 1.dp).background(ZoomGlass, CircleShape))
            Box(Modifier.padding(horizontal = 4.dp)) {
                Box(
                    Modifier
                        .graphicsLayer { translationX = slide.value.toPx() }
                        .padding(horizontal = 1.dp, vertical = 5.dp)
                        .size(width = 46.dp, height = 38.dp)
                        .background(Color.White.copy(alpha = 0.92f), CircleShape),
                )
                Row {
                    presets.forEachIndexed { index, preset ->
                        val on = index == chosen
                        Box(
                            Modifier
                                .size(ZoomPlace)
                                .pressScale()
                                .clip(CircleShape)
                                .clickable { model.zoomTo(preset) }
                                .semantics {
                                    contentDescription = "Zoom ${zoomLabel(preset)}"
                                    selected = on
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                zoomLabel(if (on) model.zoom else preset),
                                color = if (on) Color.Black else Color.White.copy(alpha = 0.9f),
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = if (on) 12.5.sp else 11.5.sp, letterSpacing = 0.sp).tabular(),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "0.6×", "1×", "2.5×": one decimal, none when whole. */
internal fun zoomLabel(ratio: Float): String {
    val tenths = (ratio * 10).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}×" else "${tenths / 10}.${abs(tenths % 10)}×"
}

/**
 * Front or back. The icon turns half a circle with each flip. P21.6: its own round button at the end of the zoom row,
 * in the zoom pill's dark glass. It stays while the new lens opens, so the turn is seen, but cannot be pressed.
 */
@Composable
internal fun LensSwitch(model: CameraModel, enabled: Boolean) {
    if (emberUi()) {
        EmberLensSwitch(model, enabled)
        return
    }
    val turn by animateFloatAsState(if (model.lens == Lens.BACK) 0f else 180f, VaultMotion.move(), label = "lens")
    VaultIconButton(
        onClick = model::switchLens,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = ZoomGlass,
            contentColor = Color.White,
            disabledContainerColor = ZoomGlass,
            disabledContentColor = Color.White.copy(alpha = 0.5f),
        ),
        modifier = Modifier.size(48.dp).padding(1.dp),
    ) {
        Icon(
            VaultIcons.Cameraswitch,
            contentDescription = if (model.lens == Lens.BACK) "Switch to front camera" else "Switch to back camera",
            modifier = Modifier.size(24.dp).graphicsLayer { rotationY = turn },
        )
    }
}

// ---- Ember (Android only) --------------------------------------------------------------------------------------

/**
 * Ember's zoom chips: places in a floating glass pill, the chosen one under an inverse pill (white, black figures) that
 * slides between them on the indicator spring (motion.md "Sliding indicator").
 */
@Composable
private fun EmberZoomRow(model: CameraModel) {
    val c = Ember.colors
    val presets = model.zoomPresets
    val chosen = presets.indexOfLast { it <= model.zoom + 0.01f }.coerceAtLeast(0)
    val slide = animateDpAsState(ZoomPlace * chosen, EmberMotion.springIndicator(), label = "zoom")
    CappedText(BAR_FONT_SCALE) {
        Box(Modifier.height(ZoomPlace)) {
            Box(
                Modifier
                    .matchParentSize()
                    .padding(vertical = 1.dp)
                    .background(EmberCameraGlass, CircleShape)
                    .border(1.dp, c.hairline, CircleShape),
            )
            Box(Modifier.padding(horizontal = 4.dp)) {
                Box(
                    Modifier
                        .graphicsLayer { translationX = slide.value.toPx() }
                        .padding(horizontal = 1.dp, vertical = 5.dp)
                        .size(width = 46.dp, height = 38.dp)
                        .background(c.inverse, CircleShape),
                )
                Row {
                    presets.forEachIndexed { index, preset ->
                        val on = index == chosen
                        Box(
                            Modifier
                                .size(ZoomPlace)
                                .emberPress()
                                .clip(CircleShape)
                                .clickable { model.zoomTo(preset) }
                                .semantics {
                                    contentDescription = "Zoom ${zoomLabel(preset)}"
                                    selected = on
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                zoomLabel(if (on) model.zoom else preset),
                                color = if (on) c.onInverse else Color.White.copy(alpha = 0.9f),
                                style = Ember.type.caption.copy(fontSize = if (on) 13.sp else 12.sp, letterSpacing = 0.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium).tabular(),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Front or back, as an Ember camera circle; the icon turns half a circle on each flip, on the Nav curve. */
@Composable
private fun EmberLensSwitch(model: CameraModel, enabled: Boolean) {
    val turn by animateFloatAsState(if (model.lens == Lens.BACK) 0f else 180f, EmberMotion.nav(EmberMotion.ContainerOpenMs, reduced = emberReduced()), label = "lens")
    EmberCameraButton(
        if (model.lens == Lens.BACK) "Switch to front camera" else "Switch to back camera",
        model::switchLens,
        enabled = enabled,
    ) { tint ->
        Icon(VaultIcons.Cameraswitch, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp).graphicsLayer { rotationY = turn })
    }
}

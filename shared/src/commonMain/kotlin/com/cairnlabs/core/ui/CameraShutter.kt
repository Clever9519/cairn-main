package com.cairnlabs.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberUi
import androidx.compose.ui.graphics.drawscope.Stroke

/** P21.6: the shutter's outer ring, as the board's (84 dp, a 4 dp white ring). */
internal val ShutterSize = 84.dp

/** P21.6: the side buttons and the last shot are 52 dp, as on the Camera board. */
internal val SideSize = 52.dp

/** P21.6: the last shot is a rounded square (the board's thumb), so it can't be read as a round button. */
internal val LastShotShape = RoundedCornerShape(16.dp)

/** How far the shutter shrinks under a finger (P22.9). */
private const val SHUTTER_PRESSED = 0.9f

/** The shape inside the shutter's ring: one shape that morphs between these (P22.9), and what the button does. */
internal enum class ShutterLook(val across: Dp, val corner: Dp, val color: Color, val says: String) {
    PHOTO(66.dp, 33.dp, Color.White, "Take photo"),

    /** The self-timer is counting: a square to stop it. */
    COUNTING(30.dp, 8.dp, Color.White, "Stop the timer"),
    VIDEO(66.dp, 33.dp, Brand.Signal, "Start recording"),
    RECORDING(30.dp, 8.dp, Brand.Signal, "Stop recording"),
}

internal fun shutterLook(mode: CaptureMode, counting: Boolean, recording: Boolean): ShutterLook = when {
    recording -> ShutterLook.RECORDING
    mode == CaptureMode.VIDEO -> ShutterLook.VIDEO
    counting -> ShutterLook.COUNTING
    else -> ShutterLook.PHOTO
}

/** The shutter and the record button (P7.3; P8.3; one button since P22.9). It acts on the release, with no delay. */
@Composable
internal fun Shutter(look: ShutterLook, enabled: Boolean, onClick: () -> Unit, progress: Float = 0f) {
    if (emberUi()) {
        EmberShutter(look, enabled, onClick, progress)
        return
    }
    val across = animateDpAsState(look.across, VaultMotion.snappy(), label = "shutter size")
    val corner = animateDpAsState(look.corner, VaultMotion.snappy(), label = "shutter corner")
    val color = animateColorAsState(look.color, VaultMotion.fadeIn(), label = "shutter colour")
    Box(
        Modifier
            .size(ShutterSize)
            .pressScale(enabled, pressed = SHUTTER_PRESSED)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(CircleShape)
            .border(4.dp, Color.White, CircleShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = look.says },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Read while drawing, so the morph redraws and lays nothing out again.
            val side = across.value.toPx()
            val round = corner.value.toPx().coerceIn(0f, side / 2)
            drawRoundRect(color.value, Offset(center.x - side / 2, center.y - side / 2), Size(side, side), CornerRadius(round))
            // P34.5: Auto scan's ring, over the white one (the 4 dp border), from the top round to full.
            if (progress > 0f) {
                val line = 4.dp.toPx()
                drawArc(
                    Brand.Ember,
                    startAngle = -90f,
                    sweepAngle = 360f * progress.coerceAtMost(1f),
                    useCenter = false,
                    topLeft = Offset(line / 2f, line / 2f),
                    size = Size(size.width - line, size.height - line),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(line, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
        }
    }
}

/** A round glass button beside the shutter: pause, or a photo while recording (P8.4). */
@Composable
internal fun RoundControl(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    if (emberUi()) {
        EmberCameraButton(description, onClick, enabled = enabled, size = SideSize) { tint ->
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
        return
    }
    VaultIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(containerColor = SideGlass, contentColor = Color.White),
        modifier = Modifier.size(SideSize),
    ) { Icon(icon, contentDescription = description, modifier = Modifier.size(24.dp)) }
}

/** Where the last shot will be: a faint square with the vault's own mark in it (P26.5, H6), before the first one. */
@Composable
internal fun EmptyShot(modifier: Modifier = Modifier) {
    val ember = emberUi()
    Box(
        modifier
            .size(SideSize)
            .clip(LastShotShape)
            .background(if (ember) EmberCameraGlass else Color.White.copy(alpha = 0.08f))
            .border(if (ember) 1.dp else 2.dp, if (ember) Ember.colors.hairline else Color.White.copy(alpha = 0.3f), LastShotShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            com.cairnlabs.core.ui.theme.VaultIcons.LockFilled,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.3f),
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * The last photo or video saved ([last]), in the corner. A new one pops from 0.6 over the one before, which stays until
 * the new picture has arrived. Each picture is leased from the grid's thumbnails while it is drawn
 * ([rememberTileThumbnail]) and given back when it leaves.
 */
@Composable
internal fun LastShot(last: ItemV2?, thumbnails: ThumbnailRequests<ImageBitmap>, onOpen: (ItemV2) -> Unit) {
    if (last == null) {
        EmptyShot()
        return
    }
    // The newest one whose picture has arrived, and the one it is popping over.
    var shown by remember { mutableStateOf<ItemV2?>(null) }
    var under by remember { mutableStateOf<ItemV2?>(null) }
    Box(
        Modifier
            .size(SideSize)
            .pressScale()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) { onOpen(last) }
            .semantics { contentDescription = if (last.mediaType == ItemV2.MEDIA_VIDEO) "Last video" else "Last photo" },
    ) {
        if (under == null) EmptyShot()
        for (item in listOfNotNull(under, shown, last).distinctBy { it.id.toHex() }) {
            key(item.id.toHex()) {
                ShotLayer(
                    item,
                    thumbnails,
                    onArrived = {
                        if (shown?.id != item.id) {
                            under = shown
                            shown = item
                        }
                    },
                    onSettled = { if (shown?.id == item.id) under = null },
                )
            }
        }
    }
}

/** One picture of [LastShot]: nothing until it has arrived (or will not), then it pops in. */
@Composable
private fun ShotLayer(item: ItemV2, thumbnails: ThumbnailRequests<ImageBitmap>, onArrived: () -> Unit, onSettled: () -> Unit) {
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, thumbnails)
    val ready = thumbnail.image != null || thumbnail.missing
    val pop = remember { Animatable(0.6f) }
    val ember = emberUi()
    val spec: androidx.compose.animation.core.FiniteAnimationSpec<Float> = if (ember) EmberMotion.springMenu() else VaultMotion.snappy()
    LaunchedEffect(ready) {
        if (ready) {
            onArrived()
            pop.animateTo(1f, spec)
            onSettled()
        }
    }
    if (!ready) return
    Box(
        Modifier
            .size(SideSize)
            .graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
            }
            .clip(LastShotShape)
            .background(if (ember) Ember.colors.surface2 else Color(0xFF302622))
            .border(2.dp, Color.White.copy(alpha = 0.9f), LastShotShape),
        contentAlignment = Alignment.Center,
    ) {
        thumbnail.image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

// ---- Ember (Android only) --------------------------------------------------------------------------------------

/** Ember's shutter ring: 76 dp across with a 4 dp ring, inside the 84 dp the row keeps for it. */
private val EmberRing = 76.dp
private val EmberRingWidth = 4.dp

/** The shape inside Ember's ring for [look]: across, corner, and whether it is the capture colour (coral). */
private fun emberInner(look: ShutterLook): Triple<Dp, Dp, Boolean> = when (look) {
    ShutterLook.PHOTO -> Triple(62.dp, 31.dp, false)
    ShutterLook.COUNTING -> Triple(28.dp, 8.dp, false)
    ShutterLook.VIDEO -> Triple(62.dp, 31.dp, true)
    ShutterLook.RECORDING -> Triple(28.dp, 8.dp, true)
}

/**
 * Ember's shutter (adapting.md "Camera"): a white ring with the inverse fill inside it; in Video the fill is coral, and
 * it morphs into a 28 dp rounded square while recording (or while the timer counts). Pressed, it shrinks to 0.9 and
 * springs back (motion.md "Press"). It acts on the release, with no delay, as before.
 */
@Composable
private fun EmberShutter(look: ShutterLook, enabled: Boolean, onClick: () -> Unit, progress: Float) {
    val c = Ember.colors
    val (inner, round, capture) = emberInner(look)
    val across = animateDpAsState(inner, EmberMotion.springIndicator(), label = "shutter size")
    val corner = animateDpAsState(round, EmberMotion.springIndicator(), label = "shutter corner")
    val color = animateColorAsState(if (capture) c.coral else c.inverse, EmberMotion.quick(), label = "shutter colour")
    val ring = c.inverse
    Box(
        Modifier
            .size(ShutterSize)
            .emberPress(enabled, pressed = SHUTTER_PRESSED)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(CircleShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = look.says },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(EmberRing)) {
            val width = EmberRingWidth.toPx()
            drawCircle(ring, radius = size.minDimension / 2 - width / 2, style = Stroke(width))
            // Auto scan's ring (P34.5), in coral over the white one, from the top round to full.
            if (progress > 0f) {
                drawArc(
                    c.coral,
                    startAngle = -90f,
                    sweepAngle = 360f * progress.coerceAtMost(1f),
                    useCenter = false,
                    topLeft = Offset(width / 2f, width / 2f),
                    size = Size(size.width - width, size.height - width),
                    style = Stroke(width, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
            val side = across.value.toPx()
            val r = corner.value.toPx().coerceIn(0f, side / 2)
            drawRoundRect(color.value, Offset(center.x - side / 2, center.y - side / 2), Size(side, side), CornerRadius(r))
        }
    }
}

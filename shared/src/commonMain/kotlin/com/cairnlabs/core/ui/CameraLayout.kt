package com.cairnlabs.core.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.camera.PhotoRatio
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.isLargeText
import kotlin.math.roundToInt

/*
 * The camera screen's decisions as plain code (P22.9): where the preview goes and what the controls say. The
 * composables are in CameraFrame.kt, CameraTopBar.kt, CameraZoom.kt, CameraPreviewArea.kt and CameraScreen.kt.
 */

/** The system bars at the top and bottom of the camera's window, in pixels. */
internal data class CameraInsets(val top: Int, val bottom: Int)

/** Where everything on the camera screen goes, in pixels. */
internal data class CameraLayout(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    /** The top bar's lower edge. */
    val barBottom: Int,
    /** The bottom controls' upper edge. */
    val controlsTop: Int,
) {
    val bottom: Int get() = top + height

    /** Controls lie over the preview there, so a scrim is drawn under them. */
    val topScrim: Boolean get() = top < barBottom
    val bottomScrim: Boolean get() = bottom > controlsTop

    /** The part of the preview no bar lies over: the zoom, the messages and the scanner's frame stay inside it. */
    val clearTop: Int get() = maxOf(top, barBottom)
    val clearBottom: Int get() = maxOf(minOf(bottom, controlsTop), clearTop)
}

/**
 * The preview's place on a [width] x [height] screen. [ratio] is the preview's width over its height. It starts at the
 * top bar's lower edge, full width. If it would run under the controls it moves up, as far as the top of the screen; if
 * it still would, it lies under them. A preview taller than the screen is fitted by height and centred.
 */
internal fun cameraLayout(width: Int, height: Int, insets: CameraInsets, ratio: Float, barHeight: Int, controlsHeight: Int): CameraLayout {
    var w = width
    var h = (width / ratio).roundToInt()
    if (h > height) {
        h = height
        w = (height * ratio).roundToInt().coerceAtMost(width)
    }
    val barBottom = insets.top + barHeight
    val controlsTop = height - insets.bottom - controlsHeight
    val top = minOf(barBottom, controlsTop - h).coerceAtLeast(0)
    return CameraLayout((width - w) / 2, top, w, h, barBottom, controlsTop)
}

/** Whether the black between the preview and the controls holds a [zoomHeight] tall zoom row. */
internal fun zoomBelow(at: CameraLayout, zoomHeight: Int): Boolean = at.controlsTop - at.bottom >= zoomHeight

/**
 * The zoom row's top (with the lens switch): in the middle of the black under the preview when it fits there, so nothing
 * lies on the picture; else (16:9, video, short screens, large text) on the preview, [gap] above its lower edge or the
 * controls, whichever is higher.
 */
internal fun zoomTop(at: CameraLayout, zoomHeight: Int, gap: Int): Int =
    if (zoomBelow(at, zoomHeight)) at.bottom + (at.controlsTop - at.bottom - zoomHeight) / 2 else at.clearBottom - gap - zoomHeight

internal fun ratioLabel(ratio: PhotoRatio): String = if (ratio == PhotoRatio.FOUR_THREE) "4:3" else "16:9"

/**
 * The words of the quick settings pill (P22.9): "4:3 · Timer off" in Photo, "1080p · 30" in Video, with "No sound" when
 * sound is off. [short] (large text): the first part only.
 */
internal fun cameraSummary(model: CameraModel, short: Boolean = false): String {
    if (model.mode == CaptureMode.VIDEO) {
        val size = (model.recordingQuality ?: model.videoOptions.quality).label
        if (short) return size
        val rate = if (model.videoOptions.fps60 && model.videoAbilities.fps60) "60" else "30"
        return "$size · $rate" + if (model.sound) "" else " · No sound"
    }
    val shape = ratioLabel(model.ratio)
    return if (short) shape else "$shape · ${timerLabel(model.timer)}"
}

/** One tile of the quick settings: its name, its value, whether it is lit, and what a tap does. */
internal class QuickTile(val label: String, val value: String, val icon: ImageVector, val on: Boolean, val tap: () -> Unit)

/** Tiles to a row: four, three with large text, and two where a name would otherwise break in the middle. */
internal fun quickColumns(fontScale: Float): Int = when {
    fontScale >= 1.7f -> 2
    isLargeText(fontScale) -> 3
    else -> 4
}

private fun onOff(on: Boolean) = if (on) "On" else "Off"

/**
 * The quick settings in order (P8.15). Photo: shape, grid, timer, self light (front camera), level. Video: size, 60 fps
 * and stabilisation where the lens has them, sound.
 */
internal fun quickTiles(model: CameraModel): List<QuickTile> = buildList {
    if (model.mode == CaptureMode.PHOTO) {
        add(
            QuickTile("Ratio", ratioLabel(model.ratio), VaultIcons.AspectRatio, model.ratio == PhotoRatio.SIXTEEN_NINE) {
                model.selectRatio(if (model.ratio == PhotoRatio.FOUR_THREE) PhotoRatio.SIXTEEN_NINE else PhotoRatio.FOUR_THREE)
            },
        )
        val grid = when (model.grid) {
            GridKind.OFF -> "Off"
            GridKind.THIRDS -> "3×3"
            GridKind.QUARTERS -> "4×4"
            GridKind.GOLDEN -> "Golden"
        }
        add(QuickTile("Grid", grid, VaultIcons.GridOn, model.grid != GridKind.OFF, model::cycleGrid))
        val timer = if (model.timer == SelfTimer.OFF) "Off" else "${model.timer.seconds} s"
        add(QuickTile("Timer", timer, VaultIcons.Timer, model.timer != SelfTimer.OFF, model::cycleTimer))
        if (model.lens == Lens.FRONT) {
            add(QuickTile("Self light", onOff(model.selfLight), VaultIcons.FlashlightOn, model.selfLight) { model.setSelfLightOn(!model.selfLight) })
        }
        add(QuickTile("Level", onOff(model.level), VaultIcons.Exposure, model.level) { model.setLevelOn(!model.level) })
    } else {
        model.recordingQuality?.let { q ->
            add(QuickTile("Quality", q.label, VaultIcons.Videocam, q == VideoQuality.UHD, model::cycleVideoQuality))
        }
        if (model.videoAbilities.fps60) {
            add(QuickTile("60 fps", onOff(model.videoOptions.fps60), VaultIcons.Fps60, model.videoOptions.fps60, model::toggleFps60))
        }
        if (model.videoAbilities.stabilisation) {
            val on = model.videoOptions.stabilised
            add(QuickTile("Stabilise", onOff(on), VaultIcons.VideoStable, on, model::toggleStabilisation))
        }
        add(QuickTile("Sound", onOff(model.sound), if (model.sound) VaultIcons.Mic else VaultIcons.MicOff, model.sound, model::toggleSound))
    }
}

/** What lies over the camera and Back closes first (P22.9). The screen that handles Back holds it. */
@Stable
class CameraPanels {
    var quickOpen by mutableStateOf(false)

    /** Closes the quick settings if they are open; true when this was all that Back had to do. */
    fun closeQuick(): Boolean {
        if (!quickOpen) return false
        quickOpen = false
        return true
    }
}

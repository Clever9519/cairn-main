package com.cairnlabs.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

internal val CameraTopBarHeight = 56.dp

/** From the zoom row to the picture's lower edge, when it lies on the picture. */
private val ZoomGap = 11.dp

/** The preview's rounded corners, drawn over it in the surround's colour. */
internal val PreviewCorner = 22.dp

/**
 * The camera's layout (P22.9): the controls are measured first, then [cameraLayout] places the preview, so its size and
 * place change in one step.
 *
 * The preview is a secure `SurfaceView`: it is only measured and placed here, never clipped, scaled, faded or blurred.
 * Its corners are [surround]-coloured shapes drawn over it, none at a corner that touches the screen's top or bottom
 * edge, and the scrims are drawn only where controls lie over it ([scrimsAlways]: on the self light's white too).
 * [onPicture] fills the part of the preview that neither a bar nor the zoom lies over. [zoom] goes where [zoomTop]
 * puts it: under the preview when there is room, else on it.
 */
@Composable
internal fun CameraFrame(
    ratio: Float,
    surround: Color,
    scrimsAlways: Boolean,
    preview: @Composable () -> Unit,
    onPicture: @Composable () -> Unit,
    zoom: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    /** Told how much of the preview lies under the bars and the zoom, as it is placed. */
    covered: PreviewCover,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing
    val insets = CameraInsets(safe.getTop(density), safe.getBottom(density))
    val startInset = safe.getLeft(density, direction)
    val endInset = safe.getRight(density, direction)
    Layout(
        contents = listOf(
            preview,
            { Scrim(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 1f to Color.Transparent)) },
            { Scrim(Brush.verticalGradient(0f to Color.Transparent, 0.3f to Color.Black.copy(alpha = 0.55f), 1f to Color.Black.copy(alpha = 0.7f))) },
            { CornerMask(surround, top = true) },
            { CornerMask(surround, top = false) },
            onPicture,
            topBar,
            controls,
            zoom,
        ),
        modifier = modifier.fillMaxSize(),
    ) { slots, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val across = (width - startInset - endInset).coerceAtLeast(0)
        val bottomControls = slots[7].map { it.measure(Constraints(minWidth = across, maxWidth = across, maxHeight = height)) }
        val bar = CameraTopBarHeight.roundToPx()
        val at = cameraLayout(width, height, insets, ratio, bar, bottomControls.maxOfOrNull { it.height } ?: 0)

        // Before the preview is measured and drawn, which read it.
        val zoomRow = slots[8].map { it.measure(Constraints(minWidth = at.width, maxWidth = at.width, maxHeight = height)) }
        val zoomHeight = zoomRow.maxOfOrNull { it.height } ?: 0
        val zoomAt = zoomTop(at, zoomHeight, ZoomGap.roundToPx())
        // Where the picture is free of the zoom: all of it up to the bars when the zoom is below.
        val freeBottom = if (zoomHeight > 0 && !zoomBelow(at, zoomHeight)) maxOf(zoomAt, at.clearTop) else at.clearBottom
        covered.top = at.clearTop - at.top
        covered.bottom = at.bottom - freeBottom

        fun fixed(slot: Int, w: Int, h: Int) = slots[slot].map { it.measure(Constraints.fixed(w.coerceAtLeast(0), h.coerceAtLeast(0))) }
        val picture = fixed(0, at.width, at.height)
        val topShade = if (at.topScrim || scrimsAlways) fixed(1, width, at.barBottom + 24.dp.roundToPx()) else emptyList()
        val bottomShadeTop = (at.controlsTop - 40.dp.roundToPx()).coerceAtLeast(0)
        val bottomShade = if (at.bottomScrim || scrimsAlways) fixed(2, width, height - bottomShadeTop) else emptyList()
        val corner = PreviewCorner.roundToPx()
        val topCorners = if (at.top > 0) fixed(3, at.width, corner) else emptyList()
        val bottomCorners = if (at.bottom < height) fixed(4, at.width, corner) else emptyList()
        val clear = fixed(5, at.width, freeBottom - at.clearTop)
        val barParts = fixed(6, across, bar)

        layout(width, height) {
            picture.forEach { it.place(at.left, at.top) }
            topShade.forEach { it.place(0, 0) }
            bottomShade.forEach { it.place(0, bottomShadeTop) }
            topCorners.forEach { it.place(at.left, at.top) }
            bottomCorners.forEach { it.place(at.left, at.bottom - corner) }
            clear.forEach { it.place(at.left, at.clearTop) }
            barParts.forEach { it.place(startInset, insets.top) }
            bottomControls.forEach { it.place(startInset, at.controlsTop) }
            zoomRow.forEach { it.place(at.left, zoomAt) }
        }
    }
}

@Composable
private fun Scrim(brush: Brush) = Box(Modifier.fillMaxSize().background(brush))

/** The two corners of one end of the preview: what lies outside a quarter circle, in the surround's [color]. */
@Composable
private fun CornerMask(color: Color, top: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        val r = size.height
        for (leftSide in listOf(true, false)) {
            val x = if (leftSide) 0f else size.width - r
            val square = Path().apply { addRect(Rect(x, 0f, x + r, r)) }
            val centre = Offset(if (leftSide) r else size.width - r, if (top) r else 0f)
            val circle = Path().apply { addOval(Rect(centre, r)) }
            drawPath(Path.combine(PathOperation.Difference, square, circle), color)
        }
    }
}

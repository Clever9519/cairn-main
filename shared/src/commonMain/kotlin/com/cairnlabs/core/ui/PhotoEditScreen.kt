package com.cairnlabs.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.cairnlabs.core.ui.theme.animationsOn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.edit.CropAspect
import com.cairnlabs.core.edit.CropHandle
import com.cairnlabs.core.edit.NormRect
import com.cairnlabs.core.edit.PhotoEditModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlin.math.hypot

/**
 * P16.7: crop and rotate one photo (restyled P21.5). [image] is the viewer's
 * decoded photo, used only to draw; the saved photo is made from the original at
 * full size. Opened over the viewer, in the app's own window (FLAG_SECURE).
 * Ratio chips, a clockwise turn and Reset under the picture; Save asks copy or
 * replace; leaving with unsaved changes asks "Discard?". Only the turn and the frame settle (P22 B11); nothing else animates it
 * out, so a lock removes the picture in the same frame.
 */
@Composable
fun PhotoEditScreen(
    model: PhotoEditModel,
    image: ImageBitmap,
    onClose: () -> Unit,
    /**
     * P9.3: crop for sharing instead of saving. Given, the button reads "Use"
     * and hands back the crop in the photo as normally shown and the turn.
     */
    onUseCrop: ((NormRect, Int) -> Unit)? = null,
    /** Private gallery: with [onUseCrop], the boxes drawn over the shared copy, measured on the copy (CoverMath.inCrop). */
    onUseCovers: ((List<com.cairnlabs.core.edit.Cover>) -> Unit)? = null,
    /** P21.5: takes the Back button while this is open (see [ViewerScreen]). */
    holdBack: @Composable (onBack: () -> Unit) -> Unit = {},
) {
    var saveSheet by remember { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val close = {
        when (editCloseStep(model.busy, model.unsaved, sharing = onUseCrop != null)) {
            EditClose.STAY -> {}
            EditClose.ASK -> confirmDiscard = true
            EditClose.CLOSE -> onClose()
        }
    }
    holdBack(close)
    // P12.3b K2: after a Replace the original is in Recently deleted; the editor closes on the new photo.
    if (model.replaced && model.savedAnyway == null) LaunchedEffect(Unit) { onClose() }
    val ember = emberUi()
    DarkChrome {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = if (ember) 8.dp else 4.dp, end = 12.dp, top = if (ember) 4.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ember) {
                    EmberCircleButton(VaultIcons.Close, "Cancel", close, enabled = !model.busy, fill = EMBER_EDIT_FILL, tint = Color.White)
                } else {
                    VaultIconButton(onClick = close, enabled = !model.busy) { Icon(VaultIcons.Close, contentDescription = "Cancel", tint = Color.White) }
                }
                Text(
                    if (onUseCrop != null) "Crop for sharing" else "Edit",
                    color = Color.White,
                    style = if (ember) Ember.type.listTitle else MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).padding(start = if (ember) 12.dp else 4.dp),
                )
                if (onUseCrop != null) {
                    VaultButton(
                        onClick = {
                            onUseCovers?.invoke(model.coversInCrop)
                            onUseCrop(com.cairnlabs.core.edit.CropMath.unrotate(model.crop, model.rotation), model.rotation)
                        },
                        enabled = model.changed,
                    ) { Text("Use") }
                } else {
                    // P12.3b K2: only an edit not yet saved; a second Save made a second copy.
                    VaultButton(onClick = { saveSheet = true }, enabled = model.unsaved && !model.busy && !model.replaced) {
                        Text("Save")
                    }
                }
            }
            if (model.busy) BusyBar(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))

            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CropArea(model, image)
            }

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                if (model.covering) {
                    VaultChip(COVER_SOLID, selected = !model.coarse, onClick = { model.selectCoarse(false) }, enabled = !model.busy)
                    VaultChip(COVER_COARSE, selected = model.coarse, onClick = { model.selectCoarse(true) }, enabled = !model.busy)
                    VaultChip(COVER_UNDO, selected = false, onClick = model::undoCover, enabled = model.covers.isNotEmpty() && !model.busy)
                } else {
                    for (aspect in CropAspect.entries) {
                        VaultChip(aspect.label, selected = model.aspect == aspect, onClick = { model.selectAspect(aspect) }, enabled = !model.busy)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            ) {
                if (ember) {
                    EmberEditTool(VaultIcons.RotateRight, "Turn", model::rotateRight, enabled = !model.busy, description = "Turn a quarter clockwise")
                    EmberEditTool(
                        VaultIcons.VisibilityOff,
                        if (model.covering) COVER_DONE else COVER_TOOL,
                        model::toggleCovering,
                        enabled = !model.busy,
                        description = if (model.covering) "Done covering" else "Cover part of the photo",
                    )
                    EmberEditTool(VaultIcons.RestartAlt, "Reset", model::reset, enabled = model.changed && !model.busy)
                } else {
                    BarAction(
                        VaultIcons.RotateRight,
                        "Turn",
                        model::rotateRight,
                        Modifier.widthIn(min = 72.dp),
                        enabled = !model.busy,
                        tint = Color.White,
                        description = "Turn a quarter clockwise",
                    )
                    BarAction(
                        VaultIcons.VisibilityOff,
                        if (model.covering) COVER_DONE else COVER_TOOL,
                        model::toggleCovering,
                        Modifier.widthIn(min = 72.dp),
                        enabled = !model.busy,
                        tint = Color.White,
                        description = if (model.covering) "Done covering" else "Cover part of the photo",
                    )
                    BarAction(
                        VaultIcons.RestartAlt,
                        "Reset",
                        model::reset,
                        Modifier.widthIn(min = 72.dp),
                        enabled = model.changed && !model.busy,
                        tint = Color.White,
                    )
                }
            }
            Text(
                if (model.covering) {
                    COVER_HELP
                } else if (onUseCrop != null) {
                    "Only the shared copy is cropped. The photo in the vault is not changed."
                } else if (model.savedAsCopy) {
                    EDIT_SAVED_AS_COPY
                } else {
                    "Saved as a new JPEG, without location, camera details or other metadata. The original stays unless you replace it."
                },
                color = Color.White.copy(alpha = 0.7f),
                style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = if (ember) 12.dp else 8.dp),
            )
        }
    }

    // Outside the dark chrome: sheets and dialogs follow the phone's theme.
    if (saveSheet) {
        VaultSheet(onDismiss = { saveSheet = false }, title = "Save the edit") {
            ListGroup {
                ListRow(
                    "Save as a copy",
                    icon = VaultIcons.AddPhotoAlternate,
                    detail = "The original stays as it is.",
                    onClick = {
                        saveSheet = false
                        model.save(replace = false)
                    },
                )
                ListRow(
                    "Replace the original",
                    icon = VaultIcons.Delete,
                    tone = Tone.ERROR,
                    detail = "The original moves to Recently deleted.",
                    onClick = {
                        saveSheet = false
                        confirmReplace = true
                    },
                )
            }
            QuietAction("Keep editing", { saveSheet = false }, Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally))
        }
    }
    if (confirmReplace) {
        VaultDialog(
            title = "Replace the original?",
            onDismiss = { confirmReplace = false },
            confirm = DialogAction(
                "Replace",
                {
                    confirmReplace = false
                    model.save(replace = true)
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Cancel", { confirmReplace = false }),
            text = "The edited photo is saved and the original moves to Recently deleted. It is kept for 30 days, " +
                "then deleted for good; Delete now there removes it at once." +
                if (model.covers.isNotEmpty()) " Until then, the photo without its covers is there too." else "",
            icon = VaultIcons.DeleteForever,
            tone = Tone.ERROR,
        )
    }
    if (confirmDiscard) {
        VaultDialog(
            title = "Discard your changes?",
            onDismiss = { confirmDiscard = false },
            confirm = DialogAction(
                "Discard",
                {
                    confirmDiscard = false
                    onClose()
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Keep editing", { confirmDiscard = false }),
            text = "The photo stays as it was.",
        )
    }
    model.error?.let { error ->
        val incomplete = model.savedAnyway != null
        val done = { if (incomplete) model.acknowledge() else model.dismissError() }
        VaultDialog(
            title = if (incomplete) "Saved, with the original kept" else "Not saved",
            onDismiss = done,
            confirm = DialogAction("OK", done),
            dismiss = null,
            text = error,
        )
    }
}

/** P12.3b K2: under the photo after Save › Save as a copy, until the next change. */
internal const val EDIT_SAVED_AS_COPY = "Saved as a new photo. The original is unchanged."

/** What a tap on ✕, or Back, does in the editor. */
internal enum class EditClose { STAY, ASK, CLOSE }

/**
 * Nothing while a save runs; "Discard?" when changes were not saved. A crop for [sharing] is not kept
 * anywhere either way, so it just closes.
 */
internal fun editCloseStep(busy: Boolean, unsaved: Boolean, sharing: Boolean): EditClose = when {
    busy -> EditClose.STAY
    unsaved && !sharing -> EditClose.ASK
    else -> EditClose.CLOSE
}

/** The photo turned as chosen, fitted to the space, with the crop frame over it. */
@Composable
private fun CropArea(model: PhotoEditModel, image: ImageBitmap) {
    val (shownW, shownH) = model.shownSize
    val currentModel by rememberUpdatedState(model)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ratio = shownW / shownH
        val boxW = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val boxH = boxW / ratio
        val density = LocalDensity.current
        val handleRadius = with(density) { 28.dp.toPx() }
        // A turn is drawn turning (P22 B11): the layout is already the new one and the layer settles into it.
        // The new look turns a layer as large as the space, so the page is fitted to the space all the way round.
        val settle = Modifier.turnSettle((model.rotation / 90) and 3, image.width, image.height, Unit)
        val ember = com.cairnlabs.core.ui.ember.emberUi()
        Box(if (ember) Modifier.fillMaxSize().then(settle) else Modifier, contentAlignment = Alignment.Center) {
        Box(Modifier.size(boxW, boxH).then(if (ember) Modifier else settle)) {
            // Drawn before the turn at the turned box's size swapped, then turned into place.
            val sideways = model.rotation % 180 != 0
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .align(Alignment.Center)
                    .requiredSize(if (sideways) boxH else boxW, if (sideways) boxW else boxH)
                    .rotate(model.rotation.toFloat()),
            )
            var grabbed by remember { mutableStateOf<CropHandle?>(null) }
            val crop = model.crop
            // The frame settles into a Reset or a new ratio; under the finger, or after a turn, it follows at once.
            val shown = remember { Animatable(Rect(crop.left, crop.top, crop.right, crop.bottom), Rect.VectorConverter) }
            val lastRotation = remember { intArrayOf(model.rotation) }
            val settle = VaultMotion.settle<Rect>().orAtOnce()
            val moving = animationsOn()
            LaunchedEffect(crop, model.rotation) {
                val to = Rect(crop.left, crop.top, crop.right, crop.bottom)
                val turned = lastRotation[0] != model.rotation
                lastRotation[0] = model.rotation
                if (grabbed != null || turned || !moving) shown.snapTo(to) else shown.animateTo(to, settle)
            }
            // Private gallery: a box being drawn with the Cover tool, from where the finger went down to where it is.
            var drawing by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = if (model.covering) "Draw a box to cover" else "Crop frame" }
                    .pointerInput(model.rotation, model.aspect, model.covering) {
                        if (currentModel.covering) {
                            detectDragGestures(
                                onDragStart = { at -> drawing = at to at },
                                onDragEnd = {
                                    drawing?.let { (a, b) -> currentModel.addCover(a.x / size.width, a.y / size.height, b.x / size.width, b.y / size.height) }
                                    drawing = null
                                },
                                onDragCancel = { drawing = null },
                            ) { change, amount ->
                                change.consume()
                                drawing = drawing?.let { (a, b) -> a to (b + amount) }
                            }
                        } else {
                            detectDragGestures(
                                onDragStart = { at -> grabbed = handleAt(at, currentModel.crop, size.width.toFloat(), size.height.toFloat(), handleRadius) },
                                onDragEnd = { grabbed = null },
                                onDragCancel = { grabbed = null },
                            ) { change, amount ->
                                val handle = grabbed ?: return@detectDragGestures
                                change.consume()
                                currentModel.drag(handle, amount.x / size.width, amount.y / size.height)
                            }
                        }
                    },
            ) {
                for (c in model.covers) {
                    val at = Offset(c.rect.left * size.width, c.rect.top * size.height)
                    val box = Size(c.rect.width * size.width, c.rect.height * size.height)
                    drawRect(if (c.coarse) Color(0xFF5A5A5A) else Color.Black, at, box)
                    if (c.coarse) {
                        // A hint of the coarse pixels it will be: a grid over the box.
                        val step = maxOf(6.dp.toPx(), minOf(box.width, box.height) / 10f)
                        var x = at.x + step
                        while (x < at.x + box.width) { drawLine(Color(0xFF7A7A7A), Offset(x, at.y), Offset(x, at.y + box.height), 1f); x += step }
                        var y = at.y + step
                        while (y < at.y + box.height) { drawLine(Color(0xFF7A7A7A), Offset(at.x, y), Offset(at.x + box.width, y), 1f); y += step }
                    }
                }
                drawing?.let { (a, b) ->
                    val tl = Offset(minOf(a.x, b.x), minOf(a.y, b.y))
                    val sz = Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y))
                    drawRect(Color.Black.copy(alpha = 0.6f), tl, sz)
                    drawRect(Color.White, tl, sz, style = Stroke(width = 2.dp.toPx()))
                }
                val frame = shown.value
                val l = frame.left * size.width
                val t = frame.top * size.height
                val r = frame.right * size.width
                val b = frame.bottom * size.height
                val shade = Color.Black.copy(alpha = 0.55f)
                drawRect(shade, Offset.Zero, Size(size.width, t))
                drawRect(shade, Offset(0f, b), Size(size.width, size.height - b))
                drawRect(shade, Offset(0f, t), Size(l, b - t))
                drawRect(shade, Offset(r, t), Size(size.width - r, b - t))
                drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(width = 2.dp.toPx()))
                // Thirds, as in the camera's grid.
                for (i in 1..2) {
                    val x = l + (r - l) * i / 3
                    val y = t + (b - t) * i / 3
                    drawLine(Color.White.copy(alpha = 0.4f), Offset(x, t), Offset(x, b), 1.dp.toPx())
                    drawLine(Color.White.copy(alpha = 0.4f), Offset(l, y), Offset(r, y), 1.dp.toPx())
                }
                for (corner in listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b))) {
                    drawCircle(Color.White, radius = 7.dp.toPx(), center = corner)
                }
            }
        }
        }
    }
}

/** Which part of the frame a drag starting at [at] grabs: a corner near it, else the inside, else nothing. */
private fun handleAt(at: Offset, crop: NormRect, width: Float, height: Float, radius: Float): CropHandle? {
    val corners = listOf(
        CropHandle.TOP_LEFT to Offset(crop.left * width, crop.top * height),
        CropHandle.TOP_RIGHT to Offset(crop.right * width, crop.top * height),
        CropHandle.BOTTOM_LEFT to Offset(crop.left * width, crop.bottom * height),
        CropHandle.BOTTOM_RIGHT to Offset(crop.right * width, crop.bottom * height),
    )
    val nearest = corners.minBy { (_, p) -> hypot(p.x - at.x, p.y - at.y) }
    if (hypot(nearest.second.x - at.x, nearest.second.y - at.y) <= radius) return nearest.first
    val inside = at.x in crop.left * width..crop.right * width && at.y in crop.top * height..crop.bottom * height
    return if (inside) CropHandle.MOVE else null
}

/** The fill of Ember's round tools over the editor's black. */
private val EMBER_EDIT_FILL = Color.White.copy(alpha = 0.12f)

/** Ember's Turn and Reset: a round tool with its word under it, the whole of it one button. */
@Composable
private fun EmberEditTool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, enabled: Boolean, description: String? = null) {
    val said = description ?: label
    Column(
        Modifier
            .widthIn(min = 72.dp)
            .emberClickable(EmberShapes.Md, enabled = enabled, onClick = onClick)
            .semantics { contentDescription = said }
            .padding(vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.4f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp).background(EMBER_EDIT_FILL, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = Ember.type.caption, color = Color.White)
    }
}

internal const val COVER_TOOL = "Cover"
internal const val COVER_DONE = "Done"
internal const val COVER_SOLID = "Solid"
internal const val COVER_COARSE = "Coarse pixels, for faces"
internal const val COVER_UNDO = "Undo box"
internal const val COVER_HELP = "Drag over what to hide. Solid boxes hide text and numbers for good; coarse pixels are for faces only."

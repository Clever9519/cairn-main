package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.Ember
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.scan.MarkBox
import com.cairnlabs.core.scan.PageMark
import com.cairnlabs.core.scan.PageMarks
import com.cairnlabs.core.scan.ScanImage
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.Signature
import com.cairnlabs.core.ui.theme.BlackOut
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.Undo
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/* ---- Words (spec S5) ---------------------------------------------------------------- */

internal fun markupTitle(number: Int): String = "Mark up page $number"

internal const val MARKUP_BLACKOUT_HINT = "Drag over what to hide. Nothing under the box is saved."
internal const val MARKUP_SELECTED_HINT = "Drag to move · pull a corner to resize"
internal const val MARKUP_SIGNED_HINT = "Drag to place it · pull a corner to resize"
internal const val SIGN_TITLE = "Sign with your finger"
internal const val SIGN_LINE = "Used on this scan only. It's forgotten when the scan is saved or closed."
internal const val SIGN_CLEAR = "Clear"
internal const val SIGN_USE = "Use"

/** Smallest a box may be, as a share of the page: a tap that hardly moved is not a box. */
internal const val MARK_MIN = 0.02f

/** How wide a new signature is placed, as a share of the page, and the most of its height. */
internal const val SIGN_WIDTH = 0.4f
internal const val SIGN_MOST_HEIGHT = 0.5f

/** Which hint the markup page shows (spec S5), or null. [selected] is the picked mark, [justSigned] a signature just placed. */
internal fun markupHint(selected: PageMark?, justSigned: Boolean, blackOutPicked: Boolean): String? = when {
    selected is PageMark.Sign && justSigned -> MARKUP_SIGNED_HINT
    selected != null -> MARKUP_SELECTED_HINT
    blackOutPicked -> MARKUP_BLACKOUT_HINT
    else -> null
}

/**
 * Where a new signature goes: in the middle, [SIGN_WIDTH] of the page wide and as tall as its [aspect] (the shape of
 * what was drawn) says on a page of [pageWidth] by [pageHeight], no taller than [SIGN_MOST_HEIGHT].
 */
internal fun signatureBox(aspect: Float, pageWidth: Int, pageHeight: Int): MarkBox {
    val shape = pageWidth.toFloat() / pageHeight.coerceAtLeast(1) / aspect.coerceAtLeast(0.05f)
    var w = SIGN_WIDTH
    var h = w * shape
    if (h > SIGN_MOST_HEIGHT) {
        h = SIGN_MOST_HEIGHT
        w = h / shape
    }
    return MarkBox(0.5f - w / 2f, 0.5f - h / 2f, 0.5f + w / 2f, 0.5f + h / 2f)
}

/**
 * A box dragged out by its corner [corner] (0 top left, 1 top right, 2 bottom right, 3 bottom left) to ([x], [y]), in
 * shares of the page, the opposite corner staying. A signature ([aspect] not null) keeps its shape on a page of
 * [pageWidth] by [pageHeight]; a black box is free. Never smaller than [MARK_MIN], never off the page.
 */
internal fun resizedBox(box: MarkBox, corner: Int, x: Float, y: Float, aspect: Float?, pageWidth: Int, pageHeight: Int): MarkBox {
    val ax = if (corner == 0 || corner == 3) box.r else box.l
    val ay = if (corner == 0 || corner == 1) box.b else box.t
    val px = x.coerceIn(0f, 1f)
    val py = y.coerceIn(0f, 1f)
    if (aspect == null) {
        val free = MarkBox(ax, ay, px, py).normalised()
        return if (free.width < MARK_MIN || free.height < MARK_MIN) box else free
    }
    val shape = pageWidth.toFloat() / pageHeight.coerceAtLeast(1) / aspect.coerceAtLeast(0.05f)
    val right = px >= ax
    val down = py >= ay
    val roomX = if (right) 1f - ax else ax
    val roomY = if (down) 1f - ay else ay
    var w = min(abs(px - ax), roomX)
    w = min(w, roomY / shape)
    if (w < MARK_MIN) return box
    val h = w * shape
    return MarkBox(
        if (right) ax else ax - w,
        if (down) ay else ay - h,
        if (right) ax + w else ax,
        if (down) ay + h else ay,
    ).normalised()
}

/** The aspect a mark keeps while it is resized: a signature's, upright (swapped on its side); null for a black box. */
private fun PageMark.keptAspect(): Float? = when (this) {
    is PageMark.Hide -> null
    is PageMark.Sign -> if (quarter and 1 == 0) signature.aspect else 1f / signature.aspect
}

/* ---- The markup page ---------------------------------------------------------------- */

/**
 * Mark up (spec S5): the page as it will be saved, with black boxes and a signature to place over it. The marks are
 * kept here while this page is open and given to the model at each change, so Back keeps them; the picture under them
 * is drawn without them, so a box can be moved. Nothing is saved until Save. Drawn in the scanner's own window.
 */
@Composable
internal fun MarkupStep(model: ScanModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val page = model.selected
    val number = if (page == null) 0 else model.session.pages.indexOfFirst { it.id == page.id } + 1
    Column(Modifier.fillMaxSize()) {
        ScanHeader(if (page == null) "Doc scan" else markupTitle(number), null, onBack) {
            VaultTextButton(onClick = onBack) { Text("Done") }
        }
        if (page == null) return@Column
        var marks by remember(page.id) { mutableStateOf(page.marks) }
        var history by remember(page.id) { mutableStateOf(emptyList<List<PageMark>>()) }
        var picked by remember(page.id) { mutableIntStateOf(-1) }
        var blackOut by remember(page.id) { mutableStateOf(true) }
        var justSigned by remember(page.id) { mutableStateOf(false) }
        var pad by remember(page.id) { mutableStateOf(false) }
        // The picture under the marks has none of them, so a box can move off what it hid.
        LaunchedEffect(page.id) {
            model.setMarks(emptyList())
            model.requestPreview()
        }
        val latest = rememberUpdatedState(marks)
        DisposableEffect(page.id) { onDispose { model.setMarks(latest.value) } }

        fun change(next: List<PageMark>) {
            if (next == marks) return
            history = (history + listOf(marks)).takeLast(UNDO_MOST)
            marks = next
            model.setMarks(next)
        }

        fun place(signature: Signature) {
            val shown = model.preview
            val box = signatureBox(signature.aspect, shown?.width ?: 1, shown?.height ?: 1)
            change(marks + PageMark.Sign(signature, box))
            picked = marks.lastIndex
            justSigned = true
            blackOut = false
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(scheme.surfaceContainer)
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val shown = model.preview
            if (shown == null) {
                BusyRing(color = scanBusy())
            } else {
                MarkCanvas(
                    image = shown,
                    marks = marks,
                    picked = picked,
                    blackOut = blackOut,
                    onPick = { index ->
                        picked = index
                        justSigned = false
                    },
                    onChange = { next -> change(next) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top,
        ) {
            ToolButton(
                VaultIcons.BlackOut, "Black out part of the page", "Black out",
                selected = blackOut,
                onClick = { blackOut = true; picked = -1 },
            )
            val signature = model.signature
            ToolButton(
                VaultIcons.Gesture, "Add your signature", "Sign",
                selected = !blackOut,
                onClick = { if (signature == null) pad = true else place(signature) },
                // A signature is there already: it is placed again at once, and a long press draws a new one (spec S5).
                onLongClick = if (signature == null) null else ({ pad = true }),
                longLabel = "Sign again",
            )
            ToolButton(
                VaultIcons.Undo, "Undo the last change", "Undo",
                enabled = history.isNotEmpty(),
                onClick = {
                    val back = history.lastOrNull() ?: return@ToolButton
                    history = history.dropLast(1)
                    marks = back
                    model.setMarks(back)
                    picked = -1
                },
            )
            if (picked in marks.indices) {
                ToolButton(
                    VaultIcons.Delete, "Delete the selected mark", "Delete",
                    onClick = {
                        val at = picked
                        picked = -1
                        change(marks.filterIndexed { i, _ -> i != at })
                    },
                )
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp).padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
            markupHint(marks.getOrNull(picked), justSigned, blackOut)?.let { line ->
                Text(line, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
        }
        if (pad) {
            SignaturePad(
                onUse = { signature ->
                    pad = false
                    model.useSignature(signature)
                    place(signature)
                },
                onDismiss = { pad = false },
            )
        }
    }
}

/** How many changes Undo can step back. */
internal const val UNDO_MOST = 30

/** The page under its marks, and the gestures that make, move and resize them. */
@Composable
internal fun MarkCanvas(
    image: ScanImage,
    marks: List<PageMark>,
    picked: Int,
    blackOut: Boolean,
    onPick: (Int) -> Unit,
    onChange: (List<PageMark>) -> Unit,
    modifier: Modifier = Modifier,
    /** P36.9: true when a finger starts moving a mark, false when it is up or the gesture is cancelled. */
    onDrag: (Boolean) -> Unit = {},
) {
    // Ember (Android): the picked mark's frame in coral; else the brand orange.
    val handleLine = if (emberUi()) Ember.colors.coral else Brand.Ember
    val bitmap = remember(image) { image.toImageBitmap() }
    val ratio = image.width.toFloat() / image.height.coerceAtLeast(1)
    // What the finger is doing: shown over [marks] until it lifts, then given to [onChange].
    var live by remember { mutableStateOf<List<PageMark>?>(null) }
    val shown = live ?: marks
    val marksNow = rememberUpdatedState(marks)
    val pickedNow = rememberUpdatedState(picked)
    val blackOutNow = rememberUpdatedState(blackOut)
    val pickNow = rememberUpdatedState(onPick)
    val changeNow = rememberUpdatedState(onChange)
    val dragNow = rememberUpdatedState(onDrag)
    val density = LocalDensity.current
    val grab = with(density) { 28.dp.toPx() }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val tall = ratio < maxWidth / maxHeight
        Box(
            Modifier
                .aspectRatio(ratio, matchHeightConstraintsFirst = tall)
                .semantics { contentDescription = "The page. Drag to black out part of it." },
        ) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(image) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            val start = down.position
                            val sx = start.x / w
                            val sy = start.y / h
                            val all = marksNow.value
                            var mode = GestureMode.NONE
                            var index = -1
                            var corner = -1
                            val sel = pickedNow.value
                            if (sel in all.indices) {
                                val b = all[sel].box
                                val corners = listOf(Offset(b.l * w, b.t * h), Offset(b.r * w, b.t * h), Offset(b.r * w, b.b * h), Offset(b.l * w, b.b * h))
                                val near = corners.withIndex().minByOrNull { (_, c) -> (c - start).getDistance() }
                                if (near != null && (near.value - start).getDistance() <= grab) {
                                    mode = GestureMode.RESIZE
                                    index = sel
                                    corner = near.index
                                }
                            }
                            if (mode == GestureMode.NONE) {
                                index = all.indexOfLast { it.box.contains(sx, sy) }
                                if (index >= 0) mode = GestureMode.MOVE
                            }
                            if (mode == GestureMode.NONE && blackOutNow.value) mode = GestureMode.CREATE
                            val box0 = if (index >= 0) all[index].box else MarkBox(sx, sy, sx, sy)
                            var moved = false
                            var next: List<PageMark>? = null
                            // However the gesture ends, cancelled with its page too, the drag it started is ended.
                            try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.positionChanged()) {
                                    if (!moved && (change.position - start).getDistance() > viewConfiguration.touchSlop) {
                                        moved = true
                                        dragNow.value(true)
                                    }
                                    if (moved) {
                                        change.consume()
                                        val px = change.position.x / w
                                        val py = change.position.y / h
                                        next = when (mode) {
                                            GestureMode.MOVE -> all.mapIndexed { i, m -> if (i == index) m.withBox(box0.moved(px - sx, py - sy)) else m }
                                            GestureMode.RESIZE -> all.mapIndexed { i, m ->
                                                if (i == index) m.withBox(resizedBox(box0, corner, px, py, m.keptAspect(), image.width, image.height)) else m
                                            }
                                            GestureMode.CREATE -> {
                                                val box = MarkBox(sx, sy, px, py).normalised()
                                                all + PageMark.Hide(box)
                                            }
                                            GestureMode.NONE -> null
                                        }
                                        live = next
                                    }
                                }
                            } while (change.pressed)
                            live = null
                            if (!moved) {
                                // A tap: the mark under it is picked, or none.
                                pickNow.value(if (mode == GestureMode.MOVE || mode == GestureMode.RESIZE) index else all.indexOfLast { it.box.contains(sx, sy) })
                            } else {
                                val made = next
                                if (made != null) {
                                    val big = mode != GestureMode.CREATE || made.last().box.let { it.width >= MARK_MIN && it.height >= MARK_MIN }
                                    if (big) {
                                        changeNow.value(made)
                                        pickNow.value(if (mode == GestureMode.CREATE) made.lastIndex else index)
                                    }
                                }
                            }
                            } finally {
                                live = null
                                if (moved) dragNow.value(false)
                            }
                        }
                    },
            ) {
                shown.forEach { mark -> drawMark(mark) }
                shown.getOrNull(picked)?.let { drawHandles(it.box, handleLine) }
            }
        }
    }
}

private enum class GestureMode { NONE, MOVE, RESIZE, CREATE }

/** One mark as it will be burned in: solid black, or the signature in its navy ink. */
private fun DrawScope.drawMark(mark: PageMark) {
    val b = mark.box.normalised()
    val left = b.l * size.width
    val top = b.t * size.height
    val width = b.width * size.width
    val height = b.height * size.height
    when (mark) {
        is PageMark.Hide -> drawRect(Color.Black, Offset(left, top), Size(width, height))
        is PageMark.Sign -> {
            val upright = if (mark.quarter and 1 == 0) height else width
            val pen = max(1.6f, upright * PageMarks.PEN)
            val ink = Color(mark.ink)
            for (stroke in mark.signature.strokes) {
                if (stroke.size < 2) continue
                val path = Path()
                var i = 0
                while (i + 1 < stroke.size) {
                    val (u, v) = PageMarks.place(stroke[i], stroke[i + 1], mark.quarter)
                    val x = left + u * width
                    val y = top + v * height
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    i += 2
                }
                // A lone point is a dot.
                if (stroke.size == 2) path.lineTo(path.getBounds().left + 0.1f, path.getBounds().top)
                drawPath(path, ink, style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** The picked mark's frame: an Ember line and a dot on each corner, white ringed; [line] is Ember's coral on Android. */
private fun DrawScope.drawHandles(box: MarkBox, line: Color = Brand.Ember) {
    val b = box.normalised()
    val left = b.l * size.width
    val top = b.t * size.height
    val width = b.width * size.width
    val height = b.height * size.height
    drawRect(line, Offset(left, top), Size(width, height), style = Stroke(2.dp.toPx()))
    for (c in listOf(Offset(left, top), Offset(left + width, top), Offset(left + width, top + height), Offset(left, top + height))) {
        drawCircle(Color.White, radius = 8.dp.toPx(), center = c)
        drawCircle(line, radius = 6.dp.toPx(), center = c)
    }
}

/* ---- The signature pad -------------------------------------------------------------- */

/**
 * The signature pad (spec S5), a sheet over the markup page: sign with a finger on white, Clear, or Use. The strokes
 * are in memory only; they are zeroed when the pad closes, and the signature made from them lives for this scan.
 */
@Composable
internal fun SignaturePad(onUse: (Signature) -> Unit, onDismiss: () -> Unit) {
    val density = LocalDensity.current
    val pen = with(density) { 3.dp.toPx() }
    var strokes by remember { mutableStateOf(emptyList<FloatArray>()) }
    var current by remember { mutableStateOf(FloatArray(0)) }
    // The pad's own points are plaintext too: wiped as it closes.
    DisposableEffect(Unit) {
        onDispose {
            strokes.forEach { it.fill(0f) }
            current.fill(0f)
        }
    }
    fun finish() {
        if (current.size >= 2) strokes = strokes + listOf(current)
        current = FloatArray(0)
    }
    DarkChrome {
        VaultSheet(onDismiss = onDismiss, title = SIGN_TITLE) {
            Text(SIGN_LINE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.7f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .semantics { contentDescription = "Signature pad. Draw with your finger." }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { at -> current = floatArrayOf(at.x, at.y) },
                            onDragEnd = { finish() },
                            onDragCancel = { finish() },
                        ) { change, _ ->
                            change.consume()
                            current = current + floatArrayOf(change.position.x, change.position.y)
                        }
                    },
            ) {
                // A thin line to sign on.
                val y = size.height * 0.72f
                drawLine(Color(0xFFBDB8B4), Offset(size.width * 0.06f, y), Offset(size.width * 0.94f, y), strokeWidth = 1.dp.toPx())
                val ink = Color(PageMark.INK)
                for (s in strokes + listOf(current)) {
                    if (s.size < 2) continue
                    val path = Path()
                    var i = 0
                    while (i + 1 < s.size) {
                        if (i == 0) path.moveTo(s[i], s[i + 1]) else path.lineTo(s[i], s[i + 1])
                        i += 2
                    }
                    if (s.size == 2) path.lineTo(s[0] + 0.1f, s[1])
                    drawPath(path, ink, style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            Spacer(Modifier.height(16.dp))
            val any = strokes.isNotEmpty() || current.size >= 2
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                QuietAction(
                    SIGN_CLEAR,
                    onClick = {
                        strokes.forEach { it.fill(0f) }
                        current.fill(0f)
                        strokes = emptyList()
                        current = FloatArray(0)
                    },
                    enabled = any,
                    modifier = Modifier.weight(1f),
                )
                PrimaryAction(
                    SIGN_USE,
                    onClick = {
                        finish()
                        val made = Signature.fromDrawing(strokes, pen)
                        strokes.forEach { it.fill(0f) }
                        strokes = emptyList()
                        if (made != null) onUse(made) else onDismiss()
                    },
                    enabled = any,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

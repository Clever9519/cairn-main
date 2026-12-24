package com.cairnlabs.core.ui

import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.cairnlabs.core.scan.ScanChange
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.cairnlabs.core.scan.PageMark
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.ScanPage
import com.cairnlabs.core.scan.ScanQuad
import com.cairnlabs.core.scan.ScanSession
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.scan.ScanView
import com.cairnlabs.core.scan.Signature
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberPrimaryPill
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.BlackOut
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.PenBadge
import com.cairnlabs.core.ui.theme.Undo
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.WholePhoto
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.tabular
import kotlin.math.roundToInt

/*
 * P36.9: the new look's scan editor, one window for every page ([ScanModel.oneWindow]): the page large, a strip of
 * all pages ("All" first, "Add a page" last), the tools, and Next to Save. It replaces the Pages page, the page editor
 * and the Mark up page of the old look. Drawn in the scanner's own window; the pages are never pictured for movement.
 */

/* ---- Words ------------------------------------------------------------------------ */

internal fun editorTitle(index: Int, pages: Int, all: Boolean): String = when {
    all -> "All $pages pages"
    index !in 0 until pages -> "Doc scan"
    pages == 1 -> "1 page"
    else -> "Page ${index + 1} of $pages"
}

internal const val ONE_PAGE_FIRST = "Tap one page first"

internal fun allEdgesHint(pages: Int): String = "Auto and Whole photo change all $pages pages."

internal fun redrawText(done: Int, total: Int): String = "Updating pages · $done of $total"

/** A page in the strip, to a screen reader. */
internal fun stripDescription(number: Int, marked: Boolean, noEdges: Boolean): String =
    pageCardDescription(number, marked) + if (noEdges) " No page found." else ""

/** The lines about pages on their way, lost or full; null when there is nothing to say. */
internal fun scanPagesLine(arriving: Boolean, failed: Int, full: Boolean): String? = when {
    arriving -> ADDING_PAGE
    failed == 1 -> "1 page could not be kept."
    failed > 1 -> "$failed pages could not be kept."
    full -> ScanSession.LIMIT_TEXT
    else -> null
}

/* ---- The Undo bar ----------------------------------------------------------------- */

/** The Undo of the last change ([ScanModel.undo]), for its time; it ends the Undo when the time is up. */
@Composable
internal fun ScanUndoBar(model: ScanModel, modifier: Modifier = Modifier) {
    val undo = model.undo ?: return
    val progress = model.redraw
    UndoPill(
        change = undo.token,
        text = undo.text,
        detail = listOfNotNull(undo.checkText, model.leftAlone?.text, progress?.let { redrawText(it.done, it.total) })
            .joinToString("\n").ifEmpty { null },
        onUndo = { model.undoLast() },
        onTimeout = model::endUndo,
        modifier = modifier,
    )
}

/* ---- The window ------------------------------------------------------------------- */

/** What Mark up holds while it is open: which mark is picked, the pad, and the changes Undo steps back. */
private class Marking {
    var picked by mutableIntStateOf(-1)
    var blackOut by mutableStateOf(true)
    var justSigned by mutableStateOf(false)
    var pad by mutableStateOf(false)
    var history by mutableStateOf(emptyList<List<PageMark>>())

    /** Every change goes to the page at once: the page's marks are what a save burns in. */
    fun change(model: ScanModel, next: List<PageMark>) {
        val now = model.selected?.marks ?: return
        if (next == now) return
        history = (history + listOf(now)).takeLast(UNDO_MOST)
        model.setMarks(next)
    }

    fun place(model: ScanModel, signature: Signature) {
        val page = model.selected ?: return
        val shown = model.preview
        val box = signatureBox(signature.aspect, shown?.width ?: 1, shown?.height ?: 1)
        change(model, page.marks + PageMark.Sign(signature, box))
        picked = model.selected?.marks?.lastIndex ?: -1
        justSigned = true
        blackOut = false
    }

    fun undo(model: ScanModel) {
        val now = model.selected?.marks ?: return
        // A step the window's Undo already took back is passed over.
        var left = history
        while (left.isNotEmpty() && left.last() == now) left = left.dropLast(1)
        val back = left.lastOrNull()
        history = left.dropLast(1)
        picked = -1
        if (back != null) model.setMarks(back)
    }
}

@Composable
internal fun ScanEditorWindow(model: ScanModel, onBack: () -> Unit) {
    // Only the new look has this window; [ScanModel.oneWindow] is set from the same flag.
    if (!emberUi()) return
    val c = Ember.colors
    val page = model.selected
    val pages = model.session.pages
    val index = if (page == null) -1 else pages.indexOfFirst { it.id == page.id }
    val marking = model.step == ScanStep.MARKUP
    var toast by remember { mutableStateOf<String?>(null) }
    // The outline grows from the photo's edges onto the page once, when the editor opens.
    val moving = animationsOn()
    val reveal = remember { Animatable(if (moving) 0f else 1f) }
    val spring = VaultMotion.settle<Float>().orAtOnce()
    LaunchedEffect(Unit) { if (reveal.value < 1f) reveal.animateTo(1f, spring) }
    // An ID card's sheet is already flat and whole: it has no edges to fix.
    val flat = page?.flat == true
    LaunchedEffect(page?.id, flat) { if (flat && model.view == ScanView.CORNERS) model.showView(ScanView.RESULT) }
    val view = if (flat) ScanView.RESULT else model.view
    // A turn takes the marks with it, so steps kept from before it no longer fit the page.
    val marks = remember(page?.id, page?.turns) { Marking() }
    KeepCovers(model)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back", tint = c.textPrimary) }
            Text(
                editorTitle(index, pages.size, model.allPages),
                style = Ember.type.screenTitle,
                color = c.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { heading(); liveRegion = LiveRegionMode.Polite },
            )
            // P36.16: the one Undo, always in its place. It lasts until the next change, Save or leaving.
            // In Mark up it steps back the marks; with none left, a change made before (never a mark change, which
            // would put back what was just undone).
            val stepsBack = marking && marks.history.isNotEmpty()
            val canUndo = page != null && (stepsBack || model.undo?.let { !marking || it.change != ScanChange.MARKS } == true)
            VaultIconButton(
                onClick = { if (stepsBack) marks.undo(model) else model.undoLast() },
                enabled = canUndo,
                modifier = Modifier.size(48.dp).background(c.surface1, CircleShape),
            ) {
                Icon(VaultIcons.Undo, contentDescription = "Undo", tint = c.textPrimary.copy(alpha = if (canUndo) 1f else 0.35f))
            }
            CappedText(BAR_FONT_SCALE) {
                EmberPrimaryPill("Next", onClick = model::toSave, enabled = pages.isNotEmpty() && !model.arriving)
            }
        }
        if (page == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (model.failed > 0) {
                    Text(
                        "This photo could not be opened for scanning.",
                        color = c.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(32.dp),
                    )
                } else {
                    BusyRing(color = scanBusy())
                }
            }
            return@Column
        }
        val tool = marking to view
        val toolFade = shortFade(tool)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Box(Modifier.fillMaxSize().padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp)).background(c.surface1)) {
                PageStage(model, page, index, view, marking, toolFade) {
                    when {
                        marking -> MarkStage(model, page, marks)
                        view == ScanView.CORNERS -> CornerEditor(model, page, Modifier.fillMaxSize(), reveal = if (page.found != null) reveal.value else 1f)
                        else -> ResultView(model, page, Modifier.fillMaxSize())
                    }
                }
            }
            Toast(toast, onGone = { toast = null }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
        }
        StatusSlot(model, page, view, marking, marks)
        // The room stays as tall as the tallest tool shown so far, so the page box stands still from page to page.
        var panel by remember { mutableIntStateOf(0) }
        val room = maxOf(PANEL_HEIGHT, with(LocalDensity.current) { panel.toDp() })
        Box(
            Modifier.fillMaxWidth().emberReadable().heightIn(min = room).onSizeChanged { panel = maxOf(panel, it.height) }.then(toolFade),
            contentAlignment = Alignment.Center,
        ) {
            when {
                marking -> MarkPanel(model, page, marks)
                view == ScanView.CORNERS -> EdgesPanel(model, page, onToast = { toast = it })
                else -> LookRow(model, page)
            }
        }
        Strip(model)
        Tools(model, page, view, marking, flat, onToast = { toast = it })
        if (marks.pad && marking) {
            SignaturePad(
                onUse = { signature ->
                    marks.pad = false
                    model.useSignature(signature)
                    marks.place(model, signature)
                },
                onDismiss = { marks.pad = false },
            )
        }
    }
}

/** The room kept for the looks, so the page above does not jump from tool to tool. */
private val PANEL_HEIGHT = 104.dp

/** The room for two short lines, so the page does not move as what was done comes and goes. */
private val SLOT_HEIGHT = 44.dp

/** The editor's row of pages (P36.16): which pages stand where, and where the row is now. */
private class PageRow(first: Int, var index: Int) {
    var slots = listOf(StripSlot(first, 0))
    val pages = HashMap<Int, ScanPage>()
    val edges = HashMap<Int, Boolean>()
    val position = Animatable(0f)

    /** How far a finger has pulled the row, in box widths, and the page it is pulled towards (+1 next, -1 before). */
    var pull by mutableFloatStateOf(0f)
    var peek by mutableIntStateOf(0)
}

/**
 * The page box. Another page: the one open slides out and the new one slides in beside it, on the app's push; the box
 * stays still (Reduce motion: they cross-fade). Both are drawn from pictures the scan already holds, never from the
 * screen (A1), see [pageStill]; [live] takes over when the row stands. A swipe on the page's look pulls the row.
 */
@Composable
private fun PageStage(
    model: ScanModel,
    page: ScanPage,
    index: Int,
    view: ScanView,
    marking: Boolean,
    toolFade: Modifier,
    live: @Composable () -> Unit,
) {
    val row = remember { PageRow(page.id, index) }
    if (row.slots.last().id != page.id) {
        // The place it had in the strip says the side; after a delete the next page has the same one.
        val way = if (index >= row.index) 1 else -1
        row.slots = stripAfter(row.slots, page.id, way, Snapshot.withoutReadObservation { row.position.value })
        row.peek = 0
    }
    row.index = index
    row.pages[page.id] = page
    row.edges[page.id] = view == ScanView.CORNERS && !page.flat
    val target = row.slots.last().at
    val moving = animationsOn()
    val reduced = com.cairnlabs.core.ui.ember.emberReduced()
    val spec = com.cairnlabs.core.ui.ember.EmberMotion.page<Float>(com.cairnlabs.core.ui.ember.EmberMotion.PushMs, calm = reduced)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val sliding by remember(row, target) { derivedStateOf { row.position.value != target.toFloat() || row.pull != 0f } }
    LaunchedEffect(row, target) { if (moving) row.position.animateTo(target.toFloat(), spec) else row.position.snapTo(target.toFloat()) }
    val at by rememberUpdatedState(index)
    val swipes = !marking && view == ScanView.RESULT
    // Another tool, picked while a finger still drags the page, ends the drag without telling: the row goes back by itself.
    LaunchedEffect(row, swipes) {
        if (!swipes && row.pull != 0f) {
            row.position.snapTo(row.position.value + row.pull)
            row.pull = 0f
            row.peek = 0
            row.position.animateTo(row.slots.last().at.toFloat(), spec)
        }
    }
    val swipe = if (!swipes) Modifier else Modifier.pointerInput(model, row, rtl) {
        var total = 0f
        fun lift(open: Boolean) {
            val way = row.peek
            val far = open && way != 0 && abs(total) > 40.dp.toPx()
            scope.launch {
                row.position.snapTo(row.position.value + row.pull)
                row.pull = 0f
                if (far) model.selectNeighbour(way) else row.position.animateTo(row.slots.last().at.toFloat(), spec)
            }
        }
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { lift(true) },
            onDragCancel = { lift(false) },
        ) { change, by ->
            change.consume()
            total += by
            // The row follows the finger towards a page that is there.
            val pulled = ((if (rtl) total else -total) / size.width).coerceIn(-1f, 1f)
            val way = if (pulled > 0f) 1 else if (pulled < 0f) -1 else 0
            val next = model.session.pages.getOrNull(at + way)?.takeIf { way != 0 }
            if (next != null) {
                row.pages[next.id] = next
                row.edges[next.id] = next.edgesMissing && !next.flat
            }
            row.peek = if (next != null) way else 0
            row.pull = if (next != null) pulled else 0f
        }
    }
    Box(Modifier.fillMaxSize().then(swipe)) {
        if (!sliding) {
            key(page.id) { Box(Modifier.fillMaxSize().padding(14.dp).then(toolFade)) { live() } }
        } else {
            val last = row.slots.last()
            val peek = model.session.pages.getOrNull(index + row.peek)
                ?.takeIf { row.peek != 0 }
                ?.let { StripSlot(it.id, last.at + row.peek) }
            val shown = if (peek == null) row.slots else row.slots.filter { it.at != peek.at } + peek
            for (slot in shown) {
                key(slot.at) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val off = slot.at - (row.position.value + row.pull)
                                if (reduced) alpha = (1f - abs(off)).coerceIn(0f, 1f)
                                else translationX = off * size.width * (if (rtl) -1f else 1f)
                            }
                            .padding(14.dp),
                    ) {
                        row.pages[slot.id]?.let { StillPage(model, it, row.edges[slot.id] == true) }
                    }
                }
            }
        }
    }
}

/** One page standing still in the row: a picture the scan already holds, or nothing (the plain box). */
@Composable
private fun StillPage(model: ScanModel, page: ScanPage, edges: Boolean) {
    val cover = page.cover
    // A deleted page waits, whole, for its Undo; one that was replaced or wiped is not drawn.
    val held = model.session.page(page.id)
    val alive = held === page || (held == null && model.session.hasWaiting)
    val still = pageStill(edges, page.marks.isNotEmpty(), cover != null && page.coverKey == page.key, alive)
    val image = when (still) {
        PageStill.COVER -> cover
        PageStill.PHOTO -> page.image
        PageStill.NONE -> null
    } ?: return
    val turns = if (still == PageStill.PHOTO) page.turns else (page.turns - page.coverTurns + 4) % 4
    val bitmap = remember(image) { image.toImageBitmap() }
    Image(
        bitmap,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            rotationZ = 90f * turns
            val s = turnScale(size.width, size.height, image.width, image.height, 0, 90f * turns)
            scaleX = s
            scaleY = s
        },
    )
}

/** Under the page: what was just done (or what this tool is for), and anything to look out for. */
@Composable
private fun StatusSlot(model: ScanModel, page: ScanPage, view: ScanView, marking: Boolean, marks: Marking) {
    val c = Ember.colors
    Box(Modifier.fillMaxWidth().heightIn(min = SLOT_HEIGHT).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        val progress = model.redraw
        // What was done takes the hint's place; in Mark up the hint stays.
        val done = model.undo?.takeUnless { marking }?.text
        val missing = !marking && view == ScanView.CORNERS && !model.allPages && page.edgesMissing
        val hint = when {
            marking -> markupHint(page.marks.getOrNull(marks.picked), marks.justSigned, marks.blackOut)
            view == ScanView.CORNERS -> when {
                model.allPages -> allEdgesHint(model.session.pages.size)
                missing -> EDGES_HINT_NONE
                else -> EDGES_HINT
            }
            page.flat -> CARD_SHEET_LINE
            else -> null
        }
        val lines = listOfNotNull(
            model.undo?.checkText,
            scanPagesLine(model.arriving, model.failed, model.hasCamera && model.session.isFull),
            model.leftAlone?.text,
            progress?.let { redrawText(it.done, it.total) },
            model.notice,
        )
        Column(Modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            for (line in lines) {
                Text(
                    line, style = Ember.type.caption, color = c.warning, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (done != null) {
                Text(
                    done, style = Ember.type.caption, color = c.textSecondary, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // "No page found" is a warning and stays.
            if (hint != null && (done == null || missing)) {
                Text(hint, style = Ember.type.caption, color = if (missing) c.warning else c.textSecondary, textAlign = TextAlign.Center)
            }
        }
    }
}

/* ---- The tools' panels ------------------------------------------------------------ */

@Composable
private fun EdgesPanel(model: ScanModel, page: ScanPage, onToast: (String) -> Unit) {
    val targets = if (model.allPages) model.session.pages.toList() else listOf(page)
    fun turned(quad: ScanQuad, turns: Int): ScanQuad {
        var q = quad
        repeat(turns) { q = q.rotated() }
        return q
    }
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        ToolButton(
            VaultIcons.AutoFix, "Find the edges again", "Auto",
            selected = targets.all { p -> p.found?.let { !p.edgesMissing && p.quad == turned(it, p.turns) } == true },
            dimmed = !model.canAutoCorners,
            onClick = { if (!model.autoCorners()) onToast(NO_PAGE_TOAST) },
        )
        ToolButton(
            VaultIcons.WholePhoto, "Use the whole photo", "Whole",
            selected = targets.all { !it.edgesMissing && it.quad == turned(ScanQuad.full(it.image.width, it.image.height), it.turns) },
            onClick = model::resetCorners,
        )
    }
}

@Composable
private fun MarkPanel(model: ScanModel, page: ScanPage, s: Marking) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
        ToolButton(
            VaultIcons.BlackOut, "Black out part of the page", "Black out",
            selected = s.blackOut,
            onClick = { s.blackOut = true; s.picked = -1 },
        )
        val signature = model.signature
        ToolButton(
            VaultIcons.Gesture, "Add your signature", "Sign",
            selected = !s.blackOut,
            onClick = { if (signature == null) s.pad = true else s.place(model, signature) },
            // A signature is there already: it is placed again at once, and a long press draws a new one.
            onLongClick = if (signature == null) null else ({ s.pad = true }),
            longLabel = "Sign again",
        )
        if (s.picked in page.marks.indices) {
            ToolButton(
                VaultIcons.Delete, "Delete the selected mark", "Remove",
                onClick = {
                    val at = s.picked
                    s.picked = -1
                    s.change(model, page.marks.filterIndexed { i, _ -> i != at })
                },
            )
        }
    }
}

/** The page under its marks. The picture is drawn without them; the page keeps them all the while. */
@Composable
private fun MarkStage(model: ScanModel, page: ScanPage, s: Marking) {
    LaunchedEffect(page.id, page.quad, page.cleanUp) { model.requestPreview(withMarks = false) }
    val spin = rememberTurnSpin(page.turns, page.id)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val shown = model.preview
        // How many quarter turns the page has had since this picture was drawn.
        val since = (page.turns - model.previewTurns + 4) % 4
        var quad = model.previewQuad
        repeat(since) { quad = quad?.rotated() }
        // Nothing is drawn on a picture that is about to change: the box would land somewhere else. A turn is different:
        // the old picture is turned as a whole, with the marks turned back to how it lies, so each stays on its spot.
        if (shown == null || (model.previewing && (quad != page.quad || model.previewLook != page.cleanUp))) {
            BusyRing(color = scanBusy())
        } else {
            var marks = page.marks
            repeat(since) { marks = marks.map { it.turnedCcw() } }
            MarkCanvas(
                image = shown,
                marks = marks,
                picked = s.picked,
                blackOut = s.blackOut,
                onPick = { index ->
                    s.picked = index
                    s.justSigned = false
                },
                onChange = { next -> if (since == 0) s.change(model, next) },
                modifier = Modifier.fillMaxSize().turnedPicture(spin, model.previewTurns, shown.width, shown.height),
                onDrag = { down -> if (down) model.startDrag() else model.endDrag() },
            )
        }
    }
}

/* ---- The strip -------------------------------------------------------------------- */

private val THUMB_WIDTH = 52.dp
private val THUMB_HEIGHT = 64.dp
private val THUMB_GAP = 8.dp
private val ThumbShape = RoundedCornerShape(10.dp)

/**
 * "All", then every page small, then "Add a page". A tap opens a page; **hold and drag** moves it, and the others make
 * room; it moves when the finger lifts, as one change. A screen reader has "Move earlier" and "Move later" instead.
 */
@Composable
private fun Strip(model: ScanModel) {
    val c = Ember.colors
    val pages = model.session.pages
    val canAdd = model.hasCamera && !model.session.isFull
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var lifted by remember { mutableStateOf<Int?>(null) }
    var finger by remember { mutableStateOf(0f) }
    var hold by remember { mutableStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    val cell = with(density) { THUMB_WIDTH.toPx() }
    val step = cell + with(density) { THUMB_GAP.toPx() }

    fun target(): Int = reorderSlot(finger - hold + cell / 2f, 0f, step, 1f, pages.size, pages.size)

    // The open page is kept in view.
    val at = pages.indexOfFirst { it.id == model.selectedId }
    LaunchedEffect(at, width) {
        if (at < 0 || width == 0) return@LaunchedEffect
        val left = (at * step).roundToInt()
        val right = left + cell.roundToInt()
        if (left < scroll.value) scroll.animateScrollTo(left) else if (right > scroll.value + width) scroll.animateScrollTo(right - width)
    }
    // A page held near either end scrolls the strip, and stays under the finger.
    LaunchedEffect(lifted) {
        if (lifted == null) return@LaunchedEffect
        val edge = with(density) { 40.dp.toPx() }
        val speed = with(density) { 6.dp.toPx() }
        while (true) {
            withFrameNanos { }
            val x = finger - scroll.value
            val by = when {
                x < edge -> -speed
                x > width - edge -> speed
                else -> continue
            }
            finger += scroll.scrollBy(by)
        }
    }

    Row(
        Modifier.fillMaxWidth().emberReadable().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(THUMB_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (pages.size > 1) {
            Column(
                Modifier
                    .size(THUMB_WIDTH, THUMB_HEIGHT)
                    .background(if (model.allPages) c.surface3 else c.surface1, ThumbShape)
                    .border(if (model.allPages) 2.dp else 1.dp, if (model.allPages) c.textPrimary else c.outline, ThumbShape)
                    .emberClickable(ThumbShape) { model.chooseAll(!model.allPages) }
                    .semantics(mergeDescendants = true) {
                        contentDescription = "All ${pages.size} pages"
                        selected = model.allPages
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CappedText(1f) { Text("All", style = Ember.type.label, color = c.textPrimary) }
            }
        }
        val count = pages.size + if (canAdd) 1 else 0
        Box(Modifier.weight(1f).onSizeChanged { width = it.width }.horizontalScroll(scroll)) {
            Box(
                Modifier
                    .width(with(density) { (count * step - (step - cell)).coerceAtLeast(0f).toDp() })
                    .height(THUMB_HEIGHT)
                    .pointerInput(model) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { down ->
                                val index = (down.x / step).toInt()
                                val page = model.session.pages.getOrNull(index) ?: return@detectDragGesturesAfterLongPress
                                if (model.session.pages.size < 2) return@detectDragGesturesAfterLongPress
                                lifted = page.id
                                finger = down.x
                                hold = down.x - index * step
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDragEnd = {
                                val from = model.session.pages.indexOfFirst { it.id == lifted }
                                lifted = null
                                if (from >= 0) {
                                    model.move(from, reorderSlot(finger - hold + cell / 2f, 0f, step, 1f, model.session.pages.size, model.session.pages.size))
                                }
                            },
                            onDragCancel = { lifted = null },
                        ) { change, drag ->
                            if (lifted != null) {
                                change.consume()
                                finger += drag.x
                            }
                        }
                    },
            ) {
                val from = pages.indexOfFirst { it.id == lifted }
                val to = if (from < 0) -1 else target()
                pages.forEachIndexed { index, page ->
                    key(page.id) {
                        val up = lifted == page.id
                        // Where the others stand while one is held over them.
                        val place = when {
                            from < 0 || up -> index
                            index in (from + 1)..to -> index - 1
                            index in to..<from -> index + 1
                            else -> index
                        }
                        val settled by animateIntOffsetAsState(IntOffset((place * step).roundToInt(), 0), VaultMotion.move(), label = "thumb")
                        Thumb(
                            page = page,
                            number = index + 1,
                            chosen = model.allPages || page.id == model.selectedId,
                            onClick = { model.openPage(page.id) },
                            onEarlier = if (index > 0) ({ model.move(index, index - 1) }) else null,
                            onLater = if (index < pages.size - 1) ({ model.move(index, index + 1) }) else null,
                            modifier = Modifier
                                .zIndex(if (up) 1f else 0f)
                                .offset { if (up) IntOffset((finger - hold).roundToInt(), 0) else settled }
                                .graphicsLayer {
                                    scaleX = if (up) 1.08f else 1f
                                    scaleY = scaleX
                                },
                        )
                    }
                }
                if (canAdd) {
                    Box(
                        Modifier
                            .offset { IntOffset((pages.size * step).roundToInt(), 0) }
                            .size(THUMB_WIDTH, THUMB_HEIGHT)
                            .border(1.dp, c.outline, ThumbShape)
                            .emberClickable(ThumbShape, onClick = model::backToCamera)
                            .semantics { contentDescription = "Add a page" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(VaultIcons.Add, contentDescription = null, tint = c.textPrimary) }
                }
            }
        }
    }
}

@Composable
private fun Thumb(
    page: ScanPage,
    number: Int,
    chosen: Boolean,
    onClick: () -> Unit,
    onEarlier: (() -> Unit)?,
    onLater: (() -> Unit)?,
    modifier: Modifier,
) {
    val c = Ember.colors
    val spin = rememberTurnSpin(page.turns, page.id)
    Box(
        modifier
            .size(THUMB_WIDTH, THUMB_HEIGHT)
            .clip(ThumbShape)
            .background(c.surface1)
            .border(if (chosen) 2.dp else 1.dp, if (chosen) c.textPrimary else c.outline, ThumbShape)
            .emberClickable(ThumbShape, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = stripDescription(number, page.marks.isNotEmpty(), page.edgesMissing)
                selected = chosen
                customActions = listOfNotNull(
                    onEarlier?.let { CustomAccessibilityAction("Move earlier") { it(); true } },
                    onLater?.let { CustomAccessibilityAction("Move later") { it(); true } },
                )
            },
    ) {
        val small = page.small()
        if (small != null) {
            // The small picture turns with the page until the new one is drawn; the plain one was never turned.
            val drawn = if (small === page.cover) page.coverTurns else 0
            PagePicture(small, Modifier.fillMaxSize().padding(4.dp).turnedPicture(spin, drawn, small.width, small.height))
        }
        CappedText(1f) {
            Text(
                "$number",
                style = Ember.type.caption.tabular(),
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(3.dp).background(ThumbBadge, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp),
            )
            if (page.edgesMissing) {
                Text(
                    "!",
                    style = Ember.type.label,
                    color = Color.Black,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).width(18.dp).background(c.warning, RoundedCornerShape(9.dp)),
                )
            }
        }
        if (page.marks.isNotEmpty()) {
            Icon(
                VaultIcons.PenBadge, contentDescription = null, tint = c.coral,
                modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).background(ThumbBadge, RoundedCornerShape(6.dp)).padding(2.dp).size(12.dp),
            )
        }
    }
}

private val ThumbBadge = Color(0xD90E0B0A)

/* ---- The tools -------------------------------------------------------------------- */

@Composable
private fun Tools(
    model: ScanModel,
    page: ScanPage,
    view: ScanView,
    marking: Boolean,
    flat: Boolean,
    onToast: (String) -> Unit,
) {
    val all = model.allPages
    /** Back from Mark up, to the tool picked. */
    fun show(next: ScanView) {
        if (model.step == ScanStep.MARKUP) model.back()
        model.showView(next)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().emberReadable().padding(start = 4.dp, end = 4.dp, bottom = 8.dp)) {
        // Six words share the width: on a narrow phone they do not grow with the text size.
        val most = if (maxWidth < 360.dp) 1f else BAR_FONT_SCALE
        CappedText(most) {
            Row(Modifier.fillMaxWidth()) {
                EditorTool(
                    VaultIcons.Crop, "Edges", "Edges",
                    chosen = !marking && view == ScanView.CORNERS,
                    dimmed = flat,
                    onClick = { if (flat) onToast(CARD_SHEET_LINE) else show(ScanView.CORNERS) },
                )
                EditorTool(VaultIcons.Tune, "Look", "Look", chosen = !marking && view == ScanView.RESULT, onClick = { show(ScanView.RESULT) })
                EditorTool(VaultIcons.RotateRight, if (all) "Turn every page" else "Turn the page", "Turn", onClick = model::rotate)
                EditorTool(
                    VaultIcons.Gesture, "Black out or sign", "Mark up",
                    chosen = marking,
                    dimmed = all,
                    marked = page.marks.isNotEmpty(),
                    onClick = { if (all) onToast(ONE_PAGE_FIRST) else model.markup() },
                )
                // A photo's scan has no camera to go back to, and its only page cannot be deleted.
                if (model.hasCamera) {
                    EditorTool(
                        VaultIcons.PhotoCamera, "Retake this page", "Retake",
                        dimmed = all,
                        onClick = { if (all) onToast(ONE_PAGE_FIRST) else model.retake() },
                    )
                }
                if (model.hasCamera || model.session.pages.size > 1) {
                    EditorTool(
                        VaultIcons.Delete, "Delete this page", "Delete",
                        dimmed = all,
                        onClick = { if (all) onToast(ONE_PAGE_FIRST) else model.deletePage() },
                    )
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.EditorTool(
    icon: ImageVector,
    description: String,
    label: String,
    onClick: () -> Unit,
    chosen: Boolean? = null,
    dimmed: Boolean = false,
    marked: Boolean = false,
) {
    val c = Ember.colors
    val shape = RoundedCornerShape(14.dp)
    val ink = if (chosen == true) c.textPrimary else c.textSecondary
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 56.dp)
            .alpha(if (dimmed) 0.4f else 1f)
            .background(if (chosen == true) c.surface3 else Color.Transparent, shape)
            .emberClickable(shape, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (chosen != null) selected = chosen
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Box {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            if (marked) {
                Icon(VaultIcons.PenBadge, contentDescription = null, tint = c.coral, modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-4).dp).size(12.dp))
            }
        }
        Text(label, style = Ember.type.caption, color = ink, maxLines = 1, softWrap = false)
    }
}

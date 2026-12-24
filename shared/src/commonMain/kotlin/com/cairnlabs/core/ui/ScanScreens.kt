package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.Ember
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.fileSize
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.scan.CardStep
import com.cairnlabs.core.scan.CleanUp
import com.cairnlabs.core.scan.ScanEstimate
import com.cairnlabs.core.scan.ScanImage
import com.cairnlabs.core.scan.ScanMath
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.ScanPage
import com.cairnlabs.core.scan.ScanPoint
import com.cairnlabs.core.scan.ScanQuad
import com.cairnlabs.core.scan.ScanFormat
import com.cairnlabs.core.scan.ScanQuality
import com.cairnlabs.core.scan.ScanSession
import com.cairnlabs.core.scan.ScanWatermark
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.scan.ScanView
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.PenBadge
import com.cairnlabs.core.ui.theme.WholePhoto
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.ui.theme.largeText
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/* ---- Words ------------------------------------------------------------------------ */

/** What an edge is called to a screen reader; edge i joins corner i and corner (i + 1) % 4. */
internal fun edgeName(index: Int): String = when (index) {
    0 -> "Top edge"
    1 -> "Right edge"
    2 -> "Bottom edge"
    else -> "Left edge"
}

/**
 * Which top corner of the editor the loupe sits in (P32.8): the right one when the handle held is on the left side of
 * the sheet as drawn ([handleX] left of the sheet's on-screen middle [centreX]), the left one when it is on the right,
 * so the loupe is never under the hand that holds the handle. The sheet is measured on screen, so this stays right
 * after the page is turned.
 */
internal fun loupeOnRight(handleX: Float, centreX: Float): Boolean = handleX < centreX

/**
 * Where the loupe's top-left goes in a box [boxWidth] wide: [margin] in from the top corner [loupeOnRight] picks, or the
 * other top corner if the held point ([held], on screen) is inside the loupe's square widened by [clearance].
 */
internal fun loupeOrigin(held: Offset, centreX: Float, boxWidth: Float, diameter: Float, margin: Float, clearance: Float): Offset {
    fun at(right: Boolean) = Offset(if (right) maxOf(0f, boxWidth - diameter - margin) else margin, margin)
    fun covers(o: Offset) = held.x >= o.x - clearance && held.x <= o.x + diameter + clearance &&
        held.y >= o.y - clearance && held.y <= o.y + diameter + clearance
    val right = loupeOnRight(held.x, centreX)
    val first = at(right)
    return if (covers(first)) at(!right) else first
}

/** What a corner is called to a screen reader. */
internal fun cornerName(index: Int): String = when (index) {
    0 -> "Top left corner"
    1 -> "Top right corner"
    2 -> "Bottom right corner"
    else -> "Bottom left corner"
}

/** "3 pages", "1 page". */
internal fun pagesLabel(count: Int): String = if (count == 1) "1 page" else "$count pages"

/** The camera's title in Scan mode: "Scan", then "1 page", "2 pages". */
internal fun captureTitle(pages: Int): String = if (pages <= 0) "Doc scan" else pagesLabel(pages)

/**
 * What the pill on the viewfinder says (spec S1): the first of these that applies. [added] is the number of a page
 * just shot, [joining] says an ID card's two sides are being put on one page, [adding] that a page is being read,
 * [shooting] that a shot is being taken, [retaking] is the page the next shot replaces, [card] the side of an ID card
 * to shoot, [starting] that the camera is still opening. With none of those: whether a page is [seen], whether Auto
 * scan is on ([auto]) and whether the page is held [steady].
 */
internal fun captureHint(
    added: Int? = null,
    joining: Boolean = false,
    adding: Boolean = false,
    shooting: Boolean = false,
    retaking: Int? = null,
    card: CardStep? = null,
    starting: Boolean = false,
    seen: Boolean = false,
    auto: Boolean = false,
    steady: Boolean = false,
): String = when {
    // P34.6: first, as Sealed Scan's: the owner holds still until the photo is really taken.
    shooting -> HOLD_STILL_SHOT
    added != null -> "Page $added added"
    joining -> JOINING_SIDES
    adding -> ADDING_PAGE
    retaking != null -> "Retake page $retaking · fit it in the frame"
    card == CardStep.FRONT -> "ID card · fit the front in the box"
    card == CardStep.BACK -> "Now the back · fit it in the box"
    starting -> "Starting the camera…"
    !seen -> "Looking for the page…"
    !auto -> "Page found · tap the shutter"
    !steady -> "Hold steady"
    else -> "Page found · hold still"
}

internal const val ADDING_PAGE = "Adding the page…"
internal const val JOINING_SIDES = "Putting both sides on one page…"
internal const val HOLD_STILL_SHOT = "Hold still…"

/** Under the viewfinder (spec S1). */
internal const val CAPTURE_NOTE = "Tap the shutter for each page. You can fix the edges after."

/** P32.3: under the viewfinder where "+" adds photos from the gallery. */
internal const val CAPTURE_NOTE_GALLERY = "Tap the shutter for each page, or + to add photos. You can fix the edges after."

/** The toasts over the viewfinder (spec S1, 2.4 s). */
internal fun autoToast(on: Boolean): String = if (on) "Auto scan on · hold the page still" else "Auto scan off · tap the shutter"

internal const val FLASH_AUTO_TOAST = "Flash auto · fires when it's dark"
internal const val FLASH_ON_TOAST = "Flash on for every page"
internal const val TORCH_TOAST = "Torch on while you frame"
internal const val FLASH_OFF_TOAST = "Flash off"
internal const val CARD_ON_TOAST = "ID card · front, then back, on one page"
internal const val CARD_OFF_TOAST = "ID card off"
internal const val CARD_OFF_FRONT_TOAST = "ID card off · the front stays as a page"
internal const val CARD_JOINED_TOAST = "Both sides on one page"
internal const val CARD_FAILED_TOAST = "Couldn't put the sides together. The front is kept as a page."
internal const val SHOT_FAILED_TOAST = "The camera didn't take the photo. Try again."

/** The editor's title: "Page 2 of 3"; "Scan" while there is no page to show. */
internal fun editTitle(index: Int, pages: Int): String = if (index in 0 until pages) "Page ${index + 1}" else "Doc scan"

/** The two halves of the editor's switch (spec S3, S4). */
internal fun scanViewLabel(view: ScanView): String = when (view) {
    ScanView.CORNERS -> "Edges"
    ScanView.RESULT -> "Look"
}

/** The edges step's line (spec S3): the finder found the page, or did not. */
internal const val EDGES_HINT = "Drag the corners or edges onto the edges of the page"
internal const val EDGES_HINT_NONE = "No page found. Drag the corners onto it."
internal const val CARD_SHEET_LINE = "Both sides are already on one page."
internal const val NO_PAGE_TOAST = "No page found in this photo"

internal fun saveSubtitle(pages: Int): String = "${pagesLabel(pages)} · encrypted on this phone"

internal fun saveTitle(format: ScanFormat): String = if (format == ScanFormat.PDF) "Save as PDF" else "Save as photos"

internal fun sealingText(format: ScanFormat): String =
    if (format == ScanFormat.PDF) SEALING_TEXT else SEALING_PHOTOS_TEXT

internal const val SEALING_PHOTOS_TEXT =
    "Making the photos and encrypting them. The pages you took are wiped from memory as soon as they're sealed."

internal fun photosLabel(count: Int): String = if (count == 1) "1 photo" else "$count photos"

internal fun sealingTitle(pages: Int): String = "Sealing ${pagesLabel(pages)}"

internal const val SEALING_TEXT =
    "Making the PDF and encrypting it. The pages you took are wiped from memory as soon as it's sealed."

/** P23.3, the locked scanner: where a scan goes, on the Save page. */
internal const val LOCKED_DESTINATION = "Your vault, at the next unlock"

/** P23.3: the line under "Saved" in the locked scanner. */
internal const val LOCKED_SAVED_PLACE = "Sealed into your vault. You'll see it there after you unlock."

internal const val SHARE = "Share"
internal const val SHARING = "Getting it ready…"

/** The line under "Saved". */
internal fun savedPlace(forNote: Boolean, folder: String?, photos: Boolean = false): String = when {
    photos -> "Saved to Photos"
    forNote -> "Added to your note"
    folder != null -> "In Files › $folder"
    else -> "In Files"
}

/** "2 pages · 1.2 MB" on the saved file's card. */
internal fun savedMeta(pages: Int, bytes: Long): String = "${pagesLabel(pages)} · ${fileSize(bytes)}"

/** The discard question, for one page or more (P21.18 F10). */
internal fun discardScanTitle(pages: Int): String = "Discard ${pagesLabel(pages)}?"

internal fun discardScanText(pages: Int): String =
    (if (pages == 1) "It hasn't been saved." else "They haven't been saved.") + " Nothing goes to the gallery either way."

/** A page's card on the Pages page, to a screen reader. */
internal fun pageCardDescription(number: Int, marked: Boolean = false): String =
    (if (marked) "Page $number, marked" else "Page $number") + ". Tap to edit, drag to move."

/* ---- Geometry --------------------------------------------------------------------- */

/**
 * Where a dragged page belongs: the cell of a grid of [columns] whose centre is nearest to ([x], [y]), the dragged
 * card's own centre, in a grid of [count] pages with cells [stepX] by [stepY] apart.
 */
internal fun reorderSlot(x: Float, y: Float, stepX: Float, stepY: Float, columns: Int, count: Int): Int {
    if (count <= 0 || stepX <= 0f || stepY <= 0f) return 0
    val column = floor(x / stepX).toInt().coerceIn(0, columns - 1)
    val row = floor(y / stepY).toInt().coerceAtLeast(0)
    return (row * columns + column).coerceIn(0, count - 1)
}

/** Point ([x], [y]) of a [width] x [height] picture after [turns] quarter turns clockwise (the sides swap when odd). */
internal fun turnedPoint(x: Float, y: Float, width: Int, height: Int, turns: Int): Offset = when (turns and 3) {
    1 -> Offset(height - y, x)
    2 -> Offset(width - x, height - y)
    3 -> Offset(y, width - x)
    else -> Offset(x, y)
}

/** A movement on the turned picture, as the movement on the picture itself. */
internal fun unturnedDelta(delta: Offset, turns: Int): Offset = when (turns and 3) {
    1 -> Offset(delta.y, -delta.x)
    2 -> Offset(-delta.x, -delta.y)
    3 -> Offset(-delta.y, delta.x)
    else -> delta
}

/** The board's dim outside the corners. */
/** The page's outline, handles and loupe: Ember's coral (Android) or the old brand orange. */
@Composable
private fun scanAccent(): Color = if (emberUi()) Ember.colors.coral else Brand.Ember

/** A chosen page, tool or look: Ember outlines it in the text colour; the old look in primary. */
@Composable
internal fun scanPick(): Color = if (emberUi()) Ember.colors.textPrimary else MaterialTheme.colorScheme.primary

/** A busy ring: Ember draws progress in the text colour, never coral. */
@Composable
internal fun scanBusy(): Color = if (emberUi()) Ember.colors.textPrimary else MaterialTheme.colorScheme.primary

private val OutsideDim = Color(0x99080605)

/** The dark disc behind a page's number and the crop mark. */
private val BadgeBack = Color(0xD90E0B0A)

/* ---- The scanner's pages ---------------------------------------------------------- */

/**
 * The scanner's pages (P21.34, the Scan board), over the camera or over a photo of the vault: **Pages** (a grid to
 * check, reorder and add to), **Edit** (one page's corners and look), **Save as PDF** (name, folder, quality),
 * **Sealing** and **Saved**. Drawn in the app's own window, so FLAG_SECURE covers it, and always dark
 * ([DarkChrome]). The pages are plaintext in memory: nothing cascades in or animates out, so a lock removes them in
 * the same frame (DESIGN principle 3).
 *
 * Back goes one step back ([ScanModel.back]); [onClose] leaves from the first step (a photo's scan), [onDone] from
 * the Saved page (back to Files, or to the note) and [onOpen] opens the file just saved.
 */
@Composable
fun ScanScreen(
    model: ScanModel,
    onClose: () -> Unit,
    onOpen: (ItemV2) -> Unit,
    onDone: () -> Unit,
) {
    val up = {
        if (!model.back()) {
            if (model.step == ScanStep.SAVED) onDone() else onClose()
        }
    }
    var newFolder by remember { mutableStateOf(false) }
    // P36.16: in the new look the pages come in from the right over the camera (which stays where it is). The scanner
    // is never pictured (A1), so on the way out nothing moves: it is gone in one frame.
    val arrives = if (emberUi()) SlideFrom.RIGHT else SlideFrom.NONE
    DarkChrome {
      StepSlide(arrives) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // Takes every touch, so none reaches the camera (or the viewer) underneath.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .safeDrawingPadding(),
        ) {
            // Each step comes in 24 dp from the right, from the left going back; the one before is gone at once (P22 B10).
            val trail = remember { ScanStepTrail() }
            // P36.9: in the one window Mark up is a tool of the editor, not a page of its own.
            val one = model.oneWindow && (model.step == ScanStep.EDIT || model.step == ScanStep.MARKUP)
            val step = if (one) ScanStep.EDIT else model.step
            val from = remember(step) { scanSlide(trail.last, step).also { trail.last = step } }
            key(step) {
                // P36.16: the new look's page starts partly in its place, as the one before is gone at once.
                val arrival = if (emberUi()) Modifier.fillMaxSize().then(pageArrival(from)) else null
                val slide: @Composable (@Composable () -> Unit) -> Unit = { shown ->
                    if (arrival != null) Box(arrival) { shown() } else StepSlide(from) { shown() }
                }
                slide {
                    if (one) ScanEditorWindow(model, onBack = up) else when (model.step) {
                        ScanStep.CAMERA -> Unit
                        ScanStep.PAGES -> PagesStep(model, onBack = up)
                        ScanStep.EDIT -> EditStep(model, onBack = up)
                        ScanStep.MARKUP -> MarkupStep(model, onBack = up)
                        ScanStep.SAVE -> SaveStep(model, onBack = up, onNewFolder = { newFolder = true })
                        ScanStep.SEALING -> SealingStep(model)
                        ScanStep.SAVED -> SavedStep(model, onOpen = onOpen, onDone = onDone)
                    }
                }
            }
        }
      }
    }

    // Dialogs follow the phone's theme, as those opened from the viewer's dark bars do (DESIGN.md).
    model.error?.let { message ->
        VaultDialog(
            title = "Couldn't save the doc scan",
            text = message,
            onDismiss = model::dismissError,
            confirm = DialogAction("OK", model::dismissError, DialogStyle.FILLED),
            dismiss = null,
        )
    }

    model.shareError?.let { message ->
        VaultDialog(
            title = "Couldn't share the doc scan",
            text = message,
            onDismiss = model::dismissShareError,
            confirm = DialogAction("OK", model::dismissShareError, DialogStyle.FILLED),
            dismiss = null,
        )
    }

    model.largeWarning?.let { megabytes ->
        VaultDialog(
            title = "This doc scan is large",
            text = "The PDF will be about $megabytes MB, and making it needs a lot of memory, so it may fail on this phone. " +
                "Standard quality and Black and white pages are much smaller. Save it anyway?",
            onDismiss = model::dismissLargeWarning,
            confirm = DialogAction("Save anyway", model::confirmLarge, DialogStyle.FILLED),
            dismiss = DialogAction("Not now", model::dismissLargeWarning),
        )
    }

    if (newFolder && model.step == ScanStep.SAVE) {
        AlbumNameDialog(
            title = "New folder",
            confirmLabel = "Create",
            onConfirm = { name -> model.createFolder(name).also { if (it == null) newFolder = false } },
            onDismiss = { newFolder = false },
            noun = "folder",
            ideas = com.cairnlabs.core.files.StarterFolders.IDEAS,
        )
    }
}

/** A page's header: back, a title with a line under it, and sometimes one button on the right. */
@Composable
internal fun ScanHeader(title: String, subtitle: String?, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    Row(
        // P34.6: the room above and below keeps a subtitle of two lines (large text) off the status bar.
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back", tint = scheme.onSurface) }
        Column(Modifier.weight(1f)) {
            Text(title, style = if (emberUi()) Ember.type.screenTitle else MaterialTheme.typography.headlineSmall, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall.tabular(), color = scheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

/**
 * [image] as large as fits, on a sheet's slightly round corners; nothing while there is no picture. [shade] lifts it
 * off the page behind.
 */
@Composable
internal fun PagePicture(image: ScanImage?, modifier: Modifier = Modifier, shade: Boolean = false) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (image == null) return@Box
        val bitmap = remember(image) { image.toImageBitmap() }
        val ratio = image.width.toFloat() / image.height.coerceAtLeast(1)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val tall = ratio < maxWidth / maxHeight
            val shape = RoundedCornerShape(3.dp)
            Image(
                bitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .aspectRatio(ratio, matchHeightConstraintsFirst = tall)
                    .shadow(if (shade) 8.dp else 0.dp, shape)
                    .clip(shape),
            )
        }
    }
}

/** The small picture a page is shown by: as it will be saved once drawn, the shot until then. Never the full page. */
internal fun ScanPage.small(): ScanImage? = cover ?: thumbnail

/** Draws the covers that are out of date, while a page that shows them is open. */
@Composable
internal fun KeepCovers(model: ScanModel) {
    val wanted = model.session.pages.map { it.id to it.key }
    LaunchedEffect(model, wanted) { model.requestCovers() }
}

/* ---- Pages ------------------------------------------------------------------------ */

/** P27.5 (S9): the review page's one line. */
internal const val PAGES_SUBTITLE = "Tap a page to fix it · hold to reorder"
internal const val PAGES_TITLE = "Check your pages"

/** "Next · 2 pages". */
internal fun pagesNextLabel(pages: Int): String = "Next · ${pagesLabel(pages)}"

@Composable
private fun ColumnScope.PagesLines(model: ScanModel) {
    val scheme = MaterialTheme.colorScheme
    val line = when {
        model.arriving -> ADDING_PAGE
        model.failed == 1 -> "1 page could not be kept."
        model.failed > 1 -> "${model.failed} pages could not be kept."
        model.hasCamera && model.isFull -> ScanSession.LIMIT_TEXT
        else -> return
    }
    Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = scheme.tertiary,
        modifier = Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun PagesStep(model: ScanModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pages = model.session.pages
    val scroll = rememberScrollState()
    var viewport by remember { mutableStateOf<LayoutCoordinates?>(null) }
    KeepCovers(model)
    Column(Modifier.fillMaxSize()) {
        ScanHeader(PAGES_TITLE, PAGES_SUBTITLE, onBack)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onGloballyPositioned { viewport = it }
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            PageGrid(model, viewport = { viewport }, scrollBy = { scroll.scrollBy(it) })
            PagesLines(model)
            Spacer(Modifier.height(16.dp))
        }
        PrimaryAction(
            pagesNextLabel(pages.size),
            onClick = model::toSave,
            enabled = pages.isNotEmpty() && !model.arriving,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
        )
    }
}

private const val COLUMNS = 2
private val GRID_GAP = 14.dp

/**
 * The pages two to a row, with their numbers, and the "Add a page" tile after them (not for a photo's scan, nor when
 * full). A tap edits a page; **hold and drag** moves it, and the others make room as it goes. Near the top or bottom
 * edge the list scrolls. A screen reader has "Move earlier" and "Move later" on each page instead.
 */
@Composable
private fun PageGrid(model: ScanModel, viewport: () -> LayoutCoordinates?, scrollBy: suspend (Float) -> Float) {
    val pages = model.session.pages
    val canAdd = model.hasCamera && !model.isFull
    val haptic = LocalHapticFeedback.current
    var lifted by remember { mutableStateOf<Int?>(null) }
    // The finger, and where on the lifted card it took hold, in the grid's own pixels.
    var finger by remember { mutableStateOf(Offset.Zero) }
    var hold by remember { mutableStateOf(Offset.Zero) }
    var grid by remember { mutableStateOf<LayoutCoordinates?>(null) }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val gap = with(density) { GRID_GAP.toPx() }
        val cellW = (constraints.maxWidth - gap * (COLUMNS - 1)) / COLUMNS
        val cellH = cellW * 4f / 3f
        val stepX = cellW + gap
        val stepY = cellH + gap
        val cells = pages.size + if (canAdd) 1 else 0
        val rows = (cells + COLUMNS - 1) / COLUMNS
        val height = with(density) { (rows * cellH + maxOf(0, rows - 1) * gap).toDp() }
        val cardW = with(density) { cellW.toDp() }
        val cardH = with(density) { cellH.toDp() }
        fun place(index: Int) = Offset((index % COLUMNS) * stepX, (index / COLUMNS) * stepY)

        /** Puts the lifted page where its card now is. */
        fun settle() {
            val from = pages.indexOfFirst { it.id == lifted }
            if (from < 0) return
            val centre = finger - hold + Offset(cellW / 2f, cellH / 2f)
            val to = reorderSlot(centre.x, centre.y, stepX, stepY, COLUMNS, pages.size)
            if (to != from) {
                model.move(from, to)
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        }
        val settleNow by rememberUpdatedState(::settle)

        // A card held near the top or the bottom scrolls the list, and the card stays under the finger.
        val scrollNow by rememberUpdatedState(scrollBy)
        LaunchedEffect(lifted) {
            if (lifted == null) return@LaunchedEffect
            val edge = with(density) { 72.dp.toPx() }
            val speed = with(density) { 8.dp.toPx() }
            while (true) {
                withFrameNanos { }
                val view = viewport()?.takeIf { it.isAttached } ?: continue
                val own = grid?.takeIf { it.isAttached } ?: continue
                val y = view.localPositionOf(own, finger).y
                val by = when {
                    y < edge -> -speed
                    y > view.size.height - edge -> speed
                    else -> continue
                }
                val moved = scrollNow(by)
                if (moved != 0f) {
                    finger += Offset(0f, moved)
                    settleNow()
                }
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .onGloballyPositioned { grid = it }
                .pointerInput(model, cellW, cellH) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { at ->
                            val column = (at.x / stepX).toInt().coerceIn(0, COLUMNS - 1)
                            val index = (at.y / stepY).toInt() * COLUMNS + column
                            val page = model.session.pages.getOrNull(index) ?: return@detectDragGesturesAfterLongPress
                            lifted = page.id
                            finger = at
                            hold = at - place(index)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDragEnd = { lifted = null },
                        onDragCancel = { lifted = null },
                    ) { change, drag ->
                        if (lifted != null) {
                            change.consume()
                            finger += drag
                            settleNow()
                        }
                    }
                },
        ) {
            pages.forEachIndexed { index, page ->
                key(page.id) {
                    val up = lifted == page.id
                    val slot = place(index).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) }
                    val settled by animateIntOffsetAsState(slot, VaultMotion.move(), label = "page")
                    PageCard(
                        page = page,
                        number = index + 1,
                        lifted = up,
                        calm = lifted != null && !up,
                        onClick = { if (lifted == null) model.edit(page.id) },
                        onEarlier = if (index > 0) ({ model.move(index, index - 1) }) else null,
                        onLater = if (index < pages.size - 1) ({ model.move(index, index + 1) }) else null,
                        modifier = Modifier
                            .zIndex(if (up) 1f else 0f)
                            .offset {
                                if (up) (finger - hold).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } else settled
                            }
                            .size(cardW, cardH),
                    )
                }
            }
            if (canAdd) {
                val at = place(pages.size)
                AddPageCard(
                    onClick = model::backToCamera,
                    modifier = Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }.size(cardW, cardH),
                )
            }
        }
    }
}

private val CardShape = RoundedCornerShape(14.dp)

@Composable
private fun PageCard(
    page: ScanPage,
    number: Int,
    lifted: Boolean,
    calm: Boolean,
    onClick: () -> Unit,
    onEarlier: (() -> Unit)?,
    onLater: (() -> Unit)?,
    modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (lifted) 1.06f else 1f, VaultMotion.snappy(), label = "lift")
    Box(
        modifier
            .pressScale()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = if (lifted) -2f else 0f
                shadowElevation = if (lifted) 16.dp.toPx() else 0f
                shape = CardShape
                alpha = if (calm) 0.75f else 1f
            }
            .clip(CardShape)
            .background(scheme.surfaceContainer)
            .border(if (lifted) 2.dp else 1.dp, if (lifted) scanPick() else scheme.outlineVariant, CardShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = pageCardDescription(number, page.marks.isNotEmpty())
                customActions = listOfNotNull(
                    onEarlier?.let { CustomAccessibilityAction("Move earlier") { it(); true } },
                    onLater?.let { CustomAccessibilityAction("Move later") { it(); true } },
                )
            },
    ) {
        PagePicture(page.small(), Modifier.fillMaxSize().padding(12.dp), shade = true)
        Box(
            Modifier.align(Alignment.BottomStart).padding(10.dp).heightIn(min = 26.dp).widthIn(min = 26.dp)
                .background(BadgeBack, CircleShape).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$number", color = Color.White, style = MaterialTheme.typography.labelMedium.tabular())
                // Spec S2: a page with black-out boxes or a signature shows a small pen beside its number.
                if (page.marks.isNotEmpty()) {
                    Icon(VaultIcons.PenBadge, contentDescription = null, tint = scanAccent(), modifier = Modifier.padding(start = 4.dp).size(14.dp))
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(10.dp).size(30.dp).background(BadgeBack, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(VaultIcons.Crop, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun AddPageCard(onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .pressScale()
            .clip(CardShape)
            .drawBehind {
                val line = 2.dp.toPx()
                drawRoundRect(
                    Color.White.copy(alpha = 0.18f),
                    topLeft = Offset(line / 2, line / 2),
                    size = Size(size.width - line, size.height - line),
                    cornerRadius = CornerRadius(14.dp.toPx()),
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))),
                )
            }
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(48.dp).background(scheme.surfaceContainerHighest, CircleShape), contentAlignment = Alignment.Center) {
            Icon(VaultIcons.Add, contentDescription = null, tint = scanPick())
        }
        Text("Add a page", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
    }
}

/* ---- Edit one page ---------------------------------------------------------------- */

/** The room under the switch's tools, the same for the edges' line and the looks, so the page above does not jump. */
private val UNDER_SWITCH = 84.dp

/** A tool button's width in the editor's rows (spec S3, S5): four fit a 360 dp phone with room to spare. */
internal val TOOL_WIDTH = 72.dp

/** P34.6: "Use for all pages" on one line; beside Turn and Mark up it still fits a 320 dp phone (304 dp of room). */
internal val ALL_PAGES_WIDTH = 152.dp

@Composable
private fun EditStep(model: ScanModel, onBack: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val page = model.selected
    val pages = model.session.pages
    val index = if (page == null) -1 else pages.indexOfFirst { it.id == page.id }
    var toast by remember { mutableStateOf<String?>(null) }
    // The outline grows from the photo's edges onto the page once, when the editor opens (spec 0); "Remove animations"
    // makes it instant. Kept here, not per page, so paging to another page does not play it again.
    val moving = animationsOn()
    val reveal = remember { Animatable(if (moving) 0f else 1f) }
    val spring = VaultMotion.settle<Float>().orAtOnce()
    LaunchedEffect(Unit) { if (reveal.value < 1f) reveal.animateTo(1f, spring) }
    // An ID card's sheet is already flat and whole: it has no edges to fix, so the Look is what opens.
    val flat = page?.flat == true
    LaunchedEffect(page?.id, flat) { if (flat && model.view == ScanView.CORNERS) model.showView(ScanView.RESULT) }
    val view = if (flat) ScanView.RESULT else model.view
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScanHeader(editTitle(index, pages.size), null, onBack) {
                // A photo's scan is one page: deleting it would be leaving, which Back does.
                if (page != null && (model.hasCamera || pages.size > 1)) {
                    // P27.5 (S7): a plain outline trash, not a red disc: it is not the page's main act.
                    VaultIconButton(onClick = { model.remove(page.id) }) {
                        Icon(VaultIcons.Delete, contentDescription = "Delete this page", tint = scheme.onSurfaceVariant)
                    }
                }
            }
            if (page == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (model.failed > 0) {
                        Text(
                            "This photo could not be opened for scanning.",
                            color = scheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(32.dp),
                        )
                    } else {
                        BusyRing(color = scanBusy())
                    }
                }
                return@Column
            }
            PillSwitch(
                ScanView.entries.map(::scanViewLabel),
                selected = view.ordinal,
                onPick = { model.showView(ScanView.entries[it]) },
                disabledOptions = if (flat) setOf(ScanView.CORNERS.ordinal) else emptySet(),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(scheme.surfaceContainer)
                    .padding(16.dp),
            ) {
                if (view == ScanView.CORNERS) {
                    CornerEditor(model, page, Modifier.fillMaxSize(), reveal = if (page.found != null) reveal.value else 1f)
                } else {
                    ResultView(model, page, Modifier.fillMaxSize())
                }
            }
            EditTools(model, page, view, onToast = { toast = it })
            Column(
                Modifier.fillMaxWidth().heightIn(min = UNDER_SWITCH).padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (view == ScanView.RESULT) {
                    LookRow(model, page)
                    model.notice?.let { line ->
                        Text(line, color = scheme.tertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    }
                } else {
                    Text(
                        if (page.found == null) EDGES_HINT_NONE else EDGES_HINT,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
                if (flat) {
                    Text(
                        CARD_SHEET_LINE,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            EditBar(model, index, pages.size)
        }
        Toast(toast, onGone = { toast = null }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 140.dp))
    }
}

/**
 * The tools under the page (spec S3, S4). Edges: Turn, Auto, Whole, Mark up. Look: Turn, Mark up, and Use for all
 * pages with two or more pages. Auto and Whole show as selected while the corners are where they put them.
 */
@Composable
private fun EditTools(model: ScanModel, page: ScanPage, view: ScanView, onToast: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val turned = { quad: ScanQuad -> var q = quad; repeat(page.turns) { q = q.rotated() }; q }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        ToolButton(VaultIcons.RotateRight, "Turn the page", "Turn", onClick = model::rotate)
        if (view == ScanView.CORNERS) {
            val found = page.found
            ToolButton(
                VaultIcons.AutoFix, "Find the edges again", "Auto",
                selected = found != null && page.quad == turned(found),
                dimmed = found == null,
                onClick = { if (!model.autoCorners()) onToast(NO_PAGE_TOAST) },
            )
            ToolButton(
                VaultIcons.WholePhoto, "Use the whole photo", "Whole",
                selected = page.quad == turned(ScanQuad.full(page.image.width, page.image.height)),
                onClick = model::resetCorners,
            )
        }
        ToolButton(VaultIcons.Gesture, "Black out or sign", "Mark up", marked = page.marks.isNotEmpty(), onClick = model::markup)
        // P27.5 (S8): with two or more pages, the look can go to all of them at once.
        if (view == ScanView.RESULT && model.session.pages.size >= 2) {
            Column(Modifier.widthIn(max = ALL_PAGES_WIDTH).heightIn(min = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                VaultTextButton(onClick = model::setCleanUpForAll, modifier = Modifier.heightIn(min = 48.dp)) {
                    CappedText(BAR_FONT_SCALE) {
                        Text(USE_FOR_ALL_PAGES, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, color = scanPick())
                    }
                }
            }
        }
    }
}

/** Retake, the pager and Done. With large text Done moves to a line of its own rather than breaking its word. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditBar(model: ScanModel, index: Int, count: Int) {
    val bar = Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
    // A photo's scan is one page, with nothing to retake or page through.
    if (!model.hasCamera && count <= 1) {
        PrimaryAction("Done", onClick = model::showPages, modifier = bar.padding(start = 8.dp))
        return
    }
    // P34.6: with large text Done has the whole width under the other two, not a lone pill on the left.
    if (largeText()) {
        Column(bar, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (model.hasCamera) QuietAction("Retake", onClick = model::retake)
                Pager(index, count, onStep = model::selectNeighbour)
            }
            PrimaryAction("Done", onClick = model::showPages, modifier = Modifier.fillMaxWidth().padding(start = 8.dp))
        }
        return
    }
    FlowRow(bar, horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        if (model.hasCamera) QuietAction("Retake", onClick = model::retake)
        Pager(index, count, onStep = model::selectNeighbour)
        // As wide as its word, with room around it.
        PrimaryAction("Done", onClick = model::showPages, modifier = Modifier.width(IntrinsicSize.Max).widthIn(min = 108.dp))
    }
}

/**
 * A round 48 dp tool on a card, with its word under it, in a [TOOL_WIDTH] column: Turn, Auto, Whole, Mark up. [selected]
 * rings it in Ember; [dimmed] fades it (it still answers a tap); [marked] puts a small pen on it. [onLongClick] adds a
 * long press, said to a screen reader as [longLabel].
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ToolButton(
    icon: ImageVector,
    description: String,
    label: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    dimmed: Boolean = false,
    marked: Boolean = false,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    longLabel: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.width(TOOL_WIDTH).alpha(if (dimmed || !enabled) 0.45f else 1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .minimumInteractiveComponentSize()
                .size(48.dp)
                .pressScale(enabled)
                .clip(CircleShape)
                .background(scheme.surfaceContainer)
                .border(if (selected) 2.dp else 1.dp, if (selected) scanPick() else scheme.outlineVariant, CircleShape)
                .combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick)
                .semantics {
                    contentDescription = description
                    if (onLongClick != null) onLongClick(label = longLabel) { onLongClick(); true }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) scanPick() else scheme.onSurface, modifier = Modifier.size(22.dp))
            if (marked) {
                Icon(
                    VaultIcons.PenBadge, contentDescription = null, tint = scanAccent(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp).size(14.dp),
                )
            }
        }
        CappedText(BAR_FONT_SCALE) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** ‹ 1 / 2 › */
@Composable
private fun Pager(index: Int, count: Int, onStep: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.clip(CircleShape).background(scheme.surfaceContainer).border(1.dp, scheme.outlineVariant, CircleShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaultIconButton(onClick = { onStep(-1) }, enabled = index > 0) {
            Icon(VaultIcons.ChevronLeft, contentDescription = "Previous page")
        }
        Text(
            "${index + 1} / $count",
            style = MaterialTheme.typography.labelLarge.tabular(),
            color = scheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 40.dp),
        )
        VaultIconButton(onClick = { onStep(1) }, enabled = index < count - 1) {
            Icon(VaultIcons.ChevronRight, contentDescription = "Next page")
        }
    }
}

/** A look's tile (spec S4): 56 dp on a 360 dp phone, 64 dp from 380 dp wide; five and four 8 dp gaps are 312 dp. */
internal fun lookTileSize(widthDp: Float): Int = if (widthDp > 380f) 64 else if (widthDp >= 344f) 56 else 54

/** P34.6: the gap between the looks' tiles: 8 dp, or 4 dp on a phone narrower than 344 dp, so the fifth is not squeezed. */
internal fun lookTileGap(widthDp: Float): Int = if (widthDp >= 344f) 8 else 4

internal const val LOOK_PICKED = "Picked"

/** The page in each of the five looks, as small pictures with their words; the one in use is ringed. */
@Composable
internal fun LookRow(model: ScanModel, page: ScanPage) {
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(page.id, page.quad, page.marks) { model.requestLooks() }
    // P36.16: in the new look the small pictures turn with the page until the new ones are drawn.
    val spin = if (emberUi()) rememberTurnSpin(page.turns, page.id) else null
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
        val tile = lookTileSize(maxWidth.value + 32f).dp
        Row(horizontalArrangement = Arrangement.spacedBy(lookTileGap(maxWidth.value + 32f).dp)) {
            for (look in CleanUp.entries) {
                // P36.9: with "All" selected a look is the one in use only when every page has it.
                val on = if (model.allPages) model.session.pages.all { it.cleanUp == look } else page.cleanUp == look
                val picked = page.picked && !model.allPages
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier
                        .width(tile)
                        .pressScale()
                        .selectable(selected = on, role = Role.RadioButton) { model.setCleanUp(look) }
                        .semantics { contentDescription = if (on && picked) "${look.label}, picked for you" else look.label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // P36.16: the new look never shows a small picture that is not the page as it now is.
                    val small = model.looks[look]?.takeIf { spin == null || model.looksStillRight(page) }
                    PagePicture(
                        small,
                        Modifier
                            .size(tile)
                            .clip(shape)
                            .background(scheme.surfaceContainer)
                            .border(2.dp, if (on) scanPick() else Color.Transparent, shape)
                            .padding(4.dp)
                            .then(
                                small?.takeIf { spin != null }
                                    ?.let { Modifier.turnedPicture(spin!!, model.looksTurns, it.width, it.height) } ?: Modifier,
                            ),
                    )
                    // Five to a row: with large text the words stop growing where they would no longer fit.
                    // P34.6: under 344 dp they do not grow at all, so "Original" is whole.
                    CappedText(if (tile < 56.dp) 1f else BAR_FONT_SCALE) {
                        Text(
                            look.label,
                            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp),
                            color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Smart chose this look, until the owner picks another; the line's room is kept for the rest.
                        Text(
                            LOOK_PICKED,
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                            color = scheme.primary,
                            maxLines = 1,
                            modifier = Modifier.alpha(if (on && picked) 1f else 0f),
                        )
                    }
                }
            }
        }
    }
}

internal const val USE_FOR_ALL_PAGES = "Use for all pages"

/** The page as it will be saved, with its look on. */
@Composable
internal fun ResultView(model: ScanModel, page: ScanPage, modifier: Modifier) {
    LaunchedEffect(page.id, page.quad, page.cleanUp, page.marks) { model.requestPreview() }
    if (emberUi()) {
        TurningResult(model, page, modifier)
        return
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val shown = model.preview
        if (shown != null) {
            val bitmap = remember(shown) { shown.toImageBitmap() }
            Image(
                bitmap,
                contentDescription = "The page as it will be saved",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (model.previewing || shown == null) BusyRing(color = scanBusy())
    }
}

/**
 * P36.16: the new look's [ResultView]. A turn turns the picture already there, and the new drawing takes its place
 * unseen, with no ring. Under it lies the small picture of the page exactly as it now is (marks included), shown while
 * the large one is not there; a ring only when there is neither, or the look itself is being drawn again.
 */
@Composable
private fun TurningResult(model: ScanModel, page: ScanPage, modifier: Modifier) {
    val spin = rememberTurnSpin(page.turns, page.id)
    Box(modifier, contentAlignment = Alignment.Center) {
        val shown = model.preview?.takeIf { model.previewHasMarksOf(page) }
        val cover = page.cover?.takeIf { page.coverKey == page.key }
        if (cover != null) {
            TurnedImage(cover, spin, page.coverTurns, if (shown == null) "The page as it will be saved" else null)
        }
        if (shown != null) TurnedImage(shown, spin, model.previewTurns, "The page as it will be saved")
        if ((shown == null && cover == null) || (shown != null && model.previewing && model.previewLook != page.cleanUp)) {
            BusyRing(color = scanBusy())
        }
    }
}

@Composable
private fun TurnedImage(image: ScanImage, spin: TurnSpin, turns: Int, description: String?) {
    val bitmap = remember(image) { image.toImageBitmap() }
    Image(
        bitmap,
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().turnedPicture(spin, turns, image.width, image.height),
    )
}

/**
 * The shot with its four corner handles, drawn turned as the owner turned the page. Each handle is dragged with a
 * finger; while it is held a magnifier shows the page around it three times larger, with a cross on the corner, so
 * the corner can be placed exactly. P21.6: the board's look: outside the corners dimmed, an Ember line, white handles
 * ringed in Ember, filled while held.
 */
@Composable
internal fun CornerEditor(model: ScanModel, page: ScanPage, modifier: Modifier, reveal: Float = 1f) {
    val accent = scanAccent()
    val image = remember(page.image) { page.image.toImageBitmap() }
    val iw = page.image.width
    val ih = page.image.height
    val turns = page.turns
    var active by remember(page.id) { mutableStateOf<Int?>(null) }
    val quadNow = rememberUpdatedState(page.quad)
    BoxWithConstraints(modifier.turnSettle(turns, iw, ih, page.id)) {
        val density = LocalDensity.current
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val turnedW = if (turns % 2 == 0) iw else ih
        val turnedH = if (turns % 2 == 0) ih else iw
        val scale = minOf(maxW / turnedW, maxH / turnedH)
        val dispW = turnedW * scale
        val dispH = turnedH * scale
        val left = (maxW - dispW) / 2f
        val top = (maxH - dispH) / 2f
        // The outline grows from the photo's edges onto the page while it is revealed (spec 0); the drag keeps the real corners.
        val quad = if (reveal >= 1f) page.quad else ScanQuad.full(iw, ih).lerp(page.quad, reveal)
        fun toScreen(p: ScanPoint) = Offset(left, top) + turnedPoint(p.x, p.y, iw, ih, turns) * scale

        Canvas(Modifier.fillMaxSize()) {
            // The picture is laid out unturned about the same middle, and turned with the canvas.
            val middle = Offset(left + dispW / 2f, top + dispH / 2f)
            rotate(90f * turns, pivot = middle) {
                drawImage(
                    image,
                    dstOffset = IntOffset((middle.x - iw * scale / 2f).roundToInt(), (middle.y - ih * scale / 2f).roundToInt()),
                    dstSize = IntSize((iw * scale).roundToInt(), (ih * scale).roundToInt()),
                )
            }
            val a = toScreen(quad.topLeft)
            val b = toScreen(quad.topRight)
            val c = toScreen(quad.bottomRight)
            val d = toScreen(quad.bottomLeft)
            val outline = Path().apply {
                moveTo(a.x, a.y)
                lineTo(b.x, b.y)
                lineTo(c.x, c.y)
                lineTo(d.x, d.y)
                close()
            }
            // Everything on the photo but the page, dimmed.
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(left, top, left + dispW, top + dispH))
                addPath(outline)
            }
            drawPath(outside, OutsideDim)
            drawPath(outline, accent, style = Stroke(width = 2.5.dp.toPx()))
        }

        val hit = 56.dp
        val hitPx = with(density) { hit.toPx() }
        // P32.8: a handle at the middle of each edge, under the corners' so a corner wins where they meet. Held, it is
        // number 4 + edge in [active]. It shifts the whole edge across itself.
        for (e in 0..3) {
            val from = toScreen(quad.corner(e))
            val to = toScreen(quad.corner((e + 1) % 4))
            val at = Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f)
            val angle = atan2(to.y - from.y, to.x - from.x) * 180f / PI.toFloat()
            val held = active == EDGE_BASE + e
            val grow by animateFloatAsState(if (held) HANDLE_HELD else 1f, VaultMotion.snappy<Float>().orAtOnce(), label = "edge handle")
            Box(
                Modifier
                    .offset { IntOffset((at.x - hitPx / 2f).roundToInt(), (at.y - hitPx / 2f).roundToInt()) }
                    .size(hit)
                    .pointerInput(page.id, e, scale, turns) {
                        var start = quadNow.value
                        var total = Offset.Zero
                        var down = false
                        fun lift() {
                            if (!down) return
                            down = false
                            active = null
                            model.endDrag()
                        }
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    start = quadNow.value
                                    total = Offset.Zero
                                    down = true
                                    active = EDGE_BASE + e
                                    model.startDrag()
                                },
                                onDragEnd = { lift() },
                                onDragCancel = { lift() },
                            ) { change, drag ->
                                change.consume()
                                total += unturnedDelta(drag, turns)
                                model.dragEdge(e, start, total.x / scale, total.y / scale)
                            }
                        } finally {
                            lift()
                        }
                    }
                    .semantics { contentDescription = edgeName(e) },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val halfLength = EDGE_PILL_LENGTH.dp.toPx() / 2f * grow
                    val halfThick = EDGE_PILL_THICKNESS.dp.toPx() / 2f * grow
                    rotate(angle, pivot = center) {
                        val topLeft = Offset(center.x - halfLength, center.y - halfThick)
                        val pill = Size(halfLength * 2f, halfThick * 2f)
                        val round = CornerRadius(halfThick)
                        drawRoundRect(if (held) accent else Color.White, topLeft, pill, round)
                        drawRoundRect(accent, topLeft, pill, round, style = Stroke(width = 2.5.dp.toPx()))
                    }
                }
            }
        }
        for (i in 0..3) {
            val at = toScreen(quad.corner(i))
            val held = active == i
            // The handle under the finger grows to 1.25 (P22 B10); read in the draw phase.
            val grow by animateFloatAsState(if (held) HANDLE_HELD else 1f, VaultMotion.snappy<Float>().orAtOnce(), label = "handle")
            Box(
                Modifier
                    .offset { IntOffset((at.x - hitPx / 2f).roundToInt(), (at.y - hitPx / 2f).roundToInt()) }
                    .size(hit)
                    .pointerInput(page.id, i, scale, turns) {
                        var start = Offset.Zero
                        var total = Offset.Zero
                        var down = false
                        fun lift() {
                            if (!down) return
                            down = false
                            active = null
                            model.endDrag()
                        }
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    val p = quadNow.value.corner(i)
                                    start = Offset(p.x, p.y)
                                    total = Offset.Zero
                                    down = true
                                    active = i
                                    model.startDrag()
                                },
                                onDragEnd = { lift() },
                                onDragCancel = { lift() },
                            ) { change, drag ->
                                change.consume()
                                total += unturnedDelta(drag, turns)
                                model.dragCorner(i, start.x + total.x / scale, start.y + total.y / scale)
                            }
                        } finally {
                            lift()
                        }
                    }
                    .semantics { contentDescription = cornerName(i) },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = 10.dp.toPx() * grow
                    drawCircle(if (held) accent else Color.White, radius = r)
                    drawCircle(accent, radius = r, style = Stroke(width = 3.dp.toPx()))
                }
            }
        }

        active?.let { held ->
            // The point looked at: the corner held, or the middle of the edge held.
            val focus = if (held >= EDGE_BASE) {
                val a = quad.corner(held - EDGE_BASE)
                val b = quad.corner((held - EDGE_BASE + 1) % 4)
                ScanPoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)
            } else {
                quad.corner(held)
            }
            // The sheet's middle as drawn, so the loupe's side is right however the page is turned.
            val screenCorners = (0..3).map { toScreen(quad.corner(it)) }
            val centreX = screenCorners.map { it.x }.average().toFloat()
            Magnifier(image, focus, toScreen(focus), centreX, scale, iw, ih, turns, maxW)
        }
    }
}

/** Where a held edge handle counts from in the editor's [active] number: corners are 0..3, edges 4..7. */
private const val EDGE_BASE = 4

/** An edge handle's pill, in dp (a touch target of 56 dp is round it; the corners' discs are 20 dp across). */
private const val EDGE_PILL_LENGTH = 26
private const val EDGE_PILL_THICKNESS = 10

/** The loupe's width, its distance from the box's top and side, and how far the held point must be from it. */
private const val LOUPE_DIAMETER_DP = 120
private const val LOUPE_MARGIN_DP = 8
private const val LOUPE_CLEARANCE_DP = 12

/**
 * A circle three times closer than the page, fixed in a top corner of the editor (P32.8): the right one while the
 * handle held is on the left of the sheet, the left one while it is on the right ([loupeOrigin]), so the finger is
 * never over it. It shows the page round [focus] with a cross on it.
 */
@Composable
private fun Magnifier(image: ImageBitmap, focus: ScanPoint, anchor: Offset, centreX: Float, scale: Float, iw: Int, ih: Int, turns: Int, containerWidth: Float) {
    val accent = scanAccent()
    val density = LocalDensity.current
    val diameter = LOUPE_DIAMETER_DP.dp
    val diameterPx = with(density) { diameter.toPx() }
    val zoom = 3f
    val corner = focus
    val side = (diameterPx / (zoom * scale)).coerceIn(8f, minOf(iw, ih).toFloat())
    val origin = ScanMath.magnifierOrigin(corner, side, iw, ih)
    val at = loupeOrigin(
        anchor, centreX, containerWidth, diameterPx,
        margin = with(density) { LOUPE_MARGIN_DP.dp.toPx() },
        clearance = with(density) { LOUPE_CLEARANCE_DP.dp.toPx() },
    )
    Canvas(
        Modifier
            .offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }
            .size(diameter)
            .clip(CircleShape)
            .background(Color.Black)
            .border(2.dp, accent, CircleShape),
    ) {
        val s = side.roundToInt().coerceAtLeast(1)
        rotate(90f * turns) {
            drawImage(
                image,
                srcOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                srcSize = IntSize(s, s),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            )
            val cx = (corner.x - origin.x) / side * size.width
            val cy = (corner.y - origin.y) / side * size.height
            val arm = 10.dp.toPx()
            val line = accent
            drawLine(line, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1.5.dp.toPx())
            drawLine(line, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1.5.dp.toPx())
        }
    }
}

/* ---- Save as PDF ------------------------------------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaveStep(model: ScanModel, onBack: () -> Unit, onNewFolder: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pages = model.session.pages
    KeepCovers(model)
    Column(Modifier.fillMaxSize()) {
        ScanHeader(saveTitle(model.format), saveSubtitle(pages.size), onBack)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            PageFan(pages.takeLast(3), Modifier.align(Alignment.CenterHorizontally))
            val photos = model.format == ScanFormat.PHOTOS
            model.partial?.let { part ->
                var getPro by remember { mutableStateOf(false) }
                if (getPro) ProSheet(ProReason.None) { getPro = false }
                val open = proUpsell { getPro = true }.takeIf { part.limit }
                NoticeCard(
                    part.text,
                    tone = Tone.WARN,
                    modifier = Modifier.padding(top = 8.dp),
                    action = open?.let { buy -> { VaultTextButton(onClick = buy) { Text(GET_PRO) } } },
                )
            }
            // A note's scan is one attachment: always a PDF.
            if (!model.forNote) {
                SaveLabel("Save as")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (format in ScanFormat.entries) {
                        VaultChip(format.label, selected = model.format == format, onClick = { model.chooseFormat(format) })
                    }
                }
            }
            // Photos are named by the date and time, and go to Photos: no name, no folder.
            if (!model.forNote && !photos && model.locked) {
                NameField(model)
            } else if (!model.forNote && !photos) {
                NameField(model)
                SaveLabel("Save to")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VaultChip("Files", selected = model.folderId == null, onClick = { model.chooseFolder(null) }, icon = VaultIcons.Folder)
                    for (f in model.folders) {
                        VaultChip(f.name, selected = model.folderId == f.id, onClick = { model.chooseFolder(f.id) }, icon = VaultIcons.Folder)
                    }
                    VaultChip("New folder", selected = false, onClick = onNewFolder, icon = VaultIcons.Add)
                }
                if (model.folderFailed) {
                    Text("The folder couldn't be made. Try again.", color = scheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            SaveLabel("Quality")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (quality in ScanQuality.entries) {
                    VaultChip(quality.label, selected = model.quality == quality, onClick = { model.chooseQuality(quality) })
                }
            }
            Text(
                QUALITY_LINE,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
            )
            // P34 (spec S6): the words go on the PDF's pages only; photos have none, so the row is not there for them.
            if (!photos) WatermarkRow(model)
            // P27.5 (S6): no summary card (its size was a guess). Where it goes is said by the chips above, except in the
            // locked scanner, which has none (P27.8): one line says it.
            if (model.locked) {
                Text(
                    "Goes to: $LOCKED_DESTINATION",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            Spacer(Modifier.height(28.dp))
        }
        // P23.3: the locked scanner can share the pages as they would be saved, without saving them.
        if (model.canShare) {
            TonalAction(
                if (model.sharing) SHARING else SHARE,
                onClick = model::share,
                enabled = !model.sharing,
                icon = VaultIcons.Share,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        PrimaryAction(
            "Save to the vault",
            onClick = model::save,
            enabled = pages.isNotEmpty() && !model.sharing,
            icon = VaultIcons.Lock,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
        )
    }
}

/** A small-capitals label over a group on the Save page, closer than [GroupLabel] so the page fits a phone. */
@Composable
private fun SaveLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp).semantics { heading() },
    )
}

/** The last pages, fanned out. */
@Composable
private fun PageFan(pages: List<ScanPage>, modifier: Modifier = Modifier) {
    Box(modifier.size(width = 190.dp, height = 122.dp)) {
        pages.forEachIndexed { i, page ->
            // One page stands straight; two lean apart; three are left, middle and right.
            val lean = when {
                pages.size == 1 -> 0
                pages.size == 2 -> if (i == 0) -1 else 1
                else -> i - 1
            }
            PagePicture(
                page.small(),
                Modifier
                    .align(Alignment.Center)
                    .graphicsLayer {
                        rotationZ = lean * 10f
                        translationX = lean * 30.dp.toPx()
                    }
                    .size(width = 76.dp, height = 102.dp),
                shade = true,
            )
        }
    }
}

internal const val QUALITY_LINE = "Small is for sending. High keeps the most detail."
internal const val WATERMARK_TITLE = "Watermark every page"
internal const val WATERMARK_DETAIL = "Words printed faintly across each page"
internal const val WATERMARK_SAVED_LINE = "The saved PDF has them too."

/**
 * The watermark's switch and, while it is on, its words (spec S6). Off for each scan; with no words left, the switch
 * turns itself off and the PDF has none ([ScanModel.chooseWatermark] tidies the words).
 */
@Composable
private fun WatermarkRow(model: ScanModel) {
    val scheme = MaterialTheme.colorScheme
    var on by remember { mutableStateOf(model.watermark != null) }
    var words by remember { mutableStateOf(model.watermark ?: ScanWatermark.DEFAULT) }
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(16.dp)
    ListGroup(Modifier.padding(top = 16.dp)) {
        ListRow(
            title = WATERMARK_TITLE,
            detail = WATERMARK_DETAIL,
            end = RowEnd.Toggle(on) { next ->
                on = next
                if (next && words.isBlank()) words = ScanWatermark.DEFAULT
                model.chooseWatermark(if (next) words else null)
            },
        )
    }
    if (on) {
        NoKeyboardLearning {
            BasicTextField(
                value = words,
                onValueChange = { typed ->
                    words = typed.replace('\n', ' ').take(ScanWatermark.MAX)
                    model.chooseWatermark(words)
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .onFocusChanged { state ->
                        if (!state.isFocused && words.isBlank()) {
                            on = false
                            model.chooseWatermark(null)
                        }
                    },
                decorationBox = { field ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(scheme.surfaceContainer, shape)
                            .border(BorderStroke(1.dp, scheme.outlineVariant), shape)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("WORDS", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        field()
                    }
                },
            )
        }
        Text(
            WATERMARK_SAVED_LINE,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )
    }
}

@Composable
private fun NameField(model: ScanModel) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(16.dp)
    NoKeyboardLearning {
        BasicTextField(
            value = model.name,
            onValueChange = model::rename,
            singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            decorationBox = { field ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceContainer, shape)
                        .border(BorderStroke(1.dp, scheme.outlineVariant), shape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("NAME", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    field()
                }
            },
        )
    }
}
/* ---- Sealing and Saved ------------------------------------------------------------ */

@Composable
private fun SealingStep(model: ScanModel) {
    StepColumn(centerVertically = true) {
        Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
            BusyRing(Modifier.fillMaxSize(), color = scanBusy())
            // Ember (Android): the sealing lock on a plain coral circle, the one create colour; else the brand gradient.
            val ember = emberUi()
            Box(
                Modifier.size(80.dp).then(
                    if (ember) Modifier.background(Ember.colors.coral, CircleShape) else Modifier.background(Brand.Gradient, CircleShape),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(VaultIcons.Lock, contentDescription = null, tint = if (ember) Ember.colors.onCoral else Brand.OnEmber, modifier = Modifier.size(36.dp))
            }
        }
        Spacer(Modifier.height(28.dp))
        // The pages are still held while the PDF is made.
        Title(sealingTitle(model.session.pages.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Body(sealingText(model.format))
    }
}

@Composable
private fun SavedStep(model: ScanModel, onOpen: (ItemV2) -> Unit, onDone: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val saved = model.saved ?: return
    StepColumn(centerVertically = true) {
        // P27.4 (S14): the one success tile (the Ember tick on its tint, as the other done pages), at its size and arrival.
        val (tileColor, tickColor) = toneTile(Tone.INFO)
        Box(
            Modifier.arriveZoom().size(96.dp).background(tileColor, MaterialTheme.shapes.extraLarge),
            contentAlignment = Alignment.Center,
        ) {
            // The tick still draws itself in as the tile arrives (P22 B10).
            DrawnTick(true, Color.Unspecified, Color.Unspecified, tickColor, Modifier, size = 48.dp, bare = true, drawIn = true)
        }
        Spacer(Modifier.height(28.dp))
        Title("Saved", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Body(if (model.locked) LOCKED_SAVED_PLACE else savedPlace(model.forNote, saved.folderName, saved.photos))
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(scheme.surfaceContainer)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconTile(if (saved.photos) VaultIcons.PhotoLibrary else VaultIcons.PictureAsPdf, Tone.INFO, size = 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val title = if (saved.photos) photosLabel(saved.pages) else displayName(saved.name)
                Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                Text(
                    if (saved.photos) fileSize(saved.bytes) else savedMeta(saved.pages, saved.bytes),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        if (model.locked) {
            // P23.3: nothing to open while locked. Share sends the scan just made, from memory.
            if (model.canShare) {
                PrimaryAction(if (model.sharing) SHARING else SHARE, onClick = model::share, enabled = !model.sharing, icon = VaultIcons.Share)
                Spacer(Modifier.height(8.dp))
            }
            if (model.hasCamera) {
                TonalAction("Scan another", onClick = model::scanAnother, enabled = !model.sharing)
                Spacer(Modifier.height(4.dp))
            }
            QuietAction("Done", onClick = onDone)
        } else if (model.forNote) {
            PrimaryAction("Back to the note", onClick = onDone)
        } else if (saved.photos) {
            PrimaryAction("View in Photos", onClick = onDone)
            if (model.hasCamera) {
                Spacer(Modifier.height(8.dp))
                TonalAction("Scan another", onClick = model::scanAnother)
            }
        } else {
            PrimaryAction("Open", onClick = { saved.item?.let(onOpen) })
            if (model.hasCamera) {
                Spacer(Modifier.height(8.dp))
                TonalAction("Scan another", onClick = model::scanAnother)
            }
            Spacer(Modifier.height(4.dp))
            QuietAction("Back to Files", onClick = onDone)
        }
    }
}

/* ---- In the camera ---------------------------------------------------------------- */

/** How long "Page 2 added" stays on the viewfinder. */
internal const val ADDED_MS = 1_500L

/** The ID card's shape, as the guide box draws it (spec S1): 85.6 by 54 mm. */
internal const val CARD_RATIO = 85.6f / 54f

/**
 * P34.6: a point [p] of the camera's frame (0..1 of the whole preview) on the viewfinder's box, which is [width] by
 * [height] and starts [above] pixels below the preview's top and ends [below] pixels above its bottom (the parts under
 * the top bar and the zoom row). Mapped onto the box alone, the outline's lower corners fell short of the page.
 */
internal fun framePoint(p: ScanPoint, width: Float, height: Float, above: Float, below: Float): Offset =
    Offset(p.x * width, p.y * (height + above + below) - above)

/** P34.6: the ID card box's top: the middle of [room], but not above [under] (the pill's end), and never off the bottom. */
internal fun cardGuideTop(room: Float, box: Float, under: Float): Float =
    maxOf((room - box) / 2f, under).coerceAtMost(maxOf(0f, room - box))

/** The camera's Doc scan toast (spec S1): said by the top bar's buttons and the viewfinder, drawn once, over the picture. */
internal class ScanCue {
    var toast by mutableStateOf<String?>(null)
}

/**
 * The words on a flash button in Doc scan (spec S1), for a screen reader, and the toast that follows a tap. The torch
 * is the flash set to Off with the light on, so [torch] decides first.
 */
internal fun scanFlashWords(flash: com.cairnlabs.core.camera.FlashMode, torch: Boolean): String = when {
    torch -> "Torch on"
    flash == com.cairnlabs.core.camera.FlashMode.AUTO -> "Flash auto"
    flash == com.cairnlabs.core.camera.FlashMode.ON -> "Flash on"
    else -> "Flash off"
}

internal fun scanFlashToast(flash: com.cairnlabs.core.camera.FlashMode, torch: Boolean): String = when {
    torch -> TORCH_TOAST
    flash == com.cairnlabs.core.camera.FlashMode.AUTO -> FLASH_AUTO_TOAST
    flash == com.cairnlabs.core.camera.FlashMode.ON -> FLASH_ON_TOAST
    else -> FLASH_OFF_TOAST
}

/** The ID card button's words (spec S1). */
internal fun cardWords(card: CardStep?): String = when (card) {
    null -> "ID card, off"
    CardStep.FRONT -> "ID card, the front"
    CardStep.BACK -> "ID card, the back"
}

/**
 * Over the viewfinder in Doc scan (spec S1): the page the camera sees, outlined live (a 2 dp Ember line, a 6 dp dot on
 * each corner, the outside dimmed); with none seen, four corner marks, or an ID card's guide box while the card is on;
 * and a pill that says what is happening, then the toast. The outline follows the page frame by frame and is only
 * drawn here, over the preview, never kept.
 *
 * P34.6: this box is only the part of the preview free of the top bar and the zoom row ([cover] says how much of the
 * preview lies above and below it), while the outline is in the whole frame's shares: it is placed with [framePoint].
 */
@Composable
internal fun BoxScope.ScanViewfinder(scan: ScanModel, camera: com.cairnlabs.core.camera.CameraModel, cue: ScanCue, cover: PreviewCover) {
    val accent = scanAccent()
    val pages = scan.session.pages
    val newest = pages.maxOfOrNull { it.id } ?: 0
    var seen by remember(scan.session) { mutableStateOf(newest) }
    var added by remember(scan.session) { mutableStateOf<Int?>(null) }
    LaunchedEffect(scan.session, newest) {
        added = null
        if (newest <= seen) return@LaunchedEffect
        seen = newest
        added = scan.session.pages.indexOfFirst { it.id == newest } + 1
        delay(ADDED_MS)
        added = null
    }
    // The card's back became a page of the sheet: said once it is done, from the joining that began at the back's shot.
    var lastCard by remember(scan.session) { mutableStateOf(scan.card) }
    var joining by remember(scan.session) { mutableStateOf(false) }
    var failedThen by remember(scan.session) { mutableIntStateOf(scan.failed) }
    LaunchedEffect(scan.card, scan.arriving) {
        if (lastCard == CardStep.BACK && scan.card == null && scan.arriving) {
            joining = true
            failedThen = scan.failed
        } else if (joining && !scan.arriving) {
            joining = false
            cue.toast = if (scan.failed > failedThen) CARD_FAILED_TOAST else CARD_JOINED_TOAST
        }
        lastCard = scan.card
    }
    var shotsFailed by remember(camera) { mutableIntStateOf(camera.shotsFailed) }
    LaunchedEffect(camera.shotsFailed) {
        if (camera.shotsFailed > shotsFailed) cue.toast = SHOT_FAILED_TOAST
        shotsFailed = camera.shotsFailed
    }

    val track = scan.track
    val outline = track?.quad
    val card = scan.card
    // P34.6: where the pill ends, so the card's guide box starts under it when large text wraps it to two lines.
    var pillBottom by remember { mutableIntStateOf(0) }
    Canvas(Modifier.fillMaxSize()) {
        if (outline != null) {
            val above = cover.top.toFloat()
            val below = cover.bottom.toFloat()
            fun at(p: ScanPoint) = framePoint(p, size.width, size.height, above, below)
            val a = at(outline.topLeft)
            val b = at(outline.topRight)
            val c = at(outline.bottomRight)
            val d = at(outline.bottomLeft)
            val page = Path().apply {
                moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
            }
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                addPath(page)
            }
            // The dim stays on this box as before; the line and dots go on to the page's corners under the zoom row.
            clipRect { drawPath(outside, OutsideDim) }
            drawPath(page, accent, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
            for (p in listOf(a, b, c, d)) drawCircle(accent, radius = 3.dp.toPx(), center = p)
        } else if (card != null) {
            // Spec S1: a card-shaped guide in the middle, instead of the corner marks.
            val width = size.width * 0.84f
            val height = width / CARD_RATIO
            drawRoundRect(
                Color.White.copy(alpha = 0.85f),
                topLeft = Offset((size.width - width) / 2f, cardGuideTop(size.height, height, pillBottom + 8.dp.toPx())),
                size = Size(width, height),
                cornerRadius = CornerRadius(12.dp.toPx()),
                style = Stroke(3.dp.toPx()),
            )
        } else {
            val inset = Offset(12.dp.toPx(), 8.dp.toPx())
            val arm = 34.dp.toPx()
            val round = 12.dp.toPx()
            val line = Stroke(4.dp.toPx(), cap = StrokeCap.Round)
            val ink = Color.White.copy(alpha = 0.85f)
            // One corner, drawn at the top left, then mirrored into the other three.
            val corner = Path().apply {
                moveTo(0f, arm)
                lineTo(0f, round)
                quadraticTo(0f, 0f, round, 0f)
                lineTo(arm, 0f)
            }
            for ((sx, sy) in listOf(1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f)) {
                drawContext.canvas.save()
                drawContext.canvas.translate(if (sx > 0) inset.x else size.width - inset.x, if (sy > 0) inset.y else size.height - inset.y)
                drawContext.canvas.scale(sx, sy)
                drawPath(corner, ink, style = line)
                drawContext.canvas.restore()
            }
        }
    }
    val words = captureHint(
        added = added,
        joining = joining,
        adding = scan.arriving,
        shooting = camera.taking,
        retaking = scan.retakingNumber,
        card = card,
        starting = camera.status != com.cairnlabs.core.camera.CameraStatus.PREVIEWING,
        seen = outline != null,
        auto = scan.autoCapture,
        steady = track?.steady == true,
    )
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .onSizeChanged { pillBottom = it.height }
            .padding(top = 22.dp, start = 16.dp, end = 16.dp)
            .background(if (emberUi()) EmberCameraGlass else Color(0xB814100E), RoundedCornerShape(20.dp))
            .heightIn(min = 36.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).background(if (added != null || outline != null) accent else Brand.Muted, CircleShape))
        // It wraps to two lines at most, with large text too (spec S1, 360 x 640).
        Text(
            words,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
    Toast(cue.toast, onGone = { cue.toast = null }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
}

/** How far a new page drops onto the stack, and how big the count is as it ticks. */
internal const val STACK_DROP_DP = 28
internal const val COUNT_TICK_FROM = 1.25f
internal const val HANDLE_HELD = 1.25f

/** The pages taken, as a small stack with their count; it opens the Pages page. Dashed and empty before the first. */
@Composable
internal fun ScanStack(scan: ScanModel, modifier: Modifier = Modifier) {
    val pages = scan.session.pages
    val count = scan.pageCount
    // A page just taken drops onto the stack and the count ticks up (P22 B10); both read in the layer. Only a count that
    // grows moves: coming back to the camera, or a page taken away, shows the stack as it is.
    // P34.6: the count ticks when the photo has arrived; the page drops once it is in the scan, so it is the new page
    // that drops (Sealed Scan's order: nothing moves while the camera is still taking the photo).
    val drop = remember { Animatable(1f) }
    val tick = remember { Animatable(1f) }
    var before by remember { mutableIntStateOf(count) }
    var pagesBefore by remember { mutableIntStateOf(pages.size) }
    val dropSpec = VaultMotion.snappy<Float>().orAtOnce()
    LaunchedEffect(count) {
        val grew = count > before
        before = count
        if (!grew) return@LaunchedEffect
        tick.snapTo(0f)
        tick.animateTo(1f, dropSpec)
    }
    LaunchedEffect(pages.size) {
        val grew = pages.size > pagesBefore
        pagesBefore = pages.size
        if (!grew) return@LaunchedEffect
        drop.snapTo(0f)
        drop.animateTo(1f, dropSpec)
    }
    // P32.3: before the first page the empty tile is "+", photos from the gallery; after, a small "+" on its corner.
    val canPick = scan.canPickPhotos
    val emptyPick = pages.isEmpty() && canPick
    Box(
        modifier
            .size(width = 56.dp, height = 68.dp)
            .pressScale(pages.isNotEmpty() || emptyPick)
            .clickable(enabled = pages.isNotEmpty() || emptyPick, role = Role.Button, onClick = if (pages.isEmpty()) scan::pickPhotos else scan::review)
            .semantics {
                contentDescription = when {
                    pages.isNotEmpty() -> "Review ${pagesLabel(count)}"
                    emptyPick -> ADD_FROM_GALLERY
                    else -> "No pages yet"
                }
            },
    ) {
        if (pages.isEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(
                    Color.White.copy(alpha = if (emptyPick) 0.6f else 0.3f),
                    cornerRadius = CornerRadius(8.dp.toPx()),
                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            }
            if (emptyPick && count == 0) {
                Icon(VaultIcons.Add, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(28.dp))
            }
        } else {
            val top = pages.takeLast(3)
            top.forEachIndexed { i, page ->
                // How far under the newest page: 0 for it, leaning left and right below.
                val under = top.size - 1 - i
                PagePicture(
                    page.small(),
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = when (under) {
                                0 -> 0f
                                1 -> 6f
                                else -> -8f
                            }
                            translationX = when (under) {
                                0 -> 0f
                                1 -> 3.dp.toPx()
                                else -> -4.dp.toPx()
                            }
                            if (under == 0) {
                                val d = drop.value
                                translationY = -(1f - d) * STACK_DROP_DP.dp.toPx()
                                alpha = d.coerceIn(0f, 1f)
                            }
                        }
                        .alpha(if (under == 0) 1f else if (under == 1) 0.85f else 0.75f),
                    shade = true,
                )
            }
        }
        if (count > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 10.dp, y = (-10).dp)
                    .graphicsLayer {
                        val t = COUNT_TICK_FROM + (1f - COUNT_TICK_FROM) * tick.value
                        scaleX = t
                        scaleY = t
                    }
                    .heightIn(min = 26.dp)
                    .widthIn(min = 26.dp)
                    .border(3.dp, Color.Black, CircleShape)
                    .padding(2.dp)
                    .then(if (emberUi()) Modifier.background(Ember.colors.coral, CircleShape) else Modifier.background(Brand.Gradient, CircleShape))
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("$count", style = MaterialTheme.typography.labelMedium.tabular(), color = if (emberUi()) Ember.colors.onCoral else Brand.OnEmber)
            }
        }
        // P32.3: more photos from the gallery, on the corner facing the count; a 48 dp touch around a 28 dp disc.
        if (count > 0 && canPick) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = (-20).dp, y = (-20).dp)
                    .size(48.dp)
                    .clickable(role = Role.Button, onClick = scan::pickPhotos)
                    .semantics { contentDescription = ADD_FROM_GALLERY },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .border(3.dp, Color.Black, CircleShape)
                        .padding(2.dp)
                        .background(Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VaultIcons.Add, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

/** P32.3: what the scanner's "+" says to a screen reader. */
internal const val ADD_FROM_GALLERY = "Add photos from the gallery"

/** "Done ›": the Pages page. Without the [arrow] with large text, so it keeps clear of the shutter. */
@Composable
internal fun ScanDoneButton(pages: Int, enabled: Boolean, arrow: Boolean = true, onClick: () -> Unit) {
    VaultTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            // Ember (Android): the camera's one primary action, inverse of its black canvas (white with black words).
            containerColor = if (emberUi()) Ember.colors.inverse else Brand.Ember,
            contentColor = if (emberUi()) Ember.colors.onInverse else Brand.OnEmber,
            disabledContainerColor = Color.White.copy(alpha = 0.15f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (pages == 0) "Done" else "Done, ${pagesLabel(pages)}" },
    ) {
        Text("Done")
        if (arrow) {
            Spacer(Modifier.width(4.dp))
            Icon(VaultIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

/** The question before a scan with pages is left: they are held in memory only and would be lost. */
@Composable
fun DiscardScanSheet(pages: Int, onDiscard: () -> Unit, onKeep: () -> Unit) {
    DarkChrome {
        VaultSheet(onDismiss = onKeep, title = discardScanTitle(pages)) {
            Body(discardScanText(pages), align = TextAlign.Start)
            Spacer(Modifier.height(8.dp))
            PrimaryAction("Keep scanning", onClick = onKeep)
            Spacer(Modifier.height(8.dp))
            DangerAction("Discard", onClick = onDiscard)
        }
    }
}

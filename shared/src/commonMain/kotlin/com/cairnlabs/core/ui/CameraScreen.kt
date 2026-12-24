package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.BoxWithConstraints
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.MakerMode
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.largeText
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.emberGrowContent
import androidx.compose.runtime.withFrameNanos
import com.cairnlabs.core.ui.ember.LocalEmberOrigins
import com.cairnlabs.core.ui.ember.EmberPrimaryPill
import com.cairnlabs.core.ui.ember.EmberSecondaryPill
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberCalm
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.DarkChrome

/** White at a low alpha: the camera's control surfaces, over any preview. */
internal val Glass = Color.White.copy(alpha = 0.16f)

/** P21.6: the round buttons either side of the shutter (the Camera board's side buttons). */
internal val SideGlass = Color.White.copy(alpha = 0.12f)

/**
 * P21.6: the zoom pill and the lens switch beside it. A warm dark grey, so they read over a bright scene and still
 * show on the black under the preview (P22.9).
 */
internal val ZoomGlass = Color(0xFF3A332F).copy(alpha = 0.65f)

/** The message pill's dark, solid enough to read over a bright scene. */
private val MessageGlass = Color(0xCC0A0706)


/** The self illumination's light: a warm white, as GrapheneOS Camera's. */
private val SelfLight = Color(0xFFFFF4E0)

/** Where the grid's lines fall, as fractions of the preview, on both axes (P8.10). */
internal fun gridStops(kind: GridKind): List<Float> = when (kind) {
    GridKind.OFF -> emptyList()
    GridKind.THIRDS -> listOf(1f / 3, 2f / 3)
    GridKind.QUARTERS -> listOf(0.25f, 0.5f, 0.75f)
    // 1 : 0.618 : 1, the golden section either side.
    GridKind.GOLDEN -> listOf(0.382f, 0.618f)
}

internal fun timerLabel(timer: SelfTimer): String = if (timer == SelfTimer.OFF) "Timer off" else "Timer ${timer.seconds} s"

/**
 * The vault's own camera (P7.1, P7.2; redesigned P8.3, P22.9; controls P8.4): a
 * secure live preview ([preview]) with tap to focus, a long press to lock
 * focus, pinch and buttons to zoom, an exposure line beside the tap, an
 * optional grid; the shutter (or either volume key), the self-timer, flash
 * (the screen, on the front camera), the front/back switch, quick settings
 * (grid, timer, shape; or 60 fps, stabilisation, sound), pause and a photo
 * while recording, the last photo in the corner ([onOpenPhoto] shows it in
 * the viewer) and Close. Always dark, whatever the theme.
 */
@Composable
fun CameraScreen(
    model: CameraModel,
    /** The open vault's thumbnails, for the corner; null in the locked camera, which has no vault (P17.2). */
    gallery: GalleryModel<ImageBitmap>?,
    preview: @Composable (CameraModel, Modifier) -> Unit,
    onClose: () -> Unit,
    onOpenPhoto: (ItemV2) -> Unit,
    /** P8.17: one photo or one video, as the [CaptureMode] is, with the phone's own camera app. Null: not offered. */
    onPhoneCamera: ((CaptureMode) -> Unit)? = null,
    /**
     * P17.2: the locked camera's mode. The corner shows only this session's own captures, from [LockedPreviews],
     * never the vault; there is no phone-camera button; the line after each capture is E2's.
     */
    locked: LockedPreviews? = null,
    /** P18.6: the scan Scan mode adds pages to; its Done button opens the page editor. */
    scan: com.cairnlabs.core.scan.ScanModel? = null,
    /** What Back closes before it leaves the camera (P22.9). */
    panels: CameraPanels = remember { CameraPanels() },
    /** The photo or video the corner shows and opens (P22.12); the locked camera has its own. */
    corner: ItemV2? = model.lastSaved,
    /** The controls arrive when the screen opens (P22.11); the locked camera's window has an arrival of its own. */
    arrives: Boolean = false,
    /**
     * P24.5 (plan F3.7): the first capture after setup says once "Not in your gallery. Not in your cloud." and the
     * corner "Tap to open Photos"; [onFirstShotProofShown] as it shows. The vault's camera only.
     */
    firstShotProof: Boolean = false,
    onFirstShotProofShown: () -> Unit = {},
    /** P31.9: the first camera after setup, which says what to do. */
    firstCamera: Boolean = false,
    /** P36.12: false keeps the cat's ears away (the locked camera of a disguised app). */
    ears: Boolean = true,
) {
    // Ember (Android only): the camera is dark in both themes, so it always draws in Ember's dark tokens. In both themes the
    // same way (P36.14): when only the light theme had the wrapper, a change of theme made the preview again.
    val body: @Composable () -> Unit = {
        CameraBody(
            model, gallery, preview, onClose, onOpenPhoto, onPhoneCamera, locked, scan, panels, corner, arrives,
            firstShotProof, onFirstShotProofShown, firstCamera, ears,
        )
    }
    if (emberUi()) DarkChrome(body) else body()
}

@Composable
private fun CameraBody(
    model: CameraModel,
    gallery: GalleryModel<ImageBitmap>?,
    preview: @Composable (CameraModel, Modifier) -> Unit,
    onClose: () -> Unit,
    onOpenPhoto: (ItemV2) -> Unit,
    onPhoneCamera: ((CaptureMode) -> Unit)?,
    locked: LockedPreviews?,
    scan: com.cairnlabs.core.scan.ScanModel?,
    panels: CameraPanels,
    corner: ItemV2?,
    arrives: Boolean,
    firstShotProof: Boolean,
    onFirstShotProofShown: () -> Unit,
    firstCamera: Boolean,
    ears: Boolean,
) {
    val ember = emberUi()
    val reduced = emberReduced()
    // P36.16, the new look: where the page grows out of its button, the camera opens once it has, not while it does.
    val origins = LocalEmberOrigins.current
    val grows = remember(model) { ember && arrives && !reduced && origins?.rect(EmberKeys.CAMERA) != null }
    if (grows) remember(model) { model.holdStart() }
    LaunchedEffect(model) {
        if (grows) {
            withFrameNanos { }
            delay(EmberMotion.ContainerOpenMs.toLong())
        }
        // A tap on the shutter has opened it already: opening it again would lose that photo.
        if (!grows || model.held) model.start()
    }
    val haptic = LocalHapticFeedback.current
    var settingsOpen by remember { mutableStateOf(false) }

    // P17.2, plan E2: "Saved. Unlock to see it in the vault." for a few seconds after each locked capture.
    var savedLine by remember { mutableStateOf(false) }
    LaunchedEffect(model.savedToInbox) {
        if (locked != null && model.savedToInbox > 0) {
            savedLine = true
            delay(4000)
            savedLine = false
        }
    }

    // P24.5 (plan F3.7): once, on the first photo or video saved after setup; a capture made before this camera opened
    // is not it.
    var proofLine by remember { mutableStateOf(false) }
    val openedWith = remember(model) { model.lastSaved }
    LaunchedEffect(model.lastSaved) {
        val saved = model.lastSaved
        if (firstShotProof && locked == null && saved != null && saved !== openedWith) {
            proofLine = true
            onFirstShotProofShown()
            delay(FirstShotText.SHOWN_MS)
            proofLine = false
        }
    }

    // Either volume key is the shutter, or starts and stops a recording (P8.4).
    val keys = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { keys.requestFocus() } }
    // A held key repeats its "down"; only the first one is a press (P8.8).
    val held = remember { com.cairnlabs.core.camera.HeldKeys<Key>() }
    val keyClock = remember { kotlin.time.TimeSource.Monotonic.markNow() }

    var blink by remember { mutableStateOf(false) }
    LaunchedEffect(model.shots) {
        if (model.shots > 0) {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            blink = true
            // Ember: the shutter's flash lasts 80 ms (adapting.md "Camera").
            delay(if (ember) 80 else 120)
            blink = false
        }
    }

    // P34.6: in Doc scan the press is a light tap under the finger; the blink and the firm tap above come once the
    // photo has arrived (CameraModel.shots), as in Sealed Scan.
    LaunchedEffect(model.taking) {
        if (model.taking && model.scanning) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val previewing = model.status == CameraStatus.PREVIEWING
    // P22.9: the quick settings close on a new mode, when a recording starts and when the preview goes.
    LaunchedEffect(model.mode, model.makerMode, model.scanning, model.recording, previewing) { panels.quickOpen = false }

    val covered = remember { PreviewCover() }
    // P36.16: what differs between Photo, Video and Doc scan comes in with a short fade. The preview never does.
    val faded = if (emberUi()) shortFade(Triple(model.scanning, model.mode, scan?.reviewing)) else Modifier
    // P34.5: what Doc scan's buttons and viewfinder say, in one toast.
    val cue = remember { ScanCue() }

    // P22.11: only what lies beside and over the preview arrives; the preview is a surface of its own and stays put.
    // Ember (Android): the controls grow out of the camera button; the preview still stays put.
    val arriving = if (emberUi()) {
        if (arrives) Modifier.emberGrowContent(EmberKeys.CAMERA) else Modifier
    } else if (arrives) Modifier.arriveZoom() else Modifier

    // The preview's shape, kept while a new lens opens, so the preview changes place in one step (P22.9).
    val shape = remember { floatArrayOf(3f / 4f) }
    if (model.previewWidth > 0 && model.previewHeight > 0) shape[0] = model.previewWidth.toFloat() / model.previewHeight

    // The self illumination (P8.10): warm white around the front preview, lighting the face.
    val surround = if (model.selfLighting) SelfLight else Color.Black
    Box(
        Modifier
            .fillMaxSize()
            .background(surround)
            // Takes every touch, so none reaches the grid underneath.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .focusRequester(keys)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.key != Key.VolumeUp && event.key != Key.VolumeDown) return@onPreviewKeyEvent false
                // P18.6: under the page editor the volume keys are not a shutter.
                if (scan?.reviewing == true) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyUp) held.up(event.key)
                val pressed = event.type == KeyEventType.KeyDown && held.down(event.key, keyClock.elapsedNow().inWholeMilliseconds)
                if (pressed && (model.status == CameraStatus.PREVIEWING || model.takesEarlyTap)) {
                    if (model.mode == CaptureMode.VIDEO) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        model.record()
                    } else {
                        model.shutter()
                    }
                }
                // Both key down and up are kept from the volume control while the camera is open.
                true
            },
    ) {
        CameraFrame(
            ratio = shape[0],
            surround = surround,
            // On the self light's white the controls need their shade even beside the preview.
            scrimsAlways = model.selfLighting,
            covered = covered,
            preview = {
                if (model.engine != null) {
                    PreviewArea(
                        model, preview, blink, covered,
                        onSwipe = { step -> if (!model.recording && model.countdown == null) stepMode(model, step) },
                    )
                }
            },
            onPicture = {
                Box(arriving.fillMaxSize()) {
                    // P21.34: in Scan mode, the frame and the pill that say what to do, above the zoom.
                    if (model.scanning && scan != null && previewing) {
                        Box(Modifier.fillMaxSize().then(faded)) { ScanViewfinder(scan, model, cue, covered) }
                        if (ember) ZoomNumber(model.zoom, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
                    }
                    message(model, locked != null)?.let { (text, actions) ->
                        CameraNotice(model, text, actions, locked != null, Modifier.align(Alignment.Center))
                    }
                    // P22.9: what the camera has to say lies over the picture, under the scan's own pill, and moves nothing.
                    Column(
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(start = 16.dp, end = 16.dp, top = if (model.scanning) 84.dp else 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (firstCamera && previewing && !model.scanning && !model.recording) FirstCameraLabel()
                        if (model.focusLocked) FocusLockedPill()
                        MessagePill(cameraStatus(model, justSaved = savedLine && locked != null, scanFull = scan?.isFull == true, proof = proofLine, scanNote = scan?.pickNote), model.videoSaving != null)
                    }
                    // P36.9: the one-window editor's last page was deleted: it can still be put back from here.
                    if (model.scanning && scan != null) ScanUndoBar(scan, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
                }
            },
            zoom = {
                // P8.17: the lens switch sits at the end of the zoom row; its old place is the phone camera's.
                // P36.16: Doc scan has neither: it reads with the back lens at 1× (pinch still zooms).
                val plain = !(ember && model.scanning)
                val showZoom = plain && previewing && model.zoomPresets.size > 1
                val showFlip = plain && !model.recording && model.canSwitch && (previewing || model.status == CameraStatus.OPENING)
                if (showZoom || showFlip) {
                    BoxWithConstraints(
                        arriving.fillMaxWidth().then(faded).padding(start = if (ember) 0.dp else 16.dp, end = if (ember) 0.dp else 15.dp).heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        // P36.16: the lens switch is centred over the last shot where the zoom row leaves the room,
                        // else it keeps the top bar's edge.
                        val zooms = if (showZoom) 48.dp * model.zoomPresets.size + 8.dp else 0.dp
                        val flipEnd = when {
                            !ember -> 0.dp
                            (maxWidth - zooms) / 2 >= SideCentre + 24.dp -> SideCentre - 24.dp
                            else -> TopBarEdge
                        }
                        if (showZoom) ZoomRow(model)
                        if (showFlip) {
                            Box(Modifier.align(Alignment.CenterEnd).padding(end = flipEnd)) { LensSwitch(model, enabled = previewing && !model.taking) }
                        }
                    }
                }
            },
            topBar = { Box(arriving, propagateMinConstraints = true) { CameraTopBar(model, scan, locked != null, panels, onClose, cue, onSkip = onClose.takeIf { firstCamera }) } },
            controls = {
                Column(arriving.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    // The strip's place is kept while it is away, so the preview does not move.
                    var stripHeight by remember { mutableIntStateOf(0) }
                    val kept = with(LocalDensity.current) { stripHeight.toDp() }
                    Box(Modifier.fillMaxWidth().heightIn(min = maxOf(48.dp, kept)), contentAlignment = Alignment.Center) {
                        val strip = VaultMotion.fade()
                        androidx.compose.animation.AnimatedVisibility(
                            !model.recording && previewing,
                            enter = if (ember) EmberMotion.appear(reduced) else strip.enter,
                            exit = if (ember) EmberMotion.vanish() else strip.exit,
                        ) {
                            Box(Modifier.onSizeChanged { stripHeight = it.height }) { ModeTabs(model) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    ShutterRow(
                        model, scan, locked, gallery, corner, onOpenPhoto, onPhoneCamera,
                        cornerHint = FirstShotText.OPEN.takeIf { proofLine },
                        ears = ember && earsShown(ears, emberCalm()),
                        onShutter = {
                            if (model.mode == CaptureMode.VIDEO) {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                model.record()
                            } else {
                                model.shutter()
                            }
                        },
                    )
                    if (model.scanning && scan != null) {
                        Text(
                            // Spec S1: the "+" line only where "+" is (not in a retake, nor with 30 pages).
                            if (scan.hasGallery && scan.retakingId == null && !scan.isFull) CAPTURE_NOTE_GALLERY else CAPTURE_NOTE,
                            color = Color.White.copy(alpha = 0.6f),
                            style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = faded.padding(start = 20.dp, end = 20.dp, top = 10.dp),
                        )
                    }
                    // P21.6: the locked camera says, the whole time, that it is locked and where its captures go.
                    if (locked != null) {
                        // Hidden while recording, its place kept.
                        val shown = !model.recording
                        Row(
                            Modifier
                                .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                                .graphicsLayer { alpha = if (shown) 1f else 0f }
                                .then(if (shown) Modifier else Modifier.clearAndSetSemantics { }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(VaultIcons.Lock, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(LockedCameraText.BADGE, color = Color.White.copy(alpha = 0.6f), style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
        )

        // The quick settings (P8.15), dropping from the top bar's pill. A tap outside closes them and does nothing else.
        val panelShown = panels.quickOpen && previewing && !model.recording && !model.scanning
        if (panelShown) {
            Box(Modifier.fillMaxSize().pointerInput(panels) { detectTapGestures { panels.quickOpen = false } })
        }
        val drop = if (ember) emberDrop(reduced) else VaultMotion.pop(origin = TransformOrigin(0.5f, 0f))
        AnimatedVisibility(
            panelShown,
            enter = drop.enter,
            exit = drop.exit,
            modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(start = 12.dp, end = 12.dp, top = CameraTopBarHeight, bottom = 12.dp),
        ) {
            QuickPanel(model, onMore = {
                panels.quickOpen = false
                settingsOpen = true
            })
        }

        // The settings sheet (P8.10), over everything but the screen flash.
        AnimatedVisibility(
            settingsOpen && !model.recording,
            enter = if (ember) EmberMotion.appear(reduced) else VaultMotion.fade().enter,
            exit = if (ember) EmberMotion.vanish() else VaultMotion.fade().exit,
            modifier = Modifier.fillMaxSize(),
        ) { CameraSettingsSheet(model, onClose = { settingsOpen = false }) }

        // The front camera's flash: the whole screen white while the photo is taken (P8.4).
        if (model.screenFlash) Box(Modifier.fillMaxSize().background(Color.White))
    }
}

/** Why there is no picture, and what can be done about it. */
@Composable
private fun CameraNotice(model: CameraModel, text: String, actions: Boolean, locked: Boolean, modifier: Modifier) {
    if (emberUi()) {
        EmberCameraNotice(model, text, actions, locked, modifier)
        return
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp).background(Brand.Surface2, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Icon(VaultIcons.PhotoCamera, contentDescription = null, tint = Brand.Ember, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(text, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        if (actions) {
            Spacer(Modifier.height(20.dp))
            // One under the other when they do not fit side by side.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                VaultTonalButton(
                    onClick = model::retry,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Glass, contentColor = Color.White),
                ) { Text("Try again") }
                if (model.status == CameraStatus.DENIED) {
                    VaultTonalButton(
                        onClick = model::openSettings,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Brand.Ember, contentColor = Brand.OnEmber),
                    ) { Text("Open settings") }
                }
            }
            // The locked camera has no vault open to lock.
            if (model.status == CameraStatus.DENIED && !locked) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "Opening settings leaves the app, which locks the vault.",
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** One mode tab: its label, whether it is the mode in use, and how to choose it (P8.15). */
internal class ModeTab(val label: String, val selected: Boolean, val choose: () -> Unit)

/**
 * The modes in strip order (P26.5, audit H6): the phone's own maker modes the lens offers on the left, then Video,
 * Photo and Doc scan. Photo, the usual one, is in the middle with Video on one side and Doc scan on the other, so
 * Doc scan is on screen while Photo is chosen and the maker modes are the ones that scroll away (P8.11, P8.15).
 */
internal fun modeTabs(model: CameraModel): List<ModeTab> = buildList {
    MakerMode.entries.filter { it in model.makerModes }.forEach { m ->
        add(ModeTab(m.label, model.makerMode == m) { model.selectMakerMode(m) })
    }
    add(ModeTab("Video", model.mode == CaptureMode.VIDEO) { model.selectMode(CaptureMode.VIDEO) })
    add(ModeTab("Photo", model.mode == CaptureMode.PHOTO && model.makerMode == null && !model.scanning) { model.selectMode(CaptureMode.PHOTO) })
    // P18.6: only where the camera has a scan to add to.
    if (model.scanOffered) add(ModeTab("Doc scan", model.scanning) { model.selectScan() })
}

/**
 * The mode a drag of the track let go at [at] chooses: the nearest one. None while a shot is being taken ([taking]),
 * and none if it is the mode already in use.
 */
internal fun releasedMode(tabs: List<ModeTab>, at: Float, taking: Boolean): ModeTab? =
    if (taking) null else tabs.getOrNull(nearestMode(at, tabs.size))?.takeIf { !it.selected }

/** The modes a screen reader is offered besides the one in use; none while the modes cannot be changed. */
internal fun otherModes(tabs: List<ModeTab>, enabled: Boolean): List<ModeTab> = if (enabled) tabs.filter { !it.selected } else emptyList()

/** A swipe across the preview (P8.15): the next mode to the right for +1, to the left for -1; nothing past the ends. */
internal fun stepMode(model: CameraModel, step: Int) {
    if (model.taking) return
    val tabs = modeTabs(model)
    val at = tabs.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: return
    tabs.getOrNull(at + step)?.choose?.invoke()
}

/** Where the mode labels' middles are along the track, as it was last laid out. */
private class TrackPlaces {
    var centres: List<Float> = emptyList()
}

/** How far the track's ends fade, so a name cut there reads as "more". */
private val TrackFade = 24.dp

/** The chosen mode and the others, as the board's. */
private val ModeOn = Color(0xFFFFB067)
private val ModeOff = Color.White.copy(alpha = 0.65f)

/**
 * The mode track (P7.3; maker modes P8.11; GrapheneOS Camera's text tabs, P8.15; a track since P22.9): NIGHT · PORTRAIT
 * · RETOUCH · PHOTO · VIDEO, the chosen one over the shutter, in light orange with a dot under it. Dragging the track
 * moves it with a tick at each mode, and the mode changes only on the release, so the lens is not opened again on the
 * way; a tap on a name and a swipe across the preview choose too. Hidden while recording.
 */
@Composable
private fun ModeTabs(model: CameraModel) {
    val tabs = modeTabs(model)
    val labels = tabs.map { it.label }
    val chosen = tabs.indexOfFirst { it.selected }.coerceAtLeast(0)
    // P21 phone check F6: the strip is hidden while recording and came back with the chosen mode (Video, last) off
    // screen. The track starts at the chosen mode, so it is right at once whenever it appears or its modes change,
    // and moves gently after a new choice (at once with "Remove animations" on).
    val shown = remember(labels) { Animatable(chosen.toFloat()) }
    var dragged by remember(labels) { mutableStateOf<Float?>(null) }
    val places = remember { TrackPlaces() }
    val gentle = animationsOn()
    // Ember (Android only): the track slides on the indicator spring, a barely seen overshoot (motion.md 2).
    val move: androidx.compose.animation.core.FiniteAnimationSpec<Float> = if (emberUi()) EmberMotion.springIndicator() else VaultMotion.move()
    LaunchedEffect(shown, chosen) { if (gentle) shown.animateTo(chosen.toFloat(), move) else shown.snapTo(chosen.toFloat()) }
    val haptic = LocalHapticFeedback.current
    val drag = rememberDraggableState { delta ->
        val from = dragged ?: shown.value
        val next = trackIndex(places.centres, trackCentre(places.centres, from) - delta)
        if (nearestMode(next, labels.size) != nearestMode(from, labels.size)) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        dragged = next
    }
    Layout(
        content = { tabs.forEach { ModeLabel(it, enabled = !model.taking, others = otherModes(tabs, !model.taking)) } },
        modifier = Modifier
            .fillMaxWidth()
            .draggable(
                drag,
                Orientation.Horizontal,
                enabled = !model.taking,
                onDragStarted = { shown.stop() },
                onDragStopped = {
                    val at = dragged ?: return@draggable
                    shown.snapTo(at)
                    dragged = null
                    // A drag cut off because a shot began (a volume key) also ends here, and chooses nothing.
                    releasedMode(modeTabs(model), at, model.taking)?.choose?.invoke()
                    // Back to the chosen one, also when the release chose nothing new.
                    val now = modeTabs(model).indexOfFirst { it.selected }.coerceAtLeast(0).toFloat()
                    if (gentle) shown.animateTo(now, move) else shown.snapTo(now)
                },
            )
            .fadedEnds(TrackFade),
    ) { measurables, constraints ->
        val names = measurables.map { it.measure(Constraints(maxHeight = constraints.maxHeight)) }
        val gap = 4.dp.roundToPx()
        var x = 0
        places.centres = names.map { name ->
            val centre = x + name.width / 2f
            x += name.width + gap
            centre
        }
        val height = names.maxOfOrNull { it.height } ?: 0
        val width = constraints.maxWidth
        layout(width, height) {
            // Read while placing, so a drag moves the names and recomposes nothing.
            val middle = trackCentre(places.centres, dragged ?: shown.value)
            names.forEachIndexed { index, name ->
                name.place((width / 2f - middle + places.centres[index] - name.width / 2f).roundToInt(), (height - name.height) / 2)
            }
        }
    }
}

/** Clips to the track's width and lets its [width] at each end fade out. */
private fun Modifier.fadedEnds(width: Dp): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
    clip = true
}.drawWithContent {
    drawContent()
    val fade = (width.toPx() / size.width).coerceIn(0f, 0.5f)
    drawRect(
        Brush.horizontalGradient(0f to Color.Transparent, fade to Color.Black, 1f - fade to Color.Black, 1f to Color.Transparent),
        blendMode = BlendMode.DstIn,
    )
}

@Composable
private fun ModeLabel(tab: ModeTab, enabled: Boolean, others: List<ModeTab>) {
    if (emberUi()) {
        EmberModeLabel(tab, enabled, others)
        return
    }
    Column(
        Modifier
            .pressScale(enabled)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Tab, onClick = tab.choose)
            .semantics {
                selected = tab.selected
                // Names off the screen cannot be reached on the track, so every name offers the other modes.
                customActions = others.map { other ->
                    CustomAccessibilityAction(other.label) {
                        other.choose()
                        true
                    }
                }
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            tab.label.uppercase(),
            color = if (tab.selected) ModeOn else ModeOff,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (tab.selected) ModeOn else Color.Transparent))
    }
}

/** What the camera has to say, over the picture; a screen reader announces it. */
@Composable
private fun MessagePill(status: String?, savingVideo: Boolean) {
    val ember = emberUi()
    val swap = if (ember) VaultTransition(EmberMotion.popIn(emberReduced()), EmberMotion.vanish()) else VaultMotion.swap()
    AnimatedContent(
        status,
        transitionSpec = { (swap.enter togetherWith swap.exit).using(null) },
        contentAlignment = Alignment.TopCenter,
        // A new figure in the same line is not a new message.
        contentKey = { if (savingVideo && it != null) "saving" else it },
        label = "message",
    ) { text ->
        if (text != null) {
            Text(
                text,
                color = Color.White,
                style = if (ember) Ember.type.meta else MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .then(if (ember) Modifier.emberCameraPill() else Modifier.background(MessageGlass, RoundedCornerShape(18.dp)))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        // Said once, not at every percent.
                        if (savingVideo) contentDescription = "Saving video"
                    },
            )
        }
    }
}

/** P31.9: over the picture of the first camera after setup; read out as one. */
@Composable
private fun FirstCameraLabel() {
    val ember = emberUi()
    Column(
        Modifier
            .then(if (ember) Modifier.emberCameraPill(RoundedCornerShape(24.dp)) else Modifier.background(MessageGlass, RoundedCornerShape(18.dp)))
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(FIRST_CAMERA_TITLE, color = Color.White, style = if (ember) Ember.type.label else MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        Text(FIRST_CAMERA_LINE, color = Color.White.copy(alpha = 0.75f), style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}

internal const val FIRST_CAMERA_TITLE = "Vault ready. Take your first private photo."
internal const val FIRST_CAMERA_LINE = "Doc scan is here too, right next to Photo."

/** What stands left of the shutter. */
private enum class LeftSide { PAUSE, SCAN_PAGES, PHONE_CAMERA, NOTHING }

/** What stands right of the shutter. */
private enum class RightSide { SNAPSHOT, SCAN_DONE, LAST_SHOT, NOTHING }

/** The row's height without the words under the phone camera button. */
private val ShutterRowHeight = 88.dp

/** The column each side button sits in: its words stay inside it, wrapping at large text. */
private val SideColumn = 88.dp

/** From the row's edge to a side column, so the buttons themselves are 32 dp in. */
private val RowEdge = 32.dp - (SideColumn - SideSize) / 2

/**
 * The shutter row (P22.9): the phone camera on the left and the last shot on the right (P8.15, P8.17); while recording,
 * pause and a photo take their places.
 */
@Composable
private fun ShutterRow(
    model: CameraModel,
    scan: com.cairnlabs.core.scan.ScanModel?,
    locked: LockedPreviews?,
    gallery: GalleryModel<ImageBitmap>?,
    corner: ItemV2?,
    onOpenPhoto: (ItemV2) -> Unit,
    onPhoneCamera: ((CaptureMode) -> Unit)?,
    /** P24.5: a short line over the corner (the first shot's "Tap to open Photos"). */
    cornerHint: String? = null,
    ears: Boolean = false,
    onShutter: () -> Unit,
) {
    val swap = if (emberUi()) VaultTransition(EmberMotion.popIn(emberReduced()), EmberMotion.vanish()) else VaultMotion.swap()
    // Room for the words is kept while the button is away, so the row's height, and the preview, stay put.
    val phoneWords = locked == null && onPhoneCamera != null
    Row(Modifier.fillMaxWidth().padding(horizontal = RowEdge), verticalAlignment = Alignment.Top) {
        // P8.15: the last shot on the right. P8.17: the phone camera on the left, where the flip was.
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val side = when {
                model.recording -> LeftSide.PAUSE
                model.scanning && scan != null -> LeftSide.SCAN_PAGES
                // Also with scan pages held: leaving for the phone's camera asks about them first.
                phoneWords && phoneCameraOffered(model.status, model.recording, model.videoSaving) -> LeftSide.PHONE_CAMERA
                else -> LeftSide.NOTHING
            }
            AnimatedContent(
                side,
                transitionSpec = { (swap.enter togetherWith swap.exit).using(null) },
                contentAlignment = Alignment.TopStart,
                label = "left of the shutter",
            ) { shown ->
                when {
                    // P21.34: the pages so far, stacked; a tap opens them.
                    // P36.16: centred in the same column as the side buttons.
                    shown == LeftSide.SCAN_PAGES && scan != null ->
                        ScanStack(scan, Modifier.padding(start = if (emberUi()) (SideColumn - 56.dp) / 2 else 32.dp - RowEdge, top = 10.dp))
                    shown == LeftSide.PHONE_CAMERA && onPhoneCamera != null -> PhoneCameraButton(model.mode) { onPhoneCamera(model.mode) }
                    else -> Column(
                        Modifier.width(SideColumn).padding(top = (ShutterRowHeight - SideSize) / 2),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (shown == LeftSide.PAUSE) {
                            RoundControl(
                                if (model.paused) VaultIcons.PlayArrow else VaultIcons.Pause,
                                if (model.paused) "Resume recording" else "Pause recording",
                                enabled = true,
                                onClick = model::pauseOrResume,
                            )
                        } else {
                            Spacer(Modifier.size(SideSize))
                        }
                        if (phoneWords) PhoneCameraWords(shown = false)
                    }
                }
            }
        }
        val video = model.mode == CaptureMode.VIDEO
        Box(Modifier.height(ShutterRowHeight), contentAlignment = Alignment.Center) {
            // Before the shutter, so they are behind it.
            if (ears) CameraEars(model.shots, Modifier.matchParentSize())
            Shutter(
                shutterLook(model.mode, counting = model.countdown != null, recording = model.recording),
                enabled = model.takesEarlyTap || if (video) model.canRecord || model.recording else model.canShoot || model.countdown != null,
                onClick = onShutter,
                // Auto scan's ring fills round the shutter while the page is held still (spec S1).
                progress = if (model.scanning && scan != null && scan.autoCapture && !scan.isFull) scan.track?.progress ?: 0f else 0f,
            )
        }
        Box(Modifier.weight(1f).height(ShutterRowHeight), contentAlignment = Alignment.CenterEnd) {
            val side = when {
                model.recording -> if (model.videoAbilities.snapshot) RightSide.SNAPSHOT else RightSide.NOTHING
                model.scanning && scan != null -> RightSide.SCAN_DONE
                locked != null || gallery != null -> RightSide.LAST_SHOT
                else -> RightSide.NOTHING
            }
            AnimatedContent(
                side,
                transitionSpec = { (swap.enter togetherWith swap.exit).using(null) },
                contentAlignment = Alignment.CenterEnd,
                label = "right of the shutter",
            ) { shown ->
                // The same column as on the left, so the two side buttons mirror each other.
                val column = Modifier.width(SideColumn)
                when {
                    shown == RightSide.SNAPSHOT -> Box(column, contentAlignment = Alignment.Center) {
                        RoundControl(VaultIcons.PhotoCamera, "Take a photo while recording", enabled = model.canSnapshot, onClick = model::snapshot)
                    }
                    // P18.6: Done opens the pages.
                    // P36.16: on the same centre line as the last shot; wider than the column, it spreads both ways.
                    shown == RightSide.SCAN_DONE && scan != null -> Box(
                        if (emberUi()) column else Modifier.padding(end = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Capped: it shares a row of fixed shape with the shutter, and says itself in full.
                        val arrow = !largeText()
                        Box(if (emberUi()) Modifier.wrapContentWidth(unbounded = true) else Modifier) {
                            CappedText(TAB_FONT_SCALE) {
                                ScanDoneButton(scan.pageCount, enabled = scan.session.pages.isNotEmpty(), arrow = arrow, onClick = scan::review)
                            }
                        }
                    }
                    shown == RightSide.LAST_SHOT -> Box(column, contentAlignment = Alignment.Center) {
                        if (locked != null) {
                            // P17.2: this session's own capture only, never the vault.
                            LockedLastShot(locked)
                        } else if (gallery != null) {
                            LastShot(corner, gallery, onOpenPhoto)
                            if (cornerHint != null) CornerHint(cornerHint, Modifier.align(Alignment.TopCenter))
                        }
                    }
                    else -> Spacer(column)
                }
            }
        }
    }
}

/** From the screen's edge to the middle of a side button. */
private val SideCentre = RowEdge + SideColumn / 2

/** The top bar's buttons stand this far in. */
private val TopBarEdge = 12.dp

/** P36.16: the zoom while a pinch changes it in Doc scan, which has no zoom buttons; gone shortly after. */
@Composable
private fun ZoomNumber(zoom: Float, modifier: Modifier) {
    var shown by remember { mutableStateOf(false) }
    val last = remember { floatArrayOf(zoom) }
    LaunchedEffect(zoom) {
        if (zoom != last[0]) {
            last[0] = zoom
            shown = true
        }
        if (shown) {
            delay(1_200)
            shown = false
        }
    }
    if (shown) {
        Text(
            zoomLabel(zoom),
            color = Color.White,
            style = Ember.type.label.tabular(),
            modifier = modifier.emberCameraPill().padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** P21.6: the words under the phone camera button, as Owner and the Camera board have them. */
internal const val PHONE_CAMERA_BUTTON = "Phone camera"

/**
 * P8.17: the phone's own camera app, for one photo or one video as the mode
 * is. P21.6: a round side button left of the shutter, where the selfie flip
 * was. P36.16: its name is always under it in the new look; the old look shows
 * it for two seconds on a long press. A long press never opens the camera.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PhoneCameraButton(mode: CaptureMode, onClick: () -> Unit) {
    var words by remember { mutableStateOf(false) }
    LaunchedEffect(words) { if (words) { delay(2_000); words = false } }
    // Ember (Android only): the camera's floating glass circle, with Ember's press.
    val ember = emberUi()
    Column(Modifier.width(SideColumn).padding(top = (ShutterRowHeight - SideSize) / 2), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(SideSize)
                .then(if (ember) Modifier.emberPress().emberCameraPill(CircleShape) else Modifier)
                .clip(CircleShape)
                .background(if (ember) Color.Transparent else SideGlass)
                .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = { words = true })
                .semantics {
                    contentDescription = phoneCameraLabel(mode)
                    // The old look's long press says what the button is, for a screen reader too.
                    if (!ember) onLongClick(label = PHONE_CAMERA_BUTTON) { words = true; true }
                },
            contentAlignment = Alignment.Center,
        ) { Icon(VaultIcons.MobileCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp)) }
        PhoneCameraWords(shown = ember || words)
    }
}

/** The words under the phone camera button, inside its column; not [shown], they only keep their room. */
@Composable
private fun PhoneCameraWords(shown: Boolean) {
    Text(
        PHONE_CAMERA_BUTTON,
        color = Color.White.copy(alpha = 0.85f),
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp, letterSpacing = 0.sp),
        textAlign = TextAlign.Center,
        maxLines = 2,
        modifier = Modifier
            .padding(top = 4.dp)
            .graphicsLayer { alpha = if (shown) 1f else 0f }
            // The button already says it, with the mode.
            .clearAndSetSemantics { },
    )
}

/** P8.17: what the phone camera button does in [mode], for screen readers. */
internal fun phoneCameraLabel(mode: CaptureMode): String = when (mode) {
    CaptureMode.PHOTO -> "Phone camera photo"
    CaptureMode.VIDEO -> "Phone camera video"
}

/**
 * P8.17: the phone camera is offered while the vault camera is ready and
 * idle; not while it records or saves a video (pause takes its place then),
 * and not when the camera could not open, since the phone's camera app would
 * need the same camera and permission.
 */
internal fun phoneCameraOffered(status: CameraStatus, recording: Boolean, videoSaving: Float?): Boolean =
    status == CameraStatus.PREVIEWING && !recording && videoSaving == null

/** The text to show for the state, and whether to offer Try again (and Settings). [locked]: the locked camera's words (P17.2). */
internal fun message(model: CameraModel, locked: Boolean = false): Pair<String, Boolean>? = when (model.status) {
    CameraStatus.ASKING -> "Allow the camera so photos and videos go straight into the vault. Nothing goes to your gallery." to false
    CameraStatus.DENIED -> (if (locked) LockedCameraText.DENIED else "The camera is not allowed. Allow it to take photos into the vault.") to true
    CameraStatus.NO_CAMERA -> "This phone has no camera." to false
    CameraStatus.ERROR -> "The camera could not be opened. Another app may be using it." to true
    CameraStatus.OPENING, CameraStatus.PREVIEWING -> null
}

/** P24.5: over the corner's last shot, ending at its right edge so it stays on the screen. Read with the pill's line. */
@Composable
private fun CornerHint(text: String, modifier: Modifier) {
    val ember = emberUi()
    Text(
        text,
        color = Color.White,
        style = if (ember) Ember.type.caption else MaterialTheme.typography.labelSmall,
        maxLines = 1,
        modifier = modifier
            .offset(y = (-34).dp)
            .wrapContentWidth(align = Alignment.End, unbounded = true)
            .then(if (ember) Modifier.emberCameraPill() else Modifier.background(MessageGlass, RoundedCornerShape(12.dp)))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

// ---- Ember (Android only) --------------------------------------------------------------------------------------

/** Ember's camera pill: translucent black with a hairline, over any preview (adapting.md "Camera"). */
@Composable
private fun Modifier.emberCameraPill(shape: androidx.compose.ui.graphics.Shape = CircleShape): Modifier =
    background(EmberCameraGlass, shape).border(1.dp, Ember.colors.hairline, shape)

/** The quick settings drop from the top bar's pill: a fade and a grow from 0.92 on the menu spring (motion.md 6). */
private fun emberDrop(reduced: Boolean): VaultTransition {
    if (reduced) return VaultTransition(EmberMotion.appear(true), EmberMotion.vanish())
    val top = TransformOrigin(0.5f, 0f)
    return VaultTransition(
        fadeIn(EmberMotion.quick()) + scaleIn(EmberMotion.springMenu(), initialScale = EmberMotion.ContentFromScale, transformOrigin = top),
        fadeOut(EmberMotion.quick()) + scaleOut(EmberMotion.quick(), targetScale = EmberMotion.ContentFromScale, transformOrigin = top),
    )
}

/**
 * One mode on Ember's track: sentence case, white when chosen, white at 60% otherwise, with a white dot under the chosen
 * one. The colours cross on Standard while the track slides on its spring.
 */
@Composable
private fun EmberModeLabel(tab: ModeTab, enabled: Boolean, others: List<ModeTab>) {
    val ink by animateColorAsState(if (tab.selected) Color.White else Color.White.copy(alpha = 0.6f), EmberMotion.quick(), label = "modeInk")
    val dot by animateColorAsState(if (tab.selected) Color.White else Color.Transparent, EmberMotion.quick(), label = "modeDot")
    Column(
        Modifier
            .emberPress(enabled)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Tab, onClick = tab.choose)
            .semantics {
                selected = tab.selected
                customActions = others.map { other ->
                    CustomAccessibilityAction(other.label) {
                        other.choose()
                        true
                    }
                }
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(tab.label, color = ink, style = Ember.type.label, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.size(5.dp).clip(CircleShape).background(dot))
    }
}

/**
 * Why there is no picture, in Ember (adapting.md "Empty states"): a coral camera circle, the words, and the actions as
 * pills: Open settings is the one inverse primary when offered, Try again the outlined second; alone, Try again leads.
 */
@Composable
private fun EmberCameraNotice(model: CameraModel, text: String, actions: Boolean, locked: Boolean, modifier: Modifier) {
    val c = Ember.colors
    // P36.12: at large text the page is tighter, so that "Open settings" and its warning are not cut on a small phone:
    // the camera circle steps aside and Open settings comes first.
    val tight = largeText()
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = if (tight) 20.dp else 32.dp, vertical = if (tight) 4.dp else 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!tight) {
            EmberTintCircle(VaultIcons.PhotoCamera, c.tints.coral, size = 64.dp)
            Spacer(Modifier.height(16.dp))
        }
        Text(text, color = c.textPrimary, textAlign = TextAlign.Center, style = Ember.type.body)
        if (actions) {
            Spacer(Modifier.height(if (tight) 12.dp else 24.dp))
            // One under the other when they do not fit side by side.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (model.status == CameraStatus.DENIED && tight) {
                    EmberPrimaryPill("Open settings", model::openSettings)
                    EmberSecondaryPill("Try again", model::retry)
                } else if (model.status == CameraStatus.DENIED) {
                    EmberSecondaryPill("Try again", model::retry)
                    EmberPrimaryPill("Open settings", model::openSettings)
                } else {
                    EmberPrimaryPill("Try again", model::retry)
                }
            }
            if (model.status == CameraStatus.DENIED && !locked) {
                Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
                Text(
                    "Opening settings leaves the app, which locks the vault.",
                    color = c.textSecondary,
                    textAlign = TextAlign.Center,
                    style = Ember.type.help,
                )
            }
        }
    }
}

package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.FocusTimeout
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.camera.PhotoOptions
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.camera.ShutterMode
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.animation.core.FiniteAnimationSpec
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberSheetHandle
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import kotlin.math.roundToInt

/** The sheet's groups, in order (P21.6): each is a small capitals label over a card of rows. */
internal val CameraSettingsGroups = listOf("Photo", "Video", "Front camera", "Framing", "General")

/** The board's sheet colour: a shade under the cards, over the dimmed preview. */
private val SheetColor = Color(0xFF15110F)

/**
 * The camera's settings (P8.10): GrapheneOS Camera's settings and "more
 * settings", but QR scanning, geo-tagging and the storage location, which
 * the vault has no use for (docs/ROADMAP.md, camera upgrade plan). Each
 * change applies and is saved at once.
 *
 * P21.6: no board shows it, so it is built from the B2 pieces (`ListGroup`,
 * `ListRow`, `VaultChip`, `VaultSwitch`) as the Camera board's settings sheet:
 * a tall dark sheet with a grab bar over the dimmed camera, always dark
 * ([DarkChrome]) whatever the theme. It is drawn in the camera's own window
 * (not a dialog), so FLAG_SECURE covers it and a lock removes it with the
 * camera in the same frame. A tap on the dimmed camera above it closes it.
 */
@Composable
internal fun CameraSettingsSheet(model: CameraModel, onClose: () -> Unit) = DarkChrome {
    // Ember (Android only): Ember's dark sheet (bgSheet, its handle, screenTitle, grouped cards); else the old one.
    val ember = emberUi()
    Box(
        Modifier
            .fillMaxSize()
            .background(if (ember) Ember.colors.scrimSheet else Color.Black.copy(alpha = 0.55f))
            // Takes every touch, so none reaches the preview underneath; a tap above the sheet closes it.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(top = 40.dp)
                // The sheet rises. It leaves as the camera does, with no motion of its own.
                .riseFromBelow()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(if (ember) Ember.colors.bgSheet else SheetColor)
                // Touches on the sheet stay on it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
        ) {
            if (ember) {
                EmberSheetHandle(Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp))
            } else {
                Box(
                    Modifier
                        .padding(top = 12.dp)
                        .align(Alignment.CenterHorizontally)
                        .size(width = 40.dp, height = 5.dp)
                        .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(3.dp)),
                )
            }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Camera settings",
                    style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.headlineSmall,
                    // Said, because the camera has no surface under it to give the words their colour.
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                VaultIconButton(
                    onClick = onClose,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                ) { Icon(com.cairnlabs.core.ui.theme.VaultIcons.Close, contentDescription = "Close camera settings") }
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                // P26.5 (L12): the photographer's words (shutter modes, JPEG quality) wait under "Advanced".
                var advanced by remember { mutableStateOf(false) }
                Group(CameraSettingsGroups[0]) {
                    if (advanced) ChoiceRow(
                        "Shutter",
                        buildList {
                            add(ShutterMode.FAST to "Fast")
                            if (model.zeroShutterLagAvailable || model.photoOptions.shutter == ShutterMode.ZERO_LAG) add(ShutterMode.ZERO_LAG to "Zero lag")
                            add(ShutterMode.FOCUSED to "Wait for focus")
                        },
                        selected = model.photoOptions.shutter,
                        onSelect = model::selectShutter,
                        hint = when (model.photoOptions.shutter) {
                            ShutterMode.FAST -> "Takes the photo at once. Tap to focus first for a shot that matters."
                            ShutterMode.ZERO_LAG ->
                                if (model.zeroShutterLagAvailable) {
                                    "Uses a frame the camera already holds, for the moment you pressed. Not with the flash, and not in low light: there it shoots as Fast, which keeps the photo cleaner."
                                } else {
                                    "This camera has no zero shutter lag; it shoots as Fast."
                                }
                            ShutterMode.FOCUSED -> "Waits for focus and exposure to settle: sharper, about a second slower."
                        },
                    )
                    Toggle(
                        "Highest resolution, back camera",
                        "Larger photos from sizes the camera can't preview at full speed.",
                        model.photoOptions.highestBack,
                    ) { model.setHighestResolution(Lens.BACK, it) }
                    Toggle(
                        "Highest resolution, front camera",
                        "Off gives brighter selfies on some phones.",
                        model.photoOptions.highestFront,
                    ) { model.setHighestResolution(Lens.FRONT, it) }
                    if (advanced) JpegQuality(model)
                    ListRow(
                        title = "Advanced",
                        detail = if (advanced) "Shutter mode and photo quality" else null,
                        end = RowEnd.Action(if (advanced) "Hide" else "Show", onClick = { advanced = !advanced }),
                        onClick = { advanced = !advanced },
                    )
                }

                Group(CameraSettingsGroups[1]) {
                    ChoiceRow(
                        "Quality",
                        VideoQuality.entries.reversed()
                            .filter { model.videoAbilities.qualities.isEmpty() || it in model.videoAbilities.qualities || it == model.videoOptions.quality }
                            .map { it to it.label },
                        selected = model.videoOptions.quality,
                        onSelect = model::selectVideoQuality,
                        hint = videoQualityHint(model.videoAbilities.qualities),
                    )
                    if (model.videoAbilities.stabilisation) {
                        Toggle("Stabilisation", "Steadier video; the picture is cropped a little.", model.videoOptions.stabilised) { model.toggleStabilisation() }
                    }
                    if (model.videoAbilities.fps60) {
                        Toggle("60 fps", "Smoother motion, larger files.", model.videoOptions.fps60) { model.toggleFps60() }
                    }
                    Toggle("Record sound", "Off, videos are silent even with the microphone allowed.", model.sound) { model.toggleSound() }
                }

                Group(CameraSettingsGroups[2]) {
                    Toggle("Mirror photos", "Keep selfies as the preview showed them.", model.photoOptions.mirrorFront, model::setMirrorFrontPhotos)
                    Toggle("Mirror videos", "Keep front-camera videos as the preview showed them.", model.videoOptions.mirrorFront, model::setMirrorFrontVideos)
                    Toggle(
                        "Self illumination",
                        "Lights your face with a white screen around the preview, at full brightness.",
                        model.selfLight,
                        model::setSelfLightOn,
                    )
                }

                Group(CameraSettingsGroups[3]) {
                    ChoiceRow(
                        "Grid",
                        listOf(GridKind.OFF to "Off", GridKind.THIRDS to "3×3", GridKind.QUARTERS to "4×4", GridKind.GOLDEN to "Golden"),
                        selected = model.grid,
                        onSelect = model::selectGrid,
                    )
                    Toggle(
                        "Level",
                        "Shows how far the phone is tilted when it is nearly straight, in Photo.",
                        model.level,
                        model::setLevelOn,
                    )
                    ChoiceRow(
                        "Self-timer",
                        SelfTimer.entries.map { it to if (it == SelfTimer.OFF) "Off" else "${it.seconds} s" },
                        selected = model.timer,
                        onSelect = model::selectTimer,
                    )
                    ChoiceRow(
                        "Focus timeout",
                        FocusTimeout.entries.map { it to if (it == FocusTimeout.OFF) "Off" else "${it.seconds} s" },
                        selected = model.focusTimeout,
                        onSelect = model::selectFocusTimeout,
                        hint = "How long a tap holds focus and brightness before the camera goes back to its own. Off holds until the next tap.",
                    )
                }

                Group(CameraSettingsGroups[4]) {
                    Toggle(
                        "Camera sounds",
                        "The shutter sound. Off, it still sounds where the law requires it.",
                        model.cameraSounds,
                        model::setCameraSoundsOn,
                    )
                }
            }
        }
    }
}

/** Comes up from below the screen the first time it is shown; there at once with "Remove animations" on. */
@Composable
private fun Modifier.riseFromBelow(): Modifier {
    val moving = animationsOn()
    val below = remember { Animatable(if (moving) 1f else 0f) }
    // Ember (Android only): the sheet's own open, 360 ms on the Ease curve, never a bounce (motion.md "Sheets").
    val spec: FiniteAnimationSpec<Float> = if (emberUi()) EmberMotion.ease(EmberMotion.SheetMs, reduced = emberReduced()) else VaultMotion.move()
    LaunchedEffect(Unit) { below.animateTo(0f, spec) }
    return graphicsLayer { translationY = below.value * size.height }
}

/** A small capitals label, then a [ListGroup] card of rows. */
@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    if (emberUi()) {
        // Ember: a quiet sentence-case label over the card (components.md "Settings group").
        Text(
            title,
            style = Ember.type.sectionLabel,
            color = Ember.colors.textLabel,
            modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp).semantics { heading() },
        )
        ListGroup(content = content)
        return
    }
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
    )
    ListGroup(content = content)
}

/** A row that picks one of a few: its name, the choices as chips (the picked one solid Ember), and a line on it. */
@Composable
private fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, hint: String? = null) {
    val scheme = MaterialTheme.colorScheme
    val ember = emberUi()
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (ember) Ember.colors.surface1 else scheme.surfaceContainer)
            .padding(start = 16.dp, top = if (ember) 16.dp else 12.dp, end = 12.dp, bottom = if (ember) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (ember) 12.dp else 10.dp),
    ) {
        Text(title, style = if (ember) Ember.type.rowTitle else MaterialTheme.typography.titleSmall, color = scheme.onSurface)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) -> VaultChip(label, selected = value == selected, onClick = { onSelect(value) }) }
        }
        if (hint != null) {
            Text(
                hint,
                style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
                color = if (ember) Ember.colors.textTertiary else scheme.onSurfaceVariant,
            )
        }
    }
}

/** A switch row: the whole row turns it. */
@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(title, detail = subtitle, end = RowEnd.Toggle(checked, onChange))
}

/** The JPEG quality, 50–100, applied when the slider is let go so the camera rebinds once. */
@Composable
private fun JpegQuality(model: CameraModel) {
    val scheme = MaterialTheme.colorScheme
    var shown by remember(model.photoOptions.jpegQuality) { mutableStateOf(model.photoOptions.jpegQuality.toFloat()) }
    val ember = emberUi()
    Column(Modifier.fillMaxWidth().background(if (ember) Ember.colors.surface1 else scheme.surfaceContainer).padding(start = 16.dp, top = 12.dp, end = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Photo quality", style = if (ember) Ember.type.rowTitle else MaterialTheme.typography.titleSmall, color = scheme.onSurface, modifier = Modifier.weight(1f))
            Text(
                "${shown.roundToInt()}",
                style = if (ember) Ember.type.meta.tabular() else MaterialTheme.typography.bodySmall.tabular(),
                color = if (ember) Ember.colors.textSecondary else scheme.onSurfaceVariant,
                modifier = Modifier.width(44.dp),
                textAlign = TextAlign.End,
            )
        }
        Slider(
            value = shown,
            onValueChange = { shown = it },
            onValueChangeFinished = { model.setJpegQuality(shown.roundToInt()) },
            valueRange = PhotoOptions.MIN_JPEG_QUALITY.toFloat()..100f,
            // Ember: progress is textPrimary, never coral (adapting.md "Progress"); the empty track is textTertiary (3:1 on the dark card).
            colors = if (ember) {
                SliderDefaults.colors(thumbColor = Ember.colors.textPrimary, activeTrackColor = Ember.colors.textPrimary, inactiveTrackColor = Ember.colors.textTertiary)
            } else {
                SliderDefaults.colors(thumbColor = scheme.primary, activeTrackColor = scheme.primary, inactiveTrackColor = scheme.surfaceContainerHighest)
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Photo quality" },
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "JPEG quality. 95 is the camera's usual; 100 makes much larger files for little gain.",
            style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
            color = if (ember) Ember.colors.textTertiary else scheme.onSurfaceVariant,
        )
    }
}

/** Under the video qualities. P36.1: 4K is explained only on a camera known to offer it; [qualities] empty: not yet known. */
internal fun videoQualityHint(qualities: Set<VideoQuality>): String? = when {
    qualities.isEmpty() -> "The sizes this camera can record show once Video has been opened on it."
    VideoQuality.UHD in qualities -> "4K is about three times the size of 1080p, in the vault and in backups, and takes longer to encrypt when you stop."
    else -> null
}

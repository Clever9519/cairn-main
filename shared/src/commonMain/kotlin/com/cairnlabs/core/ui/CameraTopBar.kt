package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.scan.CardStep
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.IdCard
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular

/** The board's warm dark glass with a hairline. The panel cannot blur the preview, so it is more solid than the board's. */
private val PanelGlass = Color(0xE614100E)
private val PanelLine = Color.White.copy(alpha = 0.08f)

/** A quick settings tile that is on: its fill and its words. */
private val TileOn = Brand.Ember.copy(alpha = 0.22f)
private val TileOnInk = Color(0xFFFFC48F)

/** The recording pill while paused, as the board's. */
private val PausedGrey = Color(0xFF5A4A44)

/** What the middle of the top bar holds. */
private enum class TopCentre { RECORDING, SCAN_TITLE, SETTINGS, NOTHING }

/**
 * The camera's top bar (P22.9): Close, the recording pill, the scan's title or the quick settings pill, then mute, torch
 * or flash. The icons are plain, with a disc and a gold icon only when on. The locked camera's pill has no summary.
 */
@Composable
internal fun CameraTopBar(model: CameraModel, scan: ScanModel?, locked: Boolean, panels: CameraPanels, onClose: () -> Unit, cue: ScanCue = ScanCue()) {
    val previewing = model.status == CameraStatus.PREVIEWING
    val mute = model.recording && model.recordingWithSound
    // P34.5: in Doc scan the right side is Auto, one flash button (Auto, On, Torch, Off) and ID card (spec S1).
    val docScan = model.scanning && scan != null && !model.recording
    val lights = model.flashAvailable && previewing
    val torch = lights && !docScan && model.mode == CaptureMode.VIDEO && model.torchAvailable
    val flash = lights && !docScan && model.mode == CaptureMode.PHOTO
    Box(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        VaultIconButton(
            onClick = onClose,
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            modifier = Modifier.align(Alignment.CenterStart),
        ) { Icon(VaultIcons.Close, contentDescription = "Close camera") }

        // The same room either side, so the middle stays in the middle. With large text and two icons on the right,
        // "Paused" needs the room on the left, so the middle gives way.
        // In Doc scan the title gives way to three buttons: Auto 48, Flash 48 and ID card 48 (spec S1, 360 dp).
        // P34.6: Auto's pill is 64 dp wide with large text, and the title ran under it.
        val end = if (docScan) (if (largeText()) 164.dp else 156.dp) else if (mute && (torch || flash)) 100.dp else 52.dp
        val start = if (docScan) 48.dp else if (largeText()) 52.dp else end
        Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(start = start, end = end), contentAlignment = Alignment.Center) {
            val centre = when {
                model.recording -> TopCentre.RECORDING
                // P21.34: in Scan mode the title counts the pages, as the Scan board does.
                model.scanning && scan != null -> TopCentre.SCAN_TITLE
                previewing -> TopCentre.SETTINGS
                else -> TopCentre.NOTHING
            }
            val swap = VaultMotion.swap()
            AnimatedContent(
                centre,
                transitionSpec = { (swap.enter togetherWith swap.exit).using(null) },
                contentAlignment = Alignment.Center,
                label = "top centre",
            ) { shown ->
                // Asked before the cap, so the pill says less with large text.
                val short = largeText()
                // A bar of fixed height between fixed icons: its words are capped, and said in full to a screen reader.
                CappedText(TAB_FONT_SCALE) {
                    when (shown) {
                        TopCentre.RECORDING -> RecordingPill(model.recordedMs, model.paused)
                        TopCentre.SCAN_TITLE -> Text(
                            captureTitle(scan?.pageCount ?: 0),
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TopCentre.SETTINGS -> SettingsPill(
                            summary = if (locked) null else cameraSummary(model, short = short),
                            open = panels.quickOpen,
                            onClick = { panels.quickOpen = !panels.quickOpen },
                        )
                        TopCentre.NOTHING -> Spacer(Modifier.size(1.dp))
                    }
                }
            }
        }

        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            if (docScan && scan != null) DocScanButtons(model, scan, previewing, cue)
            // P8.12: mute and unmute while recording, as GrapheneOS Camera's mic button.
            if (mute) {
                VaultIconButton(onClick = model::toggleMute, colors = barColors(model.muted)) {
                    Icon(
                        if (model.muted) VaultIcons.MicOff else VaultIcons.Mic,
                        contentDescription = if (model.muted) "Unmute the recording" else "Mute the recording",
                    )
                }
            }
            if (torch) {
                VaultIconButton(onClick = model::toggleTorch, colors = barColors(model.torch)) {
                    Icon(
                        if (model.torch) VaultIcons.FlashlightOn else VaultIcons.FlashlightOff,
                        contentDescription = if (model.torch) "Torch on" else "Torch off",
                    )
                }
            } else if (flash) {
                VaultIconButton(onClick = model::cycleFlash, colors = barColors(model.flash != FlashMode.OFF)) {
                    val swap = VaultMotion.swap()
                    AnimatedContent(model.flash, transitionSpec = { swap.enter togetherWith swap.exit }, label = "flash") { f ->
                        Icon(
                            when (f) {
                                FlashMode.OFF -> VaultIcons.FlashOff
                                FlashMode.AUTO -> VaultIcons.FlashAuto
                                FlashMode.ON -> VaultIcons.FlashOn
                            },
                            contentDescription = when (f) {
                                FlashMode.OFF -> "Flash off"
                                FlashMode.AUTO -> "Flash auto"
                                FlashMode.ON -> if (model.lens == Lens.FRONT) "Screen flash on" else "Flash on"
                            },
                        )
                    }
                }
            }
        }
    }
}

/** A top bar icon: plain white; on, gold on a soft disc. */
@Composable
private fun barColors(on: Boolean) = IconButtonDefaults.iconButtonColors(
    containerColor = if (on) Glass else Color.Transparent,
    contentColor = if (on) Brand.Amber else Color.White,
)

/** The pill that says the settings and opens them: 36 dp drawn, 48 dp to touch. [summary] null: the arrow alone. */
@Composable
private fun SettingsPill(summary: String?, open: Boolean, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, VaultMotion.snappy(), label = "arrow")
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).pressScale().clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 36.dp)
                .widthIn(min = 36.dp)
                .background(Color.White.copy(alpha = 0.1f), CircleShape)
                .padding(start = if (summary != null) 14.dp else 9.dp, end = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (summary != null) {
                Text(
                    summary,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp).tabular(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Icon(
                VaultIcons.ExpandMore,
                contentDescription = if (open) "Hide quick settings" else "Quick settings",
                tint = Color.White,
                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = turn },
            )
        }
    }
}

/** The rose pill with a breathing dot and the running time; grey, with a still dot and "Paused", while paused (P8.4). */
@Composable
private fun RecordingPill(recordedMs: Long, paused: Boolean) {
    val dot by breathing()
    Row(
        Modifier
            .background(if (paused) PausedGrey else Brand.Signal, CircleShape)
            .padding(horizontal = 14.dp, vertical = 7.dp)
            .semantics { contentDescription = if (paused) "Recording paused" else "Recording" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).graphicsLayer { alpha = if (paused) 1f else dot }.background(if (paused) Color.White else Brand.OnEmber, CircleShape))
        Spacer(Modifier.size(8.dp))
        val time = duration(recordedMs.coerceAtLeast(1))
        Text(
            if (paused) "Paused · $time" else time,
            color = if (paused) Color.White else Brand.OnEmber,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

/**
 * The quick settings (P8.15; a grid since P22.9): every tile in sight with its value, four to a row (three from a 1.3
 * text size), then More settings for the full sheet.
 */
@Composable
internal fun QuickPanel(model: CameraModel, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val columns = quickColumns(LocalDensity.current.fontScale)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(PanelGlass)
            .border(1.dp, PanelLine, RoundedCornerShape(24.dp))
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        quickTiles(model).chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { Tile(it, Modifier.weight(1f).fillMaxHeight()) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        // The board's "All camera settings" row: a soft full-width pill with a chevron.
        Row(
            Modifier
                .padding(top = 2.dp)
                .fillMaxWidth()
                .pressScale()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .clickable(onClick = onMore)
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(VaultIcons.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(10.dp))
            Text("More settings", color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Icon(VaultIcons.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun Tile(tile: QuickTile, modifier: Modifier) {
    val ink = if (tile.on) TileOnInk else Color.White
    Column(
        modifier
            .heightIn(min = 76.dp)
            .pressScale()
            .clip(RoundedCornerShape(16.dp))
            .background(if (tile.on) TileOn else Color.White.copy(alpha = 0.07f))
            .toggleable(value = tile.on, role = Role.Switch, onValueChange = { tile.tap() })
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(tile.icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(tile.label, color = ink, style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp), textAlign = TextAlign.Center)
        Text(
            tile.value,
            color = if (tile.on) TileOnInk else Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp).tabular(),
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Doc scan's three buttons (spec S1): the Auto pill (solid Ember when on), one flash button that cycles Auto, On,
 * Torch, Off, and ID card (Ember when on). Each says what it did in a toast. Every one is 48 dp to touch; the Auto
 * pill's word stops growing at 1.15 so the bar keeps its shape.
 */
@Composable
private fun DocScanButtons(model: CameraModel, scan: ScanModel, previewing: Boolean, cue: ScanCue) {
    val auto = model.autoScan
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .pressScale()
            .clip(CircleShape)
            .toggleable(value = auto, role = Role.Switch) {
                model.toggleAutoScan()
                cue.toast = autoToast(model.autoScan)
            }
            .semantics { contentDescription = if (auto) "Auto scan, on" else "Auto scan, off" },
        contentAlignment = Alignment.Center,
    ) {
        CappedText(BAR_FONT_SCALE) {
            Text(
                "Auto",
                color = if (auto) Brand.OnEmber else Color.White,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .background(if (auto) Brand.Ember else Color.White.copy(alpha = 0.1f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
    if (model.flashAvailable && previewing) {
        val on = model.torch || model.flash != FlashMode.OFF
        VaultIconButton(
            onClick = {
                model.cycleScanFlash()
                cue.toast = scanFlashToast(model.flash, model.torch)
            },
            colors = barColors(on),
        ) {
            Icon(
                when {
                    model.torch -> VaultIcons.FlashlightOn
                    model.flash == FlashMode.AUTO -> VaultIcons.FlashAuto
                    model.flash == FlashMode.ON -> VaultIcons.FlashOn
                    else -> VaultIcons.FlashOff
                },
                contentDescription = scanFlashWords(model.flash, model.torch),
            )
        }
    }
    val card = scan.card
    VaultIconButton(
        onClick = {
            if (card == null) {
                scan.startCard()
                if (scan.card != null) cue.toast = CARD_ON_TOAST
            } else {
                scan.cancelCard()
                cue.toast = if (card == CardStep.BACK) CARD_OFF_FRONT_TOAST else CARD_OFF_TOAST
            }
        },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (card != null) Glass else Color.Transparent,
            contentColor = if (card != null) Brand.Ember else Color.White,
        ),
    ) { Icon(VaultIcons.IdCard, contentDescription = cardWords(card)) }
}

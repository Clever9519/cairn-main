package com.cairnlabs.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.quality.QualityCompareModel
import com.cairnlabs.core.quality.QualitySample
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * P34.6: "Compare Drive quality", over the viewer (in its window, so FLAG_SECURE
 * covers it). The centre of the photo as Original, High quality and Saver,
 * each with its size on Drive. [onChoose] sets the level for the set; null
 * when this vault is not syncing with Drive (the screen only shows).
 */
@Composable
fun QualityCompareScreen(
    model: QualityCompareModel<ImageBitmap>,
    onClose: () -> Unit,
    onChoose: ((PhotoQuality) -> Unit)?,
    holdBack: @Composable (onBack: () -> Unit) -> Unit,
) {
    holdBack(onClose)
    DisposableEffect(model) { onDispose { model.close() } }
    // Ember (Android): black in both themes, so it takes the viewer's dark chrome (a cream button, readable coral).
    if (emberUi()) DarkChrome { QualityCompare(model, onClose, onChoose) } else QualityCompare(model, onClose, onChoose)
}

@Composable
private fun QualityCompare(
    model: QualityCompareModel<ImageBitmap>,
    onClose: () -> Unit,
    onChoose: ((PhotoQuality) -> Unit)?,
) {
    val shown = model.samples.first { it.quality == model.shown }
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            VaultIconButton(onClick = onClose) { Icon(VaultIcons.Close, contentDescription = "Close", tint = Color.White) }
            Text("Drive quality", style = MaterialTheme.typography.titleLarge, color = Color.White)
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF111111)), contentAlignment = Alignment.Center) {
            val image = shown.closeUp
            when {
                image != null -> Image(
                    image,
                    contentDescription = "Centre of the photo at ${shown.quality.label}",
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
                shown.failed -> Text("This photo couldn't be shown at this quality.", color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(24.dp))
                else -> BusyRing(Modifier.size(36.dp), color = Color.White)
            }
        }
        Text(
            "The middle of this photo, zoomed in, as Drive would keep it.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (sample in model.samples) {
                QualityRow(sample, selected = sample.quality == model.shown, inUse = sample.quality == model.current) { model.shown = sample.quality }
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (onChoose == null) {
                Text(
                    "You can choose a quality once Drive backup is on.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
            } else {
                VaultButton(
                    onClick = { onChoose(model.shown) },
                    enabled = model.shown != model.current,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (model.shown == model.current) "${model.current.label} is in use" else "Use ${model.shown.label} for Drive")
                }
            }
        }
    }
}

@Composable
private fun QualityRow(sample: QualitySample<ImageBitmap>, selected: Boolean, inUse: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) scheme.primary.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sample.quality.label, style = MaterialTheme.typography.titleMedium, color = Color.White)
                if (inUse) {
                    Text(
                        "  In use",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }
            Text(qualityLine(sample), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
        }
        if (selected) Icon(VaultIcons.Check, contentDescription = null, tint = scheme.primary)
    }
}

/** "1.2 MB · 4000 × 3000", or why it goes as it is. */
internal fun qualityLine(sample: QualitySample<*>): String {
    val bytes = sample.bytes
    return when {
        sample.failed && bytes == null -> "Couldn't be worked out"
        bytes == null -> "Working it out…"
        sample.keepsOriginal -> "${fileSize(bytes)} · a copy wouldn't be smaller, so it goes as it is"
        sample.width > 0 && sample.height > 0 -> "${fileSize(bytes)} · ${sample.width} × ${sample.height}"
        else -> fileSize(bytes)
    }
}

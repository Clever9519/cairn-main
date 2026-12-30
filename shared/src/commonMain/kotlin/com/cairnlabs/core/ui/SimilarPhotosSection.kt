package com.cairnlabs.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.storage.SimilarPhotos
import com.cairnlabs.core.storage.SimilarPhotosModel
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * Storage > Clean up > Similar photos (private gallery 3a, built on Owner's go-ahead of 2026-12-23, awaiting his check;
 * spec: the plan, "Similar photos"). A card for each group, its thumbnails side by side, nothing chosen in advance. A tap
 * on a photo opens it whole ([onOpen]); its circle chooses it. "Largest" only where one has more pixels than all the others.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SimilarPhotosSection(model: SimilarPhotosModel<ImageBitmap>, onOpen: (ItemV2) -> Unit, enabled: Boolean) {
    var confirm by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    ListGroup {
        ListRow(SimilarPhotosModel.TITLE, icon = VaultIcons.PhotoLibrary, detail = SimilarPhotosModel.DETAIL)
    }
    val progress = model.progress
    if (progress != null) {
        val (done, total) = progress
        Text(SimilarPhotosModel.looking(done, total), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        WavyBar(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        QuietAction(SimilarPhotosModel.STOP, model::stop, Modifier.fillMaxWidth())
        return
    }
    TonalAction(SimilarPhotosModel.FIND, model::find, enabled = enabled && !model.moving)
    if (model.failed) NoticeCard(SimilarPhotosModel.FAILED, tone = Tone.ERROR)
    val groups = model.groups ?: return
    if (model.unread > 0) NoticeCard(SimilarPhotosModel.SOME_UNREAD, tone = Tone.INFO)
    if (groups.isEmpty()) {
        Text(
            SimilarPhotosModel.NONE,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        )
        return
    }
    groups.forEachIndexed { index, group ->
        Surface(color = scheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    // Two across on the narrowest phones and at the largest text; three where there is room.
                    val across = if (maxWidth < 360.dp) 2 else 3
                    val side = (maxWidth - 8.dp * (across - 1)) / across
                    val largest = SimilarPhotos.largest(group)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (item in group) {
                            SimilarTile(item, model, side.coerceAtLeast(48.dp), item.id in model.chosen, item == largest, onOpen)
                        }
                    }
                }
                if (index == 0) {
                    Text(SimilarPhotosModel.LOOK_CLOSELY, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
    val n = model.chosen.size
    if (n > 0) PrimaryAction(SimilarPhotosModel.moveButton(n), { confirm = true }, enabled = !model.moving)
    if (confirm) {
        val whole = model.wholeGroups
        VaultDialog(
            title = SimilarPhotosModel.moveQuestion(n),
            onDismiss = { confirm = false },
            confirm = DialogAction("Move", { confirm = false; model.moveChosen() }, DialogStyle.DANGER),
            dismiss = DialogAction("Cancel", { confirm = false }),
            text = (if (whole > 0) SimilarPhotosModel.wholeGroupsNote(whole) + " " else "") +
                "They are kept in Recently deleted for 30 days, then deleted for good.",
            icon = VaultIcons.Delete,
            tone = Tone.ERROR,
        )
    }
}

@Composable
private fun SimilarTile(
    item: ItemV2,
    model: SimilarPhotosModel<ImageBitmap>,
    side: androidx.compose.ui.unit.Dp,
    chosen: Boolean,
    largest: Boolean,
    onOpen: (ItemV2) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, model)
    Box(
        Modifier
            .width(side)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceContainerHighest)
            .then(if (chosen) Modifier.border(3.dp, scheme.primary, RoundedCornerShape(12.dp)) else Modifier)
            .clickable(onClickLabel = "Open") { onOpen(item) },
    ) {
        thumbnail.image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (largest) {
            Text(
                SimilarPhotosModel.LARGEST,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        // The circle chooses; 48 dp to touch, drawn smaller.
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(48.dp)
                .toggleable(value = chosen, role = Role.Checkbox, onValueChange = { model.toggle(item) })
                .semantics { contentDescription = if (chosen) "Chosen" else "Choose" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(24.dp).clip(CircleShape)
                    .background(if (chosen) scheme.primary else Color.Black.copy(alpha = 0.35f))
                    .border(2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (chosen) Icon(VaultIcons.Check, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** A photo whole, over the Storage page (not a window of its own, so FLAG_SECURE covers it as the page). Back or Close ends it. */
@Composable
internal fun SimilarPhotoPreview(image: ImageBitmap?, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "Close", onClick = onClose)) {
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        QuietAction("Close", onClose, Modifier.align(Alignment.TopEnd).padding(12.dp), color = Color.White)
    }
}

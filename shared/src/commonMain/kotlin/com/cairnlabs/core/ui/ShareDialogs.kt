package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.share.ShareModel
import com.cairnlabs.core.share.ShareSummary
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberGroupDivider
import com.cairnlabs.core.ui.ember.EmberOptionRow
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.EmberSmallPill
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/** What the person is told before anything leaves the vault (P9.1, decision 10). */
internal const val SHARE_PROMISE = "Sent exactly as stored, with its location, camera details and date. Smaller sizes are new copies without them."

/** Said instead, or as well, when files are shared (P16.5): nothing is removed from a document. */
internal const val SHARE_DOCUMENTS = "Documents are sent as they are, with anything stored inside them."

@Composable
internal fun ConfirmShareDialog(
    items: List<ItemV2>,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    /** P9.3: the size and crop chosen; null hides the choices (no way to make smaller copies). */
    options: com.cairnlabs.core.share.ShareOptions? = null,
    onOptions: (com.cairnlabs.core.share.ShareOptions) -> Unit = {},
    /** P9.3: opens the crop screen; null when cropping is not offered (several items, or no picture on screen). */
    onCrop: (() -> Unit)? = null,
) {
    val n = items.size
    val what = when {
        n == 1 && items[0].mediaType == ItemV2.MEDIA_VIDEO -> "this video"
        n == 1 && items[0].mediaType == ItemV2.MEDIA_AUDIO -> "this recording"
        n == 1 && items[0].mediaType == ItemV2.MEDIA_FILE -> "this file"
        n == 1 -> "this photo"
        else -> "$n items"
    }
    // It says what leaves the vault and offers sizes and a crop, so it is a sheet (DESIGN.md).
    // P36.14: on the shortest phones (320 x 568) it is closer together, so that Cancel shows whole, with space under it.
    val short = emberUi() && shortWindow()
    VaultSheet(onDismiss = onDismiss, title = "Share $what?", bottom = if (short) 12.dp else 24.dp) {
        val files = items.count { it.mediaType == ItemV2.MEDIA_FILE }
        if (files < n) Text(SHARE_PROMISE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (files > 0) {
            if (files < n) Spacer(Modifier.size(8.dp))
            Text(SHARE_DOCUMENTS, style = MaterialTheme.typography.bodyMedium)
        }
        if (options != null && items.any { it.mediaType == ItemV2.MEDIA_PHOTO }) {
            Spacer(Modifier.size(if (short) 8.dp else 16.dp))
            ShareOptionsPicker(items, options, onOptions, onCrop, short)
        }
        Spacer(Modifier.size(if (short) 8.dp else 12.dp))
        Text(
            "The app you share with keeps its own copy, outside the vault.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(if (short) 8.dp else 16.dp))
        PrimaryAction("Share", onShare, icon = VaultIcons.Share)
        QuietAction("Cancel", onDismiss, Modifier.align(Alignment.CenterHorizontally))
    }
}

/** Whether the window is as short as a 320 x 568 dp phone's. */
@Composable
private fun shortWindow(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_PAGE_BELOW

/** P9.3: Original / Smaller / Smallest for photos, and crop for a single photo. */
@Composable
private fun ShareOptionsPicker(
    items: List<ItemV2>,
    options: com.cairnlabs.core.share.ShareOptions,
    onOptions: (com.cairnlabs.core.share.ShareOptions) -> Unit,
    onCrop: (() -> Unit)?,
    short: Boolean,
) {
    if (emberUi()) {
        EmberShareOptions(items, options, onOptions, onCrop, short)
        return
    }
    Column {
        Text("Photo size", style = MaterialTheme.typography.labelLarge)
        for (size in com.cairnlabs.core.share.ShareSize.entries) {
            androidx.compose.foundation.layout.Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = options.size == size, onClick = { onOptions(options.copy(size = size)) }),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                androidx.compose.material3.RadioButton(selected = options.size == size, onClick = { onOptions(options.copy(size = size)) })
                Column {
                    Text(size.label)
                    Text(size.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (items.any { it.mediaType == ItemV2.MEDIA_VIDEO }) {
            Text("Videos are sent at their own size.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onCrop != null) {
            Spacer(Modifier.size(4.dp))
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                VaultTextButton(onClick = onCrop) { Text(if (options.crop != null || options.rotation != 0) "Change the crop" else "Crop first") }
                if (options.crop != null || options.rotation != 0) {
                    VaultTextButton(onClick = { onOptions(options.copy(crop = null, rotation = 0)) }) { Text("No crop") }
                }
            }
        }
    }
}

/** Ember's size and crop choices: a card of option rows under a quiet label, the crop as small pills. Same choices. */
@Composable
private fun EmberShareOptions(
    items: List<ItemV2>,
    options: com.cairnlabs.core.share.ShareOptions,
    onOptions: (com.cairnlabs.core.share.ShareOptions) -> Unit,
    onCrop: (() -> Unit)?,
    short: Boolean,
) {
    val c = Ember.colors
    val sizes = com.cairnlabs.core.share.ShareSize.entries
    Column {
        Text("Photo size", style = Ember.type.sectionLabel, color = c.textLabel, modifier = Modifier.padding(start = 4.dp, bottom = if (short) 4.dp else 8.dp))
        Column(Modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1)) {
            sizes.forEachIndexed { i, size ->
                if (i > 0) EmberGroupDivider()
                val chosen = options.size == size
                EmberOptionRow(
                    title = size.label,
                    selected = chosen,
                    onClick = { onOptions(options.copy(size = size)) },
                    description = size.detail,
                    modifier = Modifier.semantics { selected = chosen },
                )
            }
        }
        if (items.any { it.mediaType == ItemV2.MEDIA_VIDEO }) {
            Text("Videos are sent at their own size.", style = Ember.type.help, color = c.textTertiary, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
        }
        if (onCrop != null) {
            val cropped = options.crop != null || options.rotation != 0
            Row(Modifier.padding(top = if (short) 8.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EmberSmallPill(if (cropped) "Change the crop" else "Crop first", onCrop)
                if (cropped) EmberSmallPill("No crop", { onOptions(options.copy(crop = null, rotation = 0)) })
            }
        }
    }
}

/** While the copies are made: a bar and Stop. Not dismissed by tapping outside. */
@Composable
internal fun ShareProgressDialog(share: ShareModel) {
    val target = if (share.total > 0) (share.done + share.itemProgress) / share.total else 0f
    val progress by animateFloatAsState(target.coerceIn(0f, 1f), VaultMotion.progress(), label = "share")
    VaultDialog(
        title = if (share.total == 1) "Preparing the copy" else "Preparing ${minOf(share.done + 1, share.total)} of ${share.total}",
        onDismiss = {},
        confirm = null,
        dismiss = DialogAction("Stop", share::cancel),
        icon = VaultIcons.Encrypted,
        dismissable = false,
    ) {
        Text(
            if (share.onlyExtra) "Writing the report." else "Copying from the vault.",
            style = MaterialTheme.typography.bodyMedium,
        )
        WavyBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
}

/** After a share that left something out, was stopped, or found no app. */
@Composable
internal fun ShareSummaryDialog(summary: ShareSummary, onDismiss: () -> Unit) {
    VaultDialog(
        title = shareSummaryTitle(summary),
        onDismiss = onDismiss,
        confirm = DialogAction("OK", onDismiss),
        dismiss = null,
        icon = if (summary.cancelled) VaultIcons.Info else VaultIcons.Warning,
        tone = if (summary.cancelled) Tone.INFO else Tone.WARN,
    ) {
        val style = MaterialTheme.typography.bodyMedium
        if (summary.noApp) Text("No app on this phone takes these files. Nothing was shared.", style = style)
        if (summary.reportFailed) Text("The report could not be written to the phone, so nothing was shared. Try again.", style = style)
        for (n in summary.notShared) {
            Text("${kindName(n.item)} from ${formatDate(dateOf(n.item))}: ${n.reason}.", style = style)
        }
    }
}

internal fun shareSummaryTitle(summary: ShareSummary): String {
    val left = summary.notShared.size
    return when {
        summary.cancelled -> "Sharing stopped. Nothing was shared."
        summary.reportFailed -> "The report could not be shared"
        summary.noApp -> "Nothing to share with"
        summary.shared == 0 -> if (left == 1) "It could not be shared" else "None could be shared"
        else -> "${summary.shared} shared, $left not shared"
    }
}

private fun dateOf(item: ItemV2): Long = if (item.createdAt > 0) item.createdAt else item.addedAt

private fun kindName(item: ItemV2): String = when (item.mediaType) {
    ItemV2.MEDIA_VIDEO -> "A video"
    ItemV2.MEDIA_AUDIO -> "A recording"
    else -> "A photo"
}


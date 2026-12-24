package com.cairnlabs.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberGroupGap
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.GroupPos
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.groupPos
import com.cairnlabs.core.ui.ember.groupShape
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.notes.AttachKind
import com.cairnlabs.core.notes.Attachments
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale

/** Where a note gets an attachment from (P18.10; the incident editor's, P18.7): something new, or one already in the vault. */
enum class NoteAddSource { CAMERA, GALLERY, RECORD, SCAN, FILE, VAULT }

/** What the note editor needs from the app to show and add attachments (P18.10). */
class NoteAttachmentHost(
    val gallery: GalleryModel<ImageBitmap>,
    /** Every item of the open vault, for "From the vault". */
    val vaultItems: () -> List<ItemV2>,
    /** The name an item goes by in the vault (a recording's automatic name, for one). */
    val nameOf: (ItemV2) -> String,
    /** False while something else is being added or imported. */
    val canAdd: Boolean,
    /** Starts a camera, a recorder, a scan or a picker; what it adds is attached when it is done. */
    val onAdd: (NoteAddSource) -> Unit,
    /** A photo or video is opened in the viewer. */
    val onOpenMedia: (ItemV2) -> Unit,
)

private fun iconFor(kind: AttachKind) = when (kind) {
    AttachKind.PHOTO -> VaultIcons.Image
    AttachKind.VIDEO -> VaultIcons.Videocam
    AttachKind.RECORDING -> VaultIcons.Mic
    AttachKind.SCAN -> VaultIcons.DocumentScanner
    AttachKind.FILE -> VaultIcons.Description
}

/** One way to attach, as the Attach sheet offers it: a tile's word, and what a screen reader says. */
internal data class AttachOption(val source: NoteAddSource, val label: String, val description: String)

internal val ATTACH_OPTIONS = listOf(
    AttachOption(NoteAddSource.CAMERA, "Vault camera", "Photo or video, vault camera"),
    AttachOption(NoteAddSource.GALLERY, "From gallery", "Photo or video, gallery"),
    AttachOption(NoteAddSource.RECORD, "Record", "Record sound"),
    AttachOption(NoteAddSource.SCAN, "Doc scan", "Scan a document"),
    AttachOption(NoteAddSource.FILE, "File", "File from the phone"),
    AttachOption(NoteAddSource.VAULT, "From the vault", "From the vault"),
)

/** What taking off and adding mean: a note links items, it holds no copy. */
internal const val ATTACH_NOTE = "Attachments stay in the vault. Taking one off a note does not delete it."

private fun optionIcon(source: NoteAddSource) = when (source) {
    NoteAddSource.CAMERA -> VaultIcons.PhotoCamera
    NoteAddSource.GALLERY -> VaultIcons.PhotoLibrary
    NoteAddSource.RECORD -> VaultIcons.Mic
    NoteAddSource.SCAN -> VaultIcons.DocumentScanner
    NoteAddSource.FILE -> VaultIcons.Folder
    NoteAddSource.VAULT -> VaultIcons.Shield
}

/**
 * A note's attachments, under its text (P18.10): one card each; the paperclip in the top bar (P26.7) opens a sheet of the
 * ways to add one. ✕ takes an item off the note; it stays in the vault. The list scrolls on its own so a long one
 * never pushes the text away.
 */
@Composable
internal fun NoteAttachmentsSection(
    model: NoteEditorModel,
    host: NoteAttachmentHost,
    showCards: Boolean = true,
    /** P26.7 (M9): the Attach sheet is opened by the paperclip in the editor's top bar, which holds its state. */
    adding: Boolean = false,
    onAdding: (Boolean) -> Unit = {},
) {
    var choosing by remember { mutableStateOf(false) }
    val shown = model.attached()
    // Ember (Android): the attachments are one grouped list, rows 2 dp apart (components.md 7).
    val ember = emberUi()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showCards && shown.isNotEmpty()) {
            Column(
                Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (ember) EmberGroupGap else 8.dp),
            ) {
                for ((index, item) in shown.withIndex()) {
                    val name = host.nameOf(item)
                    AttachmentRow(
                        item, host.gallery, name,
                        onOpen = if (item.mediaType == ItemV2.MEDIA_PHOTO || item.mediaType == ItemV2.MEDIA_VIDEO) ({ host.onOpenMedia(item) }) else null,
                        onRemove = { model.detach(item.id) },
                        pos = groupPos(index, shown.size),
                    )
                }
            }
        }
    }
    if (adding) {
        VaultSheet(onDismiss = { onAdding(false) }, title = "Attach") {
            Column(verticalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp)) {
                for (row in ATTACH_OPTIONS.chunked(3)) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp)) {
                        for (option in row) {
                            AttachTile(option, Modifier.weight(1f).fillMaxHeight()) {
                                onAdding(false)
                                // The list of what is already in the vault is this screen's own sheet; the app starts nothing.
                                if (option.source == NoteAddSource.VAULT) choosing = true else host.onAdd(option.source)
                            }
                        }
                    }
                }
            }
            Text(
                ATTACH_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = if (ember) Ember.colors.textTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            )
        }
    }
    if (choosing) {
        AttachFromVaultSheet(
            items = host.vaultItems(),
            alreadyKept = model.links.toSet(),
            gallery = host.gallery,
            nameOf = host.nameOf,
            onAttach = { ids -> model.attach(ids); choosing = false },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun AttachTile(option: AttachOption, modifier: Modifier, onClick: () -> Unit) {
    if (emberUi()) {
        EmberAttachTile(option, modifier, onClick)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .pressScale()
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerHighest)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = option.description }
            .heightIn(min = 96.dp)
            .padding(horizontal = 6.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(optionIcon(option.source), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(26.dp))
        Text(option.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** Ember's add-sheet tile (components.md 10): `surface2`, 16 dp corners, at least 88 dp, a 24 dp icon over a 15 sp label. */
@Composable
private fun EmberAttachTile(option: AttachOption, modifier: Modifier, onClick: () -> Unit) {
    val c = Ember.colors
    Column(
        modifier
            .emberClickable(EmberShapes.Md, onClick = onClick)
            .background(c.surface2)
            .semantics(mergeDescendants = true) { contentDescription = option.description }
            .heightIn(min = 88.dp)
            .padding(horizontal = 8.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(optionIcon(option.source), contentDescription = null, tint = c.textPrimary, modifier = Modifier.size(24.dp))
        Text(option.label, style = Ember.type.label, color = c.textPrimary, textAlign = TextAlign.Center, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** A small square: the picture of a photo or video, or the kind's icon. */
@Composable
private fun AttachmentTile(item: ItemV2, kind: AttachKind, gallery: GalleryModel<ImageBitmap>, size: Dp) {
    var lease by remember { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
    val picture = kind == AttachKind.PHOTO || kind == AttachKind.VIDEO
    if (picture) {
        DisposableEffect(item.id, item.thumbId) {
            val cancel = gallery.requestThumbnail(item.id) { lease = it }
            onDispose {
                cancel()
                lease?.close()
                lease = null
            }
        }
    }
    // Ember: an 8 dp thumbnail on the placeholder colour (tokens.md "Shape", xs).
    val ember = emberUi()
    Box(
        Modifier.size(size)
            .clip(if (ember) EmberShapes.Xs else RoundedCornerShape(10.dp))
            .background(if (ember) Ember.colors.placeholder else MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val image = lease?.value
        if (picture && image != null) {
            androidx.compose.foundation.Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(iconFor(kind), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AttachmentRow(
    item: ItemV2,
    gallery: GalleryModel<ImageBitmap>,
    name: String,
    onOpen: (() -> Unit)?,
    onRemove: () -> Unit,
    /** Ember: where the row sits in its group, for its corners. */
    pos: GroupPos = GroupPos.Single,
) {
    val kind = Attachments.kindOf(item) ?: return
    if (emberUi()) {
        EmberAttachmentRow(item, kind, gallery, name, onOpen, onRemove, pos)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier).padding(start = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AttachmentTile(item, kind, gallery, 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    kind.label + " · " + Attachments.detailOf(item, kind),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VaultIconButton(onClick = onRemove) {
                Icon(VaultIcons.Close, contentDescription = "Take $name off this note", modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Ember's attachment row (components.md 7): `surface2`, grouped corners, thumbnail, title and `meta`, a quiet ✕. */
@Composable
private fun EmberAttachmentRow(
    item: ItemV2,
    kind: AttachKind,
    gallery: GalleryModel<ImageBitmap>,
    name: String,
    onOpen: (() -> Unit)?,
    onRemove: () -> Unit,
    pos: GroupPos,
) {
    val c = Ember.colors
    val shape = groupShape(pos)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface2)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AttachmentTile(item, kind, gallery, 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(name, style = Ember.type.listTitle, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                kind.label + " · " + Attachments.detailOf(item, kind),
                style = Ember.type.meta,
                color = c.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaultIconButton(onClick = onRemove) {
            Icon(VaultIcons.Close, contentDescription = "Take $name off this note", tint = c.textTertiary, modifier = Modifier.size(20.dp))
        }
    }
}

/** Ember's mark for a picked row (adapting.md "Grid gallery and multi-select"): a 24 dp circle, `inverse` with a tick when on. */
@Composable
private fun EmberPickMark(on: Boolean) {
    val c = Ember.colors
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        if (on) {
            Box(Modifier.size(24.dp).background(c.inverse, CircleShape), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.Check, contentDescription = null, tint = c.onInverse, modifier = Modifier.size(16.dp))
            }
        } else {
            Box(Modifier.size(24.dp).border(1.5.dp, c.toggleOffEdge, CircleShape))
        }
    }
}

/**
 * "From the vault": photos, videos, recordings, scans and files already kept, newest first, to link with a note.
 * Nothing is copied; the note only links the item. What the note already keeps is not offered again.
 */
@Composable
private fun AttachFromVaultSheet(
    items: List<ItemV2>,
    alreadyKept: Set<ObjectId>,
    gallery: GalleryModel<ImageBitmap>,
    nameOf: (ItemV2) -> String,
    onAttach: (List<ObjectId>) -> Unit,
    onDismiss: () -> Unit,
) {
    var kind by remember { mutableStateOf<AttachKind?>(null) }
    val picked: SnapshotStateList<ObjectId> = remember { mutableStateListOf() }
    val shown = remember(items, kind, alreadyKept) {
        Attachments.candidates(items, kind?.let { setOf(it) }).filter { it.id !in alreadyKept }
    }
    VaultSheet(onDismiss = onDismiss, title = "From the vault") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaultChip("All", selected = kind == null, onClick = { kind = null })
            for (k in AttachKind.entries) VaultChip(k.label + "s", selected = kind == k, onClick = { kind = k })
        }
        if (shown.isEmpty()) {
            Text("Nothing to add here.", modifier = Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(vertical = 8.dp)) {
            items(shown, key = { it.id.toHex() }) { item ->
                val k = Attachments.kindOf(item) ?: return@items
                val on = item.id in picked
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = on, role = Role.Checkbox, onClick = { if (on) picked.remove(item.id) else picked.add(item.id) })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (emberUi()) EmberPickMark(on) else Checkbox(checked = on, onCheckedChange = null)
                    Spacer(Modifier.size(12.dp))
                    AttachmentTile(item, k, gallery, 44.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(nameOf(item), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            k.label + " · " + Attachments.detailOf(item, k),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        PrimaryAction(attachCountLabel(picked.size), { onAttach(picked.toList()) }, enabled = picked.isNotEmpty())
        QuietAction("Cancel", onDismiss, Modifier.align(Alignment.CenterHorizontally))
    }
}

/** The sheet's button: "Add", or "Add 3" once some are picked. */
internal fun attachCountLabel(count: Int): String = if (count == 0) "Add" else "Add $count"

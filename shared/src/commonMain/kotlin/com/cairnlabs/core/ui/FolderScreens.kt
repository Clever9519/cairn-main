package com.cairnlabs.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.files.FilesTabModel
import com.cairnlabs.core.files.FolderRow
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberChevron
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberSmallPill
import com.cairnlabs.core.ui.ember.EmberTint
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.GroupPos
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.ember.groupShape as emberGroupShape

/**
 * Folders on the Files tab (P20.4): albums for files (manifest schema 7, Album field 5). The same shapes as albums on
 * Photos (P16.1): a row per folder at the top of the tab, "Move to folder" on a selection, "New folder", and Rename and
 * Delete inside a folder. Deleting a folder keeps its files.
 */
class FolderDialogsState {
    /** "Move to folder" (or "Add to folder" inside one) for these files. */
    var addTo by mutableStateOf<List<ObjectId>?>(null)

    /** "New folder", with these files going into it (empty from the ⋮ menu and the list's own button). */
    var newWith by mutableStateOf<List<ObjectId>?>(null)

    var renaming by mutableStateOf<Album?>(null)
    var deleting by mutableStateOf<Album?>(null)
}

/** "Move to folder" at the top of the tab (the files leave the list), "Add to folder" inside a folder (they stay). */
internal fun folderMoveLabel(inFolder: Boolean, count: Int): String {
    val verb = if (inFolder) "Add" else "Move"
    return if (count <= 1) "$verb to folder" else "$verb $count to folder"
}

/* ---- Rows that read as one card (P21.7) ---- */

private val GROUP_END = 20.dp
private val GROUP_JOINT = 4.dp

/** The top and bottom corners of row [index] of [count]: round where the group ends, nearly square where rows meet. */
internal fun groupCorners(index: Int, count: Int): Pair<Dp, Dp> =
    (if (index == 0) GROUP_END else GROUP_JOINT) to (if (index == count - 1) GROUP_END else GROUP_JOINT)

/** The shape of row [index] of [count] in a lazy list whose rows, 2 dp apart, read as one card. */
internal fun groupShape(index: Int, count: Int): Shape {
    val (top, bottom) = groupCorners(index, count)
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** "Folders" over the folder rows, with the button that makes one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoldersHeader(onNew: () -> Unit, modifier: Modifier = Modifier, count: Int? = null) {
    if (emberUi()) {
        // Ember: the section title with its count, and a small outlined pill; with large text the pill wraps under it.
        FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            EmberLibraryHeader("Folders", count)
            EmberSmallPill("New folder", onNew, Modifier.padding(top = 12.dp))
        }
        return
    }
    // With large text the button moves under the label instead of squeezing it.
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        GroupLabel("Folders")
        // Dropped by what the label has above it less what it has below, so the two share a middle line.
        VaultChip("New folder", selected = false, onClick = onNew, icon = VaultIcons.Add, modifier = Modifier.padding(top = 14.dp))
    }
}

@Composable
internal fun FolderRowCard(row: FolderRow, shape: Shape, onClick: () -> Unit, modifier: Modifier = Modifier, pos: GroupPos = GroupPos.Single) {
    if (emberUi()) {
        EmberFolderRow(row, pos, onClick, modifier)
        return
    }
    Surface(shape = shape, modifier = modifier.fillMaxWidth()) {
        // P26.6 (M7): a starter folder keeps its own icon and tint (known by its name); the rest are the orange folder.
        val starter = com.cairnlabs.core.files.StarterFolders.of(row.folder)
        ListRow(
            row.folder.name,
            icon = starter?.let(::starterIcon) ?: VaultIcons.Folder,
            tone = starter?.let(::starterTone) ?: Tone.INFO,
            detail = countOf(row.count, "file"),
            end = RowEnd.Chevron,
            onClick = onClick,
        )
    }
}

/* ---- Ember (Android only): grouped rows, section titles and tints shared by Audio and Files ---- */

/**
 * Ember: one row of a grouped list (components.md 7): surface1, 16 dp outer corners and 4 dp where rows meet, stacked
 * 2 dp apart by the list. [selected] fills it with surface4, as a picked row.
 */
@Composable
internal fun EmberLibraryCard(
    pos: GroupPos,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    /** The whole card shrinks a little while pressed (Ember's press); off where the card holds controls of its own. */
    pressable: Boolean = true,
    content: @Composable () -> Unit,
) {
    val c = Ember.colors
    val fill by animateColorAsState(if (selected) c.surface4 else c.surface1, EmberMotion.quick(), label = "row fill")
    Box(modifier.fillMaxWidth().emberPress(enabled = pressable, pressed = 0.98f).clip(emberGroupShape(pos)).background(fill)) { content() }
}

/**
 * Ember: a section title with its count in tertiary grey ("Today 3"), on the list's 16 dp keyline. The list puts
 * 2 dp between items, so this is 24 dp under what is above it and 12 dp over its rows.
 */
@Composable
internal fun EmberLibraryHeader(
    title: String,
    count: Int? = null,
    modifier: Modifier = Modifier,
    /** The filter button, at the end of the first header. */
    end: (@Composable () -> Unit)? = null,
) {
    if (end != null) {
        // The filter button at the end, and the words in the middle of its height.
        Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            LibraryHeaderWords(title, count, Modifier.weight(1f).padding(end = 12.dp))
            end()
        }
    } else {
        LibraryHeaderWords(title, count, modifier.padding(top = 22.dp, bottom = 10.dp))
    }
}

@Composable
private fun LibraryHeaderWords(title: String, count: Int?, modifier: Modifier) {
    val c = Ember.colors
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        Text(title, style = Ember.type.sectionTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(count.toString(), style = Ember.type.count.copy(fontFeatureSettings = "tnum"), color = c.textTertiary, modifier = Modifier.padding(bottom = 1.dp))
        }
    }
}

/** Ember: a starter folder's tint circle, as its row's tone (yellow ID card, pink heart, green cash, blue briefcase). */
@Composable
internal fun emberStarterTint(starter: com.cairnlabs.core.files.StarterFolder): EmberTint {
    val c = Ember.colors
    return when (starter) {
        com.cairnlabs.core.files.StarterFolder.IDS -> c.tints.amber
        com.cairnlabs.core.files.StarterFolder.HEALTH -> EmberTint(c.danger.copy(alpha = 0.16f), c.danger)
        com.cairnlabs.core.files.StarterFolder.MONEY -> c.tints.green
        com.cairnlabs.core.files.StarterFolder.WORK -> c.tints.blue
    }
}

/** Ember: a folder as a grouped row: its tinted circle, name, count and a chevron (it opens inside the tab). */
@Composable
private fun EmberFolderRow(row: FolderRow, pos: GroupPos, onClick: () -> Unit, modifier: Modifier) {
    val c = Ember.colors
    val starter = com.cairnlabs.core.files.StarterFolders.of(row.folder)
    EmberLibraryCard(pos, modifier) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 72.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EmberTintCircle(starter?.let(::starterIcon) ?: VaultIcons.Folder, starter?.let { emberStarterTint(it) } ?: c.tints.coral)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(row.folder.name, style = Ember.type.listTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(countOf(row.count, "file"), style = Ember.type.meta, color = c.textSecondary, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(12.dp))
            EmberChevron()
        }
    }
}

@Composable
internal fun FolderDialogs(state: FolderDialogsState, tab: FilesTabModel) {
    val library = tab.library
    state.addTo?.let { ids ->
        VaultSheet(onDismiss = { state.addTo = null }, title = folderMoveLabel(inFolder = library.openFolderId != null, ids.size)) {
            AlbumChoice(VaultIcons.Add, "New folder") {
                state.addTo = null
                state.newWith = ids
            }
            for (f in library.folders) {
                if (f.folder.id == library.openFolderId) continue
                AlbumChoice(VaultIcons.Folder, f.folder.name, countOf(f.count, "file")) {
                    state.addTo = null
                    tab.addToFolder(f.folder.id, ids)
                }
            }
            QuietAction("Cancel", { state.addTo = null }, Modifier.align(Alignment.CenterHorizontally))
        }
    }
    state.newWith?.let { ids ->
        AlbumNameDialog(
            title = "New folder",
            confirmLabel = if (ids.isEmpty()) "Create" else "Create and add",
            onConfirm = { name -> tab.createFolder(name, ids).also { if (it == null) state.newWith = null } },
            onDismiss = { state.newWith = null },
            noun = "folder",
            ideas = com.cairnlabs.core.files.StarterFolders.IDEAS,
        )
    }
    state.renaming?.let { folder ->
        AlbumNameDialog(
            title = "Rename folder",
            confirmLabel = "Rename",
            initial = folder.name,
            onConfirm = { name -> tab.renameFolder(folder.id, name).also { if (it == null) state.renaming = null } },
            onDismiss = { state.renaming = null },
            noun = "folder",
        )
    }
    state.deleting?.let { folder ->
        VaultDialog(
            title = "Delete the folder “${folder.name}”?",
            onDismiss = { state.deleting = null },
            confirm = DialogAction(
                "Delete folder",
                {
                    state.deleting = null
                    tab.deleteFolder(folder.id)
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Cancel", { state.deleting = null }),
            text = "Only the folder goes. Its files go back to the main list, unless they are in another folder.",
            icon = VaultIcons.Delete,
            tone = Tone.ERROR,
        )
    }
}

package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.files.FilesTabModel
import com.cairnlabs.core.files.FolderRow
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.ui.theme.VaultIcons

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
internal fun FoldersHeader(onNew: () -> Unit, modifier: Modifier = Modifier) {
    // With large text the button moves under the label instead of squeezing it.
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        GroupLabel("Folders")
        // Dropped by what the label has above it less what it has below, so the two share a middle line.
        VaultChip("New folder", selected = false, onClick = onNew, icon = VaultIcons.Add, modifier = Modifier.padding(top = 14.dp))
    }
}

@Composable
internal fun FolderRowCard(row: FolderRow, shape: Shape, onClick: () -> Unit, modifier: Modifier = Modifier) {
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

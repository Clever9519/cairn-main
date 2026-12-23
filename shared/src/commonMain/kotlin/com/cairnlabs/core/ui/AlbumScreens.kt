package com.cairnlabs.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.AlbumTile
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.theme.LARGE_TEXT
import com.cairnlabs.core.ui.theme.TILE_PRESSED_SCALE
import com.cairnlabs.core.ui.theme.TILE_PRESS_DELAY_MS
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular

/**
 * Wraps a text field so the keyboard does not learn what is typed (P16.1):
 * album names live only in the encrypted manifest, and a keyboard that learns
 * words would keep them in its own dictionary. On Android this sets
 * `IME_FLAG_NO_PERSONALIZED_LEARNING`; a keyboard may still ignore it.
 */
@Composable
internal expect fun NoKeyboardLearning(content: @Composable () -> Unit)

/**
 * The album row above the main grid (P16.1; albums rework; P21.5): an "Albums" label with a New
 * button, then each album, newest first. With no albums, one grey line says what they are for.
 * Covers are plaintext: nothing here cascades in or animates out.
 */
@Composable
internal fun AlbumRow(
    model: GalleryModel<ImageBitmap>,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = GRID_INSET), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "ALBUMS",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = "Albums"
                    heading()
                },
            )
            VaultChip(
                "New album",
                selected = false,
                onClick = onNew,
                icon = VaultIcons.Add,
                enabled = !model.albumBusy,
                modifier = Modifier.semantics { contentDescription = "New album" },
            )
        }
        // P26.6 (H4): the "Make an album…" help line is gone; with no albums this row is not drawn at all.
        if (model.albums.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = GRID_INSET, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(model.albums, key = { it.album.id.toHex() }) { tile ->
                    AlbumCard(tile, model, onOpen = { model.openAlbum(tile.album.id) })
                }
            }
        }
        Spacer(Modifier.size(10.dp))
    }
}

private val CARD_WIDTH = 104.dp

@Composable
private fun AlbumCard(tile: AlbumTile, model: GalleryModel<ImageBitmap>, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    // Rounded only at the top, with the cover: a round corner at the bottom would cut the count under it.
    val card = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    // With large text the card widens and the name takes two lines.
    val width = if (largeText()) CARD_WIDTH * LARGE_TEXT else CARD_WIDTH
    Column(Modifier.width(width).pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE).clip(card).clickable(onClick = onOpen)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(scheme.surfaceContainerHigh)
                .border(1.dp, scheme.outlineVariant, shape),
            contentAlignment = Alignment.Center,
        ) {
            val cover = tile.cover
            if (cover?.thumbId != null) {
                CoverImage(cover.id, cover.thumbId, model)
            } else {
                Icon(VaultIcons.PhotoLibrary, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
            }
        }
        Text(
            tile.album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = if (largeText()) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp),
        )
        Text(
            itemCount(tile.count),
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp),
        )
    }
}

/** The cover's thumbnail, leased while on screen like a grid tile's (a lock wipes it). */
@Composable
private fun CoverImage(id: ObjectId, thumbId: ObjectId, model: GalleryModel<ImageBitmap>) {
    var lease by remember { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
    DisposableEffect(id, thumbId) {
        val cancel = model.requestThumbnail(id) { lease = it }
        onDispose {
            cancel()
            lease?.close()
            lease = null
        }
    }
    lease?.value?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
}

internal fun itemCount(n: Int): String = if (n == 1) "1 item" else "$n items"

/**
 * The line under the title on the Photos tab. [shown] is what the grid holds, [inScope] what it
 * could hold before the filter, [inAlbums] the photos and videos in albums. Browsing loose items
 * ([looseOnly]) with albums holding some adds "· 40 in albums".
 */
internal fun gallerySubtitle(shown: Int, inScope: Int, inAlbums: Int, filterActive: Boolean, looseOnly: Boolean, selecting: Boolean): String = when {
    selecting -> "Tap to add or remove"
    filterActive -> "$shown of ${itemCount(inScope)}"
    looseOnly && inAlbums > 0 -> "${itemCount(shown)} · $inAlbums in albums"
    else -> itemCount(shown)
}

/** Inside an album with nothing in it. Camera and Import float below, and both save into it (P23.6). */
@Composable
internal fun EmptyAlbum() {
    StepColumn {
        Spacer(Modifier.size(24.dp))
        EmptyState(
            CatPose.Peeking(),
            EMPTY_ALBUM_TITLE,
            body = EMPTY_ALBUM_BODY,
            bubble = VaultIcons.PhotoLibrary,
        )
    }
}

internal const val EMPTY_ALBUM_TITLE = "Nothing in this album yet"
internal const val EMPTY_ALBUM_BODY = "Take photos into it, or bring some in from your gallery. They stay out of your gallery."

/**
 * Asks for an album name (P16.1): new or renamed. [onConfirm] gets the text
 * as typed and returns why it cannot be used, or null if it was taken. The
 * field stops at [AlbumNames.MAX_LENGTH] characters.
 */
@Composable
internal fun AlbumNameDialog(
    title: String,
    confirmLabel: String,
    initial: String = "",
    onConfirm: (String) -> AlbumNames.Problem?,
    onDismiss: () -> Unit,
    /** "album", or "folder" on the Files tab (P20.4). */
    noun: String = "album",
    /** Names to fill in with one tap (P23.6: New folder). */
    ideas: List<String> = emptyList(),
) {
    var name by remember { mutableStateOf(initial) }
    var problem by remember { mutableStateOf<AlbumNames.Problem?>(null) }
    val focus = remember { FocusRequester() }
    fun submit() {
        problem = onConfirm(name)
    }
    VaultDialog(
        title = title,
        onDismiss = onDismiss,
        confirm = DialogAction(confirmLabel, ::submit, DialogStyle.FILLED),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = AlbumNames.clip(it.replace('\n', ' '))
                    problem = null
                },
                singleLine = true,
                label = { Text("Name") },
                isError = problem != null,
                supportingText = {
                    Row(Modifier.fillMaxWidth()) {
                        Text(problem?.let { AlbumNames.message(it, noun) } ?: "Only on this phone, encrypted.", Modifier.weight(1f))
                        Text("${AlbumNames.length(name)}/${AlbumNames.MAX_LENGTH}")
                    }
                },
                shape = MaterialTheme.shapes.small,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        if (ideas.isNotEmpty()) {
            Text("Ideas", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (idea in ideas) {
                    VaultChip(idea, selected = name == idea, onClick = {
                        name = idea
                        problem = null
                    })
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * "Move to album" on the main grid (the items leave it), "Add to album" inside an album (they stay).
 * [count] 1 gives the menu entry and the one-item dialog title; more gives "Move 3 to album".
 */
internal fun moveLabel(inAlbum: Boolean, count: Int): String {
    val verb = if (inAlbum) "Add" else "Move"
    return if (count == 1) "$verb to album" else "$verb $count to album"
}

/** "Move to album" or "Add to album" (by [move]): every album except [exclude] (the one open), and "New album". */
@Composable
internal fun AddToAlbumDialog(
    albums: List<AlbumTile>,
    exclude: ObjectId?,
    count: Int,
    move: Boolean,
    onPick: (Album) -> Unit,
    onNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    VaultSheet(onDismiss = onDismiss, title = moveLabel(inAlbum = !move, count = count)) {
        AlbumChoice(VaultIcons.Add, "New album", onClick = onNew)
        for (tile in albums) {
            if (tile.album.id == exclude) continue
            AlbumChoice(VaultIcons.PhotoLibrary, tile.album.name, itemCount(tile.count)) { onPick(tile.album) }
        }
        QuietAction("Cancel", onDismiss, Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
internal fun AlbumChoice(icon: ImageVector, name: String, detail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, Tone.INFO, size = 48.dp)
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DeleteAlbumDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    VaultDialog(
        title = "Delete the album “$name”?",
        onDismiss = onDismiss,
        confirm = DialogAction("Delete album", onConfirm, DialogStyle.DANGER),
        dismiss = DialogAction("Cancel", onDismiss),
        text = "Only the album goes. Its photos and videos go back to the main gallery, unless they are in another album.",
        icon = VaultIcons.Delete,
        tone = Tone.ERROR,
    )
}

/** A "more" button with a menu of [entries] (label to action); entries with a null action are left out. */
@Composable
internal fun MoreMenu(
    entries: List<Pair<String, (() -> Unit)?>>,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        VaultIconButton(onClick = { open = true }, enabled = enabled) {
            if (tint == Color.Unspecified) {
                Icon(VaultIcons.MoreVert, contentDescription = "More")
            } else {
                Icon(VaultIcons.MoreVert, contentDescription = "More", tint = tint)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((label, action) in entries) {
                if (action == null) continue
                DropdownMenuItem(text = { Text(label) }, onClick = {
                    open = false
                    action()
                })
            }
        }
    }
}

/**
 * The album actions a screen offers on [ids] (P16.1), with the dialogs they
 * open. Shared by the gallery's selection bar and the viewer. [state] holds
 * which dialog is up.
 */
class AlbumActionsState {
    var addTo by mutableStateOf<List<ObjectId>?>(null)
    var newWith by mutableStateOf<List<ObjectId>?>(null)
}

@Composable
internal fun AlbumActionDialogs(state: AlbumActionsState, model: GalleryModel<ImageBitmap>, onAdded: () -> Unit = {}) {
    state.addTo?.let { ids ->
        AddToAlbumDialog(
            albums = model.albums,
            exclude = model.openAlbumId,
            count = ids.size,
            move = model.looseOnly,
            onPick = { album ->
                state.addTo = null
                model.addToAlbum(album.id, ids) { if (it) onAdded() }
            },
            onNew = {
                state.addTo = null
                state.newWith = ids
            },
            onDismiss = { state.addTo = null },
        )
    }
    state.newWith?.let { ids ->
        AlbumNameDialog(
            title = "New album",
            confirmLabel = if (ids.isEmpty()) "Create" else "Create and add",
            onConfirm = { name ->
                model.createAlbum(name, ids) { if (it != null && ids.isNotEmpty()) onAdded() }.also {
                    if (it == null) state.newWith = null
                }
            },
            onDismiss = { state.newWith = null },
        )
    }
}

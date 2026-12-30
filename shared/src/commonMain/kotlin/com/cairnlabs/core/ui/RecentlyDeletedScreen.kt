package com.cairnlabs.core.ui

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.ui.ember.EmberBarButtons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.RecentlyDeleted
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.ui.theme.TILE_PRESSED_SCALE
import com.cairnlabs.core.ui.theme.TILE_PRESS_DELAY_MS
import com.cairnlabs.core.ui.theme.VaultDark
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberDangerText
import com.cairnlabs.core.ui.ember.EmberDarkColors
import com.cairnlabs.core.ui.ember.EmberEmptyState
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi

/** The line under the title, and in the confirmations: what Recently deleted is, said plainly. */
internal const val KEPT_FOR_30_DAYS = "Kept for 30 days, then deleted for good. Delete now to remove at once."

/**
 * Recently deleted (P16.2): everything deleted in the last 30 days, every kind
 * in one grid, newest deletion first. A tap on a photo or video opens it
 * read only ([onOpen] gets its place among the photos and videos); a tap on
 * anything else, or a long press, selects. Restore and Delete now, in the bar
 * at the bottom (P21.8a), work on the selection; Empty (⋮) deletes everything
 * for good.
 */
@Composable
fun RecentlyDeletedScreen(
    model: RecentlyDeletedModel<ImageBitmap>,
    onBack: () -> Unit,
    onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** P22.4: where the tiles are, for the viewer's flight; the tile of the item in the viewer is not drawn. */
    tiles: TileSpots? = null,
) {
    var confirmDeleteNow by remember { mutableStateOf(false) }
    val grid = rememberLazyGridState()
    // What the question counted, held from the tap: a sync can bring more in here while it is up.
    var confirmEmpty by remember { mutableStateOf<Set<ObjectId>?>(null) }
    val items = model.items
    val selecting = model.selection.isNotEmpty()
    // Ember (Android): the A: grid look (2 dp gaps), an Ember empty state, and a floating selection pill whose
    // destructive action is danger text. Nothing here cascades or cross-fades: the tiles are the vault's own items.
    val ember = emberUi()
    val reduced = emberReduced()
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        TopAppBar(
            title = { Text(if (selecting) "${model.selection.size} selected" else "Recently deleted") },
            navigationIcon = { EmberBarButtons {
                if (selecting) {
                    VaultIconButton(onClick = model::clearSelection) { Icon(VaultIcons.Close, contentDescription = "Clear selection") }
                } else {
                    VaultIconButton(onClick = onBack) { Icon(VaultIcons.ArrowBack, contentDescription = "Back") }
                }
            }},
            actions = { EmberBarButtons {
                if (!selecting) {
                    MoreMenu(
                        enabled = items.isNotEmpty() && !model.busy,
                        entries = listOf("Empty" to { confirmEmpty = items.mapTo(HashSet()) { it.id } }),
                    )
                }
            }},
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (items.isEmpty()) {
                StepColumn(centerVertically = true) {
                    if (ember) {
                        EmberEmptyState(VaultIcons.Delete, "Nothing here", pose = CatPose.Mood(CatMood.ASLEEP), body = "Deleted items wait here for 30 days.", tint = Ember.colors.tints.amber)
                    } else {
                        EmptyState(CatPose.Asleep, "Nothing here", body = "Deleted items wait here for 30 days.", bubble = VaultIcons.Delete)
                    }
                }
            } else {
                // With large text the tiles grow, so each still has room to say its days left.
                val tileMin = deletedTileMin(LocalDensity.current.fontScale).dp
                if (tiles != null) {
                    DisposableEffect(tiles, grid) {
                        tiles.attach(grid)
                        onDispose { tiles.detach(grid) }
                    }
                    // The cards above the tiles: what this page keeps, and a failure, if there is one.
                    val leading = if (model.failures > 0) 2 else 1
                    SideEffect { tiles.indexOf = { id -> items.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { it + leading } } }
                }
                LazyVerticalGrid(
                    state = grid,
                    // Ember (Android): the Photos grid's even columns, growing with the text size as before.
                    columns = if (emberUi()) EqualCells(minSize = tileMin * (88f / 108f)) else GridCells.Adaptive(minSize = tileMin),
                    contentPadding = if (ember) PaddingValues(start = 2.dp, end = 2.dp, bottom = 32.dp) else PaddingValues(start = 3.dp, end = 3.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (ember) 2.dp else 3.dp),
                    verticalArrangement = Arrangement.spacedBy(if (ember) 2.dp else 3.dp),
                    // The selection bar below keeps clear of the navigation bar itself.
                    modifier = Modifier.fillMaxSize().then(if (selecting) Modifier else Modifier.navigationBarsPadding()).then(
                        // The grid ends above the navigation bar and the selection bar, so nothing covers its bottom.
                        if (tiles != null) Modifier.onGloballyPositioned { tiles.placed(it, 0f) } else Modifier,
                    ),
                ) {
                    item(key = "about", span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.padding(horizontal = if (ember) 16.dp else 14.dp, vertical = if (ember) 12.dp else 8.dp),
                            verticalArrangement = Arrangement.spacedBy(if (ember) 4.dp else 6.dp),
                        ) {
                            Text(
                                KEPT_FOR_30_DAYS,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                deletedCountLine(items.size),
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = if (ember) Ember.colors.textTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (model.failures > 0) {
                        item(key = "failures", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                "${model.failures} could not be changed. Try again.",
                                tone = Tone.ERROR,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            )
                        }
                    }
                    items(items, key = { it.id.toHex() }) { item ->
                        DeletedTile(
                            item = item,
                            model = model,
                            selected = item.id in model.selection,
                            selecting = selecting,
                            tiles = tiles,
                            onOpen = { model.viewable.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }?.let(onOpen) ?: model.toggle(item.id) },
                        )
                    }
                }
            }
        }
        if (ember) {
            // Rises in from the bottom edge; it leaves at once, with the selection.
            AnimatedVisibility(visible = selecting, enter = EmberMotion.riseUp(reduced), exit = ExitTransition.None) {
                EmberDeletedSelectionBar(
                    enabled = !model.busy,
                    onRestore = { model.restoreSelected() },
                    onDelete = { confirmDeleteNow = true },
                )
            }
        } else if (selecting) {
            DeletedSelectionBar(
                enabled = !model.busy,
                onRestore = { model.restoreSelected() },
                onDelete = { confirmDeleteNow = true },
            )
        }
    }

    if (confirmDeleteNow) {
        val n = model.selection.size
        DeleteForGoodDialog(
            title = if (n == 1) "Delete 1 item now?" else "Delete $n items now?",
            text = deleteNowText(n),
            onConfirm = {
                confirmDeleteNow = false
                model.deleteNowSelected()
            },
            onDismiss = { confirmDeleteNow = false },
        )
    }
    confirmEmpty?.let { asked ->
        val n = items.count { it.id in asked }
        DeleteForGoodDialog(
            title = "Empty Recently deleted?",
            text = emptyRecentlyDeletedText(n),
            confirmLabel = "Empty",
            onConfirm = {
                confirmEmpty = null
                model.empty(asked)
            },
            onDismiss = { confirmEmpty = null },
        )
    }
}

/** What the selection can do, at the bottom: bring it back, or delete it for good (which asks first). */
@Composable
private fun DeletedSelectionBar(enabled: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TonalAction("Restore", onRestore, Modifier.weight(1f), enabled = enabled)
            DangerAction("Delete now", onDelete, Modifier.weight(1f), enabled = enabled)
        }
    }
}

/**
 * Ember's selection actions (adapting.md "Grid gallery and multi-select", components.md 35): one floating pill over
 * the canvas, Restore in primary text and Delete now as danger text, never two equal pills. Delete now still asks.
 */
@Composable
private fun EmberDeletedSelectionBar(enabled: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .emberFloating(CircleShape, c.chrome)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).emberClickable(CircleShape, enabled = enabled, onClick = onRestore),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Restore",
                style = Ember.type.label.copy(fontSize = Ember.type.body.fontSize),
                color = if (enabled) c.textPrimary else c.textDisabled,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        EmberDangerText("Delete now", onDelete, Modifier.weight(1f), enabled = enabled)
    }
}

@Composable
private fun DeletedTile(
    item: ItemV2,
    model: RecentlyDeletedModel<ImageBitmap>,
    selected: Boolean,
    selecting: Boolean,
    onOpen: () -> Unit,
    tiles: TilePlaces? = null,
) {
    val picture = item.mediaType == ItemV2.MEDIA_PHOTO || item.mediaType == ItemV2.MEDIA_VIDEO
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, model, wanted = picture)
    val haptic = LocalHapticFeedback.current
    val daysLeft = RecentlyDeleted.daysLeft(item.deletedAt, model.now())
    val label = kindName(item)
    val ember = emberUi()
    // As on the Photos grid (P21.5): a selected tile draws in and rounds its corners (Ember: to 0.92, adapting.md).
    val scale by animateFloatAsState(if (selected) (if (ember) 0.92f else 0.86f) else 1f, VaultMotion.move(), label = "tile scale")
    val corner by animateDpAsState(if (selected) 18.dp else 4.dp, VaultMotion.move(), label = "tile corner")
    Box(
        Modifier
            .aspectRatio(1f)
            .semantics {
                contentDescription = "$label, ${daysLeftText(daysLeft)}"
                if (selecting) this.selected = selected
            }
            .pointerInput(item.id) {
                detectTapGestures(
                    onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        model.toggle(item.id)
                    },
                    onTap = { if (selecting) model.toggle(item.id) else onOpen() },
                )
            }
            // Outside the tile's own selection scale, so the two multiply.
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    // P22.4: its photo or video is in the viewer or flying.
                    alpha = if (tiles != null && tiles.hiddenId == item.id) 0f else 1f
                }
                .clip(RoundedCornerShape(corner))
                .background(if (ember) Ember.colors.placeholder else MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            val image = thumbnail.image
            if (picture && image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(kindIcon(item), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                    if (!picture) {
                        Text(
                            label,
                            style = if (ember) Ember.type.caption else MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            if (item.mediaType == ItemV2.MEDIA_VIDEO) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VaultIcons.PlayArrowFilled, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
            // How long it has left; rose once it is nearly gone. Fixed colours: it sits on any picture.
            val soon = deletedSoon(daysLeft)
            // Ember: status is coloured text, never a fill (components.md 17): the dark theme's danger on the same dark pill.
            val soonInk = if (ember) EmberDarkColors.danger else VaultDark.onError
            val soonFill = if (ember) Color.Black.copy(alpha = 0.6f) else VaultDark.error
            Text(
                daysLeftText(daysLeft),
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp).tabular(),
                color = if (soon) soonInk else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .background(if (soon) soonFill else Color.Black.copy(alpha = 0.6f), CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = selecting,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.TopStart).padding(7.dp),
        ) {
            if (selected) {
                // Ember: the check circle is the inverse of the canvas, not coral (adapting.md "Grid gallery").
                val fill = if (ember) Ember.colors.inverse else MaterialTheme.colorScheme.primary
                val tick = if (ember) Ember.colors.onInverse else MaterialTheme.colorScheme.onPrimary
                Box(Modifier.size(24.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(VaultIcons.Check, contentDescription = null, tint = tick, modifier = Modifier.size(18.dp))
                }
            } else {
                Box(Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.25f), CircleShape).border(2.dp, Color.White, CircleShape))
            }
        }
    }
}

internal fun daysLeftText(days: Int): String = if (days == 1) "1 day left" else "$days days left"

/** The smallest tile in dp: the Photos grid's 108, growing with the text size up to half as much again. */
internal fun deletedTileMin(fontScale: Float): Float = 108f * fontScale.coerceIn(1f, 1.5f)

/** The last days, when a tile's time left turns rose. */
internal const val DELETED_SOON_DAYS = 3

internal fun deletedSoon(daysLeft: Int): Boolean = daysLeft <= DELETED_SOON_DAYS

/** Over the grid: how many there are, and how to pick them. */
internal fun deletedCountLine(count: Int): String = "${countOf(count, "item")} · Press and hold to select"

/** What "Empty" asks, here and on the storage page: the count, and that it cannot be undone. */
/** "Delete now" on a selection: one item is "It", more are "They". */
internal fun deleteNowText(count: Int): String =
    (if (count == 1) "It is" else "They are") + " deleted for good. This cannot be undone."

internal fun emptyRecentlyDeletedText(count: Int): String =
    (if (count == 1) "1 item is" else "$count items are") + " deleted for good. This cannot be undone."

private fun kindIcon(item: ItemV2): ImageVector = when (item.mediaType) {
    ItemV2.MEDIA_VIDEO -> VaultIcons.Videocam
    ItemV2.MEDIA_AUDIO -> VaultIcons.GraphicEq
    ItemV2.MEDIA_NOTE -> VaultIcons.StickyNote
    ItemV2.MEDIA_FILE -> VaultIcons.Description
    ItemV2.MEDIA_PHOTO -> VaultIcons.Image
    else -> VaultIcons.Memory
}

/** What a tile says for an item that has no picture: its title or file name, or its kind. */
private fun kindName(item: ItemV2): String = when (item.mediaType) {
    ItemV2.MEDIA_VIDEO -> "Video"
    ItemV2.MEDIA_AUDIO -> "Recording"
    ItemV2.MEDIA_NOTE -> item.title.ifBlank { "Note" }
    ItemV2.MEDIA_FILE -> displayName(item.originalName)
    ItemV2.MEDIA_PHOTO -> "Photo"
    else -> "Item"
}

/** The confirmation for a delete for good from Recently deleted: rose, with the count and that it cannot be undone. */
@Composable
internal fun DeleteForGoodDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    text: String = "They are deleted for good. This cannot be undone.",
    confirmLabel: String = "Delete",
) {
    VaultDialog(
        title = title,
        onDismiss = onDismiss,
        confirm = DialogAction(confirmLabel, onConfirm, DialogStyle.DANGER),
        dismiss = DialogAction("Cancel", onDismiss),
        text = text,
        icon = VaultIcons.DeleteForever,
        tone = Tone.ERROR,
    )
}

/**
 * From this many items a delete asks first (P26.7, audit M1, D4): one to four go to Recently deleted at once, with the
 * Undo bar and the 30 days as the protection, so there is no dialog whose verb differs from the button that opened it.
 * The dialog's button says **Delete**, as the one that opened it did. Inside an album it always asks (P26.8 review).
 */
internal const val DELETE_CONFIRM_FROM = 5

internal fun needsDeleteConfirm(count: Int): Boolean = count >= DELETE_CONFIRM_FROM

/**
 * The confirmation before a delete (P16.2): the item goes to Recently deleted, not out of the vault. Since P26.7 it
 * shows for five items or more, and inside an album.
 */
@Composable
internal fun MoveToRecentlyDeletedDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit, extra: String? = null, removeFromAlbum: (() -> Unit)? = null, removeLabel: String = REMOVE_FROM_ALBUM) {
    VaultDialog(
        title = title,
        onDismiss = onDismiss,
        confirm = DialogAction("Delete", onConfirm, DialogStyle.DANGER),
        dismiss = DialogAction("Cancel", onDismiss),
        text = listOfNotNull(
            "Kept in Recently deleted for 30 days.",
            extra,
        ).joinToString("\n\n"),
        icon = VaultIcons.Delete,
        tone = Tone.ERROR,
        extra = removeFromAlbum?.let { DialogAction(removeLabel, it) },
    )
}

internal const val REMOVE_FROM_ALBUM = "Remove from album"

/** In a delete question asked inside an album: how to keep the photo and only take it out. [label]: "Remove from album", or "Not in Dogs". */
internal fun onlyTakeOut(count: Int, label: String): String = "To only take ${if (count == 1) "it" else "them"} out of this album, use $label."

/** "Delete 12 items?" (P26.7, M1). */
internal fun moveTitle(count: Int): String =
    if (count == 1) "Delete 1 item?" else "Delete $count items?"

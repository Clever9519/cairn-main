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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.AlbumTile
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.RowAlbum
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.LARGE_TEXT
import com.cairnlabs.core.ui.theme.TILE_PRESSED_SCALE
import com.cairnlabs.core.ui.theme.TILE_PRESS_DELAY_MS
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberUi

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
 * button, then each album, newest first, then the people and categories the Smart features made ([GalleryModel.row]).
 * Covers are plaintext: nothing here cascades in or animates out.
 */
@Composable
internal fun AlbumRow(
    model: GalleryModel<ImageBitmap>,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    if (emberUi()) {
        EmberAlbumRow(model, onNew, modifier)
        return
    }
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
        if (model.row.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = GRID_INSET, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(model.row, key = { it.key }) { tile ->
                    AlbumCard(tile, model, onOpen = { model.openAlbum(tile) })
                }
            }
        }
        Spacer(Modifier.size(10.dp))
    }
}

private val CARD_WIDTH = 104.dp
private val EMBER_CARD_WIDTH = 104.dp

/** Where the two folders of Ember's album row lead, and how a face's picture is made. */
internal class SmartFolders(
    val crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    val onPeople: () -> Unit,
    val onCategories: () -> Unit,
)

internal val LocalSmartFolders = staticCompositionLocalOf<SmartFolders?> { null }

/**
 * Ember's album row (components.md 5 "Recents carousel", 7; Owner 2026-12-27): People and Categories as two folders,
 * the owner's own albums, and "New album" at the end. A picture and a name each, no numbers. An album's card is a
 * container-transform origin: its grid grows out of it ([EmberKeys.album]).
 */
@Composable
private fun EmberAlbumRow(model: GalleryModel<ImageBitmap>, onNew: () -> Unit, modifier: Modifier) {
    val folders = model.folders
    val smart = LocalSmartFolders.current
    Column(modifier) {
        Text(
            "Albums",
            style = Ember.type.sectionTitle,
            color = Ember.colors.textPrimary,
            modifier = Modifier.padding(start = GRID_INSET + 3.dp, end = GRID_INSET, top = 8.dp, bottom = 8.dp).semantics { heading() },
        )
        LazyRow(
            contentPadding = PaddingValues(start = GRID_INSET + 3.dp, end = GRID_INSET + 3.dp, top = 0.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (smart != null && folders.people.isNotEmpty()) item(key = "folder-people") {
                FolderCard(PeopleText.TITLE, smart.onPeople, folders.people) { person ->
                    Box(Modifier.fillMaxSize().clip(CircleShape).background(Ember.colors.surface4), contentAlignment = Alignment.Center) {
                        PersonFace(person, smart.crop, mark = 20.dp)
                    }
                }
            }
            if (smart != null && folders.categories.isNotEmpty()) item(key = "folder-categories") {
                FolderCard(SmartText.CATEGORIES, smart.onCategories, folders.categories) { photo ->
                    Box(Modifier.fillMaxSize().clip(FOLDER_PICTURE).background(Ember.colors.placeholder)) {
                        photo.thumbId?.let { CoverImage(photo.id, it, model) }
                    }
                }
            }
            items(model.row.filter { !it.smart }, key = { it.key }) { tile ->
                EmberAlbumCard(tile, model, onOpen = { model.openAlbum(tile) })
            }
            item(key = "new-album") { NewAlbumCard(onNew, enabled = !model.albumBusy) }
        }
        Spacer(Modifier.size(2.dp))
    }
}

private val FOLDER_PICTURE = RoundedCornerShape(9.dp)

/** Wider with the text, so that "Categories" stays one word. */
@Composable
private fun emberCardWidth() = EMBER_CARD_WIDTH * LocalDensity.current.fontScale.coerceIn(1f, 1.75f)

/** The card's name, under its picture: two lines before it is cut, since the card is narrow (P36.7). */
@Composable
private fun EmberCardName(name: String) = Text(
    name,
    style = Ember.type.label,
    color = Ember.colors.textPrimary,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(top = 8.dp, start = 2.dp, bottom = 4.dp),
)

/** People or Categories: up to four of [inside] in one card, two by two, with the Smart features' symbol. */
@Composable
private fun <T> FolderCard(name: String, onOpen: () -> Unit, inside: List<T>, picture: @Composable (T) -> Unit) {
    val c = Ember.colors
    Column(
        Modifier
            .width(emberCardWidth())
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE)
            .clip(EmberShapes.Md)
            .clickable(onClick = onOpen)
            .semantics { contentDescription = "$name, $MADE_BY_SMART" },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(EmberShapes.Md).background(c.surface3).border(1.dp, c.hairline, EmberShapes.Md)) {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (line in 0..1) Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (place in 0..1) Box(Modifier.weight(1f).aspectRatio(1f)) { inside.getOrNull(line * 2 + place)?.let { picture(it) } }
                }
            }
            SmartBadge(Modifier.align(Alignment.TopEnd), tint = Brand.Ember)
        }
        EmberCardName(name)
    }
}

/** The end of the row: an empty place with a dashed edge. The line in the ⋮ menu makes one too. */
@Composable
private fun NewAlbumCard(onNew: () -> Unit, enabled: Boolean) {
    val c = Ember.colors
    val edge = c.textTertiary
    Column(
        Modifier
            .width(emberCardWidth())
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE)
            .clip(EmberShapes.Md)
            .clickable(enabled = enabled, role = Role.Button, onClick = onNew),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).drawBehind {
                val line = 1.5.dp.toPx()
                drawRoundRect(
                    edge,
                    topLeft = Offset(line / 2, line / 2),
                    size = Size(size.width - line, size.height - line),
                    cornerRadius = CornerRadius(16.dp.toPx()),
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))),
                )
            },
            contentAlignment = Alignment.Center,
        ) { Icon(VaultIcons.Add, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(26.dp)) }
        EmberCardName("New album")
    }
}

/** An album card: the cover in a 16 dp rounded square (a coral tint with no cover) and the name. */
@Composable
private fun EmberAlbumCard(tile: RowAlbum, model: GalleryModel<ImageBitmap>, onOpen: () -> Unit) {
    val c = Ember.colors
    val tint = c.tints.coral
    Column(
        Modifier
            .width(emberCardWidth())
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE)
            .clip(EmberShapes.Md)
            .clickable(onClick = onOpen)
            // The number is read out, not shown.
            .semantics { contentDescription = "${tile.name}, ${itemCount(tile.count)}" },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .emberOrigin(EmberKeys.album(tile.key), corner = 16.dp)
                .clip(EmberShapes.Md)
                .background(if (tile.cover?.thumbId != null) c.placeholder else tint.container)
                .border(1.dp, c.hairline, EmberShapes.Md),
            contentAlignment = Alignment.Center,
        ) {
            val cover = tile.cover
            if (cover?.thumbId != null) {
                CoverImage(cover.id, cover.thumbId, model)
            } else {
                Icon(VaultIcons.PhotoLibrary, contentDescription = null, tint = tint.content, modifier = Modifier.size(28.dp))
            }
        }
        EmberCardName(tile.name)
    }
}

/** Ember's text field (components.md 28): a 2 dp focus ring in the focus colour, an outline at rest. */
@Composable
internal fun emberFieldColors(): TextFieldColors {
    val c = Ember.colors
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = c.focus,
        unfocusedBorderColor = c.outline,
        focusedLabelColor = c.focus,
        unfocusedLabelColor = c.textSecondary,
        cursorColor = c.textPrimary,
        focusedTextColor = c.textPrimary,
        unfocusedTextColor = c.textPrimary,
        focusedSupportingTextColor = c.textTertiary,
        unfocusedSupportingTextColor = c.textTertiary,
        errorBorderColor = c.danger,
        errorLabelColor = c.danger,
        errorSupportingTextColor = c.danger,
        errorCursorColor = c.danger,
    )
}

@Composable
private fun AlbumCard(tile: RowAlbum, model: GalleryModel<ImageBitmap>, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    // Rounded only at the top, with the cover: a round corner at the bottom would cut the count under it.
    val card = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    // With large text the card widens and the name takes two lines.
    val width = if (largeText()) CARD_WIDTH * LARGE_TEXT else CARD_WIDTH
    Column(Modifier.width(width).pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE).clip(card).clickable(onClick = onOpen).cardWords(tile)) {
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
            if (tile.smart) SmartBadge(Modifier.align(Alignment.TopEnd))
        }
        Text(
            tile.name,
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

internal const val MADE_BY_SMART = "made by Smart search"

/** What TalkBack says for a card the Smart features made; an own album's name and count are read as they stand. */
internal fun smartCardWords(tile: RowAlbum): String = "${tile.name}, ${itemCount(tile.count)}, $MADE_BY_SMART"

private fun Modifier.cardWords(tile: RowAlbum): Modifier = if (tile.smart) semantics { contentDescription = smartCardWords(tile) } else this

/** The Smart features' symbol in a corner of a cover, on a dark disc so it reads on any picture. [smartCardWords] says it. */
@Composable
private fun SmartBadge(modifier: Modifier, tint: Color = Color.White) {
    Box(modifier.padding(6.dp).size(24.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(VaultIcons.AutoFix, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

/** The same symbol after the title of a category or a person. It grows with the text, and a long name gives way to it. */
@Composable
internal fun SmartMark(tint: Color) {
    val size = with(LocalDensity.current) { 22.sp.toDp() }
    Icon(VaultIcons.AutoFix, contentDescription = MADE_BY_SMART, tint = tint, modifier = Modifier.padding(start = 8.dp).size(size))
}

/** The cover's thumbnail, leased while on screen like a grid tile's (a lock wipes it). */
@Composable
internal fun CoverImage(id: ObjectId, thumbId: ObjectId, model: GalleryModel<ImageBitmap>) {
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

/** Inside an album with nothing in it. Camera and Import float below, and both save into it (P23.6); not for one the Smart features made ([smart]). */
@Composable
internal fun EmptyAlbum(smart: Boolean = false) {
    StepColumn {
        Spacer(Modifier.size(24.dp))
        EmptyState(
            catPose(CatPose.Peeking(), CatMood.NOTHING_FOUND),
            EMPTY_ALBUM_TITLE,
            body = EMPTY_ALBUM_BODY.takeIf { !smart },
            bubble = VaultIcons.PhotoLibrary,
        )
        // Room to scroll the words clear of the floating buttons and the tab bar.
        Spacer(Modifier.size(160.dp))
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
                colors = if (emberUi()) emberFieldColors() else OutlinedTextFieldDefaults.colors(),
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
    /** Ember only: the button is a 48 dp raised circle, as in a tab's top cluster (components.md 1). */
    circle: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val ember = emberUi()
    Box {
        if (ember && circle) {
            EmberCircleButton(VaultIcons.MoreVert, "More", { open = true }, enabled = enabled)
        } else {
            VaultIconButton(onClick = { open = true }, enabled = enabled) {
                if (tint == Color.Unspecified) {
                    Icon(VaultIcons.MoreVert, contentDescription = "More")
                } else {
                    Icon(VaultIcons.MoreVert, contentDescription = "More", tint = tint)
                }
            }
        }
        // Ember: the menu is a raised card with 16 dp corners.
        VaultMenu(
            expanded = open,
            onDismiss = { open = false },
            shape = if (ember) EmberShapes.Md else MenuDefaults.shape,
            containerColor = if (ember) emberMenuColor() else MenuDefaults.containerColor,
        ) {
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

/** Ember's menu card: surface2 on dark, white on light (floating chrome, tokens.md 6). */
@Composable
internal fun emberMenuColor(): Color = Ember.colors.let { c -> if (c.isDark) c.surface2 else c.surface1 }

/**
 * The album actions a screen offers on [ids] (P16.1), with the dialogs they
 * open. Shared by the gallery's selection bar and the viewer. [state] holds
 * which dialog is up.
 */
class AlbumActionsState {
    var addTo by mutableStateOf<List<ObjectId>?>(null)
    var newWith by mutableStateOf<List<ObjectId>?>(null)

    /** The new look's one sheet for these chosen photos ([EmberChosenAlbumSheet]). */
    var sheetFor by mutableStateOf<List<ItemV2>?>(null)
}

@Composable
internal fun AlbumActionDialogs(
    state: AlbumActionsState,
    model: GalleryModel<ImageBitmap>,
    corrections: com.cairnlabs.core.gallery.Corrections? = null,
    onAdded: () -> Unit = {},
) {
    state.sheetFor?.let { chosen ->
        EmberChosenAlbumSheet(
            chosen, model, corrections,
            onNewAlbum = {
                state.sheetFor = null
                state.newWith = chosen.map { it.id }
            },
            onDismiss = { state.sheetFor = null },
        )
    }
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

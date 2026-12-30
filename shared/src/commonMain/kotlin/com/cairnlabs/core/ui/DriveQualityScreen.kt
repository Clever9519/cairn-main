package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.quality.DriveQualityModel
import com.cairnlabs.core.quality.LevelSize
import com.cairnlabs.core.quality.OriginalPicture
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.quality.qualityAlbums
import com.cairnlabs.core.quality.qualityGrid
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.viewer.PageState

/** P36.18: what the page "Photo quality on Drive" reads from the open vault. */
@Immutable
class DriveQualitySource(
    /** The vault's own photos, newest first. */
    internal val photos: () -> List<ItemV2>,
    internal val openOriginal: (ItemV2) -> OriginalPicture<ImageBitmap>,
    internal val atQuality: (ItemV2, PhotoQuality, (EditedPhoto?) -> Unit) -> Unit,
    /** A JPEG as a picture no larger than the page can show, zoomed in too; closing it erases it. */
    internal val decode: (ByteArray, (ThumbnailLease<ImageBitmap>?) -> Unit) -> Unit,
    internal val locked: () -> Boolean,
    /** For the grid of "Choose another photo", and how to let them go. */
    internal val openThumbnails: () -> Pair<ThumbnailRequests<ImageBitmap>, () -> Unit>,
    /** The vault's albums and folders, for the chips of that grid. */
    internal val albums: () -> List<Album> = { emptyList() },
)

/** Why the page is open. */
internal enum class QualityUse { TURN_ON, BACK_UP_NOW, CHANGE }

internal const val QUALITY_PAGE_TITLE = "Photo quality on Drive"
internal const val QUALITY_SMALLER_LINE = "If you lose this phone, Drive gives back these smaller photos, not the originals."
internal const val QUALITY_EXACT_LINE = "Drive keeps every photo exactly as it is."
internal const val QUALITY_OTHERS_LINE = "Videos, recordings, PDFs and other files always go as they are."
internal const val QUALITY_MOTION_LINE = "Motion photos keep the picture, not the short clip. Choose Original to keep clips."
internal const val QUALITY_LATER_LINE = "This is for new photos. Photos already on Drive stay as they are."
internal const val QUALITY_AS_IT_IS = "Goes as it is"
internal const val CHOOSE_ANOTHER_PHOTO = "Choose another photo"
internal const val PHOTO_UNREADABLE = "This photo can't be read."
internal const val PHOTO_TOO_LARGE = "This photo is too large to show here."
internal const val COPY_UNREADABLE = "This photo can't be shown at this quality."

internal const val LARGEST_CHIP = "Largest"

/** "1 photo", "1,234 photos". */
internal fun photoCountLine(count: Int): String =
    if (count == 1) "1 photo" else count.toString().reversed().chunked(3).joinToString(",").reversed() + " photos"

/** The lines under the three rows. */
internal fun qualityNotes(selected: PhotoQuality, use: QualityUse): List<String> = buildList {
    add(if (selected == PhotoQuality.ORIGINAL) QUALITY_EXACT_LINE else QUALITY_SMALLER_LINE)
    add(QUALITY_OTHERS_LINE)
    if (selected != PhotoQuality.ORIGINAL) add(QUALITY_MOTION_LINE)
    if (use == QualityUse.CHANGE) add(QUALITY_LATER_LINE)
}

internal fun qualityButton(selected: PhotoQuality, use: QualityUse): String = when (use) {
    QualityUse.TURN_ON -> "Continue"
    QualityUse.BACK_UP_NOW -> BACK_UP_NOW
    QualityUse.CHANGE -> "Use ${selected.label}"
}

/** A row's second line: size and pixels for the photo on the page. [size] null: not worked out yet. */
internal fun qualityRowLine(quality: PhotoQuality, photo: ItemV2, size: LevelSize?): String {
    fun sized(bytes: Long, width: Long, height: Long) =
        if (width > 0 && height > 0) "${fileSize(bytes)} · $width × $height" else fileSize(bytes)
    return when {
        quality == PhotoQuality.ORIGINAL -> sized(photo.plaintextSize, photo.width, photo.height)
        size == null -> "Working it out…"
        size.asItIs -> "${fileSize(size.bytes)} · $QUALITY_AS_IT_IS"
        else -> {
            // Rounded down; nothing is said under 1%.
            val saved = if (photo.plaintextSize > 0) (photo.plaintextSize - size.bytes) * 100 / photo.plaintextSize else 0L
            sized(size.bytes, size.width.toLong(), size.height.toLong()) + if (saved >= 1) " · $saved% smaller" else ""
        }
    }
}

/**
 * P36.18: the full page "Photo quality on Drive", in the activity's own window (FLAG_SECURE), dark in either theme.
 * [current] is the level in use; [onLeave] is Back and the arrow. [beside]: a panel next to the list in a wide
 * window, which stays clear of the bars.
 */
@Composable
internal fun DriveQualityScreen(
    source: DriveQualitySource,
    use: QualityUse,
    current: PhotoQuality,
    enabled: Boolean,
    onChoose: (PhotoQuality) -> Unit,
    onLeave: () -> Unit,
    holdBack: @Composable (onBack: () -> Unit) -> Unit,
    beside: Boolean,
    modifier: Modifier = Modifier,
) {
    val model = remember(source) {
        DriveQualityModel(
            photos = source.photos(),
            start = if (use == QualityUse.TURN_ON) PhotoQuality.ORIGINAL else current,
            openOriginal = source.openOriginal,
            atQuality = source.atQuality,
            decode = source.decode,
            locked = source.locked,
        )
    }
    DisposableEffect(model) { onDispose { model.close() } }
    var choosing by remember { mutableStateOf(false) }
    val pick = remember(source) { PhotoPick() }
    val albums = remember(model) { qualityAlbums(source.albums(), model.photos) }
    val inGrid = remember(model, pick.album, pick.largest) { qualityGrid(model.photos, pick.album, pick.largest) }
    holdBack { if (choosing) choosing = false else onLeave() }
    DarkChrome {
        val bars = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        Column(
            modifier.fillMaxSize()
                .then(if (beside) bars.background(Color.Black) else Modifier.background(Color.Black).then(bars))
                // Nothing under the page is touched.
                .pointerInput(Unit) { detectTapGestures { } },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                VaultIconButton(onClick = { if (choosing) choosing = false else onLeave() }) {
                    Icon(VaultIcons.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column(Modifier.padding(start = 8.dp, end = 8.dp)) {
                    Text(
                        if (choosing) "Choose a photo" else QUALITY_PAGE_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (choosing) {
                        Text(photoCountLine(inGrid.size), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
                    }
                }
            }
            if (choosing) {
                PhotoGrid(source, albums, inGrid, pick, model.item?.id) { model.choose(it); choosing = false }
            } else {
                BoxWithConstraints(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth()) {
                    val pictureHeight = (maxHeight * 0.55f).coerceAtLeast(180.dp)
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                        if (model.photos.isNotEmpty()) {
                            Picture(model, Modifier.fillMaxWidth().height(pictureHeight))
                            QuietAction(CHOOSE_ANOTHER_PHOTO, { choosing = true }, Modifier.align(Alignment.CenterHorizontally), color = Color.White)
                        }
                        Rows(model, current.takeIf { use == QualityUse.CHANGE })
                        for (line in qualityNotes(model.selected, use)) {
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
                            )
                        }
                        Box(Modifier.height(12.dp))
                    }
                }
                PrimaryAction(
                    qualityButton(model.selected, use),
                    { onChoose(model.selected) },
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    enabled = enabled && (use != QualityUse.CHANGE || model.selected != current),
                )
            }
        }
    }
}

@Composable
private fun Picture(model: DriveQualityModel<ImageBitmap>, modifier: Modifier) {
    val item = model.item
    val state = model.original?.state
    val image = model.picture()
    val message = when {
        state == PageState.Failed -> PHOTO_UNREADABLE
        model.cannotShow(model.selected) -> COPY_UNREADABLE
        state == PageState.TooLarge && image == null && !model.working -> PHOTO_TOO_LARGE
        else -> null
    }
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF111111)).clipToBounds(), contentAlignment = Alignment.Center) {
        when {
            message != null -> Text(message, color = Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
            image != null && item != null -> {
                // Kept for the photo, so the zoom and the place stay when the level changes.
                ZoomableImage(
                    image, item, current = true, seen = true, onTap = {}, onZoomed = {},
                    description = "Your photo at ${model.selected.label}",
                )
                if (model.working) BusyRing(Modifier.align(Alignment.BottomEnd).padding(12.dp).size(24.dp), color = Color.White)
            }
            else -> BusyRing(Modifier.size(36.dp).semantics { contentDescription = "Loading the photo" }, color = Color.White)
        }
    }
}

/** The three levels. With a photo, what it takes at each; without one, or one that can't be read, what each does. */
@Composable
private fun Rows(model: DriveQualityModel<ImageBitmap>, inUse: PhotoQuality?) {
    val photo = model.item
    val readable = model.original?.state != PageState.Failed
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (quality in PhotoQuality.entries) {
            val line = when {
                model.searching -> "Working it out…"
                photo == null || !readable -> quality.detail
                else -> qualityRowLine(quality, photo, model.sizes[quality])
            }
            val selected = quality == model.selected
            val scheme = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) scheme.primary.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                    .selectable(selected, role = Role.RadioButton) { model.select(quality) }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(quality.label, style = MaterialTheme.typography.titleMedium, color = Color.White)
                    if (quality == inUse) Text("In use", style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                    Text(line, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
                }
                if (selected) Icon(VaultIcons.Check, contentDescription = null, tint = scheme.primary)
            }
        }
    }
}

/** Where the grid of "Choose another photo" stands, kept while the page is open so that coming back finds it. */
private class PhotoPick {
    val grid = LazyGridState()
    var album by mutableStateOf<ObjectId?>(null)
    var largest by mutableStateOf(false)
}

@Composable
private fun ColumnScope.PhotoGrid(
    source: DriveQualitySource,
    albums: List<Album>,
    photos: List<ItemV2>,
    pick: PhotoPick,
    inUse: ObjectId?,
    onPick: (ItemV2) -> Unit,
) {
    val opened = remember(source) { source.openThumbnails() }
    DisposableEffect(opened) { onDispose { opened.second() } }
    // Another choice of photos starts at its top. Asked for together with the new order: the grid would else stay with the
    // photo that was first, and leave the largest ones out of sight above it.
    fun toTop() = pick.grid.requestScrollToItem(0)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (albums.isNotEmpty()) {
                VaultChip("All", selected = pick.album == null, onClick = { pick.album = null; toTop() })
                for (album in albums) {
                    VaultChip(album.name, selected = pick.album == album.id, onClick = { pick.album = album.id; toTop() })
                }
            }
        }
        VaultChip(LARGEST_CHIP, selected = pick.largest, onClick = { pick.largest = !pick.largest; toTop() })
    }
    LazyVerticalGrid(
        GridCells.Adaptive(100.dp),
        Modifier.weight(1f).fillMaxWidth().drawWithContent {
            drawContent()
            // Where the grid is in the whole list, at its right edge.
            val info = pick.grid.layoutInfo
            val total = info.totalItemsCount
            val seen = info.visibleItemsInfo.size
            if (seen in 1 until total) {
                val height = (size.height * seen / total).coerceAtLeast(32.dp.toPx())
                val top = (size.height - height) * (pick.grid.firstVisibleItemIndex.toFloat() / (total - seen)).coerceIn(0f, 1f)
                drawRoundRect(
                    Color.White.copy(alpha = 0.6f),
                    topLeft = Offset(size.width - 4.dp.toPx(), top),
                    size = Size(3.dp.toPx(), height),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
            }
        },
        state = pick.grid,
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(photos, key = { it.id.toString() }) { photo ->
            val thumbnail = rememberTileThumbnail(photo.id, photo.thumbId, opened.first)
            val day = formatDate(if (photo.createdAt > 0) photo.createdAt else photo.addedAt)
            val size = fileSize(photo.plaintextSize)
            val used = photo.id == inUse
            Box(
                Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF222222))
                    .semantics {
                        contentDescription = "Photo, $day, $size"
                        selected = used
                    }
                    .clickable(role = Role.Button) { onPick(photo) },
                contentAlignment = Alignment.Center,
            ) {
                thumbnail.image?.let {
                    androidx.compose.foundation.Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (thumbnail.missing) Icon(VaultIcons.Image, contentDescription = null, tint = Color.White.copy(alpha = 0.5f))
                Text(
                    size,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f)).padding(vertical = 2.dp).clearAndSetSemantics { },
                )
                if (used) {
                    Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)))
                    Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(VaultIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

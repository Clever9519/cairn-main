package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Brush
import com.cairnlabs.core.ui.theme.animationsOn
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.viewer.PageState
import com.cairnlabs.core.viewer.VideoModel
import com.cairnlabs.core.viewer.ViewerModel
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.tabular
import com.cairnlabs.core.ui.theme.largeText
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Pinch range and the double-tap zoom (decision 4). */
internal const val MAX_ZOOM = 4f
internal const val DOUBLE_TAP_ZOOM = 2.5f

/** P21.22: the viewer's entry that saves the item on screen, as stored, where the owner chooses. */
internal const val SAVE_TO_DEVICE = "Save to device"

/**
 * The photo viewer (P6.3; P21.5): full screen over the gallery, swipe between
 * items, pinch and double-tap to zoom. Bars over scrims, the date at the top and
 * the actions at the bottom; a tap shows or hides them ([onImmersive]).
 *
 * The picture is plaintext (principle 3): a lock removes the viewer in the same
 * frame, and a delete that empties it or the editor never animate out. Its owner's
 * close (Back, the arrow, a swipe down) belongs to [flight] alone (P22.4, Owner's
 * approval 1): the photo flies back to its tile and stays decrypted until it lands,
 * then the viewer goes and is wiped as before. The bars and a deleted photo
 * shrinking away animate while the vault stays open.
 */
@Composable
fun ViewerScreen(
    model: ViewerModel<ImageBitmap>,
    /** The gallery being paged through; null in the read-only view of Recently deleted, where [deleted] stands in. */
    gallery: GalleryModel<ImageBitmap>?,
    onClose: () -> Unit,
    onImmersive: (Boolean) -> Unit,
    /** A playback model for a video page (P6.4); no player exists until Play. */
    newVideo: (ItemV2) -> VideoModel,
    /** The platform's secure video surface for a playing model. */
    videoSurface: @Composable (VideoModel, Modifier) -> Unit,
    /** Shares a clean copy of the item on screen (P9.1); the caller asks first. Null hides it. */
    onShare: ((List<ItemV2>) -> Unit)? = null,
    /** Crop and rotate (P16.7): an edit model for a photo of the given shape (width over height). Null hides Edit. */
    newEdit: ((ItemV2, Float, Float) -> com.cairnlabs.core.edit.PhotoEditModel)? = null,
    /** P9.3: shares the photo on screen with its picture, so the share dialog can offer a crop. Null: [onShare]. */
    onShareWithPicture: ((ItemV2, ImageBitmap?) -> Unit)? = null,
    /** Keeps the screen on while a slideshow runs (P16.7). The idle lock is not held. */
    keepScreenOn: (Boolean) -> Unit = {},
    /** P21.22: "Save to device", the item exactly as stored, through the system "save as" picker. Null hides it. */
    onSaveToDevice: ((ItemV2) -> Unit)? = null,
    /** F18: how the last Save to device ended, said over the viewer; null for nothing. [onDismissSaveNotice] clears it. */
    saveNotice: String? = null,
    onDismissSaveNotice: () -> Unit = {},
    /** P18.6: "Make a scan" on the photo on screen. The scan and its editor belong to the caller (which also owns Back while it is open). Null hides the entry. */
    onMakeScan: ((ItemV2) -> Unit)? = null,
    /**
     * Read-only mode (P16.2): the photos and videos of Recently deleted. Only
     * Details, Restore and Delete now are offered; no share, edit, album or slideshow.
     */
    deleted: RecentlyDeletedModel<ImageBitmap>? = null,
    /**
     * P21.5: takes Back for the editor while it is open, so Back asks before dropping changes. The caller sets
     * [onBack] as its Back handler and puts the viewer's own back when this leaves.
     */
    holdBack: @Composable (onBack: () -> Unit) -> Unit = {},
    /** P34.6: "Compare Drive quality" on a photo. Null hides it. */
    newQualityCompare: ((ItemV2) -> com.cairnlabs.core.quality.QualityCompareModel<ImageBitmap>?)? = null,
    /** P34.6: sets the set's photo quality from the compare screen; null when this vault does not sync with Drive. */
    onChooseQuality: ((com.cairnlabs.core.quality.PhotoQuality) -> Unit)? = null,
    /**
     * P22.4: the flight in from the tile and back, the swipe down and the Back preview. The arrow closes through
     * it; [onClose] stays the instant close (a delete that leaves nothing to show).
     */
    flight: ViewerFlight? = null,
) {
    require((gallery == null) != (deleted == null)) { "one of the gallery or Recently deleted" }
    val thumbnails: ThumbnailRequests<ImageBitmap> = deleted ?: gallery!!
    val items = deleted?.viewable ?: gallery!!.items
    val busy = deleted?.busy ?: gallery!!.deleting
    val pager = rememberPagerState(initialPage = model.index) { items.size }
    var barsShown by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val albumActions = remember { AlbumActionsState() }
    var details by remember { mutableStateOf<ItemV2?>(null) }
    // P16.3: the item whose note is being edited.
    var noteFor by remember { mutableStateOf<ItemV2?>(null) }
    // P21.24: the item being renamed.
    var renaming by remember { mutableStateOf<ItemV2?>(null) }
    var videoPlaying by remember { mutableStateOf(false) }
    // P16.7: the edit screen over the viewer, and the slideshow.
    var editing by remember { mutableStateOf<Pair<com.cairnlabs.core.edit.PhotoEditModel, ImageBitmap>?>(null) }
    var slideshow by remember { mutableStateOf(false) }
    // P34.6: the Drive quality compare screen over the viewer.
    var comparing by remember { mutableStateOf<com.cairnlabs.core.quality.QualityCompareModel<ImageBitmap>?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    // P21.5: the item being moved to Recently deleted, whose page shrinks away while the move runs.
    var leaving by remember { mutableStateOf<ObjectId?>(null) }
    val currentKeepScreenOn by rememberUpdatedState(keepScreenOn)
    DisposableEffect(slideshow) {
        currentKeepScreenOn(slideshow)
        onDispose { if (slideshow) currentKeepScreenOn(false) }
    }
    // The next photo after the one on screen every 3 s; videos are skipped and the last photo ends it.
    // Nothing here touches the idle lock: it still counts from the last touch (decision 9).
    LaunchedEffect(slideshow, pager.settledPage, items) {
        if (!slideshow) return@LaunchedEffect
        delay(SLIDESHOW_MS)
        val next = nextPhoto(items, pager.settledPage)
        if (next == null) slideshow = false else pager.animateScrollToPage(next)
    }

    // Decode around the page the pager settles on, and again whenever the list changes (a delete).
    LaunchedEffect(pager.settledPage, items) {
        if (items.isEmpty()) onClose() else model.show(pager.settledPage)
    }
    DisposableEffect(Unit) {
        onDispose { onImmersive(false) }
    }
    LaunchedEffect(barsShown) { onImmersive(!barsShown) }
    // While a video plays, the bars and its controls hide after 3 s; a tap brings them back (P6.4).
    LaunchedEffect(barsShown, videoPlaying) {
        if (barsShown && videoPlaying) {
            delay(3_000)
            barsShown = false
        }
    }

    // P22.4: the page on screen, its tile hidden in the grid; its picture's shape, for the flight.
    val onScreen = items.getOrNull(pager.currentPage)
    if (flight != null) {
        flight.pictureOf = { item -> flightShape(item, (model.state(item) as? PageState.Shown)?.image?.let { IntSize(it.width, it.height) }) }
        // P22.15: a photo flies once its full picture is decoded (or there will be none); a video at once.
        flight.pictureReady = { item -> item.mediaType == ItemV2.MEDIA_VIDEO || model.state(item) != PageState.Loading }
        SideEffect { flight.showing(onScreen) }
    }
    val closing = flight?.phase == ViewerFlight.Phase.CLOSING
    Box(
        Modifier
            .fillMaxSize()
            .viewerPlace(flight)
            // The black fades with the flight, the swipe and the Back preview, so the grid shows beneath.
            .drawBehind { drawRect(Color.Black, alpha = flight?.backdrop() ?: 1f) },
    ) {
        HorizontalPager(
            state = pager,
            key = { items.getOrNull(it)?.id?.toHex() ?: it },
            // While the photo flies, the flight draws it; the pages are not drawn until it lands.
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (flight?.flying == true) 0f else 1f },
        ) { page ->
            val item = items.getOrNull(page) ?: return@HorizontalPager
            // A photo on screen moves in its own zoom layer; any other page (a video, a photo still loading) here,
            // under its own swipe handler.
            val zoomable = item.mediaType != ItemV2.MEDIA_VIDEO && model.state(item) is PageState.Shown
            val posed = flight != null && !zoomable && page == pager.currentPage
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (flight != null && !zoomable) {
                            Modifier.pointerInput(flight) { swipeDownGestures(flight) }.graphicsLayer {
                                if (posed) {
                                    val k = flight.pageScale
                                    scaleX = k
                                    scaleY = k
                                    translationX = flight.pageShift.x
                                    translationY = flight.pageShift.y
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .shrinkAway(movingAway(item.id, leaving, busy)),
            ) {
                if (item.mediaType == ItemV2.MEDIA_VIDEO) {
                    VideoPage(
                        item = item,
                        thumbnails = thumbnails,
                        newVideo = newVideo,
                        surface = videoSurface,
                        // A closing flight stops playback first; then the thumbnail flies (P22.4).
                        settled = pager.settledPage == page && !closing,
                        controlsShown = barsShown,
                        onTap = { if (slideshow) slideshow = false else barsShown = !barsShown },
                        onPlayingChanged = { videoPlaying = it },
                        bottomRoom = VIEWER_BAR_HEIGHT,
                    )
                } else {
                    Page(
                        item = item,
                        state = model.state(item),
                        thumbnails = thumbnails,
                        onTap = { if (slideshow) slideshow = false else barsShown = !barsShown },
                        // Only the page the pager is on reports. A page that is neither current nor still settling
                        // away goes back to 1x unseen (P22.3). The pager is never locked: a zoomed picture at its
                        // edge hands the swipe over to it.
                        current = page == pager.currentPage,
                        seen = page == pager.currentPage || page == pager.settledPage,
                        onZoomed = { zoomed = it },
                        flight = flight,
                    )
                }
            }
        }

        // P22.4: the one picture that flies, over the pages; it takes every touch while it does.
        if (flight != null && flight.flying && onScreen != null) {
            ViewerFlightPicture(flight, onScreen, { (model.state(onScreen) as? PageState.Shown)?.image }, thumbnails)
        }

        // The bars float over soft scrims and slide away with a tap (P8.3, P21.5). Not composed under the editor.
        val current = items.getOrNull(pager.currentPage)
        // The bars come after the photo lands, and go while it is swiped or previewed.
        val chrome = barsShown && editing == null && (flight?.idle ?: true)
        AnimatedVisibility(
            visible = chrome,
            // P32.13: shown and hidden at every tap, so the calm `move` spring in and the quicker `snappy` out, no bounce.
            enter = fadeIn(VaultMotion.fadeIn()) + slideInVertically(VaultMotion.move()) { -it / 2 },
            exit = fadeOut(VaultMotion.fadeOut()) + slideOutVertically(VaultMotion.snappy()) { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            DarkChrome {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                        .safeDrawingPadding()
                        .padding(start = 4.dp, end = 4.dp, bottom = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaultIconButton(onClick = { if (flight != null) flight.close() else onClose() }) { Icon(VaultIcons.ArrowBack, contentDescription = "Back", tint = Color.White) }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(
                            current?.let { dateLine(it) } ?: "",
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            maxLines = if (largeText()) 2 else 1,
                        )
                        Text(
                            "${pager.currentPage + 1} of ${items.size}",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                        )
                        // P16.3: the note, two lines at most; a tap edits it (not in Recently deleted, which is read only).
                        if (current != null && current.caption.isNotEmpty()) {
                            Text(
                                current.caption,
                                color = Color.White.copy(alpha = 0.9f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .then(if (gallery != null) Modifier.clickable { noteFor = current }.heightIn(min = 48.dp).wrapContentHeight() else Modifier),
                            )
                        }
                    }
                    VaultIconButton(onClick = { details = current }, enabled = current != null) {
                        Icon(VaultIcons.Info, contentDescription = "Details", tint = Color.White)
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = chrome,
            // P32.13: shown and hidden at every tap, so the calm `move` spring in and the quicker `snappy` out, no bounce.
            enter = fadeIn(VaultMotion.fadeIn()) + slideInVertically(VaultMotion.move()) { it / 2 },
            exit = fadeOut(VaultMotion.fadeOut()) + slideOutVertically(VaultMotion.snappy()) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            DarkChrome {
                val shown = current?.let { (model.state(it) as? PageState.Shown)?.image }
                val idle = current != null && !busy && gallery?.albumBusy != true
                val rose = MaterialTheme.colorScheme.error
                val ember = MaterialTheme.colorScheme.primary
                val pop = Modifier.popOnFavourite(current)
                val actions = viewerActions(
                    readOnly = deleted != null,
                    video = current?.mediaType == ItemV2.MEDIA_VIDEO,
                    canShare = onShare != null || onShareWithPicture != null,
                    canEdit = newEdit != null,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 12.dp),
                ) {
                    for (action in actions) {
                        val place = Modifier.weight(1f)
                        when (action) {
                            ViewerAction.SHARE -> BarAction(
                                VaultIcons.Share,
                                "Share",
                                {
                                    current?.let { item ->
                                        if (onShareWithPicture != null) onShareWithPicture(item, shown) else onShare?.invoke(listOf(item))
                                    }
                                },
                                place,
                                enabled = idle,
                                tint = Color.White,
                            )
                            // P16.3: star or un-star the item on screen. Under the Favourites chip an un-starred
                            // photo leaves the list and the pager moves on (or closes when none is left).
                            ViewerAction.FAVOURITE -> BarAction(
                                if (current?.favourite == true) VaultIcons.StarFilled else VaultIcons.Star,
                                "Favourite",
                                { current?.let { gallery?.setFavourite(listOf(it.id), !it.favourite) } },
                                place,
                                enabled = idle,
                                tint = if (current?.favourite == true) ember else Color.White,
                                description = if (current?.favourite == true) "Remove from favourites" else "Add to favourites",
                                iconModifier = pop,
                            )
                            // P16.7: a photo whose picture is on screen can be cropped and turned.
                            ViewerAction.EDIT -> BarAction(
                                VaultIcons.Tune,
                                "Edit",
                                {
                                    val make = newEdit
                                    if (make != null && current != null && shown != null) {
                                        editing = make(current, shown.width.toFloat(), shown.height.toFloat()) to shown
                                    }
                                },
                                place,
                                enabled = idle && shown != null,
                                tint = Color.White,
                            )
                            ViewerAction.DELETE -> BarAction(
                                VaultIcons.Delete,
                                "Delete",
                                // P26.7 (M1): no dialog; the photo slides away and the Undo bar shows. In an album it
                                // still asks (P26.8 review), since the dialog says how to only take it out of the album.
                                {
                                    if (current != null && gallery?.openAlbum != null) {
                                        confirmDelete = true
                                    } else if (current != null) {
                                        leaving = current.id
                                        gallery?.delete(listOf(current.id))
                                    }
                                },
                                place,
                                enabled = current != null && !busy,
                                tint = rose,
                            )
                            ViewerAction.MORE -> BarAction(VaultIcons.MoreVert, "More", { moreOpen = true }, place, enabled = idle, tint = Color.White)
                            // P16.2: read only. Restore puts it back (with its albums); Delete now is for good.
                            ViewerAction.RESTORE -> BarAction(
                                VaultIcons.RestartAlt,
                                "Restore",
                                { current?.let { deleted?.restore(listOf(it.id)) } },
                                place,
                                enabled = current != null && !busy,
                                tint = Color.White,
                            )
                            ViewerAction.DELETE_NOW -> BarAction(
                                VaultIcons.DeleteForever,
                                "Delete now",
                                { confirmDelete = true },
                                place,
                                enabled = current != null && !busy,
                                tint = rose,
                            )
                        }
                    }
                }
            }
        }
    }

    editing?.let { (edit, image) ->
        // The editor takes every touch: none reaches the pager or the bars under it.
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
            PhotoEditScreen(edit, image, onClose = { editing = null }, holdBack = holdBack)
        }
    }

    comparing?.let { compare ->
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
            QualityCompareScreen(
                compare,
                onClose = { comparing = null },
                onChoose = onChooseQuality?.let { choose -> { q -> choose(q); comparing = null } },
                holdBack = holdBack,
            )
        }
    }

    if (gallery != null) {
        noteFor?.let { target ->
            ItemNoteDialog(
                initial = target.caption,
                onSave = { text ->
                    noteFor = null
                    gallery.setNote(target.id, text)
                },
                onDismiss = { noteFor = null },
            )
        }
        renaming?.let { target ->
            RenameMediaDialog(
                target,
                onRename = { name ->
                    renaming = null
                    gallery.setName(target.id, name)
                },
                onDismiss = { renaming = null },
            )
        }
        AlbumActionDialogs(albumActions, gallery)
        // An album change that failed: said here, since the grid's notice is hidden under the viewer.
        gallery.albumError?.let { error ->
            VaultDialog(
                title = "That did not work",
                onDismiss = gallery::dismissAlbumError,
                confirm = DialogAction("OK", gallery::dismissAlbumError),
                dismiss = null,
                text = error,
            )
        }
        // The actions that don't fit the bar.
        val target = items.getOrNull(pager.currentPage)
        if (moreOpen && target != null) {
            val album = gallery.openAlbum
            val entries: List<Triple<ImageVector, String, (() -> Unit)?>> = listOf(
                Triple(
                    VaultIcons.DocumentScanner,
                    "Make a doc scan",
                    onMakeScan?.takeIf { target.mediaType == ItemV2.MEDIA_PHOTO }?.let { make -> { make(target) } },
                ),
                Triple(VaultIcons.Folder, SAVE_TO_DEVICE, onSaveToDevice?.let { save -> { save(target) } }),
                Triple(
                    VaultIcons.Cloud,
                    "Compare Drive quality",
                    newQualityCompare?.takeIf { target.mediaType == ItemV2.MEDIA_PHOTO }?.let { make -> { comparing = make(target) } },
                ),
                Triple(VaultIcons.Description, "Rename", { renaming = target }),
                Triple(VaultIcons.StickyNote, noteMenuLabel(target), { noteFor = target }),
                Triple(VaultIcons.PlayArrow, "Slideshow", if (nextPhoto(items, -1) != null) ({ slideshow = true; barsShown = false }) else null),
                // P16.1: album actions on the item on screen.
                Triple(VaultIcons.PhotoLibrary, moveLabel(inAlbum = !gallery.looseOnly, count = 1), { albumActions.addTo = listOf(target.id) }),
                Triple(VaultIcons.Close, "Remove from album", album?.let { a -> { gallery.removeFromAlbum(a.id, listOf(target.id)) } }),
                Triple(VaultIcons.Image, "Use as album cover", album?.let { a -> { gallery.setAlbumCover(a.id, target.id) } }),
            ) + timerEntries(listOf(target)).map { (label, action) -> Triple(VaultIcons.Timer, label, action) }
            VaultSheet(onDismiss = { moreOpen = false }) {
                for ((icon, label, action) in entries) {
                    if (action == null) continue
                    SheetRow(icon, label, onClick = {
                        moreOpen = false
                        action()
                    })
                }
            }
        }
    }
    // F18: Save to device ends here, over the viewer, not on the grid behind it.
    if (saveNotice != null) {
        VaultDialog(
            title = SAVE_TO_DEVICE,
            onDismiss = onDismissSaveNotice,
            confirm = DialogAction("OK", onDismissSaveNotice),
            dismiss = null,
            text = saveNotice,
        )
    }
    // P16.2: a Restore or Delete now that failed, said here for the same reason.
    if (deleted != null && deleted.failures > 0) {
        VaultDialog(
            title = "That did not work",
            onDismiss = deleted::dismissFailures,
            confirm = DialogAction("OK", deleted::dismissFailures),
            dismiss = null,
            text = "This item could not be changed. Try again.",
        )
    }

    if (confirmDelete) {
        val target = items.getOrNull(pager.currentPage)
        val video = target?.mediaType == ItemV2.MEDIA_VIDEO
        if (deleted != null) {
            DeleteForGoodDialog(
                title = if (video) "Delete this video now?" else "Delete this photo now?",
                text = "It is deleted for good. This cannot be undone.",
                onConfirm = {
                    confirmDelete = false
                    if (target != null) deleted.deleteNow(listOf(target.id))
                },
                onDismiss = { confirmDelete = false },
            )
        } else if (gallery != null) {
            MoveToRecentlyDeletedDialog(
                title = if (video) "Move this video to Recently deleted?" else "Move this photo to Recently deleted?",
                onConfirm = {
                    confirmDelete = false
                    if (target != null) {
                        leaving = target.id
                        gallery.delete(listOf(target.id))
                    }
                },
                onDismiss = { confirmDelete = false },
                extra = if (gallery.openAlbum != null) "To only take it out of this album, use Remove from album." else null,
                removeFromAlbum = gallery.openAlbum?.let { a ->
                    {
                        confirmDelete = false
                        if (target != null) gallery.removeFromAlbum(a.id, listOf(target.id))
                    }
                },
            )
        }
    }

    // Details in a bottom sheet. Its window inherits FLAG_SECURE from the app's (the default policy).
    // P21.24: a photo or video with a name shows it.
    details?.let { item -> ItemDetailsSheet(item, onDismiss = { details = null }, name = item.originalName.ifBlank { null }) }
}

/** What the viewer's bottom bar offers. */
internal enum class ViewerAction { SHARE, FAVOURITE, EDIT, DELETE, MORE, RESTORE, DELETE_NOW }

/**
 * The bar's actions, left to right. [readOnly] is the view of Recently deleted
 * (P16.2): only Restore and Delete now. A video has no editor.
 */
internal fun viewerActions(readOnly: Boolean, video: Boolean, canShare: Boolean, canEdit: Boolean): List<ViewerAction> =
    if (readOnly) {
        listOf(ViewerAction.RESTORE, ViewerAction.DELETE_NOW)
    } else {
        listOfNotNull(
            ViewerAction.SHARE.takeIf { canShare },
            ViewerAction.FAVOURITE,
            ViewerAction.EDIT.takeIf { canEdit && !video },
            ViewerAction.DELETE,
            ViewerAction.MORE,
        )
    }

/** Room the bottom bar takes above the system's: what a video's controls and the Undo bar keep clear of. */
internal val VIEWER_BAR_HEIGHT = 84.dp

/** Whether [page] is the item being moved away right now. */
internal fun movingAway(page: ObjectId, leaving: ObjectId?, busy: Boolean): Boolean = busy && page == leaving

/** A page whose item is being deleted draws in and fades; one whose delete fails comes back. */
@Composable
private fun Modifier.shrinkAway(going: Boolean): Modifier {
    val away by animateFloatAsState(if (going) 1f else 0f, VaultMotion.snappy(), label = "delete")
    val shown by animateFloatAsState(if (going) 0f else 1f, if (going) VaultMotion.fadeOut() else VaultMotion.fadeIn(), label = "delete fade")
    return graphicsLayer {
        val s = 1f - 0.7f * away
        scaleX = s
        scaleY = s
        alpha = shown.coerceIn(0f, 1f)
    }
}

/** A favourite just set on the item the bar is showing: its star pops. Paging to a favourite does not. */
internal fun favouritePops(before: Pair<ObjectId, Boolean>?, now: Pair<ObjectId, Boolean>?): Boolean =
    before != null && now != null && before.first == now.first && !before.second && now.second

@Composable
private fun Modifier.popOnFavourite(item: ItemV2?): Modifier {
    val scale = remember { Animatable(1f) }
    // What the star last showed; read only inside the effect, so a plain holder will do.
    val seen = remember { arrayOfNulls<Pair<ObjectId, Boolean>>(1) }
    val spec = VaultMotion.bounce<Float>()
    LaunchedEffect(item?.id, item?.favourite) {
        val now = item?.let { it.id to it.favourite }
        val pop = favouritePops(seen[0], now)
        seen[0] = now
        if (pop) {
            scale.snapTo(0.6f)
            scale.animateTo(1f, spec)
        } else {
            scale.snapTo(1f)
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/** Details in a bottom sheet for any item (P18.1b factored it out of the viewer). */
@Composable
internal fun ItemDetailsSheet(item: ItemV2, onDismiss: () -> Unit, name: String? = null) {
    VaultSheet(onDismiss = onDismiss, title = "Details") {
        val facts = detailFacts(item, name, timerLine(item))
        ListGroup {
            for (fact in facts) DetailRow(fact)
        }
        // P18.8: the sheet scrolls, so the fingerprint fits a small phone. P26.7 (M10): it sits under "Advanced".
        Spacer(Modifier.height(12.dp))
        var advanced by remember { mutableStateOf(false) }
        ListGroup {
            ListRow(
                title = "Advanced",
                detail = if (advanced) null else "Fingerprint",
                end = RowEnd.Action(if (advanced) "Hide" else "Show", onClick = { advanced = !advanced }),
                onClick = { advanced = !advanced },
            )
        }
        if (advanced) {
            Spacer(Modifier.height(12.dp))
            FingerprintSection(item)
        }
    }
}

/** One fact about an item. A [stacked] one has its value under its label, for text the owner wrote. */
internal data class DetailFact(val label: String, val value: String, val stacked: Boolean = false)

/**
 * What the vault knows about an item, in order (the same facts as [detailsText]). It serves an item of any
 * kind (P18.1b): a recording shows [name] (when given), when it was recorded, its length, its size, its note
 * and whether it is a favourite. [timer] is the auto-delete line, if one is set.
 */
internal fun detailFacts(item: ItemV2, name: String? = null, timer: String? = null, date: (Long) -> String = ::formatDate): List<DetailFact> {
    val audio = item.mediaType == ItemV2.MEDIA_AUDIO
    return buildList {
        if (name != null) add(DetailFact("Name", name, stacked = true))
        if (item.caption.isNotEmpty()) add(DetailFact("Note", item.caption, stacked = true))
        if (audio) add(DetailFact("Favourite", if (item.favourite) "Yes" else "No"))
        if (timer != null) add(DetailFact("Auto-delete", timer))
        add(DetailFact(if (audio) "Recorded" else "Taken", if (item.createdAt > 0) date(item.createdAt) else "Unknown"))
        add(DetailFact("Added to the vault", date(item.addedAt)))
        // P26.7 (M10): "Dimensions" is the pixels, "Size" the bytes, "Type" what it is.
        if (item.width > 0 && item.height > 0) add(DetailFact("Dimensions", "${item.width} × ${item.height}"))
        if ((item.mediaType == ItemV2.MEDIA_VIDEO || audio) && item.durationMs > 0) {
            add(DetailFact("Length", if (audio) com.cairnlabs.core.audio.AudioDays.duration(item.durationMs) else duration(item.durationMs)))
        }
        add(DetailFact("Size", fileSize(item.plaintextSize)))
        if (!audio) add(DetailFact("Type", typeLabel(item.mimeType)))
        // Only when it applies: nothing is said about an item that was stored as it came. The vault does not record
        // where an item came from, so there is no "Source" row (a format change).
        if (!audio && item.modifiedOnImport) add(DetailFact("Location", "Removed on import"))
    }
}

/** "JPEG photo", "MP4 video": what a MIME type is called to a person (P26.7, M10); an unknown one is shown as it is. */
internal fun typeLabel(mime: String): String = when (mime.lowercase()) {
    "image/jpeg", "image/jpg" -> "JPEG photo"
    "image/png" -> "PNG image"
    "image/webp" -> "WebP image"
    "image/heic", "image/heif" -> "HEIC photo"
    "image/gif" -> "GIF image"
    "video/mp4" -> "MP4 video"
    "video/quicktime" -> "QuickTime video"
    "video/webm" -> "WebM video"
    "video/3gpp" -> "3GP video"
    else -> mime
}

/** One fact as a row of a details card; the viewer's and the Files tab's. */
@Composable
internal fun DetailRow(fact: DetailFact) {
    val scheme = MaterialTheme.colorScheme
    val row = Modifier.fillMaxWidth().background(scheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 12.dp)
    if (fact.stacked) {
        Column(row, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(fact.label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            Text(fact.value, style = MaterialTheme.typography.bodyLarge)
        }
    } else {
        Row(row, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fact.label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(
                fact.value,
                style = MaterialTheme.typography.titleSmall.tabular(),
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.4f),
            )
        }
    }
}

@Composable
private fun Page(
    item: ItemV2,
    state: PageState<ImageBitmap>,
    thumbnails: ThumbnailRequests<ImageBitmap>,
    onTap: () -> Unit,
    current: Boolean,
    seen: Boolean,
    onZoomed: (Boolean) -> Unit,
    flight: ViewerFlight? = null,
) {
    // The thumbnail is a square cut of the photo, so showing it first made a photo open in two steps. A quick load
    // shows nothing before the photo, which then fades in; only a slow one gets the stand-in.
    val loading = state == PageState.Loading
    val waitedForIt = remember(item.id) { loading }
    var slow by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id, loading) {
        if (loading) {
            delay(STAND_IN_AFTER_MS)
            slow = true
        }
    }
    val currentOnTap by rememberUpdatedState(onTap)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            state is PageState.Shown -> {
                // Over a stand-in the photo takes its place at once: fading would pass through black.
                // One that arrived while the flight drew it is already seen: no fade (P22.4).
                val fadesIn = remember(item.id) { waitedForIt && !slow && flight?.flying != true }
                Box(Modifier.fillMaxSize().then(if (fadesIn) Modifier.fadedIn() else Modifier)) {
                    ZoomableImage(state.image, item, current, seen, onTap, onZoomed, flight)
                }
            }
            !showsStandIn(state, slow) ->
                Box(Modifier.fillMaxSize().pointerInput(item.id) { detectTapGestures(onTap = { currentOnTap() }) })
            else -> {
                // The thumbnail stands in while a slow photo loads, and for a photo too large or one that failed.
                ViewerThumbnail(item, thumbnails, onTap)
                val note = when (state) {
                    PageState.TooLarge -> "Too large to show."
                    PageState.Failed -> "This photo could not be shown."
                    else -> null
                }
                if (note != null) {
                    Text(
                        note,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 128.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** Whether a page with no photo yet shows its thumbnail: at once if it will get none, else only when [slow]. */
internal fun showsStandIn(state: PageState<*>, slow: Boolean): Boolean = state != PageState.Loading || slow

/** Alpha from nothing, once. Only ever for arriving: a photo leaves in the frame it goes. */
@Composable
private fun Modifier.fadedIn(): Modifier {
    val moving = animationsOn()
    val alpha = remember { Animatable(if (moving) 0f else 1f) }
    val spec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) { alpha.animateTo(1f, spec) }
    return graphicsLayer { this.alpha = alpha.value.coerceIn(0f, 1f) }
}

@Composable
internal fun ViewerThumbnail(item: ItemV2, thumbnails: ThumbnailRequests<ImageBitmap>, onTap: () -> Unit) {
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, thumbnails)
    Box(
        Modifier.fillMaxSize().pointerInput(item.id) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center,
    ) {
        thumbnail.image?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
    }
}

/** How long the viewer waits for a photo before its square thumbnail stands in. */
internal const val STAND_IN_AFTER_MS = 300L

/** How long each photo shows in a slideshow (P16.7, decision 9). */
internal const val SLIDESHOW_MS = 3_000L

/** The first photo after index [after] in [items], or null if there is none; videos are skipped. */
internal fun nextPhoto(items: List<ItemV2>, after: Int): Int? {
    for (i in (after + 1) until items.size) if (items[i].mediaType == ItemV2.MEDIA_PHOTO) return i
    return null
}

/** "12 Mar 2026, 14:05" from the capture date, else the date added. */
internal fun dateLine(item: ItemV2): String {
    val ms = if (item.createdAt > 0) item.createdAt else item.addedAt
    return formatDate(ms)
}

internal fun detailsText(item: ItemV2): String = buildString {
    if (item.caption.isNotEmpty()) appendLine("Note: " + item.caption)
    appendLine("Taken: " + if (item.createdAt > 0) formatDate(item.createdAt) else "unknown")
    appendLine("Added: " + formatDate(item.addedAt))
    if (item.width > 0 && item.height > 0) appendLine("Size: ${item.width} × ${item.height}")
    if (item.mediaType == ItemV2.MEDIA_VIDEO && item.durationMs > 0) appendLine("Length: ${duration(item.durationMs)}")
    appendLine("File: ${fileSize(item.plaintextSize)}, ${item.mimeType}")
    if (item.modifiedOnImport) append("Location removed on import") else append("Stored exactly as imported")
}.trimEnd()

internal fun fileSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> oneDecimal(bytes / (1024.0 * 1024 * 1024)) + " GB"
    bytes >= 1L shl 20 -> oneDecimal(bytes / (1024.0 * 1024)) + " MB"
    bytes >= 1L shl 10 -> "${bytes / 1024} KB"
    else -> "$bytes bytes"
}

private fun oneDecimal(v: Double): String {
    val tenths = kotlin.math.round(v * 10).toLong()
    return "${tenths / 10}.${abs(tenths % 10)}"
}

/** Local time, from the platform (commonMain has no time zone database of its own). */
internal expect fun formatDate(epochMs: Long): String

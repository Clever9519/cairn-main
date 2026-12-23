package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.audio.AudioLibrary
import com.cairnlabs.core.audio.AudioRecorderModel
import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.audio.RecorderStatus
import com.cairnlabs.core.audio.WaveformBars
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.viewer.VideoModel
import com.cairnlabs.core.viewer.VideoState
import kotlinx.coroutines.delay

/**
 * The tabs of the home screen (DESIGN.md "Tabs"): Photos, Audio since P18.1, Files since P16.5, Notes since P18.3,
 * and Vault since P21.3 (plan D3: safety, storage and settings, which left ⋮). Vault holds no items.
 */
enum class VaultTab(val label: String) { PHOTOS("Photos"), AUDIO("Audio"), FILES("Files"), NOTES("Notes"), VAULT("Vault") }

/**
 * The Audio tab (P18.1; DESIGN.md "Audio"). Recordings by day, the one
 * playing open in place as a player, and the gradient Record button. The tab
 * bar and the buttons float at the bottom and stay while the list scrolls (P21.35).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AudioScreen(
    library: AudioLibrary,
    gallery: GalleryModel<ImageBitmap>,
    newPlayer: (ItemV2) -> VideoModel,
    onRecord: () -> Unit,
    onLock: () -> Unit,
    /** A long press on the Lock button: lockdown (P15.3). */
    onLockdown: () -> Unit = {},
    onShare: (ItemV2) -> Unit,
    tabs: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    /** True while a recording is open, or one of its sheets or dialogs; false after. P18.9 (review I3): the timers' minute sweep waits. */
    onInUse: (Boolean) -> Unit = {},
    /** "Add sound files" from the phone; null where the phone cannot offer a file picker. */
    onImport: (() -> Unit)? = null,
    /** The import in progress or its summary, shown at the top of the list. */
    import: com.cairnlabs.core.imports.ImportModel? = null,
    /** The search text shared by the tabs (P16.3). Null: no search button. */
    search: com.cairnlabs.core.find.VaultSearch? = null,
    /** What matches in the other tabs, drawn under the title while a search has words (P16.3). */
    searchExtras: @Composable () -> Unit = {},
    /** The recorder or the camera is open over this tab: what plays is paused. */
    covered: Boolean = false,
    /** The list's place, kept by the caller so it outlives this screen (P22 B2). */
    list: LazyListState = rememberLazyListState(),
) {
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var open by remember { mutableStateOf<ItemV2?>(null) }
    var confirmDelete by remember { mutableStateOf<ItemV2?>(null) }
    var renaming by remember { mutableStateOf<ItemV2?>(null) }
    // P16.3: the recording whose note is being edited.
    var noting by remember { mutableStateOf<ItemV2?>(null) }
    // P18.1b: the recording whose details are shown.
    var details by remember { mutableStateOf<ItemV2?>(null) }
    val inUse = open != null || confirmDelete != null || renaming != null || noting != null || details != null
    LaunchedEffect(inUse) { onInUse(inUse) }
    DisposableEffect(Unit) { onDispose { onInUse(false) } }
    // One player at a time: the open row's. Released when another opens or the tab goes.
    val player = remember(open?.id) { open?.let(newPlayer) }
    DisposableEffect(player) { onDispose { player?.release() } }
    // Not resumed afterwards: the row stays open, with its play button.
    LaunchedEffect(covered) { if (covered) player?.pause() }

    val importShown = import != null && (import.running || import.finished)
    // Nothing recorded and nothing to say: the cat, with its own two buttons.
    val empty = showsEmptyPage(library.count == 0 && notice == null && !importShown, undoShown = gallery.lastDeleted.isNotEmpty())

    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .nestedScroll(appBar.nestedScrollConnection),
    ) {
        Column(Modifier.fillMaxSize().glassSource()) {
            LargeFlexibleTopAppBar(
                title = {
                    if (search?.open == true) SearchField(search.query, { search.query = it }, search::close) else Text("Audio")
                },
                subtitle = {
                    val filtered = library.favouritesOnly || search?.active == true
                    Text(if (filtered) "${library.shown} of ${countOf(library.count, "recording")}" else countOf(library.count, "recording"))
                },
                actions = {
                    if (search != null && !search.open) {
                        VaultIconButton(onClick = search::openSearch) {
                            Icon(VaultIcons.Search, contentDescription = "Search")
                        }
                    }
                    LockButton(onLock = onLock, onLockdown = onLockdown)
                    MoreMenu(entries = listOf(settingsEntry()))
                },
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            if (empty) {
                NoRecordings(onRecord, onImport)
            } else {
                BringImportCardIntoView(import, importShown) { list.scrollToItem(0) }
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = navBottom + TABS_HEIGHT + 104.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (import != null && importShown) {
                        item(key = "import") { ImportStatus(import, Modifier.padding(vertical = 6.dp)) }
                    }
                    if (notice != null) {
                        item(key = "notice") { NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 6.dp)) }
                    }
                    if (library.count > 0) {
                        item(key = "find") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                VaultChip("All", selected = !library.favouritesOnly, onClick = { library.setFavouritesOnly(false) })
                                FavouritesChip(library.favouritesOnly) { library.setFavouritesOnly(!library.favouritesOnly) }
                            }
                        }
                    }
                    if (library.changeFailed) {
                        item(key = "change-failed") {
                            NoticeCard(
                                "This recording could not be changed. Try again.",
                                tone = Tone.ERROR,
                                onDismiss = library::dismissChangeFailed,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    }
                    if (library.count > 0 && library.shown == 0) {
                        item(key = "nothing-matches") {
                            NothingMatches(
                                onClear = { library.setFavouritesOnly(false); search?.close() },
                                why = noMatch(search?.active == true, library.favouritesOnly, otherFilter = false),
                                searchWords = search?.terms?.joinToString(" ").orEmpty(),
                                onClearSearch = { search?.close() },
                            )
                        }
                    }
                    if (library.renameFailed) {
                        item(key = "rename-failed") {
                            NoticeCard(
                                "The recording could not be renamed. Try again.",
                                tone = Tone.ERROR,
                                onDismiss = library::dismissRenameFailed,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    }
                    if (gallery.deleteFailures > 0) {
                        item(key = "delete-failures") {
                            NoticeCard("The recording could not be deleted. Try again.", tone = Tone.ERROR, modifier = Modifier.padding(vertical = 6.dp))
                        }
                    }
                    for (group in library.groups) {
                        item(key = "day-${group.label}") { GroupLabel(group.label) }
                        items(group.items, key = { it.id.toHex() }) { item ->
                            val isOpen = open?.id == item.id
                            RecordingRow(
                                item = item,
                                label = library.label(item),
                                recorded = library.recordedAt(item),
                                gallery = gallery,
                                player = if (isOpen) player else null,
                                onToggle = { open = if (isOpen) null else item },
                                onShare = { onShare(item) },
                                onRename = { renaming = item },
                                onFavourite = { library.setFavourite(item, !item.favourite) },
                                onNote = { noting = item },
                                onDetails = { details = item },
                                // P26.7 (M1): no dialog; it moves to Recently deleted and the Undo bar shows.
                                onDelete = {
                                    if (open?.id == item.id) open = null
                                    gallery.delete(listOf(item.id)) { library.refresh() }
                                },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }

        // The gradient Record button (DESIGN.md: the tab's main job), with a small "add sound files" button beside it.
        // Hidden on the empty tab, which has its own two buttons (one gradient on a screen).
        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = !empty,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                .padding(end = 16.dp, bottom = FLOATING_GAP + TABS_HEIGHT),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onImport != null) {
                    SquareButton(VaultIcons.Add, "Add sound files", onClick = { if (import?.running != true) onImport() })
                }
                // Silent before the microphone opens, so none of it is in the new recording.
                GradientPill(VaultIcons.MicFilled, "Record", { player?.pause(); onRecord() })
            }
        }
        tabs(Modifier.align(Alignment.BottomCenter))
    }

    noting?.let { item ->
        ItemNoteDialog(
            initial = item.caption,
            onSave = { text ->
                noting = null
                library.setNote(item, text)
            },
            onDismiss = { noting = null },
        )
    }

    details?.let { item ->
        // The live copy, so a name, note or star changed while it is open shows at once.
        val live = library.groups.firstNotNullOfOrNull { g -> g.items.firstOrNull { it.id == item.id } } ?: item
        ItemDetailsSheet(live, onDismiss = { details = null }, name = library.label(live))
    }

    renaming?.let { item ->
        RenameRecordingDialog(
            item = item,
            automaticName = library.automaticName(item),
            onRename = { name ->
                renaming = null
                library.rename(item, name)
            },
            onDismiss = { renaming = null },
        )
    }

    confirmDelete?.let { item ->
        MoveToRecentlyDeletedDialog(
            title = "Move this recording to Recently deleted?",
            onConfirm = {
                confirmDelete = null
                if (open?.id == item.id) open = null
                gallery.delete(listOf(item.id)) { library.refresh() }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun NoRecordings(onRecord: () -> Unit, onImport: (() -> Unit)?) {
    StepColumn {
        Spacer(Modifier.height(24.dp))
        EmptyState(
            CatPose.Sitting(Glance.RIGHT),
            "No recordings yet",
            body = "Record straight into the vault. Encrypted as you record; never saved anywhere else.",
            bubble = VaultIcons.Mic,
        ) {
            PrimaryAction("Record", onRecord, icon = VaultIcons.MicFilled)
            if (onImport != null) TonalAction("Add sound files from this phone", onImport)
        }
        // Room to scroll the last button clear of the floating buttons and the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

/** One recording: its name, when it was made and how long it is; open, the player. */
@Composable
private fun RecordingRow(
    item: ItemV2,
    label: String,
    recorded: String,
    gallery: GalleryModel<ImageBitmap>,
    player: VideoModel?,
    onToggle: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onFavourite: () -> Unit,
    onNote: () -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val open = player != null
    // Only the open recording draws its waveform, so only it asks for the picture.
    var lease by remember { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
    DisposableEffect(item.id, item.thumbId, open) {
        val cancel = if (open) gallery.requestThumbnail(item.id) { lease = it } else null
        onDispose {
            cancel?.invoke()
            lease?.close()
            lease = null
        }
    }
    val scheme = MaterialTheme.colorScheme
    // P32.13: the row's colour and edge change with its size, not a frame before it.
    val fill by animateColorAsState(if (open) scheme.surfaceContainerHigh else scheme.surfaceContainer, VaultMotion.fadeIn(), label = "row fill")
    val edge by animateColorAsState(if (open) scheme.primary.copy(alpha = 0.35f) else scheme.outlineVariant, VaultMotion.fadeIn(), label = "row edge")
    Surface(
        color = fill,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, edge),
        modifier = modifier.fillMaxWidth(),
    ) {
        // P32.15: the size animates inside the card, so its fill and edge follow it both ways. On the Surface's own
        // modifier the card was drawn at its new size at once: opening looked right, closing snapped shut.
        Column(Modifier.animateContentSize(VaultMotion.move())) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(onClickLabel = if (open) "Close" else "Play", onClick = onToggle)
                    .heightIn(min = 68.dp)
                    .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = if (open) 4.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // A mark, not a button: the row opens and plays; the open one's controls are below.
                Box(
                    Modifier.size(44.dp).background(if (open) scheme.primaryContainer else scheme.surfaceContainerHighest, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (open) VaultIcons.GraphicEq else VaultIcons.PlayArrowFilled,
                        contentDescription = null,
                        tint = if (open) scheme.onPrimaryContainer else scheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = if (open || largeText()) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (item.favourite) {
                            Spacer(Modifier.size(6.dp))
                            Icon(VaultIcons.StarFilled, contentDescription = "Favourite", tint = scheme.primary, modifier = Modifier.size(16.dp))
                        }
                        if (item.hasTimer) {
                            Spacer(Modifier.size(6.dp))
                            TimerMark()
                        }
                    }
                    // P18.1b: when it was recorded, which a name never replaces.
                    Text(recorded, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = if (largeText()) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
                if (!open) {
                    Text(AudioDays.duration(item.durationMs), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                } else {
                    MoreMenu(
                        entries = listOf(
                            "Details" to onDetails,
                            "Rename" to onRename,
                            (if (item.favourite) "Remove from favourites" else "Add to favourites") to onFavourite,
                            noteMenuLabel(item) to onNote,
                            "Share" to onShare,
                            "Delete" to onDelete,
                        ) + timerEntries(listOf(item)),
                    )
                }
            }
            if (player != null) Player(player, lease?.value, item, onFavourite = onFavourite, onNote = onNote)
        }
    }
}

/** The open recording's player (DESIGN.md): waveform to drag along, speed, back and forward 10 s, the star and the note. */
@Composable
private fun Player(
    model: VideoModel,
    waveform: ImageBitmap?,
    item: ItemV2,
    onFavourite: () -> Unit,
    onNote: () -> Unit,
) {
    // Opening a row plays it at once.
    LaunchedEffect(model) { model.play() }
    var position by remember { mutableLongStateOf(0L) }
    LaunchedEffect(model) {
        while (true) {
            withFrameMillis { }
            position = model.positionMs()
            delay(50)
        }
    }
    val duration = model.durationMs.coerceAtLeast(1)
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
        if (model.state == VideoState.ERROR) {
            Text("This recording could not be played.", color = scheme.error, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }
        // The length is read as the finger moves: an imported file's can be known only once it plays.
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Waveform(
                waveform,
                progress = (position.toFloat() / duration).coerceIn(0f, 1f),
                played = scheme.primary,
                unplayed = scheme.onSurfaceVariant.copy(alpha = 0.4f),
                knob = scheme.primary,
                modifier = Modifier.fillMaxSize()
                    .semantics {
                        contentDescription = "Position ${AudioDays.duration(position)} of ${AudioDays.duration(duration)}"
                        progressBarRangeInfo = ProgressBarRangeInfo((position.toFloat() / duration).coerceIn(0f, 1f), 0f..1f)
                        setProgress { to ->
                            model.seek(seekAt(to, 1f, model.durationMs))
                            true
                        }
                    }
                    .pointerInput(model) {
                        detectTapGestures { at -> model.seek(seekAt(at.x, size.width.toFloat(), model.durationMs)) }
                    }
                    .pointerInput(model) {
                        detectHorizontalDragGestures(
                            onDragEnd = { model.scrubEnd() },
                            onDragCancel = { model.scrubEnd() },
                        ) { change, _ -> model.scrub(seekAt(change.position.x, size.width.toFloat(), model.durationMs)) }
                    },
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp)) {
            Text(AudioDays.duration(position), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(AudioDays.duration(duration), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            val speed = speedLabel(model.playbackSpeed)
            Surface(
                onClick = { model.changeSpeed(nextSpeed(model.playbackSpeed)) },
                shape = CircleShape,
                color = scheme.surfaceContainerHighest,
                contentColor = scheme.onSurface,
                modifier = Modifier.pressScale().semantics { contentDescription = "Playback speed $speed" },
            ) {
                Box(Modifier.heightIn(min = 36.dp).widthIn(min = 52.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(speed, style = MaterialTheme.typography.labelLarge)
                }
            }
            VaultIconButton(onClick = { model.skip(-10_000) }) { Icon(VaultIcons.Replay10, contentDescription = "Back 10 seconds") }
            // Solid Ember, so play and pause stand out; the gradient stays with Record (principle 2).
            VaultFilledIconButton(
                onClick = model::toggle,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = scheme.primary, contentColor = scheme.onPrimary),
                modifier = Modifier.size(64.dp),
            ) {
                // Play and pause morph into each other (P22 B11): a quick swap in place.
                val swap = VaultMotion.swap()
                AnimatedContent(model.playing, transitionSpec = { swap.together }, label = "play or pause") { playing ->
                    Icon(
                        if (playing) VaultIcons.PauseFilled else VaultIcons.PlayArrowFilled,
                        contentDescription = if (playing) "Pause" else "Play",
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            VaultIconButton(onClick = { model.skip(10_000) }) { Icon(VaultIcons.Forward10, contentDescription = "Forward 10 seconds") }
            // P18.1b: the favourite star on the open recording.
            VaultIconButton(onClick = onFavourite) {
                Icon(
                    if (item.favourite) VaultIcons.StarFilled else VaultIcons.Star,
                    contentDescription = if (item.favourite) "Remove from favourites" else "Add to favourites",
                    tint = if (item.favourite) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        }
        // P16.3: the note, in full; a tap edits it. P18.1b: with none, a line that adds one.
        Row(
            Modifier.fillMaxWidth()
                .padding(top = 12.dp)
                .clip(MaterialTheme.shapes.small)
                .background(scheme.surfaceContainerHighest.copy(alpha = 0.6f))
                .clickable(onClickLabel = noteMenuLabel(item), onClick = onNote)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(VaultIcons.StickyNote, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text(
                item.caption.ifEmpty { "Add a note" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.caption.isEmpty()) scheme.onSurfaceVariant else scheme.onSurface,
            )
        }
    }
}

/** The speed a tap on the speed pill goes to next: 1×, 1.5×, 2×, 0.75×, and round again. */
internal fun nextSpeed(speed: Float): Float = PLAYBACK_SPEEDS[(PLAYBACK_SPEEDS.indexOf(speed) + 1) % PLAYBACK_SPEEDS.size]

private val PLAYBACK_SPEEDS = listOf(1f, 1.5f, 2f, 0.75f)

internal fun speedLabel(speed: Float): String = when (speed) {
    1f -> "1×"
    2f -> "2×"
    else -> "$speed×"
}

/**
 * A recording's waveform from its thumbnail (white bars on black, P18.1),
 * tinted by reading brightness as coverage: [played] up to [progress],
 * [unplayed] after, with a [knob] at [progress]. A sound file from the phone has
 * no thumbnail: the same bars, all of one height, so both kinds look and drag alike.
 */
@Composable
internal fun Waveform(image: ImageBitmap?, progress: Float, played: Color, unplayed: Color, knob: Color, modifier: Modifier = Modifier) {
    val playedFilter = remember(played) { coverageFilter(played) }
    val unplayedFilter = remember(unplayed) { coverageFilter(unplayed) }
    Canvas(modifier) {
        val split = size.width * progress.coerceIn(0f, 1f)
        if (image == null) {
            clipRect(right = split) { evenBars(played) }
            clipRect(left = split) { evenBars(unplayed) }
        } else {
            val dst = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            clipRect(right = split) { drawImage(image, dstSize = dst, colorFilter = playedFilter) }
            clipRect(left = split) { drawImage(image, dstSize = dst, colorFilter = unplayedFilter) }
        }
        // Inside the edges, so it is whole at both ends.
        val r = KNOB.toPx()
        val x = split.coerceIn(r, maxOf(r, size.width - r))
        drawLine(knob, Offset(x, r), Offset(x, size.height - r), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(knob, r, Offset(x, size.height / 2))
    }
}

private val KNOB = 6.dp

/** The waveform picture's bars ([WaveformBars]), all of one height. */
private fun DrawScope.evenBars(color: Color) {
    val slot = size.width / WaveformBars.COUNT
    val wide = slot * 0.6f
    val tall = size.height * 0.3f
    for (i in 0 until WaveformBars.COUNT) {
        drawRoundRect(color, Offset(i * slot + (slot - wide) / 2, (size.height - tall) / 2), Size(wide, tall), CornerRadius(wide / 2))
    }
}

/** The place in a recording of [durationMs] for a finger at [x] on a bar [width] wide. */
internal fun seekAt(x: Float, width: Float, durationMs: Long): Long =
    if (width <= 0f || durationMs <= 0) 0 else ((x / width).coerceIn(0f, 1f).toDouble() * durationMs).toLong()

/** Every pixel becomes [color], with the source's brightness as its alpha. */
private fun coverageFilter(color: Color): ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0f, 0f, 0f, 0f, color.red * 255f,
            0f, 0f, 0f, 0f, color.green * 255f,
            0f, 0f, 0f, 0f, color.blue * 255f,
            0.299f * color.alpha, 0.587f * color.alpha, 0.114f * color.alpha, 0f, 0f,
        ),
    ),
)

/**
 * The recorder (P18.1; DESIGN.md): a large timer, the live waveform,
 * Discard top left (away from the thumb), Pause, and the gradient Stop and
 * save. Opening it starts recording at once. The screen stays on; after 30 s
 * without a touch it dims to a dark clock that moves a little each minute,
 * against burn-in. A touch brings it back.
 */
@Composable
fun RecorderScreen(model: AudioRecorderModel, onClose: () -> Unit, onOpenSettings: () -> Unit, locked: Boolean = false) {
    LaunchedEffect(model) { model.start() }
    var confirmDiscard by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            now = withFrameMillis { it }
            if (lastTouch == 0L) lastTouch = now
            delay(250)
        }
    }
    val active = model.active
    val dimmed = active && now - lastTouch > DIM_AFTER_MS
    // Once a recording has started, its end (saved or discarded) closes the screen; a problem stays to be read.
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(model.status, model.problem) {
        if (model.active) started = true
        if (started && model.status == RecorderStatus.IDLE && model.problem == null) onClose()
    }

    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize()
            .background(if (dimmed) Color.Black else scheme.surface)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        lastTouch = now
                    }
                }
            },
    ) {
        if (dimmed) {
            // A dark clock, moved a little each minute against burn-in.
            val minute = ((now / 60_000) % 6).toInt()
            Text(
                AudioDays.duration(model.elapsedMs),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 56.sp,
                fontWeight = FontWeight.Light,
                modifier = Modifier.align(Alignment.Center).offset { IntOffset(((minute - 3) * 12).dp.roundToPx(), ((minute % 3 - 1) * 16).dp.roundToPx()) },
            )
            return@Box
        }
        val paused = model.status == RecorderStatus.PAUSED
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.widthIn(min = 88.dp)) {
                    VaultTextButton(
                        onClick = { if (active) confirmDiscard = true else onClose() },
                        enabled = model.status != RecorderStatus.SAVING,
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSurfaceVariant),
                    ) { Text(if (active) "Discard" else "Close") }
                }
                Text(
                    RECORDER_TITLE,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                // P26.6 (L5): the favourite star sits in the top bar, next to the title; the locked recorder has none.
                Box(Modifier.widthIn(min = 88.dp), contentAlignment = Alignment.CenterEnd) {
                    if (active && !locked) {
                        VaultIconButton(onClick = { lastTouch = now; model.changeFavourite(!model.favourite) }) {
                            Icon(
                                if (model.favourite) VaultIcons.StarFilled else VaultIcons.Star,
                                contentDescription = if (model.favourite) "Remove from favourites" else "Add to favourites",
                                tint = if (model.favourite) scheme.primary else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        AudioDays.duration(model.elapsedMs),
                        style = MaterialTheme.typography.displayLarge,
                        fontSize = 64.sp,
                        lineHeight = 72.sp,
                        textAlign = TextAlign.Center,
                    )
                    val statusColor = if (paused) scheme.onSurfaceVariant else scheme.error
                    Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        recorderStatusLine(model.status)?.let { line ->
                            Box(Modifier.size(8.dp).background(statusColor, CircleShape))
                            Text(line, style = MaterialTheme.typography.labelLarge, color = statusColor)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    LiveWaveform(model.recentLevels, paused, Modifier.fillMaxWidth().height(88.dp))
                    Spacer(Modifier.height(16.dp))
                    // Optional: name it now or later (Rename). Typing keeps the screen from dimming.
                    // P23.4: the locked recorder offers none of these: they live in the index, which is not open.
                    if (active && !locked) {
                        RecordingNameField(
                            value = model.name,
                            onValueChange = { lastTouch = now; model.changeName(it) },
                            automaticName = "Recording, day and time",
                        )
                        Spacer(Modifier.height(8.dp))
                        // P18.1b: a note, saved with the recording like the name (the star is in the top bar, P26.6).
                        RecordingNoteField(
                            value = model.note,
                            onValueChange = { lastTouch = now; model.changeNote(it) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    // P32.4: the locked recorder always says it is locked and where its recordings go, where the
                    // vault's recorder has its name and note.
                    if (locked) {
                        LockedRecorderBadge()
                        Spacer(Modifier.height(8.dp))
                    }
                    model.problem?.let { problem ->
                        NoticeCard(
                            if (locked) lockedRecorderProblemText(problem) else recorderProblemText(problem),
                            tone = Tone.ERROR,
                            onDismiss = { model.dismissProblem(); onClose() },
                            action = if (problem == RecorderProblem.NO_PERMISSION) ({
                                VaultTextButton(onClick = onOpenSettings, contentPadding = PaddingValues(0.dp)) { Text("Open settings") }
                            }) else null,
                        )
                    }
                    if (model.status == RecorderStatus.SAVING) Text("Saving…", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                }
            }
            Row(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VaultFilledIconButton(
                    onClick = { if (paused) model.resume() else model.pause() },
                    enabled = active,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.onSurface),
                    modifier = Modifier.size(64.dp),
                ) {
                    Icon(
                        if (paused) VaultIcons.MicFilled else VaultIcons.PauseFilled,
                        contentDescription = if (paused) "Resume" else "Pause",
                        modifier = Modifier.size(30.dp),
                    )
                }
                PrimaryAction("Stop and save", model::stop, Modifier.weight(1f), enabled = active, icon = VaultIcons.StopFilled)
            }
        }
    }

    if (confirmDiscard) {
        VaultDialog(
            title = "Discard this recording?",
            onDismiss = { confirmDiscard = false },
            confirm = DialogAction(
                "Discard",
                {
                    confirmDiscard = false
                    model.discard()
                },
                DialogStyle.DANGER,
            ),
            dismiss = DialogAction("Keep recording", { confirmDiscard = false }),
            text = "It is deleted, not saved.",
            icon = VaultIcons.DeleteForever,
            tone = Tone.ERROR,
        )
    }
}

internal const val RECORDER_TITLE = "New recording"

/** P32.4: the locked recorder's line under the waveform (the locked camera says the same under its shutter). */
@Composable
private fun LockedRecorderBadge() {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(VaultIcons.Lock, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(LockedRecorderText.BADGE, style = MaterialTheme.typography.bodyMedium, color = tint, textAlign = TextAlign.Center)
    }
}

/** The line under the recorder's timer; null while nothing is being recorded. */
internal fun recorderStatusLine(status: RecorderStatus): String? = when (status) {
    RecorderStatus.RECORDING -> "Recording"
    RecorderStatus.PAUSED -> "Paused"
    RecorderStatus.IDLE, RecorderStatus.SAVING -> null
}

internal fun recorderProblemText(problem: RecorderProblem): String = when (problem) {
    RecorderProblem.NO_PERMISSION -> "The vault is not allowed to use the microphone."
    RecorderProblem.COULD_NOT_START -> "The microphone would not start. Another app may be using it."
    RecorderProblem.FAILED -> "The recording stopped by error and was not saved."
    RecorderProblem.LOCKED -> "The vault locked before the recording was saved, so it was deleted."
    RecorderProblem.CANNOT_SEAL -> LockedRecorderText.NOT_READY
}

/** The recorder's live waveform: newest on the right; faded while paused. */
@Composable
private fun LiveWaveform(levels: List<Float>, paused: Boolean, modifier: Modifier = Modifier) {
    val bar = MaterialTheme.colorScheme.primary.copy(alpha = if (paused) 0.4f else 1f)
    Canvas(modifier) {
        val slots = AudioRecorderModel.RECENT_LEVELS
        val slot = size.width / slots
        val barWidth = slot * 0.6f
        // P26.6 (L5): it grows from the centre, so it fills both halves; once full it is as before, newest on the right.
        val start = (slots - levels.size) / 2f
        for ((i, level) in levels.withIndex()) {
            val h = maxOf(barWidth, level * size.height * 0.9f)
            val x = (start + i) * slot + (slot - barWidth) / 2
            drawRoundRect(bar, Offset(x, (size.height - h) / 2), Size(barWidth, h), CornerRadius(barWidth / 2))
        }
    }
}

private const val DIM_AFTER_MS = 30_000L

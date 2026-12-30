package com.cairnlabs.core.ui

import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.audio.AudioShow
import com.cairnlabs.core.audio.AudioSort
import com.cairnlabs.core.gallery.TimerActions
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberTabButtons
import com.cairnlabs.core.ui.ember.emberTabPage
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberEmptyState
import com.cairnlabs.core.ui.ember.EmberGroupGap
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.EmberTint
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.GroupPos
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.emberListEdge
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.ember.groupPos
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.viewer.VideoModel
import kotlinx.coroutines.delay

/**
 * The tabs of the home screen (DESIGN.md "Tabs"): Photos, Audio since P18.1, Files since P16.5, Notes since P18.3,
 * and Vault since P21.3 (plan D3: safety, storage and settings, which left ⋮). Vault holds no items.
 */
enum class VaultTab(val label: String) { PHOTOS("Photos"), AUDIO("Audio"), FILES("Files"), NOTES("Notes"), VAULT("Vault") }

/**
 * The Audio tab (P18.1; DESIGN.md "Audio"). Recordings by day, the open
 * one on its own page over the list ([RecordingPage]), and the gradient Record button. The tab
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
    /** P36.7: Share and Delete in the bar while choosing. */
    onShareChosen: (List<ItemV2>) -> Unit = {},
    onDeleteChosen: () -> Unit = {},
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
    /** What was said, on a recording's page (speech to text); null where this build has no speech model. */
    transcripts: TranscriptActions? = null,
) {
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Android's Ember look (docs/android-ember-plan.md); every other platform keeps the look below unchanged.
    val ember = emberUi()
    // P36.7: kept by the library, so that choosing closes it.
    val open = library.open
    var confirmDelete by remember { mutableStateOf<ItemV2?>(null) }
    var renaming by remember { mutableStateOf<ItemV2?>(null) }
    // P16.3: the recording whose note is being edited.
    var noting by remember { mutableStateOf<ItemV2?>(null) }
    // P18.1b: the recording whose details are shown.
    var details by remember { mutableStateOf<ItemV2?>(null) }
    val inUse = open != null || confirmDelete != null || renaming != null || noting != null || details != null
    LaunchedEffect(inUse) { onInUse(inUse) }
    DisposableEffect(Unit) { onDispose { onInUse(false) } }
    // One player at a time: the open recording's. Released when another opens, its page is left or the tab goes.
    val player = remember(open?.id) { open?.let(newPlayer) }
    DisposableEffect(player) { onDispose { player?.release() } }
    DisposableEffect(library) { onDispose { library.closeOpen() } }
    // Not resumed afterwards: the page stays open, with its play button.
    LaunchedEffect(covered) { if (covered) player?.pause() }

    val importShown = import != null && (import.running || import.finished)
    // Nothing recorded and nothing to say: the cat, with its own two buttons.
    val empty = showsEmptyPage(library.count == 0 && notice == null && !importShown, undoShown = gallery.lastDeleted.isNotEmpty())
    // P36.7: several recordings chosen for one action. Ember only: the old look has no bar for it.
    val choosing = ember && library.choice.choosing

    // P36.1: while searching only the field, its filters and the results show.
    val searching = search?.open == true && !choosing
    val results = remember(searching) { LazyListState() }
    val shownList = if (searching) results else list
    // P36.7: Record and "+" slide away while scrolling down, as on Photos.
    val buttons = rememberFloatingHide(shownList, null)

    // P36.13: rows stay readable in a wide window.
    val edge = emberListEdge(twoSides = false)

    // Search, Lock and the ⋮, the same in both looks.
    val topButtons: @Composable (List<Pair<String, (() -> Unit)?>>) -> Unit = { entries ->
        // The new look has Search in the bottom bar.
        if (search != null && !search.open && !ember) {
            VaultIconButton(onClick = search::openSearch) {
                Icon(VaultIcons.Search, contentDescription = "Search")
            }
        }
        LockButton(onLock = onLock, onLockdown = onLockdown)
        MoreMenu(entries = entries)
    }
    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .then(if (searching || ember) Modifier else Modifier.nestedScroll(appBar.nestedScrollConnection)),
    ) {
        // Under a recording's page the list is not read out.
        Column(Modifier.fillMaxSize().then(if (open != null) Modifier.clearAndSetSemantics { } else Modifier).emberTabPage().aboveKeyboard(searching).glassSource()) {
            if (ember && !searching) {
                val places = LocalTabPlaces.current
                EmberPhotosTopRow(
                    selected = if (choosing) library.choice.ids.size else null,
                    navigation = {
                        if (choosing) {
                            EmberCircleButton(VaultIcons.Close, "Cancel selection", library.choice::clear, Modifier.padding(start = 16.dp, end = 12.dp))
                        }
                    },
                    head = TabHead("Audio", shownNumber(library.shown, "recording")),
                    actions = { EmberBarButtons {
                        if (choosing) {
                            // "Delete after…" is a pill under the bar; what else a timer offers is here.
                            val rest = timerEntries(library.chosenItems).filterNot { it.first == TimerActions.DELETE_AFTER }
                            if (rest.any { it.second != null }) MoreMenu(entries = rest)
                        } else {
                            topButtons(
                                tabMenu(
                                    select = if (library.count > 0) library.choice::start else null,
                                    own = emptyList(),
                                    places = places,
                                    settings = settingsEntry(),
                                ),
                            )
                        }
                    } },
                )
                if (choosing) {
                    val chosen = library.chosenItems
                    val shownCount = library.groups.sumOf { it.items.size }
                    EmberChoosingPills(
                        all = shownCount > 0 && chosen.size >= shownCount,
                        busy = gallery.deleting,
                        onAll = library::selectAll,
                        onNone = library.choice::clear,
                        deleteAfter = timerEntries(chosen).firstOrNull { it.first == TimerActions.DELETE_AFTER }?.second,
                        hasTimers = LocalTimerActions.current != null,
                    )
                }
            } else if (search != null && searching) SearchTopBar(search, onLock, onLockdown) else LargeFlexibleTopAppBar(
                title = { Text("Audio") },
                subtitle = {
                    val filtered = library.favouritesOnly || search?.active == true
                    Text(if (filtered) "${library.shown} of ${countOf(library.count, "recording")}" else countOf(library.count, "recording"))
                },
                actions = { EmberBarButtons {
                    topButtons(listOf(settingsEntry()))
                }},
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    // Ember: no bar fill when the list scrolls under the title; the canvas stays quiet.
                    scrolledContainerColor = if (ember) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            if (empty && !searching) {
                NoRecordings(onRecord, onImport)
            } else {
                BringImportCardIntoView(import, importShown) { list.scrollToItem(0) }
                val filter = audioFilter(library, searching, choosing)
                LazyColumn(
                    state = shownList,
                    contentPadding = PaddingValues(start = edge, end = edge, bottom = listBottom(searching, navBottom + tabsHeight() + 104.dp)),
                    // Ember: a day's recordings read as one grouped card, its rows 2 dp apart.
                    verticalArrangement = Arrangement.spacedBy(if (ember) EmberGroupGap else 8.dp),
                    modifier = Modifier.fillMaxSize().nestedScroll(buttons.connection),
                ) {
                    if (import != null && importShown && !searching) {
                        item(key = "import") { ImportStatus(import, Modifier.padding(vertical = 6.dp)) }
                    }
                    if (notice != null && !searching) {
                        item(key = "notice") { NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 6.dp)) }
                    }
                    if (library.count > 0 && !choosing && filter?.inHeader != true) {
                        item(key = "find") {
                            if (filter != null) {
                                FilterRow(filter.chosen, filter.button, places = filter.places)
                            } else {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    VaultChip("All", selected = !library.favouritesOnly, onClick = { library.setFavouritesOnly(false) })
                                    FavouritesChip(library.favouritesOnly) { library.setFavouritesOnly(!library.favouritesOnly) }
                                }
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
                    val shelf = library.shelfPage
                    if (shelf.empty.ofCloud()) {
                        item(key = "cloud-empty") { CloudEmpty(shelf.empty, "recordings", { library.cloud.choose(com.cairnlabs.core.gallery.Shelf.CLOUD) }) }
                    } else if (library.shown == 0 && (library.count > 0 || (searching && search?.active == true))) {
                        item(key = "nothing-matches") {
                            NothingMatches(
                                onClear = { library.clearFilter(); search?.close() },
                                why = noMatch(search?.active == true, library.favouritesOnly, otherFilter = library.show == AudioShow.WITH_NOTE || !library.range.any),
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
                            NoticeCard(recordingsNotDeletedText(gallery.deleteFailures), tone = Tone.ERROR, modifier = Modifier.padding(vertical = 6.dp))
                        }
                    }
                    for (group in library.groups) {
                        // By length or by name the list has no headings (P36.7).
                        if (group.label.isNotEmpty()) item(key = "day-${group.label}") {
                            if (ember) EmberLibraryHeader(group.label, group.items.size, end = filter?.button?.takeIf { filter.inHeader && group === library.groups.first() }) else GroupLabel(group.label)
                        }
                        items(group.items, key = { it.id.toHex() }) { item ->
                            RecordingRow(
                                item = item,
                                label = if (ember) shownRecordingName(library.label(item), item.originalName, uses24HourClock()) else library.label(item),
                                recorded = if (ember) clockStamp(library.shortRecordedAt(item), uses24HourClock()) else library.recordedAt(item),
                                onOpen = { library.tap(item) },
                                choosing = choosing,
                                chosen = item.id in library.choice,
                                onChoose = { library.choice.toggle(item.id) },
                                modifier = Modifier.animateItem(),
                                pos = if (ember) groupPos(group.items.indexOfFirst { it.id == item.id }, group.items.size) else GroupPos.Single,
                                inCloud = library.cloud.isInCloud(item.id),
                            )
                        }
                    }
                    if (ember && shelf.more > 0 && !choosing && !searching) {
                        item(key = "more-in-cloud") { MoreInCloud(shelf.more, { library.cloud.choose(com.cairnlabs.core.gallery.Shelf.CLOUD) }) }
                    }
                }
            }
        }


        // The gradient Record button (DESIGN.md: the tab's main job), with a small "add sound files" button beside it.
        // Hidden on the empty tab, which has its own two buttons (one gradient on a screen).
        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = !empty && !searching && !choosing && buttons.shown,
            enter = if (ember) EmberMotion.riseUp(emberReduced()) else pop.enter,
            exit = if (ember) EmberMotion.dropDown() else pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).emberTabButtons().navigationBarsPadding()
                .padding(end = edge, bottom = FLOATING_GAP + tabsHeight()),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onImport != null) {
                    val add = { if (import?.running != true) onImport() }
                    if (ember) EmberAddButton("Add sound files", add) else SquareButton(VaultIcons.Add, "Add sound files", onClick = add)
                }
                // Silent before the microphone opens, so none of it is in the new recording.
                // Ember: the recorder grows out of this button (container transform; the recorder's layer grows from RECORDER).
                GradientPill(VaultIcons.MicFilled, "Record", { player?.pause(); onRecord() }, Modifier.emberOrigin(EmberKeys.RECORDER, corner = 28.dp))
            }
        }
        if (!choosing) {
            if (!searching) tabs(Modifier.align(Alignment.BottomCenter))
        }
        if (choosing) {
            val chosen = library.chosenItems
            val allFavourite = library.allChosenFavourite
            val cloudParts = LocalCloudPages.current?.parts
            EmberChosenBar(
                if (library.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) cloudChosenActions(
                    chosen.size,
                    busy = gallery.deleting,
                    onDownload = cloudParts?.let { parts -> { parts.download(chosen); library.choice.clear() } },
                    onShare = { onShareChosen(chosen) },
                    onDelete = onDeleteChosen,
                ) else audioActions(
                    chosen = chosen.size,
                    allFavourite = allFavourite,
                    deleting = gallery.deleting,
                    onShare = { onShareChosen(chosen) },
                    onFavourite = { library.setFavourite(chosen.map { it.id }, !allFavourite) },
                    onDelete = onDeleteChosen,
                ),
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
        // The open recording's page, over the whole tab; Back closes it first (the app's Back handler).
        if (open != null && player != null) {
            val item = open
            var lease by remember(item.id) { mutableStateOf<ThumbnailLease<ImageBitmap>?>(null) }
            DisposableEffect(item.id, item.thumbId) {
                val cancel = gallery.requestThumbnail(item.id) { lease = it }
                onDispose {
                    cancel?.invoke()
                    lease?.close()
                    lease = null
                }
            }
            val smart = LocalSmartSearch.current
            val is24 = uses24HourClock()
            val menu = listOf(
                "Details" to { details = item },
                "Rename" to { renaming = item },
                (if (item.favourite) "Remove from favourites" else "Add to favourites") to { library.setFavourite(item, !item.favourite) },
                noteMenuLabel(item) to { noting = item },
                "Share" to { onShare(item) },
                // P26.7 (M1): no dialog; it moves to Recently deleted and the Undo bar shows.
                "Delete" to {
                    library.closeOpen()
                    gallery.delete(listOf(item.id)) { library.refresh() }
                },
            ) + timerEntries(listOf(item))
            RecordingPage(
                item = item,
                name = shownRecordingName(library.label(item), item.originalName, is24),
                recorded = clockStamp(library.shortRecordedAt(item), is24),
                player = player,
                waveform = lease?.value,
                terms = search?.terms.orEmpty(),
                transcripts = transcripts,
                menu = menu,
                onClose = library::closeOpen,
                onFavourite = { library.setFavourite(item, !item.favourite) },
                onNote = { noting = item },
                onTurnOn = { smart?.onOpen?.invoke() },
                problems = listOfNotNull(
                    "This recording could not be changed. Try again.".takeIf { library.changeFailed },
                    "The recording could not be renamed. Try again.".takeIf { library.renameFailed },
                ),
            )
        }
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
        val name = library.label(live)
        ItemDetailsSheet(live, onDismiss = { details = null }, name = if (emberUi()) shownRecordingName(name, live.originalName, uses24HourClock()) else name)
    }

    renaming?.let { item ->
        RenameRecordingDialog(
            item = item,
            automaticName = library.automaticName(item).let { if (emberUi()) clockStamp(it, uses24HourClock()) else it },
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
                if (open?.id == item.id) library.closeOpen()
                gallery.delete(listOf(item.id)) { library.refresh() }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun NoRecordings(onRecord: () -> Unit, onImport: (() -> Unit)?) {
    if (emberUi()) {
        EmberNoRecordings(onRecord, onImport)
        return
    }
    StepColumn {
        Spacer(Modifier.height(24.dp))
        EmptyState(
            CatPose.Sitting(Glance.RIGHT),
            "No recordings yet",
            body = "Record straight into the vault. Encrypted as you record; never saved anywhere else.",
            bubble = VaultIcons.Mic,
        ) {
            CreateAction("Record", onRecord, icon = VaultIcons.MicFilled)
            if (onImport != null) TonalAction("Add sound files from this phone", onImport)
        }
        // Room to scroll the last button clear of the floating buttons and the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

/** Ember: the empty tab: the coral tint circle, the same words and the same two buttons, centred (adapting.md "Empty states"). */
@Composable
private fun EmberNoRecordings(onRecord: () -> Unit, onImport: (() -> Unit)?) {
    StepColumn {
        Spacer(Modifier.height(48.dp))
        EmberEmptyState(
            VaultIcons.Mic,
            "No recordings yet",
            modifier = Modifier.arrive(),
            body = "Record straight into the vault. Encrypted as you record; never saved anywhere else.",
            tint = emberAudioTint(),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CreateAction("Record", onRecord, Modifier.emberOrigin(EmberKeys.RECORDER, corner = 28.dp), icon = VaultIcons.MicFilled)
                if (onImport != null) TonalAction("Add sound files from this phone", onImport)
            }
        }
        // Room to scroll the last button clear of the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

/** Ember: the brand's coral tint, the one colour every recording's circle takes (P36.7). */
@Composable
private fun emberAudioTint(): EmberTint = Ember.colors.tints.coral

/** One recording: its name, when it was made and how long it is. A tap opens its page. */
@Composable
private fun RecordingRow(
    item: ItemV2,
    label: String,
    recorded: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    /** Where the row sits in its day's group (Ember's grouped rows); unused by the old look. */
    pos: GroupPos = GroupPos.Single,
    /** P36.7 (Ember): the list is choosing, this row is chosen, and a long press chooses it. */
    choosing: Boolean = false,
    chosen: Boolean = false,
    onChoose: () -> Unit = {},
    /** Only in the backup: its mark, in the new look. */
    inCloud: Boolean = false,
) {
    if (emberUi()) {
        EmberRecordingCard(item, label, recorded, pos, onOpen, modifier, choosing, chosen, onChoose, inCloud)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = "Open", onClick = onOpen)
                .heightIn(min = 68.dp)
                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // A mark, not a button: the row opens its page.
            Box(Modifier.size(44.dp).background(scheme.surfaceContainerHighest, CircleShape), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.PlayArrowFilled, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.titleSmall, maxLines = if (largeText()) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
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
            Text(AudioDays.duration(item.durationMs), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
    }
}

/**
 * Ember: a recording as a grouped row (components.md 7 with the audio recipe in adapting.md): the coral circle with
 * play, the name and when it was recorded, its length in tabular figures.
 */
@Composable
private fun EmberRecordingCard(
    item: ItemV2,
    label: String,
    recorded: String,
    pos: GroupPos,
    onOpen: () -> Unit,
    modifier: Modifier,
    choosing: Boolean,
    chosen: Boolean,
    onChoose: () -> Unit,
    inCloud: Boolean,
) {
    val c = Ember.colors
    EmberLibraryCard(pos, modifier, selected = chosen, pressable = true) {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(
                    onClickLabel = if (choosing) null else "Open",
                    onLongClickLabel = "Select",
                    onLongClick = onChoose,
                    onClick = onOpen,
                )
                .then(if (choosing) Modifier.semantics { selected = chosen } else Modifier)
                .heightIn(min = 72.dp)
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A mark, not a button: the row opens its page.
            if (chosen) {
                Box(Modifier.size(40.dp).background(c.inverse, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(VaultIcons.Check, contentDescription = "Selected", tint = c.onInverse, modifier = Modifier.size(22.dp))
                }
            } else {
                EmberTintCircle(VaultIcons.PlayArrowFilled, emberAudioTint())
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label,
                        style = Ember.type.listTitle,
                        color = c.textPrimary,
                        // The automatic name ends in its time, which one line cuts on a narrow phone (P36.7).
                        maxLines = if (largeText()) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.favourite) {
                        Spacer(Modifier.size(6.dp))
                        Icon(VaultIcons.StarFilled, contentDescription = "Favourite", tint = c.textSecondary, modifier = Modifier.size(16.dp))
                    }
                    if (item.hasTimer) {
                        Spacer(Modifier.size(6.dp))
                        TimerMark()
                    }
                }
                // When it was recorded, which a name never replaces.
                Text(
                    recorded,
                    style = Ember.type.meta,
                    color = c.textSecondary,
                    maxLines = if (largeText()) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(AudioDays.duration(item.durationMs), style = Ember.type.meta.copy(fontFeatureSettings = "tnum"), color = c.textSecondary)
            if (inCloud) CloudRowMark(Modifier.padding(start = 10.dp))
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
    // Ember (Android only): its type and colours, and the coral record circle; the flow is the same.
    val ember = emberUi()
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
        // P36.7 (Ember, large text): between the two top buttons the title breaks in the middle of a word, so it gets
        // a line of its own under them.
        val titleUnder = ember && largeText()
        val title: @Composable (Modifier) -> Unit = { place ->
            Text(
                RECORDER_TITLE,
                style = if (ember) Ember.type.screenTitle else MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                modifier = place,
            )
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().emberReadable().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.widthIn(min = 88.dp)) {
                    VaultTextButton(
                        onClick = { if (active) confirmDiscard = true else onClose() },
                        enabled = model.status != RecorderStatus.SAVING,
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSurfaceVariant),
                    ) { Text(if (active) "Discard" else "Close") }
                }
                if (titleUnder) Spacer(Modifier.weight(1f)) else title(Modifier.weight(1f))
                // P26.6 (L5): the favourite star sits in the top bar, next to the title; the locked recorder has none.
                Box(Modifier.widthIn(min = 88.dp), contentAlignment = Alignment.CenterEnd) {
                    if (active && !locked) {
                        VaultIconButton(onClick = { lastTouch = now; model.changeFavourite(!model.favourite) }) {
                            Icon(
                                if (model.favourite) VaultIcons.StarFilled else VaultIcons.Star,
                                contentDescription = if (model.favourite) "Remove from favourites" else "Add to favourites",
                                tint = if (model.favourite) (if (ember) Ember.colors.textPrimary else scheme.primary) else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (titleUnder) title(Modifier.fillMaxWidth())
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        AudioDays.duration(model.elapsedMs),
                        // Ember: the count style (regular weight) at timer size, in tabular figures so digits never jump.
                        style = if (ember) Ember.type.count.copy(fontFeatureSettings = "tnum", color = Ember.colors.textPrimary) else MaterialTheme.typography.displayLarge,
                        fontSize = 64.sp,
                        lineHeight = 72.sp,
                        textAlign = TextAlign.Center,
                    )
                    val statusColor = if (ember) {
                        // Ember: a coral dot while it records (the one dot it allows); the word itself stays text-coloured.
                        if (paused) Ember.colors.textTertiary else Ember.colors.coral
                    } else {
                        if (paused) scheme.onSurfaceVariant else scheme.error
                    }
                    val statusText = if (ember) (if (paused) Ember.colors.textSecondary else Ember.colors.textPrimary) else statusColor
                    Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        recorderStatusLine(model.status)?.let { line ->
                            Box(Modifier.size(8.dp).background(statusColor, CircleShape))
                            Text(line, style = MaterialTheme.typography.labelLarge, color = statusText)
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
                            tone = if (problem.kept) Tone.WARN else Tone.ERROR,
                            onDismiss = { model.dismissProblem(); onClose() },
                            action = if (problem == RecorderProblem.NO_PERMISSION) ({
                                VaultTextButton(onClick = onOpenSettings, contentPadding = PaddingValues(0.dp)) { Text("Open settings") }
                            }) else null,
                        )
                    }
                    if (model.status == RecorderStatus.SAVING) Text("Saving…", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                }
            }
            if (ember) {
                EmberRecorderControls(model, active, paused)
            } else {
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

/**
 * Ember: the recorder's controls (adapting.md "Audio recorder"): the 76 dp circle in the brand gradient pauses and
 * resumes (capture is where it belongs), and under it the screen's one primary action, Stop and save, full width. Nothing here
 * animates: the recorder keeps its instant exit.
 */
@Composable
private fun EmberRecorderControls(model: AudioRecorderModel, active: Boolean, paused: Boolean) {
    val c = Ember.colors
    Column(
        Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        VaultFilledIconButton(
            onClick = { if (paused) model.resume() else model.pause() },
            enabled = active,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.Transparent,
                contentColor = Brand.OnEmber,
                disabledContainerColor = c.inverseDisabled,
                disabledContentColor = c.textDisabled,
            ),
            modifier = Modifier.size(76.dp).then(if (active) Modifier.background(Brand.Gradient, CircleShape) else Modifier),
        ) {
            Icon(
                if (paused) VaultIcons.MicFilled else VaultIcons.PauseFilled,
                contentDescription = if (paused) "Resume" else "Pause",
                modifier = Modifier.size(34.dp),
            )
        }
        PrimaryAction("Stop and save", model::stop, Modifier.fillMaxWidth(), enabled = active, icon = VaultIcons.StopFilled)
    }
}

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
    RecorderProblem.STOPPED_EARLY -> "The recording stopped early because of an error. What was recorded until then is saved."
    RecorderProblem.PHONE_FULL -> "The phone is almost full, so the recording stopped. What was recorded until then is saved."
}

/** The recorder's live waveform: newest on the right; faded while paused. */
@Composable
private fun LiveWaveform(levels: List<Float>, paused: Boolean, modifier: Modifier = Modifier) {
    // Ember: the same bars in the text colour (adapting.md "Audio recorder"); the accent is the record circle's.
    val base = if (emberUi()) Ember.colors.textPrimary else MaterialTheme.colorScheme.primary
    val bar = base.copy(alpha = if (paused) 0.4f else 1f)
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

/** The new look's filter on Audio: its own kinds and orders, and the months a recording was made in. */
@Composable
private fun audioFilter(library: AudioLibrary, searching: Boolean, choosing: Boolean): ListFilter? {
    val chosen = chosenFilters(
        library.show.label.takeIf { library.show != AudioShow.ALL }, library.range,
        onShowAll = { library.setShow(AudioShow.ALL) },
        onAnyTime = { library.setLook(library.show, MonthRange(), library.sort) },
    )
    val places = if (library.shelfPage.bar) PlaceChoice(library.cloud.shelf, library.cloud::choose) else null
    return listFilter(chosen, searching, choosing, headers = library.groups.count { it.label.isNotEmpty() }, places = places) { close ->
        // Cloud has its own two orders.
        if (library.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) FilterSheet(
            shows = AudioShow.entries, show = library.show, showLabel = { it.label },
            range = library.range, months = { library.monthsHere() },
            orders = com.cairnlabs.core.gallery.CloudSort.entries, order = library.cloud.sort, orderLabel = ::cloudSortLabel,
            count = { show, range, _ -> library.countWith(show, range) },
            onDone = { show, range, order -> close(); library.setLook(show, range, library.sort); library.cloud.choose(order) },
            onDismiss = close,
            list = library.groups,
        ) else FilterSheet(
            shows = AudioShow.entries, show = library.show, showLabel = { it.label },
            range = library.range, months = { library.monthsHere() },
            orders = AudioSort.entries, order = library.sort, orderLabel = { it.short },
            count = { show, range, _ -> library.countWith(show, range) },
            onDone = { show, range, order -> close(); library.setLook(show, range, order) },
            onDismiss = close,
            list = library.groups,
        )
    }
}

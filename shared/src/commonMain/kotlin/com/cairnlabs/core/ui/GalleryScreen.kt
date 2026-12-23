package com.cairnlabs.core.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.derivedStateOf
import androidx.compose.material3.LocalTextStyle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import com.cairnlabs.core.pro.ProPaywall
import com.cairnlabs.core.pro.ProStatus
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.TILE_PRESSED_SCALE
import com.cairnlabs.core.ui.theme.TILE_PRESS_DELAY_MS
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular

/**
 * The Photos tab (P6.1; redesigned P8.3 and P21.5): a collapsing large title
 * with the count, the notice cards that are due, the albums row, the chips and
 * the grid edge to edge, with the gradient camera button and a small Import
 * button floating over it. Long-press selects; the title bar then counts, and a
 * bar of actions takes the bottom.
 *
 * The grid is plaintext (principle 3): nothing here animates it out, or in as a
 * cascade, and a lock removes the whole screen in the same frame.
 */
@Composable
fun GalleryScreen(
    model: GalleryModel<ImageBitmap>,
    onLock: () -> Unit,
    /** A long press on the Lock button: lockdown (P15.3). */
    onLockdown: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Opens the storage page (P16.6, in ⋮ as DESIGN.md has it). Null hides it. */
    onStorage: (() -> Unit)? = null,
    /** Opens Recently deleted (P16.2, in ⋮). Null hides it. */
    onRecentlyDeleted: (() -> Unit)? = null,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    import: com.cairnlabs.core.imports.ImportModel? = null,
    onAdd: () -> Unit = {},
    /** A tap on a tile while not selecting: open the viewer at that index (P6.3). */
    onOpen: (Int) -> Unit = {},
    /** Opens the vault's own camera (P7.1); the phone's camera is inside it (P8.17). */
    onCamera: () -> Unit = {},
    /** 0..1 while a phone-camera video is being encrypted into the vault (P8.7); null otherwise. */
    savingVideo: Float? = null,
    /** Shares clean copies of these items (P9.1); the caller asks first. Null hides it. */
    onShare: ((List<ItemV2>) -> Unit)? = null,
    /** The Photos | Audio bar (P18.1), drawn at the bottom; it hides only while selecting. */
    tabs: (@Composable (Modifier) -> Unit)? = null,
    /** The search text shared by the tabs (P16.3). Null: no search button. */
    search: com.cairnlabs.core.find.VaultSearch? = null,
    /** What matches in the other tabs, drawn under the title while a search has words (P16.3). */
    searchExtras: @Composable () -> Unit = {},
    /** Opens the backup page from the reminder card (P10.4). Null: no card. */
    onBackUpNow: (() -> Unit)? = null,
    /** Opens the Automatic backup page from the trouble card (P10.9). Null: no card. */
    onOpenAutoBackup: (() -> Unit)? = null,
    /** Get started (P23.6), above the photos and above the cat on an empty vault. Null: gone, or not there. */
    getStarted: GetStartedState? = null,
    /** P26.3 (D9, upsell B): runs when the one-time value card is answered; null: it is not due (or not here). */
    valueCard: (() -> Unit)? = null,
    /** The grid's place and the album it last showed, kept by the caller so both outlive this screen (P22 B2). */
    grid: LazyGridState = rememberLazyGridState(),
    shownAlbum: ShownScope = remember { ShownScope() },
    /** P22.4: where the tiles are, for the viewer's flight; the tile of the photo in the viewer is not drawn. */
    tiles: TileSpots? = null,
    /** The area's free limits, for the counter and Get Pro (Phase 11 §4.2). Null: neither. */
    allowance: com.cairnlabs.core.limits.ItemAllowance? = null,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    // P16.1: the album dialogs.
    val albumActions = remember(model) { AlbumActionsState() }
    var renameAlbum by remember { mutableStateOf(false) }
    var confirmDeleteAlbum by remember { mutableStateOf(false) }
    val album = model.openAlbum
    // One read: the items and their months together (see GalleryModel.arranged).
    val arranged = model.arranged
    val items = arranged.items
    val selecting = model.selecting
    var getPro by remember { mutableStateOf(false) }
    if (getPro) ProSheet(ProReason.None) { getPro = false }
    // P27.7 (S4): the lines of "N Pro features are now off", in a sheet.
    var proChanged by remember { mutableStateOf(false) }
    if (proChanged) {
        VaultSheet(onDismiss = { proChanged = false }, title = PRO_CHANGED_TITLE) {
            for (line in LocalProCards.current?.off.orEmpty()) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    val onGetPro = proUpsell { getPro = true }
    val counter = proCounter(allowance, PHOTO_COUNTERS, arranged)
    // P26.3 (#8): its ✕ hides the card until the vault locks; nothing is stored.
    var counterHidden by remember { mutableStateOf(false) }
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // P21.18 F11: every change of album starts at the top ([scopeStartsAtTop]).
    if (shownAlbum.startsAtTop(album?.id)) grid.requestScrollToItem(0)
    // P22 B2: tiles glide for a delete, undo or import, not for a new album, filter, search or order.
    val placement = remember(model) { TilePlacement() }
    val glide = placement.glides(arranged, GridChoice(model.openAlbumId, model.filter, model.searchTerms, model.sort))
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val tabsRoom = if (tabs != null) TABS_HEIGHT else 0.dp
    // A vault with nothing in it and nothing to say: the cat, with its own two buttons.
    val emptyVault = showsEmptyPage(
        album == null && model.inScope == 0 && !model.everythingInAlbums && model.albums.isEmpty() &&
            import?.running != true && import?.finished != true && savingVideo == null,
        undoShown = model.lastDeleted.isNotEmpty(),
    )
    val camera = floatingButtonsShown(selecting, emptyVault = emptyVault)
    // P22.6: one vocabulary (VaultMotion), read here because a transition spec is not composable.
    val pop = VaultMotion.pop()
    val swap = VaultMotion.swap()
    val bar = VaultMotion.bar()
    val titleFade = VaultMotion.fade().together

    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .nestedScroll(appBar.nestedScrollConnection),
    ) {
        Column(Modifier.fillMaxSize().glassSource()) {
            LargeFlexibleTopAppBar(
                title = {
                    AnimatedContent(selecting, transitionSpec = { titleFade }, label = "title") { sel ->
                        if (!sel && search?.open == true) {
                            SearchField(search.query, { search.query = it }, search::close)
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    galleryTitle(if (sel) model.selection.size else 0, album?.name),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                // P31.10: beside the plain "Photos" title only.
                                if (!sel && album == null) ProPill({ appBar.state.collapsedFraction }, onClick = { getPro = true })
                            }
                        }
                    }
                },
                // P26.4 (H4): no count under the plain "Photos" title (the month header has it); it says something only
                // while filtering, selecting, inside an album, or when photos sit in albums.
                subtitle = if (album != null || selecting || model.filter.active || model.searchTerms.isNotEmpty() || (model.looseOnly && model.inAlbumsCount > 0)) {
                    {
                        Text(
                            gallerySubtitle(
                                shown = items.size,
                                inScope = model.inScope,
                                inAlbums = model.inAlbumsCount,
                                filterActive = model.filter.active || model.searchTerms.isNotEmpty(),
                                looseOnly = model.looseOnly,
                                selecting = selecting,
                            ),
                            maxLines = if (largeText()) 2 else 1,
                        )
                    }
                } else {
                    null
                },
                navigationIcon = {
                    AnimatedContent(
                        when {
                            selecting -> 1
                            album != null -> 2
                            else -> 0
                        },
                        transitionSpec = { swap.together },
                        label = "navigation",
                    ) { mode ->
                        when (mode) {
                            1 -> VaultIconButton(onClick = model::clearSelection) {
                                Icon(VaultIcons.Close, contentDescription = "Cancel selection")
                            }
                            // Inside an album (P16.1): back to the whole vault.
                            2 -> VaultIconButton(onClick = model::closeAlbum) {
                                Icon(VaultIcons.ArrowBack, contentDescription = "All items")
                            }
                            else -> {}
                        }
                    }
                },
                actions = {
                    AnimatedContent(selecting, transitionSpec = { swap.together }, label = "actions") { sel ->
                        if (sel) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // P16.4: everything the grid shows (the filter applies). "None" leaves selecting.
                                val all = selectAllLabel(model.selection.size, items.size) == SELECT_NONE
                                VaultTextButton(
                                    onClick = { if (all) model.clearSelection() else model.selectAll() },
                                    enabled = !model.deleting,
                                    modifier = Modifier.semantics { contentDescription = if (all) "Select none" else "Select all" },
                                ) { Text(selectAllLabel(model.selection.size, items.size)) }
                                // Share, Favourite, Album and Delete are in the bar at the bottom; the rest is here.
                                val selected = model.selection.toList()
                                val rest: List<Pair<String, (() -> Unit)?>> = listOf(
                                    "Remove from album" to album?.let { a -> { model.removeFromAlbum(a.id, selected) } },
                                    "Use as album cover" to album?.takeIf { selected.size == 1 }?.let { a -> { model.setAlbumCover(a.id, selected.single()) } },
                                ) + timerEntries(items.filter { it.id in model.selection })
                                if (rest.any { it.second != null }) {
                                    MoreMenu(enabled = !model.albumBusy && !model.deleting, entries = rest)
                                }
                            }
                        } else {
                            Row {
                                if (search != null && !search.open) {
                                    VaultIconButton(onClick = search::openSearch) {
                                        Icon(VaultIcons.Search, contentDescription = "Search")
                                    }
                                }
                                LockButton(onLock = onLock, onLockdown = onLockdown)
                                // P21.3 (plan D3): Settings left ⋮ for the Vault tab. Storage and Recently deleted stay, left
                                // out while importing (P8.8): they replace this screen, which would end the import.
                                val selectAll: (() -> Unit)? = if (items.isNotEmpty()) model::selectAll else null
                                val deletedEntry = (if (model.deletedCount > 0) "Recently deleted (${model.deletedCount})" else "Recently deleted") to
                                    onRecentlyDeleted?.takeIf { import?.running != true }
                                MoreMenu(
                                    enabled = album == null || !model.albumBusy,
                                    entries = if (album != null) {
                                        listOf(
                                            "Select all" to selectAll,
                                            "Rename album" to { renameAlbum = true },
                                            "Delete album" to { confirmDeleteAlbum = true },
                                            deletedEntry,
                                            settingsEntry(),
                                        )
                                    } else {
                                        // P26.4 (H9): Settings last, on every tab's ⋮.
                                        listOf("Select all" to selectAll, deletedEntry, "Storage" to onStorage?.takeIf { import?.running != true }, settingsEntry())
                                    },
                                )
                            }
                        }
                    }
                },
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )

            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            // An import into an empty album shows its card in the grid below, so the empty page waits for it.
            if (album != null && model.inScope == 0 && model.albumError == null && import?.running != true && import?.finished != true) {
                EmptyAlbum()
            } else if (emptyVault) {
                // P21 phone check F8, P23.6: a new vault is exactly where Get started is needed.
                EmptyVault(
                    onCamera = onCamera,
                    onAdd = onAdd,
                    // P27.6 (S18): a notice no longer takes the empty page away; it shows above it. P27.7: so do the Pro cards.
                    notice = if (notice == null && LocalProCards.current?.let { it.showLastDay || it.showOff } != true) null else {
                        {
                            val cards = LocalProCards.current
                            if (cards?.showLastDay == true && LocalPro.current != null) {
                                NoticeCard(
                                    LAST_DAY_CARD_TEXT,
                                    tone = Tone.NEUTRAL,
                                    icon = VaultIcons.StarFilled,
                                    onDismiss = cards::hideLastDay,
                                    modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp),
                                    action = { VaultTextButton(onClick = { getPro = true }) { Text(SEE_PRO) } },
                                )
                            }
                            if (cards?.showOff == true) {
                                NoticeCard(
                                    proOffCardText(proOffFeatureCount(cards.off)),
                                    tone = Tone.NEUTRAL,
                                    icon = VaultIcons.Info,
                                    onDismiss = cards::hideOff,
                                    modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp),
                                    action = { VaultTextButton(onClick = { proChanged = true }) { Text(SEE_WHAT_CHANGED) } },
                                )
                            }
                            val n = notice
                            if (n != null) NoticeCard(
                                n,
                                onDismiss = onDismissNotice,
                                icon = if (isNewSecretNotice(n)) VaultIcons.CheckCircle else noticeIcon(Tone.INFO),
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp),
                            )
                        }
                    },
                    getStarted = getStarted?.let { state ->
                        {
                            // P26.2 (L13): on an empty tab it starts as the 56 dp pill, since the empty state has the same actions.
                            var expanded by remember { mutableStateOf(false) }
                            GetStartedCard(state.withOpen(expanded) { expanded = !expanded })
                        }
                    },
                )
            } else Box(Modifier.fillMaxSize()) {
                // The full-width rows above the first month. Each flag both shows its row below and is
                // counted for the fast-scroll thumb, so the two cannot drift apart (the backup card did).
                val showNotice = notice != null
                val showCounter = counter != null && album == null && !selecting && !counterHidden
                val showBackupReminder = model.backupDue && !selecting && album == null && onBackUpNow != null
                val trouble = model.trouble
                val showTrouble = trouble != null && !selecting && album == null && onOpenAutoBackup != null
                val showGetStarted = getStarted != null && !selecting && album == null
                // P27.7 (S4): the trial's last day and what Pro's end turned off, in the slot of the value card.
                val proCards = LocalProCards.current
                val showLastDay = proCards?.showLastDay == true && !selecting && album == null && LocalPro.current != null
                val showProOff = proCards?.showOff == true && !selecting && album == null
                val showValueCard = valueCard != null && !selecting && album == null && proView().status is ProStatus.Trial
                val showImport = import != null && (import.running || import.finished)
                val showSavingVideo = savingVideo != null
                val showAlbumError = model.albumError != null
                // P26.6 (H4): with no albums the row, its help line and its button are gone: "Albums +" is a chip in the find bar.
                val showAlbumRow = album == null && !selecting && model.albums.isNotEmpty()
                val showAllInAlbums = album == null && model.everythingInAlbums
                val showNoItems = album == null && model.inScope == 0 && !model.everythingInAlbums && model.albums.isNotEmpty()
                val showFind = !selecting && model.inScope > 0
                val showNothingMatches = items.isEmpty() && model.inScope > 0
                val showDeleteFailures = model.deleteFailures > 0
                val leading = listOf(
                    showNotice, showLastDay, showProOff, showCounter, showGetStarted, showValueCard, showTrouble, showBackupReminder, showImport, showSavingVideo, showAlbumError, showAlbumRow,
                    showAllInAlbums, showNoItems, showFind, showNothingMatches, showDeleteFailures,
                ).count { it }
                // P22.4: the flight reads where a tile is from the grid's own layout, while the grid is shown.
                if (tiles != null) {
                    DisposableEffect(tiles, grid) {
                        tiles.attach(grid)
                        onDispose { tiles.detach(grid) }
                    }
                    val months = arranged.months
                    SideEffect {
                        tiles.indexOf = { id -> tileIndex(items.indexOfFirst { it.id == id }, leading, months.map { it.start to it.count }) }
                    }
                }
                val bottomCover = with(LocalDensity.current) { (navBottom + tabsRoom).toPx() }
                BringImportCardIntoView(import, showImport) { grid.scrollToItem(0) }
                ShowTopRowsAfterSelecting(selecting, { grid.firstVisibleItemIndex }) { grid.requestScrollToItem(0) }
                // P26.11 (B3): the lazy grid keeps its first visible row when a card is put above it, so the one-time
                // value card would land above the screen until the next unlock. Near the top, the grid goes back to show it.
                LaunchedEffect(showValueCard) {
                    if (showValueCard && Snapshot.withoutReadObservation { grid.firstVisibleItemIndex } <= leading) grid.scrollToItem(0)
                }
                LazyVerticalGrid(
                    state = grid,
                    columns = GridCells.Adaptive(minSize = 108.dp),
                    contentPadding = PaddingValues(start = 3.dp, end = 3.dp, bottom = navBottom + tabsRoom + 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize().then(
                        if (tiles != null) Modifier.onGloballyPositioned { tiles.placed(it, bottomCover) } else Modifier,
                    ),
                ) {
                    // Notices and import progress scroll with the grid, above the first row.
                    if (showNotice && notice != null) {
                        item(key = "notice", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                notice,
                                onDismiss = onDismissNotice,
                                // P27.4 (S14): "Your new PIN is set." is a success: the same tick as the other done pages.
                                icon = if (isNewSecretNotice(notice)) VaultIcons.CheckCircle else noticeIcon(Tone.INFO),
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                            )
                        }
                    }
                    if (showLastDay && proCards != null) {
                        item(key = "pro-last-day", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                LAST_DAY_CARD_TEXT,
                                tone = Tone.NEUTRAL,
                                icon = VaultIcons.StarFilled,
                                onDismiss = proCards::hideLastDay,
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                                action = { VaultTextButton(onClick = { getPro = true }) { Text(SEE_PRO) } },
                            )
                        }
                    }
                    if (showProOff && proCards != null) {
                        item(key = "pro-off", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                proOffCardText(proOffFeatureCount(proCards.off)),
                                tone = Tone.NEUTRAL,
                                icon = VaultIcons.Info,
                                onDismiss = proCards::hideOff,
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                                action = { VaultTextButton(onClick = { proChanged = true }) { Text(SEE_WHAT_CHANGED) } },
                            )
                        }
                    }
                    // Phase 11 §4.2: past 80 % of a free limit.
                    if (showCounter && counter != null) {
                        item(key = "pro-counter", span = { GridItemSpan(maxLineSpan) }) {
                            ProCounterCard(counter, onGetPro, Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(), onDismiss = { counterHidden = true })
                        }
                    }
                    // P26.3 (D9, upsell B): once, in the trial, at the 25th item.
                    if (showValueCard && valueCard != null) {
                        item(key = "value-card", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                VALUE_CARD_TEXT,
                                tone = Tone.NEUTRAL,
                                icon = VaultIcons.StarFilled,
                                onDismiss = valueCard,
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                                action = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        VaultTextButton(onClick = { getPro = true; valueCard() }) { Text(SEE_PRO) }
                                        VaultTextButton(onClick = valueCard) { Text(PRO_NOT_NOW) }
                                    }
                                },
                            )
                        }
                    }
                    // P23.6: Get started, where the "Save your recovery words" card was.
                    if (showGetStarted && getStarted != null) {
                        item(key = "get-started", span = { GridItemSpan(maxLineSpan) }) {
                            GetStartedCard(getStarted, Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem())
                        }
                    }
                    // P10.9: an automatic backup failing for 3 days, where the reminder card goes (it replaces it).
                    if (showTrouble && trouble != null && onOpenAutoBackup != null) {
                        item(key = "backup-trouble", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                text = trouble.title,
                                detail = trouble.detail,
                                tone = Tone.ERROR,
                                icon = VaultIcons.Shield,
                                onDismiss = model::closeTrouble,
                                action = { VaultTextButton(onClick = onOpenAutoBackup) { Text("Open") } },
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                            )
                        }
                    }
                    // P10.4: the backup reminder, on the whole vault's grid only, and not while selecting.
                    if (showBackupReminder && onBackUpNow != null) {
                        item(key = "backup-reminder", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                text = if (model.neverBackedUp) "This vault has no backup yet" else model.lastBackupText,
                                detail = "Automatic backup is the only way to get your photos back if this phone is lost or broken.",
                                tone = Tone.WARN,
                                icon = VaultIcons.Shield,
                                onDismiss = model::closeBackupReminder,
                                action = { VaultTextButton(onClick = onBackUpNow) { Text("Back up now") } },
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                            )
                        }
                    }
                    if (showImport && import != null) {
                        item(key = "import", span = { GridItemSpan(maxLineSpan) }) {
                            ImportStatus(import, Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(), onGetPro)
                        }
                    }
                    if (showSavingVideo && savingVideo != null) {
                        item(key = "saving-video", span = { GridItemSpan(maxLineSpan) }) {
                            SavingVideo(savingVideo, Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem())
                        }
                    }
                    model.albumError?.takeIf { showAlbumError }?.let { error ->
                        item(key = "album-error", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                error,
                                tone = Tone.ERROR,
                                onDismiss = model::dismissAlbumError,
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                            )
                        }
                    }
                    // P16.1: the album row, on the whole vault's grid only, and not while selecting.
                    if (showAlbumRow) {
                        item(key = "albums", span = { GridItemSpan(maxLineSpan) }) {
                            AlbumRow(model, onNew = { albumActions.newWith = emptyList() }, modifier = Modifier.animateItem())
                        }
                    }
                    // Albums rework: every photo is in an album, or there are albums and nothing else yet.
                    if (showAllInAlbums) {
                        item(key = "all-in-albums", span = { GridItemSpan(maxLineSpan) }) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp).animateItem(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("Everything is in albums", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "New photos and videos land here until you move them.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                    if (showNoItems) {
                        item(key = "no-items", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp).animateItem(),
                                contentAlignment = Alignment.TopCenter,
                            ) { EmptyState(CatPose.Sitting(), "No photos or videos yet.", rises = false) }
                        }
                    }
                    // P16.4: the chips, and "nothing matches" when the filter hides everything.
                    if (showFind) {
                        item(key = "find", span = { GridItemSpan(maxLineSpan) }) {
                            FindBar(
                                model,
                                Modifier.animateItem(),
                                onNewAlbum = if (album == null && model.albums.isEmpty()) ({ albumActions.newWith = emptyList() }) else null,
                            )
                        }
                    }
                    if (showNothingMatches) {
                        item(key = "nothing-matches", span = { GridItemSpan(maxLineSpan) }) {
                            val searching = model.searchTerms.isNotEmpty()
                            val filter = model.filter
                            NothingMatches(
                                onClear = { model.clearFilter(); search?.close() },
                                modifier = Modifier.animateItem(),
                                why = noMatch(searching, filter.favouritesOnly, filter.copy(favouritesOnly = false).active),
                                searchWords = model.searchTerms.joinToString(" "),
                                onClearSearch = { search?.close() },
                            )
                        }
                    }
                    if (showDeleteFailures) {
                        item(key = "delete-failures", span = { GridItemSpan(maxLineSpan) }) {
                            NoticeCard(
                                "${model.deleteFailures} could not be deleted. Try again.",
                                tone = Tone.ERROR,
                                modifier = Modifier.padding(horizontal = GRID_INSET, vertical = 6.dp).animateItem(),
                            )
                        }
                    }
                    // P16.4: a header per month, then its tiles. Keyed by id and thumbnail, so
                    // a thumbnail made later gives the tile a fresh load.
                    for (group in arranged.months) {
                        item(key = "month-${group.month.ordinal}", span = { GridItemSpan(maxLineSpan) }, contentType = "month") {
                            MonthHeader(group, model, Modifier.animateItem())
                        }
                        val start = group.start
                        itemsIndexed(
                            items.subList(start, start + group.count),
                            key = { _, it -> "${it.id.toHex()}-${it.thumbId.toHex()}" },
                            contentType = { _, _ -> "tile" },
                        ) { offset, item ->
                            Tile(
                                item,
                                model,
                                selected = item.id in model.selection,
                                onOpen = { onOpen(start + offset) },
                                modifier = if (glide) Modifier.animateItem() else Modifier.animateItem(placementSpec = null),
                                tiles = tiles,
                            )
                        }
                    }
                }
                // P16.4: the fast-scroll thumb, placed past the [leading] rows counted above.
                // Its track ends above the camera button, which stays while the grid scrolls (P21.35).
                val foot = if (camera) FLOATING_GAP + BUTTON_HEIGHT else 16.dp
                FastScroller(grid, model, leading, Modifier.align(Alignment.TopEnd).padding(bottom = navBottom + tabsRoom + foot + 8.dp))
            }
        }

        // P8.17, P21.5: the gradient camera button, with a small Import button beside it (DESIGN.md).
        // Both stay while the grid scrolls (P21.35). Inside an album they save into it (P23.6). Hidden on the empty
        // vault, which has its own two buttons. Import hides while one runs.
        AnimatedVisibility(
            visible = camera,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 16.dp, bottom = FLOATING_GAP + tabsRoom),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(import?.running != true, enter = pop.enter, exit = pop.exit) {
                    ImportButton(onAdd)
                }
                CameraButton(onCamera)
            }
        }
        AnimatedVisibility(
            visible = selecting,
            enter = bar.enter,
            exit = bar.exit,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) {
            SelectionBar(
                model,
                onShare = onShare?.let { share -> { share(items.filter { it.id in model.selection }) } },
                onAlbum = { albumActions.addTo = model.selection.toList() },
                // P26.7 (M1): fewer than five go to Recently deleted at once; the Undo bar is the way back.
                // P26.8 review: inside an album it always asks, since the dialog says how to only take them out of the album.
                onDelete = { if (album != null || needsDeleteConfirm(model.selection.size)) confirmDelete = true else model.deleteSelected() },
            )
        }
        if (tabs != null) {
            AnimatedVisibility(
                visible = !selecting,
                enter = bar.enter,
                exit = bar.exit,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) { tabs(Modifier) }
        }
    }

    if (confirmDelete) {
        DeleteItemsDialog(
            count = model.selection.size,
            inAlbum = album != null,
            onRemoveFromAlbum = album?.let { a ->
                {
                    confirmDelete = false
                    model.removeFromAlbum(a.id, model.selection.toList())
                }
            },
            onConfirm = {
                confirmDelete = false
                model.deleteSelected()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    AlbumActionDialogs(albumActions, model)
    if (renameAlbum && album != null) {
        AlbumNameDialog(
            title = "Rename album",
            confirmLabel = "Rename",
            initial = album.name,
            onConfirm = { name -> model.renameAlbum(album.id, name).also { if (it == null) renameAlbum = false } },
            onDismiss = { renameAlbum = false },
        )
    }
    if (confirmDeleteAlbum && album != null) {
        DeleteAlbumDialog(
            album.name,
            onConfirm = {
                confirmDeleteAlbum = false
                model.deleteAlbum(album.id)
            },
            onDismiss = { confirmDeleteAlbum = false },
        )
    }
}

/** The Photos tab's title (P21.5); an open album shows its name, and selecting shows the count. */
internal const val PHOTOS_TITLE = "Photos"

internal fun galleryTitle(selected: Int, albumName: String?): String = when {
    selected > 0 -> "$selected selected"
    albumName != null -> albumName
    else -> PHOTOS_TITLE
}

internal const val SELECT_ALL = "All"
internal const val SELECT_NONE = "None"

/** The selection's button on the title bar: "None" once everything the grid shows is selected. */
internal fun selectAllLabel(selected: Int, shown: Int): String = if (shown > 0 && selected >= shown) SELECT_NONE else SELECT_ALL

/** Whether the camera and Import buttons float over the grid. Scrolling does not hide them (P21.35). */
internal fun floatingButtonsShown(selecting: Boolean, emptyVault: Boolean): Boolean =
    !selecting && !emptyVault

/** The gap between the tab bar and a tab's floating buttons (Camera, Record, Scan, New note), [BUTTON_HEIGHT] tall. */
internal val FLOATING_GAP = 16.dp

/** How far above the navigation bar the Undo bar sits (P16.2): over the viewer, over a file or a note, or on a tab. */
internal fun undoBarBottom(overViewer: Boolean, overPage: Boolean): androidx.compose.ui.unit.Dp = when {
    overViewer -> VIEWER_BAR_HEIGHT + 12.dp
    overPage -> 24.dp
    // Clear above the tab's floating buttons, whether or not they are showing, so the bar never jumps.
    else -> TABS_HEIGHT + FLOATING_GAP + BUTTON_HEIGHT + 12.dp
}

/**
 * P21.18 F12: whether a tab with nothing in it shows its empty page. Not while the Undo bar is up: the page's own
 * buttons are where the bar sits, so until it goes the tab keeps its list and its floating buttons.
 */
internal fun showsEmptyPage(nothingThere: Boolean, undoShown: Boolean): Boolean = nothingThere && !undoShown

/** A full-width row of the grid lines up with the 16 dp screen edge: the grid itself is inset 3 dp. */
internal val GRID_INSET = 13.dp

/** The one thing to do next on Photos: the Ember gradient (principle 2). */
@Composable
private fun CameraButton(onClick: () -> Unit) {
    Row(
        Modifier
            .pressScale()
            .shadow(8.dp, CircleShape)
            .clip(CircleShape)
            .background(Brand.Gradient)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = BUTTON_HEIGHT)
            .padding(start = 20.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(VaultIcons.PhotoCameraFilled, contentDescription = null, tint = Brand.OnEmber)
        Text("Camera", style = MaterialTheme.typography.titleSmall, color = Brand.OnEmber)
    }
}

@Composable
private fun ImportButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        modifier = Modifier.size(BUTTON_HEIGHT).pressScale(),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(VaultIcons.AddPhotoAlternate, contentDescription = "Import from gallery") }
    }
}

/** What the selection can have done to it. A null [onShare] leaves Share out. */
@Composable
private fun SelectionBar(model: GalleryModel<ImageBitmap>, onShare: (() -> Unit)?, onAlbum: () -> Unit, onDelete: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val some = model.selection.isNotEmpty()
    val idle = some && !model.albumBusy && !model.deleting
    val allFavourite = model.selectionAllFavourite
    Surface(
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 4.dp)) {
            if (onShare != null) BarAction(VaultIcons.Share, "Share", onShare, Modifier.weight(1f), enabled = idle)
            BarAction(
                if (allFavourite) VaultIcons.StarFilled else VaultIcons.Star,
                "Favourite",
                { model.setFavourite(model.selection.toList(), !allFavourite) },
                Modifier.weight(1f),
                enabled = idle,
                tint = if (allFavourite) scheme.primary else Color.Unspecified,
                description = if (allFavourite) "Remove from favourites" else "Add to favourites",
            )
            BarAction(
                VaultIcons.PhotoLibrary,
                "Album",
                onAlbum,
                Modifier.weight(1f),
                enabled = idle,
                description = moveLabel(inAlbum = !model.looseOnly, count = 1),
            )
            BarAction(VaultIcons.Delete, "Delete", onDelete, Modifier.weight(1f), enabled = some && !model.deleting, tint = scheme.error)
        }
    }
}

/** The selection's delete confirm (also the Files tab's, P16.5): a move to Recently deleted (P16.2). [title] replaces "Move n items to Recently deleted?". */
@Composable
internal fun DeleteItemsDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit, inAlbum: Boolean = false, title: String? = null, onRemoveFromAlbum: (() -> Unit)? = null) {
    MoveToRecentlyDeletedDialog(
        title = title ?: moveTitle(count),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        extra = if (inAlbum) "To only take ${if (count == 1) "it" else "them"} out of this album, use Remove from album." else null,
        removeFromAlbum = onRemoveFromAlbum.takeIf { inAlbum },
    )
}

/** The first screen of a new vault: Get started (P23.6), the cat, and the two ways to fill it. */
@Composable
private fun EmptyVault(onCamera: () -> Unit, onAdd: () -> Unit, getStarted: (@Composable () -> Unit)? = null, notice: (@Composable () -> Unit)? = null) {
    StepColumn {
        notice?.invoke()
        getStarted?.invoke()
        // With Get started (P27.8: or a notice or Pro card above it) the page is tighter and the cat smaller, so that
        // both buttons stay in view (F25).
        val tight = getStarted != null || notice != null
        Spacer(Modifier.height(if (tight) 12.dp else 24.dp))
        EmptyState(
            CatPose.Sitting(),
            "Nothing here yet",
            small = tight,
            body = "Take private photos, or bring them in from your gallery. Originals stay in your gallery until you delete them.",
            bubble = VaultIcons.PhotoCamera,
        ) {
            PrimaryAction("Take a photo", onCamera, icon = VaultIcons.PhotoCamera)
            TonalAction("Import from gallery", onAdd, icon = VaultIcons.AddPhotoAlternate)
        }
        // Room to scroll the last button clear of the floating buttons and the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

@Composable
private fun Tile(item: ItemV2, model: GalleryModel<ImageBitmap>, selected: Boolean, onOpen: () -> Unit, modifier: Modifier, tiles: TilePlaces? = null) {
    val pop = VaultMotion.pop()
    val currentOnOpen by rememberUpdatedState(onOpen)
    // v2 (P14.7): every item has a thumbnail; one that decrypts to nothing is a placeholder, shown as an icon.
    val thumbnail = rememberTileThumbnail(item.id, item.thumbId, model)
    val haptic = LocalHapticFeedback.current
    val video = item.mediaType == ItemV2.MEDIA_VIDEO
    val selecting = model.selecting
    val spatial = VaultMotion.move<Float>()
    // Selected tiles draw in and round their corners, like a photo lifted off the page.
    val scale by animateFloatAsState(if (selected) 0.86f else 1f, spatial, label = "tile scale")
    val corner by animateDpAsState(if (selected) 18.dp else 4.dp, VaultMotion.move(), label = "tile corner")
    val image = thumbnail.image
    // Fades in only when it had to be loaded: one already in memory is there from the first frame, so this starts at 1.
    val shown by animateFloatAsState(if (image != null) 1f else 0f, VaultMotion.fadeIn(), label = "thumbnail")

    Box(
        modifier
            .aspectRatio(1f)
            .semantics {
                contentDescription = (if (video) "Video" else "Photo") + (if (item.favourite) ", favourite" else "") + if (item.hasTimer) ", auto-delete timer set" else ""
                if (selecting) this.selected = selected
            }
            .pointerInput(item.id) {
                detectTapGestures(
                    onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        model.toggle(item.id)
                    },
                    // The current onOpen, not the one from when this tile was first drawn: the
                    // gesture is keyed by the item, and the item's position changes as others
                    // are added or deleted (found in P7.4: a tile opened its old position).
                    onTap = {
                        if (model.selecting) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            model.toggle(item.id)
                        } else {
                            currentOnOpen()
                        }
                    },
                )
            }
            // Outside the tile's own selection scale, so the two multiply.
            .pressScale(delayMs = TILE_PRESS_DELAY_MS, pressed = TILE_PRESSED_SCALE),
    ) {
        // The picture and its marks draw in together when the tile is selected.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    // P22.4: its photo is in the viewer or flying; read here, so only this layer redraws.
                    alpha = if (tiles != null && tiles.hiddenId == item.id) 0f else 1f
                }
                .clip(RoundedCornerShape(corner))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = shown },
                )
            } else if (thumbnail.missing) {
                Icon(
                    if (video) VaultIcons.Videocam else VaultIcons.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).size(28.dp),
                )
            }
            if (video) {
                Row(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                        .padding(start = 5.dp, end = 7.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(VaultIcons.PlayArrowFilled, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.size(3.dp))
                    Text(duration(item.durationMs), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp).tabular(), color = Color.White)
                }
            }
            if (item.favourite) {
                // P16.3: a small star on a favourite, top right, on a soft dark disc so it reads on any picture.
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(22.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VaultIcons.StarFilled, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
            // P18.9: a timer is set on it: it is deleted for good when the time runs out.
            if (item.hasTimer) TimerBadge(Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        AnimatedVisibility(
            visible = selecting,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.TopStart).padding(7.dp),
        ) {
            SelectionBadge(selected)
        }
    }
}

@Composable
private fun SelectionBadge(selected: Boolean) {
    val swap = VaultMotion.swap()
    AnimatedContent(selected, transitionSpec = { swap.together }, label = "badge") { on ->
        if (on) {
            Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
            }
        } else {
            Box(Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.25f), CircleShape).border(2.dp, Color.White, CircleShape))
        }
    }
}

/** "0:42", "12:05", "1:02:03". Unknown (0) shows nothing more than "Video". */
internal fun duration(ms: Long): String {
    if (ms <= 0) return "Video"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
}

/** A phone-camera video being encrypted into the vault (P8.7): leaving now would lock the vault and lose it. */
@Composable
private fun SavingVideo(fraction: Float, modifier: Modifier) {
    val progress by animateFloatAsState(fraction.coerceIn(0f, 1f), VaultMotion.progress(), label = "saving-video")
    NoticeCard(
        "Saving your video into the vault",
        tone = Tone.NEUTRAL,
        icon = VaultIcons.Encrypted,
        detail = SAVING_VIDEO_DETAIL,
        modifier = modifier,
        action = {
            Spacer(Modifier.height(6.dp))
            WavyBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
        },
    )
}

internal const val SAVING_VIDEO_DETAIL = "Stay in the vault until this finishes. If you leave or the screen turns off, the vault locks and the video is not kept."

/**
 * P21.14 F9: a lazy list keeps its first visible row where it is when a row is put above it, so a new import's card
 * would sit out of sight. Once for each run, while the card is [shown], [toTop] scrolls to it.
 */
@Composable
internal fun BringImportCardIntoView(import: com.cairnlabs.core.imports.ImportModel?, shown: Boolean, toTop: suspend () -> Unit) {
    val waiting = shown && import?.unseen == true
    LaunchedEffect(import, waiting) {
        if (waiting) {
            toTop()
            import?.seen()
        }
    }
}

/**
 * P21.19 F14: selecting takes rows away from above the items (albums, folders, chips), and a lazy list keeps its first
 * visible row where it is when they come back, which would leave them above the screen. So a selection that ends with
 * the list at its first row goes back to the top; one that ends further down keeps its place.
 */
@Composable
internal fun ShowTopRowsAfterSelecting(selecting: Boolean, firstRow: () -> Int, toTop: () -> Unit) {
    val was = remember { booleanArrayOf(selecting) }
    if (was[0] != selecting) {
        // Read without watching it: the screen is not to be redrawn each time the first row changes.
        if (selectionEndsAtTop(was[0], selecting) { Snapshot.withoutReadObservation(firstRow) }) toTop()
        was[0] = selecting
    }
}

internal fun selectionEndsAtTop(wasSelecting: Boolean, selecting: Boolean, firstRow: () -> Int): Boolean =
    wasSelecting && !selecting && firstRow() == 0

/** The import's progress as a wavy bar in a card, then its summary until dismissed (P6.2). */
@Composable
internal fun ImportStatus(
    import: com.cairnlabs.core.imports.ImportModel,
    modifier: Modifier,
    /** Get Pro on the summary of an import the free limit cut short (Phase 11 §4.2). Null with Pro. */
    onGetPro: (() -> Unit)? = null,
) {
    if (import.running) {
        val target = if (import.total > 0) import.processed.toFloat() / import.total else 0f
        val progress by animateFloatAsState(target, VaultMotion.progress(), label = "import")
        NoticeCard(
            "Importing ${minOf(import.processed + 1, import.total)} of ${import.total}",
            tone = Tone.NEUTRAL,
            icon = VaultIcons.Encrypted,
            modifier = modifier,
            action = {
                Spacer(Modifier.height(6.dp))
                WavyBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    VaultTextButton(onClick = import::cancel) { Text("Stop") }
                }
            },
        )
    } else if (import.finished) {
        val tone = importTone(import)
        NoticeCard(
            importSummary(import),
            tone = tone,
            icon = if (tone == Tone.WARN) VaultIcons.Warning else VaultIcons.CheckCircle,
            detail = importDetail(import),
            onDismiss = import::dismiss,
            modifier = modifier,
            action = getProAction(import, onGetPro),
        )
    }
}

/** Where the originals of what was just added still are; null if nothing was added. */
internal fun importDetail(import: com.cairnlabs.core.imports.ImportModel): String? = when {
    import.added == 0 -> null
    import.fromOtherApp -> "The originals are still in the app you shared from. Delete them there if you want them only in the vault."
    // The file picker's sound files can come from any folder or provider (P21.11).
    import.soundFiles -> "The originals are still where you picked them from. Delete them there if you want them only in the vault."
    else -> "Your originals are still in your gallery. Delete them there if you want them only in the vault."
}

/**
 * A finished import's card: amber if something could not be added as it should have been, green only when
 * everything chosen went in (DESIGN.md: green only after something really succeeded).
 */
internal fun importTone(import: com.cairnlabs.core.imports.ImportModel): Tone =
    importTone(import.added, import.failed + import.anotherFile, import.locationNotRemoved, import.notMedia, import.cancelled, import.overLimit.values.sum())

internal fun importTone(added: Int, failed: Int, locationNotRemoved: Int, notMedia: Int, cancelled: Boolean, overLimit: Int = 0): Tone = when {
    failed > 0 || locationNotRemoved > 0 -> Tone.WARN
    added > 0 && notMedia == 0 && !cancelled && overLimit == 0 -> Tone.OK
    else -> Tone.INFO
}

internal fun importSummary(import: com.cairnlabs.core.imports.ImportModel): String = buildString {
    append(if (import.added == 1) "1 added." else "${import.added} added.")
    val bad = import.failed
    if (bad > 0) append(if (bad == 1) " 1 could not be added." else " $bad could not be added.")
    if (import.notMedia > 0) append(if (import.notMedia == 1) " 1 was not a photo or video." else " ${import.notMedia} were not photos or videos.")
    val kept = import.locationNotRemoved
    if (kept > 0) {
        append(if (kept == 1) " 1 was not added: its location could not be removed." else " $kept were not added: their location could not be removed.")
    }
    val other = import.anotherFile
    if (other > 0) {
        append(
            if (other == 1) " 1 was not added: Android handed over a different file than the one you picked. Add it from the Files tab instead."
            else " $other were not added: Android handed over different files than the ones you picked. Add them from the Files tab instead.",
        )
    }
    // Phase 11 §4.2: what the free limits left out, one sentence for each.
    for (kind in com.cairnlabs.core.limits.LimitKind.entries) {
        val over = import.overLimit[kind] ?: continue
        // P26.3 (#9): what Free keeps, and that Pro has no limit.
        append(if (over == 1) " 1 wasn't added." else " $over weren't added.")
        append(" Free keeps ${kind.free} ${kind.many}; Pro has no limit.")
    }
    if (import.cancelled) append(" Stopped.")
}

/**
 * P22.4: the grid's own index of the tile at [position] among the items: the [leading] full-width rows first, then
 * each month's header and its tiles. [months] are (start, count) in item positions. Null if it is not in the grid.
 */
internal fun tileIndex(position: Int, leading: Int, months: List<Pair<Int, Int>>): Int? {
    if (position < 0) return null
    val month = months.indexOfFirst { (start, count) -> position >= start && position < start + count }
    return if (month < 0) null else leading + month + 1 + position
}

/** The notice a reset leaves ("Your new PIN is set."), which gets a success tick. */
internal fun isNewSecretNotice(notice: String): Boolean = notice.startsWith("Your new ") && " is set." in notice

/**
 * P31.10: "★ Pro · 7 days" after the large title, fading as the header folds. The app bar draws its title twice, large
 * and small: the pill is in the large one only, so nothing unseen takes a tap in the folded bar. A tap opens the Pro
 * sheet, which alone talks to billing.
 */
@Composable
private fun ProPill(collapsed: () -> Float, onClick: () -> Unit) {
    val status = proView().status
    val text = proPillText(status) ?: return
    if (LocalTextStyle.current.fontSize.value <= MaterialTheme.typography.titleLarge.fontSize.value) return
    val gone by remember { derivedStateOf { collapsed() >= 0.99f } }
    val description = proPillDescription(status)
    Box(
        Modifier
            .padding(start = 10.dp)
            .graphicsLayer { alpha = (1f - collapsed()).coerceIn(0f, 1f) }
            .clickable(enabled = !gone, onClickLabel = "See Pro", role = Role.Button, onClick = onClick)
            .then(if (gone) Modifier.clearAndSetSemantics { } else Modifier.semantics { contentDescription = description })
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(color = Brand.Ember, contentColor = Brand.OnEmber, shape = CircleShape) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).clearAndSetSemantics { },
            )
        }
    }
}

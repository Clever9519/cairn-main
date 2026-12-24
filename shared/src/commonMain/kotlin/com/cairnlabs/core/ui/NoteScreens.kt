package com.cairnlabs.core.ui

import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberTabButtons
import com.cairnlabs.core.ui.ember.emberTabPage
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberEmptyState
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.notes.NotesShow
import com.cairnlabs.core.notes.NotesSort
import com.cairnlabs.core.gallery.TimerActions
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.MenuDefaults
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.LocalOpenItem
import com.cairnlabs.core.ui.ember.emberListEdge
import com.cairnlabs.core.ui.ember.emberPanes
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.notes.EditableRow
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.notes.JournalLibrary
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.notes.NoteProblem
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import com.cairnlabs.core.ui.theme.pressScale
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import com.cairnlabs.core.ui.ember.emberCalm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Notes tab (P18.3; DESIGN.md "Notes"): the Notes | Journal switch, then
 * notes in two columns, each its title and the first lines, most recently
 * edited first, from the index alone. The gradient button makes a new note or
 * checklist (in Journal, an entry for the chosen day).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NotesScreen(
    library: NotesLibrary,
    onOpen: (ItemV2) -> Unit,
    onNew: (Long) -> Unit,
    onLock: () -> Unit,
    /** A long press on the Lock button: lockdown (P15.3). */
    onLockdown: () -> Unit = {},
    tabs: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    /** The search text shared by the tabs (P16.3). Null: no search button. */
    search: com.cairnlabs.core.find.VaultSearch? = null,
    /** What matches in the other tabs, drawn under the title while a search has words. */
    searchExtras: @Composable () -> Unit = {},
    /** The Journal view (P18.4); null: no switch. */
    journal: JournalLibrary? = null,
    /** True while the Journal view, not All notes, is showing. */
    showJournal: Boolean = false,
    onShowJournal: (Boolean) -> Unit = {},
    /** The Undo bar is up: the empty page waits for it to go (P21.18 F12). */
    undoShown: Boolean = false,
    /** How many of the last delete failed (the gallery's count), P36.7. */
    deleteFailures: Int = 0,
    /** P36.7: Delete in the bar while choosing, and whether a delete is running. */
    onDeleteChosen: () -> Unit = {},
    deleting: Boolean = false,
    /** The places of the notes and of the Journal, kept by the caller so they outlive this screen (P22 B2). */
    grid: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    journalList: LazyListState = rememberLazyListState(),
) {
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var choosing by remember { mutableStateOf(false) }
    val notes = library.notes
    val journalOn = showJournal && journal != null
    // No notes and nothing to say: the cat, with its own two buttons.
    val notesEmpty = showsEmptyPage(library.total == 0 && notice == null && deleteFailures == 0, undoShown)
    val empty = !journalOn && notesEmpty
    // Ember (Android): the bar never fills when the list scrolls under it, the search pill grows out of its button,
    // and the editor grows out of the card or the New note button (EmberKeys).
    val ember = emberUi()

    // P36.7: several notes chosen for one action. Ember only: the old look has no bar for it.
    val picking = ember && !journalOn && library.choice.choosing

    // P36.13: rows stay readable in a wide window; a narrow list beside its page has one card across.
    val edge = emberListEdge(twoSides = true)
    val oneAcross = emberPanes().list?.let { it < com.cairnlabs.core.ui.ember.EmberAdaptive.NarrowList } == true

    // P36.1: while searching only the field, the Notes | Journal choice and the results show.
    val searching = search?.open == true && !picking
    val results = remember(searching) { LazyStaggeredGridState() }
    val shownGrid = if (searching) results else grid
    val journalResults = remember(searching) { LazyListState() }
    val shownJournal = if (searching) journalResults else journalList
    // P36.7: New note slides away while scrolling down, as the buttons on Photos.
    val buttons = rememberFloatingHide(if (journalOn) shownJournal else shownGrid, journalOn)
    val countLine = if (journalOn) {
        if (search?.active == true) "${journal!!.shown} of ${countOf(journal.total, "entry", "entries")}" else countOf(journal!!.total, "entry", "entries")
    } else if (search?.active == true || (ember && library.show != NotesShow.ALL)) {
        "${notes.size} of ${countOf(library.total, "note")}"
    } else {
        countOf(notes.size, "note")
    }
    val tabSwitch: @Composable (Modifier) -> Unit = { place ->
        // P18.10: two sections. Notes has the notes and checklists; journal entries are only in Journal.
        if (journal != null) {
            PillSwitch(
                listOf("Notes", "Journal"),
                selected = if (journalOn) 1 else 0,
                onPick = { onShowJournal(it == 1) },
                modifier = place.widthIn(max = 480.dp).fillMaxWidth(),
            )
        }
    }
    // Ember: the title, its count and the switch head both sides, stay where they are when the side changes, and
    // scroll away with the list (P36.16). Only the words of the title and the count change, with a short fade.
    val calm = emberCalm()
    val heading: @Composable () -> Unit = {
        Column {
            val title = if (journalOn) "Journal" else "Notes"
            val line = countLine.takeIf { (if (journalOn) journal!!.total else library.total) > 0 }
            // One title fades into the other, so the place is never empty; a count that changes simply changes.
            AnimatedContent(
                title to line,
                transitionSpec = { fadeIn(EmberMotion.quick()) togetherWith fadeOut(EmberMotion.quick()) using null },
                contentKey = { it.first },
                label = "notesTitle",
            ) { (name, count) -> EmberGalleryTitle(name, count, inset = 0.dp) }
            tabSwitch(Modifier.padding(vertical = 4.dp))
        }
    }

    // Search, Lock and the ⋮, the same in both looks.
    val topButtons: @Composable (List<Pair<String, (() -> Unit)?>>) -> Unit = { entries ->
        if (search != null && !search.open) {
            VaultIconButton(onClick = search::openSearch, modifier = Modifier.emberOrigin(EmberKeys.search(VaultTab.NOTES), corner = 24.dp)) {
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
        Column(Modifier.fillMaxSize().emberTabPage().aboveKeyboard(searching).glassSource()) {
            if (ember && !searching) {
                val places = LocalTabPlaces.current
                EmberPhotosTopRow(
                    selected = if (picking) library.choice.ids.size else null,
                    navigation = {
                        if (picking) {
                            EmberCircleButton(VaultIcons.Close, "Cancel selection", library.choice::clear, Modifier.padding(start = 16.dp, end = 12.dp))
                        }
                    },
                    actions = { EmberBarButtons {
                        if (picking) {
                            val rest = timerEntries(library.chosenItems).filterNot { it.first == TimerActions.DELETE_AFTER }
                            if (rest.any { it.second != null }) MoreMenu(entries = rest)
                        } else {
                            topButtons(
                                tabMenu(
                                    select = if (!journalOn && library.total > 0) library.choice::start else null,
                                    own = emptyList(),
                                    places = places,
                                    settings = settingsEntry(),
                                ),
                            )
                        }
                    } },
                )
                if (picking) {
                    val chosen = library.chosenItems
                    EmberChoosingPills(
                        all = notes.isNotEmpty() && chosen.size >= notes.size,
                        busy = false,
                        onAll = library::selectAll,
                        onNone = library.choice::clear,
                        deleteAfter = timerEntries(chosen).firstOrNull { it.first == TimerActions.DELETE_AFTER }?.second,
                        hasTimers = LocalTimerActions.current != null,
                    )
                }
            } else if (search != null && searching) SearchTopBar(search, onLock, onLockdown, originKey = EmberKeys.search(VaultTab.NOTES)) else LargeFlexibleTopAppBar(
                title = { Text(if (journalOn) "Journal" else "Notes") },
                subtitle = { Text(countLine) },
                actions = { EmberBarButtons {
                    // P26.6 (L6): Search stays on the Journal view too; it narrows the calendar to the entries that match.
                    topButtons(listOf(settingsEntry()))
                }},
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = if (ember) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            if (!ember || searching) tabSwitch(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            // One side of the switch. [headRoom] is the room the Ember heading takes over the list; null without one.
            val side: @Composable (Boolean, Dp?) -> Unit = { journalSide, headRoom ->
                if (journalSide) Column(Modifier.fillMaxSize()) {
                    val note: (@Composable () -> Unit)? = notice?.takeIf { !searching }?.let { text ->
                        { NoticeCard(text, onDismiss = onDismissNotice, modifier = Modifier.padding(horizontal = if (headRoom == null) 16.dp else 0.dp, vertical = 6.dp)) }
                    }
                    if (headRoom == null) note?.invoke()
                    JournalView(
                        journal!!,
                        onOpen = onOpen,
                        bottomPadding = listBottom(searching, navBottom + tabsHeight() + 104.dp),
                        modifier = Modifier.nestedScroll(buttons.connection),
                        list = shownJournal,
                        header = headRoom?.let { room -> ({ Column { Spacer(Modifier.height(room)); note?.invoke() } }) },
                        edge = edge,
                    )
                } else if (notesEmpty && !searching) {
                    Column(Modifier.fillMaxSize()) {
                        if (headRoom != null) Spacer(Modifier.height(headRoom))
                        NoNotes(onNew)
                    }
                } else {
                    LazyVerticalStaggeredGrid(
                    state = shownGrid,
                    // With large text one column, so words are not split down the middle.
                    columns = StaggeredGridCells.Fixed(if (largeText() || oneAcross) 1 else 2),
                    contentPadding = PaddingValues(start = edge, end = edge, top = 8.dp, bottom = listBottom(searching, navBottom + tabsHeight() + 104.dp)),
                    horizontalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp),
                    verticalItemSpacing = if (ember) 8.dp else 10.dp,
                    modifier = Modifier.fillMaxSize().nestedScroll(buttons.connection),
                ) {
                    if (headRoom != null && !picking) item(key = "title", span = StaggeredGridItemSpan.FullLine) { Spacer(Modifier.height(headRoom)) }
                    if (ember && !picking && library.total > 0) {
                        item(key = "find", span = StaggeredGridItemSpan.FullLine) {
                            EmberListControls(
                                shows = NotesShow.entries,
                                show = library.show,
                                showLabel = { it.label },
                                onShow = library::setShow,
                                orders = NotesSort.entries,
                                order = library.sort,
                                orderLabel = { it.label },
                                orderShort = { it.short },
                                onOrder = library::setSort,
                            )
                        }
                    }
                    if (notice != null && !searching) {
                        item(key = "notice", span = StaggeredGridItemSpan.FullLine) {
                            NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                    if (deleteFailures > 0) {
                        item(key = "delete-failures", span = StaggeredGridItemSpan.FullLine) {
                            NoticeCard(deleteFailedText(deleteFailures), tone = Tone.ERROR, modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                    if (notes.isEmpty() && (library.total > 0 || (searching && search?.active == true))) {
                        item(key = "nothing-matches", span = StaggeredGridItemSpan.FullLine) {
                            NothingMatches(
                                onClear = { library.setShow(NotesShow.ALL); search?.close() },
                                why = noMatch(search?.active == true, favouritesOnly = false, otherFilter = library.show != NotesShow.ALL),
                                searchWords = search?.terms?.joinToString(" ").orEmpty(),
                                onClearSearch = { search?.close() },
                            )
                        }
                    }
                    items(notes, key = { it.id.toHex() }) { note ->
                        NoteCard(
                            note,
                            onClick = { onOpen(note) },
                            modifier = Modifier.animateItem(),
                            picking = picking,
                            picked = note.id in library.choice,
                            onLongClick = if (ember) ({ library.choice.toggle(note.id) }) else null,
                        )
                    }
                }
                }
            }
            if (ember && !searching) {
                val head = if (picking) null else heading
                UnderHeading(
                    head = {
                        // It lies over the list, so a drag on it is passed to the list of the side in view.
                        val under: ScrollableState = if (journalOn) shownJournal else shownGrid
                        head?.let {
                            Box(
                                Modifier
                                    // Read out before the list it lies over.
                                    .semantics {
                                        isTraversalGroup = true
                                        traversalIndex = -1f
                                    }
                                    .nestedScroll(buttons.connection)
                                    .scrollable(under, Orientation.Vertical, reverseDirection = true)
                                    .padding(horizontal = edge),
                            ) { it() }
                        }
                    },
                    journalOn = journalOn,
                    notesScrolled = { if (notesEmpty) 0 else shownGrid.firstVisibleItemScrollOffset.takeIf { shownGrid.firstVisibleItemIndex == 0 } },
                    journalScrolled = { shownJournal.firstVisibleItemScrollOffset.takeIf { shownJournal.firstVisibleItemIndex == 0 } },
                ) { headRoom ->
                    // Only what is under the title and the switch moves: Journal from the right, Notes from the left.
                    AnimatedContent(
                        journalOn,
                        Modifier.fillMaxSize(),
                        transitionSpec = {
                            val way = if (targetState) 1 else -1
                            if (calm) {
                                fadeIn(EmberMotion.quick()) togetherWith fadeOut(EmberMotion.quick())
                            } else {
                                slideInHorizontally(EmberMotion.nav(EmberMotion.PushMs)) { it * way } togetherWith
                                    slideOutHorizontally(EmberMotion.nav(EmberMotion.PushMs)) { -it * way }
                            }
                        },
                        label = "notesSide",
                    ) { on -> side(on, headRoom) }
                }
            } else {
                side(journalOn, null)
            }
        }
        EmberSearchBack(search?.open == true, EmberKeys.search(VaultTab.NOTES))

        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = !empty && !searching && !picking && buttons.shown,
            enter = if (ember) EmberMotion.riseUp(emberReduced()) else pop.enter,
            exit = if (ember) EmberMotion.dropDown() else pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).emberTabButtons().navigationBarsPadding()
                .padding(end = edge, bottom = FLOATING_GAP + tabsHeight()),
        ) {
            if (journalOn) {
                // Starts an entry on the day chosen in the calendar: "Today", or "Write for <day>" (S25 check P18.4 #3).
                GradientPill(VaultIcons.NoteAdd, journalButtonLabel(journal!!.selected, journal.today()), { onNew(NoteKind.JOURNAL) }, Modifier.emberOrigin(EmberKeys.NEW_NOTE, corner = 28.dp))
            } else Box {
                GradientPill(VaultIcons.NoteAdd, "New note", { choosing = true }, Modifier.emberOrigin(EmberKeys.NEW_NOTE, corner = 28.dp))
                DropdownMenu(
                    expanded = choosing,
                    onDismissRequest = { choosing = false },
                    shape = if (ember) EmberShapes.Md else MenuDefaults.shape,
                    containerColor = if (ember) emberMenuColor() else MenuDefaults.containerColor,
                ) {
                    DropdownMenuItem(
                        text = { Text("Note") },
                        leadingIcon = { Icon(VaultIcons.StickyNote, contentDescription = null) },
                        onClick = { choosing = false; onNew(NoteKind.TEXT) },
                    )
                    DropdownMenuItem(
                        text = { Text("Checklist") },
                        leadingIcon = { Icon(VaultIcons.Checklist, contentDescription = null) },
                        onClick = { choosing = false; onNew(NoteKind.CHECKLIST) },
                    )
                }
            }
        }
        if (!picking) {
            if (!searching) tabs(Modifier.align(Alignment.BottomCenter))
        }
        if (picking) {
            EmberChosenBar(
                notesActions(chosen = library.chosenItems.size, deleting = deleting, onDelete = onDeleteChosen),
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }
}

/**
 * [head] over [pages], and not part of either of them: it follows how far the shown side's list has scrolled
 * ([notesScrolled], [journalScrolled]: null once its first item is gone), and glides between the two when the side
 * changes. The pages are given the room to leave for it, measured before they are built.
 */
@Composable
private fun UnderHeading(
    head: @Composable () -> Unit,
    journalOn: Boolean,
    notesScrolled: () -> Int?,
    journalScrolled: () -> Int?,
    pages: @Composable (headRoom: Dp) -> Unit,
) {
    val to = animateFloatAsState(if (journalOn) 1f else 0f, EmberMotion.nav(EmberMotion.PushMs, reduced = emberReduced()), label = "notesHead")
    // The lists' own top padding (8 dp) is over their first item.
    SubcomposeLayout(Modifier.fillMaxSize().clipToBounds().semantics { isTraversalGroup = true }) { constraints ->
        val top = 8.dp.roundToPx()
        val heads = subcompose("head", head).map { it.measure(constraints.copy(minHeight = 0)) }
        val height = heads.maxOfOrNull { it.height } ?: 0
        val body = subcompose("pages") { pages(height.toDp()) }.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            body.forEach { it.place(0, 0) }
            heads.forEach {
                it.placeWithLayer(0, top) {
                    val gone = height + top
                    val a = notesScrolled() ?: gone
                    val b = journalScrolled() ?: gone
                    translationY = -(a + (b - a) * to.value)
                }
            }
        }
    }
}

@Composable
private fun NoNotes(onNew: (Long) -> Unit) {
    if (emberUi()) {
        EmberNoNotes(onNew)
        return
    }
    StepColumn {
        Spacer(Modifier.height(24.dp))
        EmptyState(
            CatPose.Sitting(),
            "No notes yet",
            body = "Notes and checklists are encrypted on this phone like everything else in the vault, and never leave it.",
            bubble = VaultIcons.StickyNote,
        ) {
            CreateAction("New note", { onNew(NoteKind.TEXT) }, icon = VaultIcons.NoteAdd)
            TonalAction("New checklist", { onNew(NoteKind.CHECKLIST) }, icon = VaultIcons.Checklist)
        }
        // Room to scroll the last button clear of the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

/** Ember's empty Notes tab (adapting.md "Empty states"): a tinted circle, the words, one primary and one secondary pill. */
@Composable
private fun EmberNoNotes(onNew: (Long) -> Unit) {
    StepColumn {
        // Less than on the other empty tabs: the Notes | Journal switch is above (P36.7).
        Spacer(Modifier.height(8.dp))
        EmberEmptyState(
            VaultIcons.StickyNote,
            "No notes yet",
            body = "Notes and checklists are encrypted on this phone like everything else in the vault, and never leave it.",
            tint = Ember.colors.tints.amber,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CreateAction("New note", { onNew(NoteKind.TEXT) }, Modifier.emberOrigin(EmberKeys.NEW_NOTE, corner = 28.dp), icon = VaultIcons.NoteAdd)
                TonalAction("New checklist", { onNew(NoteKind.CHECKLIST) }, icon = VaultIcons.Checklist)
            }
        }
        // Room to scroll the last button clear of the tab bar.
        Spacer(Modifier.height(160.dp))
    }
}

/** One line of a note card's preview; [done] says whether a checklist item is ticked, and is null for plain text. */
internal data class PreviewRow(val text: String, val done: Boolean?)

private const val TICKED = "☑"
private const val UNTICKED = "☐"

/** The index's preview of a checklist (spec §6.5: "☑ " or "☐ " before each item) as rows, at most [max]. */
internal fun previewRows(preview: String, max: Int = 6): List<PreviewRow> =
    preview.split('\n').asSequence().filter { it.isNotBlank() }.map { line ->
        when {
            line.startsWith(TICKED) -> PreviewRow(line.removePrefix(TICKED).trim(), true)
            line.startsWith(UNTICKED) -> PreviewRow(line.removePrefix(UNTICKED).trim(), false)
            else -> PreviewRow(line, null)
        }
    }.take(max).toList()

@Composable
internal fun NoteCard(
    note: ItemV2,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showJournalMark: Boolean = true,
    /** P36.7 (Ember): the list is choosing, this card is chosen, and a long press chooses it. */
    picking: Boolean = false,
    picked: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    if (emberUi()) {
        EmberNoteCard(note, onClick, modifier, showJournalMark, picking, picked, onLongClick)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        color = scheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth().pressScale(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (note.hasTimer) TimerNoteLine()
            if (showJournalMark && note.noteKind == NoteKind.JOURNAL) {
                // "Journal", and the entry's own day (it is not the edit date).
                Text(
                    "Journal · " + JournalDays.civil(note.journalDay).let { (y, m, d) -> "$d ${JournalDays.MONTH_NAMES[m - 1].take(3)} $y" },
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.primary,
                )
            }
            if (note.title.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (note.noteKind == NoteKind.CHECKLIST) {
                        Icon(VaultIcons.Checklist, contentDescription = "Checklist", modifier = Modifier.size(18.dp), tint = scheme.primary)
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(note.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (note.preview.isNotEmpty()) {
                if (note.noteKind == NoteKind.CHECKLIST) {
                    for (row in previewRows(note.preview)) PreviewLine(row)
                } else {
                    Text(note.preview, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
            }
            // P18.10: what is kept with the note, as a count (the items themselves show when it is opened).
            if (note.linkedIds.isNotEmpty()) {
                Text(countOf(note.linkedIds.size, "attachment"), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            }
            if (note.title.isEmpty() && note.preview.isEmpty()) {
                Text("Empty note", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Ember's note card (components.md 7 / 5): a `surface1` card with 16 dp corners and no border, the title in
 * `listTitle`, the first lines in `meta`, details in `caption`. A favourite shows a coral star, a journal entry its
 * day in coral text. The editor grows out of this card (EmberKeys.note).
 */
@Composable
private fun EmberNoteCard(
    note: ItemV2,
    onClick: () -> Unit,
    modifier: Modifier,
    showJournalMark: Boolean,
    picking: Boolean,
    picked: Boolean,
    onLongClick: (() -> Unit)?,
) {
    val c = Ember.colors
    val t = Ember.type
    Column(
        modifier
            .fillMaxWidth()
            .emberOrigin(EmberKeys.note(note.id.toHex()), corner = 16.dp)
            .emberPress(pressed = 0.98f)
            .clip(EmberShapes.Md)
            .combinedClickable(onLongClickLabel = if (onLongClick != null) "Select" else null, onLongClick = onLongClick, onClick = onClick)
            .then(if (picking) Modifier.semantics { selected = picked } else Modifier)
            .background(if (picked) c.surface4 else if (LocalOpenItem.current == note.id) c.surface3 else c.surface1)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (picked) {
            Box(Modifier.size(24.dp).background(c.inverse, CircleShape), contentAlignment = Alignment.Center) {
                Icon(VaultIcons.Check, contentDescription = "Selected", tint = c.onInverse, modifier = Modifier.size(16.dp))
            }
        }
        if (note.hasTimer) TimerNoteLine()
        if (showJournalMark && note.noteKind == NoteKind.JOURNAL) {
            Text(
                "Journal · " + JournalDays.civil(note.journalDay).let { (y, m, d) -> "$d ${JournalDays.MONTH_NAMES[m - 1].take(3)} $y" },
                style = t.caption,
                color = c.coralText,
            )
        }
        if (note.title.isNotEmpty() || note.favourite) {
            Row(verticalAlignment = Alignment.Top) {
                if (note.noteKind == NoteKind.CHECKLIST && note.title.isNotEmpty()) {
                    Icon(VaultIcons.Checklist, contentDescription = "Checklist", modifier = Modifier.padding(top = 2.dp).size(18.dp), tint = c.textSecondary)
                    Spacer(Modifier.size(8.dp))
                }
                Text(note.title, style = t.listTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (note.favourite) {
                    Icon(VaultIcons.StarFilled, contentDescription = "Favourite", tint = c.coral, modifier = Modifier.padding(start = 8.dp, top = 2.dp).size(16.dp))
                }
            }
        }
        if (note.preview.isNotEmpty()) {
            if (note.noteKind == NoteKind.CHECKLIST) {
                for (row in previewRows(note.preview)) EmberPreviewLine(row)
            } else {
                Text(note.preview, style = t.meta, color = c.textSecondary, maxLines = 8, overflow = TextOverflow.Ellipsis)
            }
        }
        if (note.linkedIds.isNotEmpty()) {
            Text(countOf(note.linkedIds.size, "attachment"), style = t.caption, color = c.textTertiary)
        }
        if (note.title.isEmpty() && note.preview.isEmpty()) {
            Text("Empty note", style = t.meta, color = c.textTertiary)
        }
    }
}

/** A checklist item on an Ember card: a small box, and the words struck through in tertiary when it is ticked. */
@Composable
private fun EmberPreviewLine(row: PreviewRow) {
    val c = Ember.colors
    val done = row.done
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (done != null) {
            Icon(
                if (done) VaultIcons.CheckBoxFilled else VaultIcons.CheckBoxBlank,
                contentDescription = if (done) "Ticked" else "Not ticked",
                tint = if (done) c.textTertiary else c.textSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            row.text,
            style = Ember.type.meta,
            color = if (done == true) c.textTertiary else c.textSecondary,
            textDecoration = if (done == true) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A checklist item on a card: a small box, and the words struck through when it is ticked. */
@Composable
private fun PreviewLine(row: PreviewRow) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val done = row.done
        if (done != null) {
            Icon(
                if (done) VaultIcons.CheckBoxFilled else VaultIcons.CheckBoxBlank,
                contentDescription = if (done) "Ticked" else "Not ticked",
                tint = if (done) MaterialTheme.colorScheme.primary else muted,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            row.text,
            style = MaterialTheme.typography.bodySmall,
            color = muted,
            textDecoration = if (done == true) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** No underline, no fill: the editor's fields read as a page. */
@Composable
private fun pageFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
)

/** The page fields in Ember: no fill, no underline, the words in `textPrimary`, the hints in `textTertiary`. */
@Composable
private fun emberPageFieldColors() = Ember.colors.let { c ->
    TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        focusedTextColor = c.textPrimary,
        unfocusedTextColor = c.textPrimary,
        focusedPlaceholderColor = c.textTertiary,
        unfocusedPlaceholderColor = c.textTertiary,
        cursorColor = c.textPrimary,
    )
}

/** Suggestions off; with [NoKeyboardLearning], the keyboard is asked not to learn what is typed. */
private val noteKeyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false)

/** Where the editor's saving stands, in the words its top bar shows; empty for an untouched new note. */
internal fun editorStatus(saving: Boolean, loading: Boolean, changed: Boolean, kept: Boolean): String = when {
    saving -> "Saving…"
    loading -> ""
    changed -> "Saves when you close it"
    kept -> EDITOR_SAVED
    else -> ""
}

internal const val EDITOR_SAVED = "Saved"

internal val TICKS_LOST = ConfirmText(
    "Turn it into a note?",
    "Each item becomes a line. A note keeps no ticks.",
    "Turn into a note",
    "Cancel",
)

/**
 * One note (P18.3): a title, the Note | Checklist switch (P21.7), then the text or the checklist, with the
 * attachments under it. It saves itself: the back arrow, Back and leaving the app all keep what was typed.
 */
@Composable
fun NoteEditorScreen(
    model: NoteEditorModel,
    onClose: () -> Unit,
    onMoved: (com.cairnlabs.core.format.ObjectId) -> Unit = {},
    /** For a journal entry (P18.4): the calendar its day can be moved on. */
    journal: JournalLibrary? = null,
    /** Attachments (P18.10): photos, videos, recordings, scans and files kept with the note. Null shows none. */
    attachments: NoteAttachmentHost? = null,
    /** P26.7 (M9): runs when the keyboard hint is closed; null when it was closed before (or there is nowhere to remember it). */
    onKeyboardHintClosed: (() -> Unit)? = null,
) {
    var attaching by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var confirmNote by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    // With the keyboard up the attachment cards step aside, so the note keeps its room.
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    // Ember (Android): floating chrome over a plain page, Ember type and colours, the Ember checklist box.
    val ember = emberUi()
    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        // P36.13: in a wide window the page is as wide as a line of text should be, with its buttons at its corners.
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().emberReadable()) {
            val status = editorStatus(model.saving, model.loading, model.changed, kept = model.current != null && model.problem == null)
            val menu: List<Pair<String, (() -> Unit)?>> = listOfNotNull(
                if (model.kind == NoteKind.JOURNAL && journal != null) "Move to another day" to { moving = true } else null,
                // P26.7 (M9): the Note / Checklist switch moved here.
                if (model.kind == NoteKind.TEXT && model.canChangeKind) "Turn into checklist" to { model.changeKind(NoteKind.CHECKLIST) } else null,
                if (model.kind == NoteKind.CHECKLIST && model.canChangeKind) {
                    "Turn into note" to { if (model.hasTicks) confirmNote = true else model.changeKind(NoteKind.TEXT) }
                } else {
                    null
                },
                // P26.7 (M1): no dialog; the note moves to Recently deleted and the Undo bar shows.
                "Delete" to { model.delete(onMoved = onMoved) { ok -> if (ok) onClose() } },
            ) + timerEntries(listOfNotNull(model.current))
            if (ember) {
                EmberEditorBar(
                    status = status,
                    saving = model.saving,
                    onClose = { model.close(onClose) },
                    onAttach = if (attachments != null) ({ attaching = true }) else null,
                    canAttach = attachments?.canAdd == true,
                    menu = menu,
                )
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                VaultIconButton(onClick = { model.close(onClose) }, enabled = !model.saving) {
                    Icon(VaultIcons.ArrowBack, contentDescription = "Save and close")
                }
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Green only for what is really saved.
                    if (status == EDITOR_SAVED) Box(Modifier.size(8.dp).background(LocalVaultAccents.current.ok, CircleShape))
                    Text(status, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
                // P26.7 (M9): Attach is a paperclip here, not the strongest button on a writing screen.
                if (attachments != null) {
                    VaultIconButton(onClick = { attaching = true }, enabled = attachments.canAdd && !model.saving) {
                        Icon(VaultIcons.AttachFile, contentDescription = "Attach")
                    }
                }
                MoreMenu(enabled = !model.saving, entries = menu)
            }
            model.problem?.let { problem ->
                NoticeCard(
                    noteProblemText(problem),
                    tone = Tone.ERROR,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    onDismiss = if (problem == NoteProblem.DAMAGED) onClose else null,
                )
            }
            if (model.loading) {
                Text("Opening…", modifier = Modifier.padding(24.dp), color = scheme.onSurfaceVariant)
                return@Column
            }
            if (model.problem == NoteProblem.DAMAGED) return@Column
            NoKeyboardLearning {
                Column(Modifier.weight(1f)) {
                    if (model.kind == NoteKind.JOURNAL) {
                        // The entry's day is the title line; a tap moves it (also in the menu).
                        Text(
                            dayHeading(model.journalDay, journal?.today() ?: -1),
                            style = if (ember) Ember.type.label else MaterialTheme.typography.titleSmall,
                            color = if (ember) Ember.colors.link else scheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                                .then(if (journal != null) Modifier.clickable { moving = true }.heightIn(min = 48.dp).wrapContentHeight() else Modifier),
                        )
                    }
                    // The font's own line height: a field clips to its line, and a tight one cuts descenders.
                    val titleType = if (ember) {
                        // adapting.md "Notes": the title 22 sp / 500.
                        Ember.type.screenTitle.copy(fontSize = 22.sp, lineHeight = TextUnit.Unspecified)
                    } else {
                        MaterialTheme.typography.headlineMedium.copy(lineHeight = TextUnit.Unspecified)
                    }
                    TextField(
                        value = model.title,
                        onValueChange = { model.title = it.replace('\n', ' ') },
                        placeholder = { Text(if (model.kind == NoteKind.JOURNAL) "Title (optional)" else "Title", style = titleType) },
                        textStyle = titleType,
                        singleLine = true,
                        keyboardOptions = noteKeyboard,
                        colors = if (ember) emberPageFieldColors() else pageFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (model.kind == NoteKind.CHECKLIST) {
                        Checklist(model, Modifier.weight(1f))
                    } else {
                        TextField(
                            value = model.body,
                            onValueChange = { model.body = it },
                            placeholder = { Text("Note") },
                            textStyle = MaterialTheme.typography.bodyLarge,
                            keyboardOptions = noteKeyboard,
                            colors = if (ember) emberPageFieldColors() else pageFieldColors(),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                    }
                }
            }
            if (attachments != null) NoteAttachmentsSection(model, attachments, showCards = !typing, adding = attaching, onAdding = { attaching = it })
            // P26.7 (M9): said once, and closable; its "seen" bit is in the guide file, not in the vault.
            if (onKeyboardHintClosed != null) {
                var hidden by remember { mutableStateOf(false) }
                if (!hidden) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            KEYBOARD_HINT,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ember) Ember.colors.textTertiary else scheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        VaultTextButton(onClick = { hidden = true; onKeyboardHintClosed() }) { Text("Got it") }
                    }
                }
            }
        }
    }

    if (confirmNote) {
        VaultDialog(
            title = TICKS_LOST.title,
            onDismiss = { confirmNote = false },
            confirm = DialogAction(TICKS_LOST.confirm, { confirmNote = false; model.changeKind(NoteKind.TEXT) }, DialogStyle.FILLED),
            dismiss = DialogAction(TICKS_LOST.dismiss, { confirmNote = false }),
            text = TICKS_LOST.body,
        )
    }
    if (moving && journal != null) {
        MoveToDayDialog(
            current = model.journalDay,
            today = journal.today(),
            hasEntries = journal::hasEntries,
            onPick = { model.moveToDay(it); moving = false },
            onDismiss = { moving = false },
        )
    }
}

/**
 * The editor's top bar in Ember (components.md 1, adapting.md "Notes"): floating shapes over the page, no bar fill.
 * Left, the back circle; centre, the save state in `meta` (a success dot only when really saved); right, a pill
 * holding the paperclip and the menu.
 */
@Composable
private fun EmberEditorBar(
    status: String,
    saving: Boolean,
    onClose: () -> Unit,
    onAttach: (() -> Unit)?,
    canAttach: Boolean,
    menu: List<Pair<String, (() -> Unit)?>>,
) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).emberFloating(CircleShape), contentAlignment = Alignment.Center) {
            VaultIconButton(onClick = onClose, enabled = !saving) {
                Icon(VaultIcons.ArrowBack, contentDescription = "Save and close")
            }
        }
        Row(
            Modifier.weight(1f).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Green only for what is really saved.
            if (status == EDITOR_SAVED) Box(Modifier.size(8.dp).background(c.success, CircleShape))
            Text(status, style = Ember.type.meta, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.heightIn(min = 48.dp).emberFloating(CircleShape), verticalAlignment = Alignment.CenterVertically) {
            // P26.7 (M9): Attach is a paperclip here, not the strongest button on a writing screen.
            if (onAttach != null) {
                VaultIconButton(onClick = onAttach, enabled = canAttach && !saving) {
                    Icon(VaultIcons.AttachFile, contentDescription = "Attach")
                }
            }
            MoreMenu(enabled = !saving, entries = menu)
        }
    }
}

/** The note editor's one-time keyboard hint (P26.7, M9). */
internal const val KEYBOARD_HINT = "Your keyboard app sees what you type. Cairn asks it not to learn it."

/** How long an item just ticked (or unticked) stays where it is before it moves (P21.7). */
internal const val TICK_HOLD_MS = 480L

/**
 * A checklist's rows as the editor shows them: those to do, then those done, each in their own order. A row in
 * [held] (its key to what it was before the tick) still counts as that, so it shows its tick in place before it
 * moves. Only the view is sorted: the note keeps its rows in the order they were written.
 */
internal fun checklistSections(rows: List<EditableRow>, held: Map<Long, Boolean>): Pair<List<EditableRow>, List<EditableRow>> {
    val (done, todo) = rows.partition { held[it.key] ?: it.done }
    return todo to done
}

internal fun doneHeading(count: Int): String = "Done · $count"

@Composable
private fun Checklist(model: NoteEditorModel, modifier: Modifier = Modifier) {
    // Rows just ticked, with what they were before; they leave after [TICK_HOLD_MS].
    val held = remember(model) { mutableStateMapOf<Long, Boolean>() }
    val scope = rememberCoroutineScope()
    // One wait per row: a second tick within the hold starts it again rather than letting the first one end it.
    val waits = remember(model) { HashMap<Long, kotlinx.coroutines.Job>() }
    fun tick(row: EditableRow, done: Boolean) {
        if (row.key !in held) held[row.key] = row.done
        row.done = done
        waits.remove(row.key)?.cancel()
        waits[row.key] = scope.launch {
            delay(TICK_HOLD_MS)
            held.remove(row.key)
            waits.remove(row.key)
        }
    }
    val (todo, done) = checklistSections(model.rows, held)
    LazyColumn(modifier.fillMaxWidth()) {
        items(todo, key = { it.key }) { row -> ChecklistRow(model, row, ::tick, Modifier.animateItem()) }
        item(key = "add") { AddItemRow(onClick = { model.addRow(focus = true) }, modifier = Modifier.animateItem()) }
        if (done.isNotEmpty()) {
            item(key = "done-heading") {
                if (emberUi()) {
                    // Ember: a sentence-case section label, 24 dp above and 8 dp below, on the 16 dp keyline.
                    Text(
                        doneHeading(done.size),
                        style = Ember.type.sectionLabel,
                        color = Ember.colors.textLabel,
                        modifier = Modifier.animateItem().padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
                    )
                } else {
                    GroupLabel(doneHeading(done.size), Modifier.animateItem().padding(start = 12.dp))
                }
            }
            items(done, key = { it.key }) { row -> ChecklistRow(model, row, ::tick, Modifier.animateItem()) }
        }
    }
}

@Composable
private fun ChecklistRow(model: NoteEditorModel, row: EditableRow, onTick: (EditableRow, Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    // A row just made (Enter, or "Add item") takes the cursor.
    val focus = remember { FocusRequester() }
    LaunchedEffect(model.focusRowKey) {
        if (model.focusRowKey == row.key) {
            runCatching { focus.requestFocus() }
            model.focusRowKey = null
        }
    }
    val ember = emberUi()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp)) {
        if (ember) {
            EmberTickBox(done = row.done, onTick = { onTick(row, it) })
        } else {
            VaultCheckbox(checked = row.done, onCheckedChange = { onTick(row, it) })
        }
        TextField(
            value = row.text,
            onValueChange = { typed ->
                if (typed.contains('\n')) {
                    // Enter makes the next row.
                    row.text = typed.substringBefore('\n')
                    model.addRow(after = model.rows.indexOf(row), focus = true)
                } else {
                    row.text = typed
                }
            },
            placeholder = { Text("Item") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                // Ember: a ticked item goes tertiary and struck through (adapting.md "Notes").
                color = if (row.done) (if (ember) Ember.colors.textTertiary else scheme.onSurfaceVariant) else scheme.onSurface,
                textDecoration = if (row.done) TextDecoration.LineThrough else TextDecoration.None,
            ),
            keyboardOptions = noteKeyboard,
            colors = if (ember) emberPageFieldColors() else pageFieldColors(),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        VaultIconButton(onClick = { model.removeRow(row) }) {
            Icon(
                VaultIcons.Close,
                contentDescription = "Remove item",
                tint = if (ember) Ember.colors.textTertiary else LocalContentColor.current,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** "Add item", after the rows to do: a dashed box where the next one's tick will be. */
@Composable
private fun AddItemRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ember = emberUi()
    // Ember: the dashed box in the visible edge colour (3:1), the words in tertiary.
    val muted = if (ember) emberBoxEdge() else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // As wide as a checkbox's touch target, so the words line up under the items'.
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(if (ember) 20.dp else 18.dp)) {
                val width = 1.5.dp.toPx()
                val dashes = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                drawRoundRect(muted, cornerRadius = CornerRadius((if (ember) 6.dp else 4.dp).toPx()), style = Stroke(width, pathEffect = dashes))
            }
        }
        Text(
            "Add item",
            style = MaterialTheme.typography.bodyLarge,
            color = if (ember) Ember.colors.textTertiary else muted,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

/** The edge of an empty Ember box: visible at 3:1 on the canvas in both themes (principles.md 9). */
@Composable
private fun emberBoxEdge(): Color = Ember.colors.toggleOffEdge

/**
 * Ember's checklist box (adapting.md "Notes, checklist"): a rounded square with a visible edge; ticked, an `inverse`
 * fill with the tick drawn in `onInverse`. The 48 dp cell is the target and reads as a checkbox.
 */
@Composable
private fun EmberTickBox(done: Boolean, onTick: (Boolean) -> Unit) {
    val c = Ember.colors
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .toggleable(value = done, role = Role.Checkbox, onValueChange = onTick),
        contentAlignment = Alignment.Center,
    ) {
        DrawnTick(
            done = done,
            doneColor = c.inverse,
            ringColor = emberBoxEdge(),
            checkColor = c.onInverse,
            size = 28.dp,
            square = true,
        )
    }
}

internal fun noteProblemText(problem: NoteProblem): String = when (problem) {
    NoteProblem.DAMAGED -> "This note is damaged and cannot be opened."
    NoteProblem.NOT_SAVED -> "The note could not be saved. Your text is still here; try again."
    NoteProblem.LOCKED -> "The vault locked before the note was saved, so the last changes were lost."
}

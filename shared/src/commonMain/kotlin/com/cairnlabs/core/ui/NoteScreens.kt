package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    val empty = showsEmptyPage(!journalOn && library.total == 0 && notice == null, undoShown)

    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .nestedScroll(appBar.nestedScrollConnection),
    ) {
        Column(Modifier.fillMaxSize().glassSource()) {
            LargeFlexibleTopAppBar(
                title = { if (search?.open == true) SearchField(search.query, { search.query = it }, search::close) else Text(if (journalOn) "Journal" else "Notes") },
                subtitle = {
                    if (journalOn) {
                        Text(if (search?.active == true) "${journal!!.shown} of ${countOf(journal.total, "entry", "entries")}" else countOf(journal!!.total, "entry", "entries"))
                    } else {
                        Text(if (search?.active == true) "${notes.size} of ${countOf(library.total, "note")}" else countOf(notes.size, "note"))
                    }
                },
                actions = {
                    // P26.6 (L6): Search stays on the Journal view too; it narrows the calendar to the entries that match.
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
            // P18.10: two sections. Notes has the notes and checklists; journal entries are only in Journal.
            if (journal != null) {
                PillSwitch(
                    listOf("Notes", "Journal"),
                    selected = if (journalOn) 1 else 0,
                    onPick = { onShowJournal(it == 1) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 480.dp).fillMaxWidth(),
                )
            }
            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            if (journalOn) {
                if (notice != null) NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                JournalView(journal!!, onOpen = onOpen, bottomPadding = navBottom + TABS_HEIGHT + 104.dp, list = journalList)
            } else if (empty) {
                NoNotes(onNew)
            } else {
                LazyVerticalStaggeredGrid(
                    state = grid,
                    // With large text one column, so words are not split down the middle.
                    columns = StaggeredGridCells.Fixed(if (largeText()) 1 else 2),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = navBottom + TABS_HEIGHT + 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalItemSpacing = 10.dp,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (notice != null) {
                        item(key = "notice", span = StaggeredGridItemSpan.FullLine) {
                            NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                    if (notes.isEmpty() && library.total > 0) {
                        item(key = "nothing-matches", span = StaggeredGridItemSpan.FullLine) {
                            NothingMatches(
                                onClear = { search?.close() },
                                why = noMatch(search?.active == true, favouritesOnly = false, otherFilter = false),
                                searchWords = search?.terms?.joinToString(" ").orEmpty(),
                                onClearSearch = { search?.close() },
                            )
                        }
                    }
                    items(notes, key = { it.id.toHex() }) { note ->
                        NoteCard(note, onClick = { onOpen(note) }, modifier = Modifier.animateItem())
                    }
                }
            }
        }

        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = !empty,
            enter = pop.enter,
            exit = pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                .padding(end = 16.dp, bottom = FLOATING_GAP + TABS_HEIGHT),
        ) {
            if (journalOn) {
                // Starts an entry on the day chosen in the calendar: "Today", or "Write for <day>" (S25 check P18.4 #3).
                GradientPill(VaultIcons.NoteAdd, journalButtonLabel(journal!!.selected, journal.today()), { onNew(NoteKind.JOURNAL) })
            } else Box {
                GradientPill(VaultIcons.NoteAdd, "New note", { choosing = true })
                DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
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
        tabs(Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun NoNotes(onNew: (Long) -> Unit) {
    StepColumn {
        Spacer(Modifier.height(24.dp))
        EmptyState(
            CatPose.Sitting(),
            "No notes yet",
            body = "Notes and checklists are encrypted on this phone like everything else in the vault, and never leave it.",
            bubble = VaultIcons.StickyNote,
        ) {
            PrimaryAction("New note", { onNew(NoteKind.TEXT) }, icon = VaultIcons.NoteAdd)
            TonalAction("New checklist", { onNew(NoteKind.CHECKLIST) }, icon = VaultIcons.Checklist)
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
internal fun NoteCard(note: ItemV2, onClick: () -> Unit, modifier: Modifier = Modifier, showJournalMark: Boolean = true) {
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
    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                VaultIconButton(onClick = { model.close(onClose) }, enabled = !model.saving) {
                    Icon(VaultIcons.ArrowBack, contentDescription = "Save and close")
                }
                val status = editorStatus(model.saving, model.loading, model.changed, kept = model.current != null && model.problem == null)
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
                MoreMenu(
                    enabled = !model.saving,
                    entries = listOfNotNull(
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
                    ) + timerEntries(listOfNotNull(model.current)),
                )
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
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                                .then(if (journal != null) Modifier.clickable { moving = true }.heightIn(min = 48.dp).wrapContentHeight() else Modifier),
                        )
                    }
                    // The font's own line height: a field clips to its line, and a tight one cuts descenders.
                    val titleType = MaterialTheme.typography.headlineMedium.copy(lineHeight = TextUnit.Unspecified)
                    TextField(
                        value = model.title,
                        onValueChange = { model.title = it.replace('\n', ' ') },
                        placeholder = { Text(if (model.kind == NoteKind.JOURNAL) "Title (optional)" else "Title", style = titleType) },
                        textStyle = titleType,
                        singleLine = true,
                        keyboardOptions = noteKeyboard,
                        colors = pageFieldColors(),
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
                            colors = pageFieldColors(),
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
                            color = scheme.onSurfaceVariant,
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
            item(key = "done-heading") { GroupLabel(doneHeading(done.size), Modifier.animateItem().padding(start = 12.dp)) }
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
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp)) {
        VaultCheckbox(checked = row.done, onCheckedChange = { onTick(row, it) })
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
                color = if (row.done) scheme.onSurfaceVariant else scheme.onSurface,
                textDecoration = if (row.done) TextDecoration.LineThrough else TextDecoration.None,
            ),
            keyboardOptions = noteKeyboard,
            colors = pageFieldColors(),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        VaultIconButton(onClick = { model.removeRow(row) }) {
            Icon(VaultIcons.Close, contentDescription = "Remove item", modifier = Modifier.size(20.dp))
        }
    }
}

/** "Add item", after the rows to do: a dashed box where the next one's tick will be. */
@Composable
private fun AddItemRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // As wide as a checkbox's touch target, so the words line up under the items'.
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(18.dp)) {
                val width = 1.5.dp.toPx()
                val dashes = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                drawRoundRect(muted, cornerRadius = CornerRadius(4.dp.toPx()), style = Stroke(width, pathEffect = dashes))
            }
        }
        Text("Add item", style = MaterialTheme.typography.bodyLarge, color = muted, modifier = Modifier.padding(start = 16.dp))
    }
}

internal fun noteProblemText(problem: NoteProblem): String = when (problem) {
    NoteProblem.DAMAGED -> "This note is damaged and cannot be opened."
    NoteProblem.NOT_SAVED -> "The note could not be saved. Your text is still here; try again."
    NoteProblem.LOCKED -> "The vault locked before the note was saved, so the last changes were lost."
}

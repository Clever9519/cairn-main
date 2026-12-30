package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.camera.CameraAsk
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.AttachKind
import com.cairnlabs.core.notes.Attachments
import com.cairnlabs.core.notes.EditableRow
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.notes.JournalLibrary
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.notes.NoteProblem
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.ui.ATTACH_NOTE
import com.cairnlabs.core.ui.ATTACH_OPTIONS
import com.cairnlabs.core.ui.EDITOR_SAVED
import com.cairnlabs.core.ui.JOURNAL_NO_MATCH_BODY
import com.cairnlabs.core.ui.JOURNAL_NO_MATCH_TITLE
import com.cairnlabs.core.ui.NO_ENTRIES_BODY
import com.cairnlabs.core.ui.NO_ENTRIES_TITLE
import com.cairnlabs.core.ui.TICKS_LOST
import com.cairnlabs.core.ui.attachCountLabel
import com.cairnlabs.core.ui.countOf
import com.cairnlabs.core.ui.doneHeading
import com.cairnlabs.core.ui.editorStatus
import com.cairnlabs.core.ui.journalButtonLabel
import com.cairnlabs.core.ui.journalDayHeading
import com.cairnlabs.core.ui.noteProblemText
import com.cairnlabs.core.ui.previewRows
import platform.UIKit.UIImage

/** One line of a card: a checklist's item has a tick or an empty circle. */
class IosNoteLine internal constructor(val text: String, /** 0 plain, 1 to do, 2 done. */ val tick: Int)

/** One card of the Notes tab, or one entry of the journal. */
class IosNoteCard internal constructor(
    val key: String,
    val title: String,
    val lines: List<IosNoteLine>,
    val checklist: Boolean,
    /** "2 attachments", or empty. */
    val attachmentsText: String,
    val hasTimer: Boolean,
)

/** One day of the journal's list. */
class IosJournalDay internal constructor(val day: Int, val heading: String, val selected: Boolean, val entries: List<IosNoteCard>)

/** One cell of the month calendar; [number] 0 is an empty place. */
class IosDayCell internal constructor(
    val id: Int,
    val day: Int,
    val number: Int,
    val today: Boolean,
    val selected: Boolean,
    val hasEntries: Boolean,
    val label: String,
)

/**
 * The Notes tab on one open vault (P33.12): notes and checklists, and the journal, on Android's `NotesLibrary` and
 * `JournalLibrary`. The cards come from the index alone; no note is opened to list it. Made by [IosGallery.openNotes];
 * Swift closes it. Main thread.
 */
class IosNotesTab internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    /** Both null once closed: no title and no entry stays. */
    private var notes: NotesLibrary? = host.newNotesLibrary(vault)
    private var journal: JournalLibrary? = host.newJournalLibrary(vault)
    private var closed = false

    /** A lock lets go of every title and entry inside it; the page goes later. */
    private val unlisten: () -> Unit = host.addLockListener { close() }

    val actions = IosItemActions(host, vault, nameOf = { it.title }, noun = "note", onChanged = ::refresh)

    /** The Notes | Journal switch. */
    var journalOn by mutableStateOf(false)
        private set

    fun showJournal(on: Boolean) {
        journalOn = on
    }

    fun watched(): Any? {
        notes?.notes
        notes?.total
        journal?.month
        journal?.selected
        journal?.days
        journal?.entryCount
        journalOn
        sortIndex
        showIndex
        journalSortIndex
        journalShowIndex
        selection
        actions.watched()
        host.firstActionNow
        host.openNotes.anyWaiting
        return null
    }

    fun refresh() {
        if (closed) return
        notes?.refresh()
        journal?.refresh()
    }

    private val smartSearch = IosSmartSearch(host, vault)

    /** The search, and Smart search's notes found by their whole text once the words settle (2026-12-25). */
    fun setSearch(text: String) {
        if (closed) return
        val terms = ItemSearch.terms(text)
        notes?.setSearch(terms)
        journal?.setSearch(terms)
        smartSearch.notes(terms) { refresh() }
    }

    private fun card(note: ItemV2) = IosNoteCard(
        key = note.id.toHex(),
        title = note.title,
        lines = previewRows(note.preview).map { IosNoteLine(it.text, if (it.done == null) 0 else if (it.done == true) 2 else 1) },
        checklist = note.noteKind == NoteKind.CHECKLIST,
        attachmentsText = if (note.linkedIds.isEmpty()) "" else countOf(note.linkedIds.size, "attachment"),
        hasTimer = note.hasTimer,
    )

    /** Build 15 (Owner's menu): 0 last edited first, 1 oldest first, 2 name, A to Z. */
    var sortIndex by mutableIntStateOf(0)
        private set

    /** 0 all notes, 1 checklists, 2 with attachments. */
    var showIndex by mutableIntStateOf(0)
        private set

    fun setSort(index: Int) {
        sortIndex = index.coerceIn(0, 2)
    }

    fun setShow(index: Int) {
        showIndex = index.coerceIn(0, 2)
    }

    val cards: List<IosNoteCard>
        get() {
            val shown = notes?.notes.orEmpty().filter {
                when (showIndex) {
                    1 -> it.noteKind == NoteKind.CHECKLIST
                    2 -> it.linkedIds.isNotEmpty()
                    else -> true
                }
            }
            val ordered = when (sortIndex) {
                1 -> shown.sortedBy { it.createdAt }
                2 -> shown.sortedBy { it.title.lowercase() }
                else -> shown
            }
            return ordered.map(::card)
        }

    /** Recently Deleted, from this tab's menu; null once locked. Swift closes it, then calls [refresh]. */
    fun openDeleted(): IosDeleted? = if (closed || vault.isLocked) null else IosDeleted(host, vault, host.newSwiftDeleted(vault))

    // ---- Build 16 (Owner): Select, as in Photos, and the count beside Recently Deleted ----

    /** The keys selected while selecting; empty otherwise. */
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    fun toggle(key: String) {
        selection = if (key in selection) selection - key else selection + key
    }

    fun isSelected(key: String): Boolean = key in selection

    val selectedCount: Int get() = selection.size

    val selectedKeys: List<String> get() = selection.toList()

    fun clearSelection() {
        selection = emptySet()
    }

    /** How many items wait in Recently Deleted, for the menu's "Recently Deleted (N)". */
    val deletedCount: Int get() = if (closed || vault.isLocked) 0 else vault.recentlyDeleted.size

    /** Every note shown now, or in the journal every entry shown now. */
    fun selectAll() {
        selection = if (journalOn) shownDays().flatMap { it.second }.map { it.id.toHex() }.toSet() else cards.map { it.key }.toSet()
    }

    /** How many notes there are, before the search. */
    val total: Int get() = notes?.total ?: 0

    // ---- The journal ----

    /** Build 17 (Owner: the Journal's menu had only Recently Deleted): 0 newest day first, 1 oldest day first. */
    var journalSortIndex by mutableIntStateOf(0)
        private set

    /** 0 all entries, 1 with attachments. */
    var journalShowIndex by mutableIntStateOf(0)
        private set

    fun setJournalSort(index: Int) {
        journalSortIndex = index.coerceIn(0, 1)
    }

    fun setJournalShow(index: Int) {
        journalShowIndex = index.coerceIn(0, 1)
    }

    /** The days with something to show, in the order and with the entries the menu asks for. */
    private fun shownDays(): List<Pair<Int, List<ItemV2>>> =
        JournalLibrary.arranged(journal?.days.orEmpty(), oldestFirst = journalSortIndex == 1, withAttachments = journalShowIndex == 1)

    val monthTitle: String get() = journal?.month?.label.orEmpty()
    val weekdays: List<String> get() = JournalDays.WEEKDAYS

    fun showMonth(by: Int) {
        journal?.let { it.showMonth(it.month.plus(by)) }
    }

    /** The month's cells, Monday first, with empty places before the 1st. */
    val cells: List<IosDayCell>
        get() {
            val journal = journal ?: return emptyList()
            val today = journal.today()
            val shown = shownDays().map { it.first }.toSet()
            return JournalDays.grid(journal.month).mapIndexed { i, day ->
                if (day == null) {
                    IosDayCell(i, 0, 0, today = false, selected = false, hasEntries = false, label = "")
                } else {
                    IosDayCell(
                        id = i,
                        day = day,
                        number = JournalDays.civil(day).third,
                        today = day == today,
                        selected = day == journal.selected,
                        hasEntries = day in shown,
                        label = JournalDays.longLabel(day) + (if (day == today) ", today" else "") + (if (day in shown) ", has entries" else ""),
                    )
                }
            }
        }

    fun selectDay(day: Int) {
        journal?.select(day)
    }

    val days: List<IosJournalDay>
        get() {
            val journal = journal ?: return emptyList()
            val today = journal.today()
            return shownDays().map { (day, entries) -> IosJournalDay(day, journalDayHeading(day, today), day == journal.selected, entries.map(::card)) }
        }

    /** "Today", or "Write for Friday 13 November". */
    val journalButton: String get() = journal?.let { journalButtonLabel(it.selected, it.today()) }.orEmpty()
    val journalEmptyTitle: String get() = if ((journal?.entryCount ?: 0) > 0) JOURNAL_NO_MATCH_TITLE else NO_ENTRIES_TITLE
    val journalEmptyLine: String get() = if ((journal?.entryCount ?: 0) > 0) JOURNAL_NO_MATCH_BODY else NO_ENTRIES_BODY

    // ---- The editor ----

    private fun editor(note: OpenNotes.Note) = IosNoteEditor(host, vault, note, actions, ::refresh)

    /** Note [key] to edit, with what was typed in it if that is not saved yet; null if it is gone, or its page is still up or going. Swift closes the editor. */
    fun openNote(key: String): IosNoteEditor? {
        if (closed || vault.isLocked) return null
        return host.openNotes.open(vault, key) {
            vault.items.firstOrNull { it.id.toHex() == key }?.let { host.newSwiftNote(vault, it, it.noteKind) }
        }?.let(::editor)
    }

    /** A note that could not be saved as its page closed, to go on with; null if there is none. Swift closes the editor. */
    fun openKept(): IosNoteEditor? = if (closed || vault.isLocked) null else host.openNotes.take(vault)?.let(::editor)

    /** A new one: 0 a note, 1 a checklist, 2 a journal entry on the chosen day. */
    fun startNote(kind: Int): IosNoteEditor? {
        if (closed || vault.isLocked) return null
        val made = editor(
            host.newSwiftNote(
                vault, null,
                when (kind) {
                    1 -> NoteKind.CHECKLIST
                    2 -> NoteKind.JOURNAL
                    else -> NoteKind.TEXT
                },
            ),
        )
        if (kind == 2) journal?.let { made.moveToDay(it.selected) }
        return made
    }

    /** "Write your first private note" asked for a new note: true once. */
    fun takeNoteRequest(): Boolean {
        if (host.firstActionNow != com.cairnlabs.core.ui.FirstAction.NOTE) return false
        host.firstActionTaken()
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        smartSearch.stop()
        actions.close()
        notes = null
        journal = null
        selection = emptySet()
    }
}

/** One checklist item in the editor. */
class IosChecklistRow internal constructor(val key: String, val text: String, val done: Boolean)

/** One thing a note keeps, or one that can be added from the vault. */
class IosAttachment internal constructor(
    val key: String,
    val name: String,
    val detail: String,
    /** 0 photo, 1 video, 2 recording, 3 doc scan, 4 file. */
    val kind: Int,
)

/**
 * The note editor (P33.12), on the shared `NoteEditorModel`. What is typed stays in memory until it is saved, encrypted:
 * when the editor closes, before anything is attached, and when the app leaves. Swift calls [close] when its screen goes;
 * a lock drops the text. Main thread.
 */
class IosNoteEditor internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    note: OpenNotes.Note,
    private val actions: IosItemActions,
    private val onSaved: () -> Unit,
) {
    private var kept by mutableStateOf(false)
    private var closed = false
    private var gallery: GalleryModel<UIImage>? = host.newSwiftGallery(vault)
    private val pictures = LentPictures(gallery)
    /** Until the page closes. */
    private var held: OpenNotes.Note? = note
    private var model = note.model

    /** A lock drops the text inside it, after its save has had its turn: the page, and what it draws, go later. */
    private val unlisten: () -> Unit = host.addLockListener { atLock() }

    init {
        note.onSaved = {
            kept = true
            onSaved()
        }
    }

    /** An open note is not deleted by its timer: its save puts a new one in its place, which needs it to be there. */
    private val letGo = host.holdTimers(vault)

    /** What was in the vault before a camera, a recorder, a scan or an import was opened for this note. */
    private var before: Set<ObjectId>? = null

    val photos = IosFileAdding(host, vault, host.newImport(vault, onAdded = {}), host::pickMedia, fromFiles = false, onEnded = ::attachNew)
    val files = IosFileAdding(host, vault, host.newFileImport(vault, onAdded = {}), host::pickFiles, fromFiles = true, onEnded = ::attachNew)

    fun watched(): Any? {
        model.loading
        model.saving
        model.problem
        model.title
        model.body
        model.kind
        model.links
        model.journalDay
        model.focusRowKey
        for (row in model.rows) {
            row.text
            row.done
        }
        kept
        photos.watched()
        files.watched()
        // Build 24 (Owner: the camera's photos and scans never reached the note): the page now redraws when the
        // camera opens and closes, so it sees the close and asks for what is new.
        host.cameraNow
        return null
    }

    val loading: Boolean get() = model.loading
    val saving: Boolean get() = model.saving

    /** The note could not be read: nothing can be typed. */
    val damaged: Boolean get() = model.problem == NoteProblem.DAMAGED
    val problem: String? get() = model.problem?.let(::noteProblemText)
    val status: String get() = editorStatus(model.saving, model.loading, model.changed, kept).ifEmpty { if (kept) EDITOR_SAVED else "" }
    val isJournal: Boolean get() = model.kind == NoteKind.JOURNAL
    val isChecklist: Boolean get() = model.kind == NoteKind.CHECKLIST
    val title: String get() = model.title
    val body: String get() = model.body

    /** Nothing in it and never saved: the title takes the cursor. */
    val isNew: Boolean get() = model.current == null

    fun changeTitle(text: String) {
        if (closed) return
        model.title = text.replace('\n', ' ')
    }

    fun changeBody(text: String) {
        if (closed) return
        model.body = text
    }

    // ---- The checklist ----

    val rows: List<IosChecklistRow> get() = model.rows.map { IosChecklistRow(it.key.toString(), it.text, it.done) }

    private fun row(key: String): EditableRow? = model.rows.firstOrNull { it.key.toString() == key }

    /** Return in an item, or pasted lines, start new items after it. */
    fun changeRow(key: String, text: String) {
        if (closed) return
        val row = row(key) ?: return
        val lines = text.split('\n')
        row.text = lines.first()
        var last = row
        for (line in lines.drop(1)) last = model.addRow(after = model.rows.indexOf(last), focus = true).also { it.text = line }
    }

    fun tick(key: String, done: Boolean) {
        row(key)?.done = done
    }

    fun addRow() {
        // After the last one still to do, where "Add Item" is.
        model.addRow(after = model.rows.indexOfLast { !it.done }, focus = true)
    }

    fun removeRow(key: String) {
        row(key)?.let(model::removeRow)
    }

    val focusKey: String? get() = model.focusRowKey?.toString()

    fun focusTaken() {
        model.focusRowKey = null
    }

    fun doneTitle(count: Int): String = doneHeading(count)

    // ---- What kind, and which day ----

    val canChangeKind: Boolean get() = model.canChangeKind

    /** Turning a checklist with ticks into a note loses them: asked first. */
    val asksAboutTicks: Boolean get() = model.hasTicks
    val ticksTitle: String get() = TICKS_LOST.title
    val ticksLine: String get() = TICKS_LOST.body

    fun turnInto(checklist: Boolean) = model.changeKind(if (checklist) NoteKind.CHECKLIST else NoteKind.TEXT)

    /** The entry's day: "Friday 13 November 2026". */
    val dayText: String get() = if (isJournal) JournalDays.longLabel(model.journalDay) else ""

    /** Noon of the entry's day in UTC, for a calendar set to UTC, so no time zone moves it. */
    val dayMillis: Long get() = model.journalDay * DAY_MS + DAY_MS / 2

    fun moveToDate(millisUtc: Long) = moveToDay(JournalDays.dayOf(millisUtc, 0))

    internal fun moveToDay(day: Int) = model.moveToDay(day)

    // ---- Attachments ----

    private fun nameOf(item: ItemV2, kind: AttachKind): String = if (kind == AttachKind.RECORDING) {
        com.cairnlabs.core.audio.AudioDays.nameOf(item.originalName, item.createdAt, host.zoneOffset(item.createdAt))
    } else {
        item.originalName.trim().ifEmpty { kind.label }
    }

    private fun attachment(item: ItemV2): IosAttachment? {
        val kind = Attachments.kindOf(item) ?: return null
        return IosAttachment(item.id.toHex(), nameOf(item, kind), Attachments.detailOf(item, kind), kind.ordinal)
    }

    val attachments: List<IosAttachment> get() = if (closed) emptyList() else model.attached().mapNotNull(::attachment)

    fun detach(key: String) {
        model.links.firstOrNull { it.toHex() == key }?.let(model::detach)
    }

    fun picture(key: String, onReady: (UIImage?) -> Unit): IosCancel {
        val id = if (closed || vault.isLocked) null else vault.items.firstOrNull { it.id.toHex() == key }?.id
        return lease(pictures, id, onReady)
    }

    /** "Vault camera", "From gallery", "Record", "Doc scan", "File", "From the vault", in that order. */
    val sources: List<String> get() = ATTACH_OPTIONS.map { it.label }
    val attachLine: String get() = ATTACH_NOTE

    /** False while something else is being added. */
    val canAttach: Boolean get() = !closed && !model.loading && !damaged && host.canAdd()

    /** What is typed is saved first: a camera or a picker can end in a lock. */
    private fun begin() {
        model.saveNow {}
        before = Attachments.ids(vault.items)
    }

    /** The vault's camera, or its scanner: when it closes, Swift calls [attachNew]. */
    fun attachFromCamera(scan: Boolean) {
        if (!canAttach || vault.isLocked) return
        begin()
        host.askForCamera(CameraAsk(album = null, scan = scan, forNote = true))
    }

    fun attachFromPhotos() {
        if (!canAttach || vault.isLocked) return
        begin()
        photos.pick { photos.import.start(it) }
    }

    fun attachFromFiles() {
        if (!canAttach || vault.isLocked) return
        begin()
        files.pick { files.import.start(it) }
    }

    /** A recorder for this note: when its screen closes, Swift calls [attachNew]. */
    fun openRecorder(): IosRecorder? {
        if (!canAttach || vault.isLocked) return null
        begin()
        return IosRecorder(host, vault, onSaved = ::attachNew)
    }

    /** Links whatever is new in the vault since [begin]. */
    fun attachNew() {
        val was = before ?: return
        if (closed || vault.isLocked) return
        // Build 24: read on the vault's worker, behind the camera's own saves (one queue), so the last photo or scan
        // taken just before the camera closed is in the list too.
        host.onWorker({ Attachments.added(was, vault.items) }) { result ->
            val added = result.getOrNull() ?: return@onWorker
            if (closed || vault.isLocked) return@onWorker
            before = (before ?: was) + added
            if (added.isNotEmpty()) model.attach(added)
        }
    }

    val kindLabels: List<String> get() = AttachKind.entries.map { it.label }

    /** Everything in the vault that can still be added, newest first; [kind] -1 for all kinds. */
    fun candidates(kind: Int): List<IosAttachment> {
        if (closed || vault.isLocked) return emptyList()
        val kinds = AttachKind.entries.getOrNull(kind)?.let { setOf(it) }
        val linked = model.links.toSet()
        return Attachments.candidates(vault.items, kinds).filter { it.id !in linked }.mapNotNull(::attachment)
    }

    fun addLabel(count: Int): String = attachCountLabel(count)

    fun attachFromVault(keys: List<String>) {
        if (closed || vault.isLocked) return
        val wanted = keys.toSet()
        model.attach(vault.items.filter { it.id.toHex() in wanted }.map { it.id })
    }

    /** The viewer over this note's photos and videos, from [key]; null for anything else. Swift closes it. */
    fun openViewer(key: String): IosViewer? {
        if (closed || vault.isLocked) return null
        fun media() = model.attached().filter { it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO }
        val shown = media()
        val start = shown.indexOfFirst { it.id.toHex() == key }
        if (start < 0) return null
        return IosViewer({ shown }, pictures, host.newSwiftViewer(vault, { shown }, start), { null }) { host.newSwiftVideo(vault, it) }
    }

    // ---- Leaving ----

    /** Back: saves if anything changed, then [then]. A save that fails keeps the editor open and says so. */
    fun saveAndClose(then: () -> Unit) = model.closeFully({ vault.isLocked }, then)

    /**
     * [saveAndClose] from beside the open note (iPhone Duo open: the list stays in reach), before another one opens. Both save
     * what was typed during the save too, then [then]. Not run if the save failed or the vault locked meanwhile.
     */
    fun saveAndSwitch(then: () -> Unit) = model.closeFully({ vault.isLocked }, then)

    /** The note's card: which one is open beside the list, and what a delete from the list takes. Null while new. */
    val key: String? get() = model.current?.id?.toHex()

    /** To Recently Deleted, then [then]; the Undo bar on the list brings it back. */
    fun delete(then: () -> Unit) = model.delete(onMoved = actions::offerUndo) { ok ->
        onSaved()
        if (ok) then()
    }

    /** The screen is gone: what is typed is saved if it was not, then dropped; if it can't be saved it waits in [OpenNotes]. */
    fun close() {
        if (closed) return
        closed = true
        unlisten()
        photos.close()
        files.close()
        pictures.letGo()
        gallery?.dispose()
        held?.let { host.openNotes.closed(it, letGo) }
        held = null
    }

    private fun atLock() {
        close()
        gallery?.locked()
        gallery = null
        // The dropped note still knows its title and first lines, as the index had them.
        model = host.blankNote(vault, model.kind)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}

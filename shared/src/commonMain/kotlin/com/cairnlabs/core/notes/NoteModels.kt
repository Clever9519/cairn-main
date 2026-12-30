package com.cairnlabs.core.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ChecklistEntry
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.format.NotePayload
import com.cairnlabs.core.format.NotePayloadCodec
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ItemChoice
import com.cairnlabs.core.io.ByteSource

/** The order of the Notes view (P36.7). [label] is the menu's line, [short] the word on the button. */
enum class NotesSort(val label: String, val short: String) {
    LAST_EDITED("Last edited first", "Last edited"),
    OLDEST("Oldest first", "Oldest"),
    NAME("Name, A to Z", "Name"),
}

/** What the Notes view shows (P36.7), one at a time, as on Photos. */
enum class NotesShow(val label: String) {
    ALL("All notes"),
    CHECKLISTS("Checklists"),
    WITH_ATTACHMENTS("With attachments"),
    ;

    /** An attachment counts as it does on the note's card. */
    fun admits(note: ItemV2): Boolean = when (this) {
        ALL -> true
        CHECKLISTS -> note.noteKind == NoteKind.CHECKLIST
        WITH_ATTACHMENTS -> note.linkedIds.isNotEmpty()
    }
}

/**
 * The order and filter of the Notes view while the vault is open (P36.7). **Memory only**: never in the index, a
 * setting or a file. The app keeps it in `GalleryView`, which is made again at every lock, so each unlock starts fresh.
 */
class NotesView {
    var sort by mutableStateOf(NotesSort.LAST_EDITED)
    var show by mutableStateOf(NotesShow.ALL)

    fun reset() {
        sort = NotesSort.LAST_EDITED
        show = NotesShow.ALL
    }
}

/**
 * The Notes tab's list (P18.3): every note, most recently edited first unless
 * another order is chosen (P36.7), from the index alone (title, preview and
 * kind, spec §6.3): no note is opened to list it. Main thread.
 */
class NotesLibrary(
    private val vault: UnlockedVaultV2,
    /** The order and the filter (P36.7); the app keeps one per open vault. */
    private val view: NotesView = NotesView(),
) {
    /** What is chosen (P36.7), always among [notes]. An edit gives a note a new id, so an edited note leaves the choice. */
    val choice = ItemChoice()

    /** The chosen notes, in the list's order. */
    val chosenItems: List<ItemV2> get() = notes.filter { it.id in choice }

    fun selectAll() = choice.all(notes.map { it.id })

    /** The order (P36.7). It holds in a search too, as on Photos. */
    val sort: NotesSort get() = view.sort

    /** The filter (P36.7). */
    val show: NotesShow get() = view.show

    fun setSort(sort: NotesSort) {
        if (view.sort == sort) return
        view.sort = sort
        refresh()
    }

    fun setShow(show: NotesShow) {
        if (view.show == show) return
        view.show = show
        refresh()
    }

    /** The vault locked (P36.7): the choice, the order and the filter go at once. */
    fun locked() {
        choice.clear()
        view.reset()
    }

    /** The notes shown: all of them, or those the filter and the search find. */
    var notes by mutableStateOf<List<ItemV2>>(emptyList())
        private set

    /** How many notes there are before the filter and the search (P16.3): tells "none yet" from "nothing matches". */
    var total by mutableStateOf(0)
        private set

    private var terms: List<String> = emptyList()

    init {
        refresh()
    }

    /** Searches titles and the first 200 characters of each note by [terms] (from [ItemSearch.terms]); empty ends the search. */
    fun setSearch(terms: List<String>) {
        if (this.terms == terms) return
        this.terms = terms
        refresh()
    }

    fun refresh() {
        if (vault.isLocked) return
        val all = notesOf(vault.items)
        total = all.size
        val wanted = all.filter { view.show.admits(it) && ItemSearch.matches(it, terms) }
        notes = when (view.sort) {
            NotesSort.LAST_EDITED -> wanted
            NotesSort.OLDEST -> wanted.reversed()
            // A note with no words goes last. Equal names stay last edited first (the sort is stable).
            NotesSort.NAME -> wanted.sortedWith(compareBy({ nameOf(it).isEmpty() }, { nameOf(it).lowercase() }))
        }
        choice.keepOnly(notes.mapTo(HashSet()) { it.id })
    }

    companion object {
        /** What a note is sorted by: its title, or its first words (a checklist's first item without its box). */
        fun nameOf(note: ItemV2): String = note.title.trim().ifEmpty {
            note.preview.lineSequence().map { it.trimStart('\u2610', '\u2611', ' ').trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        }

        /**
         * Notes and checklists, newest edit first (an edit is a new item, so `added_at` is when it was last edited).
         * P18.10: journal entries are only in Journal, and records (`note_kind` 4, no longer made) show nowhere.
         */
        fun notesOf(items: List<ItemV2>): List<ItemV2> =
            newestFirst(items.filter { it.mediaType == ItemV2.MEDIA_NOTE && it.noteKind != NoteKind.JOURNAL && it.noteKind != NoteKind.RECORD })

        /** [notes] newest edit first (the journal's order within a day too). */
        fun newestFirst(notes: List<ItemV2>): List<ItemV2> =
            notes
                .sortedWith(compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() })
    }
}

/** One checklist row while it is edited; [key] keeps the row's place in the list stable. */
class EditableRow(val key: Long, text: String, done: Boolean) {
    var text by mutableStateOf(text)
    var done by mutableStateOf(done)
}

enum class NoteProblem {
    /** The note's content would not decode. */
    DAMAGED,

    /** It could not be saved; the editor stays open with the text. */
    NOT_SAVED,

    /** The vault locked before it was saved. */
    LOCKED,
}

/**
 * Editing one note (P18.3). Main thread, except where it says.
 *
 * **Saving is automatic**: [close] (the editor's back arrow and Back) and
 * [saveNow] (leaving the app) save it if it changed. An edit is a new item
 * put in the old one's place by one commit (`replaceItem`, spec §6.5). A new
 * note with nothing in it is not kept.
 *
 * **The text is in memory as ordinary strings** while the editor is open:
 * Compose's text fields need them, and a string cannot be wiped. [clear]
 * drops every reference when the editor closes or the vault locks. The
 * payload's bytes are wiped as soon as they are written or read.
 */
class NoteEditorModel(
    private val vault: UnlockedVaultV2,
    /** The note being edited, or null for a new one. */
    existing: ItemV2?,
    /** For a new note: [NoteKind.TEXT] or [NoteKind.CHECKLIST]. */
    newKind: Long = NoteKind.TEXT,
    /** Runs a block on the vault's worker thread. */
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Milliseconds since the epoch. */
    private val clock: () -> Long,
    /** A save went through; main thread. */
    private val onSaved: () -> Unit = {},
    /** A save was lost to the lock (leaving the app); main thread, after the lock. */
    private val onLost: () -> Unit = {},
    /** The phone's zone offset at a moment, in ms: a new journal entry takes its day from it (P18.4). */
    zoneOffsetMs: (Long) -> Int = { 0 },
) {
    /** The note as it is in the vault now: the last saved version, or null while it is new. */
    var current: ItemV2? = existing
        private set

    /** [NoteKind.TEXT], [NoteKind.CHECKLIST] or [NoteKind.JOURNAL]; only [changeKind] changes it. */
    var kind: Long by mutableStateOf(existing?.noteKind?.takeIf { it != 0L } ?: newKind)
        private set

    /** The note's attachments, as ids in the order they were added (`linked_ids`, spec §8.3 field 19; any note kind since P18.10). */
    var links by mutableStateOf<List<ObjectId>>(existing?.linkedIds.orEmpty())
        private set
    private var savedLinks: List<ObjectId> = links

    var loading by mutableStateOf(existing != null)
        private set
    var saving by mutableStateOf(false)
        private set
    var problem by mutableStateOf<NoteProblem?>(null)
        private set

    /**
     * A journal entry's day (P18.4): days since 1970-01-01 in the phone's zone **when the entry was
     * started**; it never follows the zone or the clock after that, only [moveToDay]. 0 for any other kind.
     */
    var journalDay by mutableStateOf(
        when {
            kind != NoteKind.JOURNAL -> 0
            existing != null -> existing.journalDay
            else -> clock().let { JournalDays.dayOf(it, zoneOffsetMs(it)) }
        },
    )
        private set

    /** Puts a journal entry on another day; saved with the rest, as a new container. */
    fun moveToDay(day: Int) {
        if (kind == NoteKind.JOURNAL) journalDay = day
    }

    var title by mutableStateOf("")
    var body by mutableStateOf("")
    val rows = mutableStateListOf<EditableRow>()

    /** The row that should take the cursor next (a row just made), or null. The screen clears it once done. */
    var focusRowKey by mutableStateOf<Long?>(null)
    private var nextKey = 0L
    private var createdAt = existing?.createdAt ?: 0L

    /** What was last loaded or saved, to tell whether anything changed. */
    private var saved: NotePayload? = null

    init {
        if (existing == null) {
            if (kind == NoteKind.CHECKLIST) addRow()
        } else {
            load(existing)
        }
    }

    private fun load(item: ItemV2) {
        worker {
            val result = runCatching { read(item) }
            main {
                loading = false
                val payload = result.getOrNull()
                if (payload == null) {
                    problem = if (result.exceptionOrNull() is VaultLockedException) NoteProblem.LOCKED else NoteProblem.DAMAGED
                } else if (!cleared) {
                    show(payload)
                }
            }
        }
    }

    /** Worker thread. */
    private fun read(item: ItemV2): NotePayload = NoteReader.read(vault, item)

    private fun show(payload: NotePayload) {
        saved = payload
        // The payload's own copy of the day is the one kept with the text; the index copy only speeds the calendar up.
        if (kind == NoteKind.JOURNAL && payload.journalDay != 0) journalDay = payload.journalDay
        title = payload.title
        body = payload.body
        rows.clear()
        for (entry in payload.checklist) rows += EditableRow(nextKey++, entry.text, entry.done)
        if (kind == NoteKind.CHECKLIST && rows.isEmpty()) addRow()
    }

    /** A new empty row after [after]; it takes the cursor when [focus] (Enter, or "Add item"). */
    fun addRow(after: Int = rows.size - 1, focus: Boolean = false): EditableRow {
        val row = EditableRow(nextKey++, "", false)
        rows.add((after + 1).coerceIn(0, rows.size), row)
        if (focus) focusRowKey = row.key
        return row
    }

    fun removeRow(row: EditableRow) {
        rows.remove(row)
        if (rows.isEmpty() && kind == NoteKind.CHECKLIST) addRow()
    }

    /** What a note holds in one of its two forms, text or list. */
    private data class Content(val body: String, val checklist: List<ChecklistEntry>)

    /** The last [changeKind]: what the note held before it, and what that was turned into. */
    private var switched: Pair<Content, Content>? = null

    /** Whether the Note | Checklist switch (P21.7) works now: a note or a checklist that is open and not being saved. */
    val canChangeKind: Boolean
        get() = !loading && !saving && problem != NoteProblem.DAMAGED && (kind == NoteKind.TEXT || kind == NoteKind.CHECKLIST)

    /** Turning this into a note drops the ticks, so the screen asks first. */
    val hasTicks: Boolean get() = kind == NoteKind.CHECKLIST && rows.any { it.done && it.text.isNotBlank() }

    /**
     * Turns a note into a checklist or back (P21.7): each line that has words becomes an item, and each item a line;
     * ticks are not kept in a note. **Switching straight back, with nothing edited, restores exactly what was there**,
     * blank lines and ticks included. Nothing is written until the note is saved, as any other edit.
     */
    fun changeKind(to: Long) {
        if (!canChangeKind || to == kind || (to != NoteKind.TEXT && to != NoteKind.CHECKLIST)) return
        val now = content()
        val last = switched
        val next = if (last != null && last.second == now) last.first else converted(now, to)
        switched = now to next
        kind = to
        body = next.body
        rows.clear()
        for (entry in next.checklist) rows += EditableRow(nextKey++, entry.text, entry.done)
        focusRowKey = null
        if (to == NoteKind.CHECKLIST && rows.isEmpty()) addRow()
    }

    private fun content(): Content = if (kind == NoteKind.CHECKLIST) {
        Content("", rows.filter { it.text.isNotBlank() }.map { ChecklistEntry(it.text, it.done) })
    } else {
        Content(body, emptyList())
    }

    private fun converted(from: Content, to: Long): Content = if (to == NoteKind.CHECKLIST) {
        Content("", from.body.lines().filter { it.isNotBlank() }.map { ChecklistEntry(it.trim(), false) })
    } else {
        Content(from.checklist.joinToString("\n") { it.text }, emptyList())
    }

    /** Attaches items already in the vault (photos, videos, recordings, scans, files) to the note; they are saved with it. */
    fun attach(ids: Collection<ObjectId>) {
        links = (links + ids).distinct()
    }

    fun detach(id: ObjectId) {
        links = links - id
    }

    /**
     * The attached items that still show: not in Recently deleted, not missing. A hidden history item never does.
     * Photos, videos, recordings, scans and files (P18.10: any note, any of these).
     */
    fun attached(): List<ItemV2> {
        if (vault.isLocked) return emptyList()
        val byId = vault.items.associateBy { it.id }
        return links.mapNotNull { byId[it] }.filter { item ->
            Attachments.kindOf(item) != null
        }
    }

    /** The note as the screen holds it now. Blank checklist rows are left out. */
    fun payload(editedAt: Long): NotePayload = NotePayload(
        kind = kind,
        title = title.trim(),
        body = if (kind == NoteKind.CHECKLIST) "" else body,
        checklist = if (kind == NoteKind.CHECKLIST) rows.filter { it.text.isNotBlank() }.map { ChecklistEntry(it.text.trim(), it.done) } else emptyList(),
        journalDay = journalDay,
        editedAt = editedAt,
    )

    /** True if saving would write something. */
    val changed: Boolean
        get() {
            if (cleared || loading || problem == NoteProblem.DAMAGED) return false
            val now = payload(0)
            val before = saved
            if (links != savedLinks) return true
            if (before == null) return !isEmpty(now)
            return now.copy(editedAt = 0) != before.copy(editedAt = 0)
        }

    private fun isEmpty(p: NotePayload): Boolean {
        return p.title.isEmpty() && p.body.isBlank() && p.checklist.isEmpty() &&
            p.fields.isEmpty() && links.isEmpty()
    }

    /** Back or the close arrow: saves if it changed, then [then]. A failed save keeps the editor open and says so. */
    fun close(then: () -> Unit) {
        if (saving) return
        if (!changed) {
            then()
            return
        }
        save(onDone = { ok -> if (ok) then() })
    }

    /**
     * [close] from beside the note (P36.13: a wide window's list and tabs, which stay in reach while it saves): what was
     * typed during the save is saved too before [then]. Not run if the save failed or the vault locked meanwhile.
     */
    fun closeFully(locked: () -> Boolean, then: () -> Unit) {
        close {
            when {
                locked() -> Unit
                changed -> closeFully(locked, then)
                else -> then()
            }
        }
    }

    /**
     * Leaving the app: saves now if it changed. [onSettled] runs on the worker
     * once the save is done or failed, so the host may wait for it. Returns
     * false, and never calls it, if there was nothing to save. [onFailed] runs on the main thread if it could not be
     * saved though the vault was open ([NoteProblem.NOT_SAVED]; for a lock there is [onLost]).
     */
    fun saveNow(onFailed: () -> Unit = {}, onSettled: () -> Unit): Boolean {
        if (saving || !changed) return false
        save(onDone = { ok -> if (!ok && problem == NoteProblem.NOT_SAVED) onFailed() }, onSettled = onSettled)
        return true
    }

    /** The save that is running, or the last one. [result] is the worker's alone, known there before the main thread hears of it. */
    private class Running(val payload: NotePayload, val links: List<ObjectId>, val previous: ItemV2?) {
        var result: Result<ItemV2>? = null
    }

    private var running: Running? = null

    /**
     * As [saveNow], for a lock that holds the main thread and **locks the vault right behind it, without fail**: a save that
     * is still running can't be heard of, so what was typed since is written on the worker behind it, in place of the
     * version it made. This model is not told of that newer version. [onFailed]: not everything is in the vault; it may run
     * beside [onLost].
     */
    fun saveAtLock(onFailed: () -> Unit) {
        if (!saving) {
            saveNow(onFailed) {}
            return
        }
        // None: it is being deleted, or its text was dropped.
        val first = running ?: return
        val at = clock()
        val payload = payload(at)
        val known = vault.manifest.items.mapTo(HashSet()) { it.id }
        val sentLinks = links.filter { it in known }
        val more = sentLinks != first.links || payload.copy(editedAt = 0) != first.payload.copy(editedAt = 0)
        val empty = isEmpty(payload)
        // As [save] makes it.
        val item = NewItemV2(
            mediaType = ItemV2.MEDIA_NOTE,
            mimeType = NotePayloadCodec.MIME_TYPE,
            createdAt = createdAt,
            addedAt = at,
            title = payload.title,
            preview = payload.preview(),
            noteKind = kind,
            journalDay = payload.journalDay,
            linkedIds = sentLinks,
        )
        worker {
            val previous = first.result?.getOrNull() ?: first.previous
            val ok = when {
                !more -> first.result?.isSuccess == true
                // Emptied again before it was ever in the vault.
                previous == null && empty -> true
                else -> {
                    val bytes = NotePayloadCodec.encode(payload)
                    runCatching {
                        val source = bytesSource(bytes)
                        if (previous == null) vault.addItem(item, source, null) else vault.replaceItem(previous.id, item, source, null, links = sentLinks)
                    }.also { VaultCrypto.wipe(bytes) }.isSuccess
                }
            }
            if (!ok) main(onFailed)
        }
    }

    /** Something here is not in the vault yet: a save is due, or still running. */
    val unsaved: Boolean get() = saving || changed

    /** The vault is about to lock and this note is being saved for it ([saveForLock]): its screen may go, its text stays until the lock. */
    var savingForLock = false
        private set

    /** Run once a save or a delete that was running has ended ([saveForLock]). */
    private var afterRunning: (() -> Unit)? = null

    /**
     * The Lock button beside the open note (P36.14): saves what is not saved yet, also what was typed while an earlier save
     * was running, then [settled] once, saved or not. Main thread; the writing is on the worker. A note that could not be
     * saved is said after the lock, as one the lock was too fast for ([onLost]).
     */
    fun saveForLock(settled: () -> Unit) {
        if (savingForLock) return
        savingForLock = true
        saveRest(settled)
    }

    private fun saveRest(settled: () -> Unit) {
        when {
            saving -> afterRunning = { saveRest(settled) }
            changed -> save(onDone = { ok ->
                settled()
                if (!ok && problem == NoteProblem.NOT_SAVED) onLost()
            })
            else -> settled()
        }
    }

    /**
     * The note's page is gone (the iPhone's tabs): saves what is not in the vault yet, also what was typed while a save still
     * running was made, then [done] once: whether everything is in the vault now. Main thread.
     */
    fun finish(done: (Boolean) -> Unit) {
        when {
            saving -> {
                val before = afterRunning
                afterRunning = {
                    before?.invoke()
                    finish(done)
                }
            }
            changed -> save(onDone = { ok -> if (ok) finish(done) else done(false) })
            else -> done(true)
        }
    }

    private fun ranOut() {
        val next = afterRunning ?: return
        afterRunning = null
        next()
    }

    private fun save(onDone: (Boolean) -> Unit, onSettled: () -> Unit = {}) {
        val at = clock()
        val payload = payload(at)
        val bytes = NotePayloadCodec.encode(payload)
        val previous = current
        if (createdAt == 0L) createdAt = at
        // Only photos still in the vault are linked; a deleted one's link is dropped here and by the engine.
        val sentLinks = vault.manifest.items.mapTo(HashSet()) { it.id }.let { known -> links.filter { it in known } }
        val item = NewItemV2(
            mediaType = ItemV2.MEDIA_NOTE,
            mimeType = NotePayloadCodec.MIME_TYPE,
            createdAt = createdAt,
            addedAt = at,
            title = payload.title,
            preview = payload.preview(),
            noteKind = kind,
            journalDay = payload.journalDay,
            linkedIds = sentLinks,
        )
        saving = true
        problem = null
        val now = Running(payload, sentLinks, previous).also { running = it }
        worker {
            val result = runCatching {
                val source = bytesSource(bytes)
                if (previous == null) vault.addItem(item, source, null) else vault.replaceItem(previous.id, item, source, null, links = sentLinks)
            }
            VaultCrypto.wipe(bytes)
            now.result = result
            val locked = result.exceptionOrNull() is VaultLockedException || vault.isLocked
            main {
                saving = false
                val entry = result.getOrNull()
                if (entry != null) {
                    current = entry
                    // Dropped meanwhile ([clear]): the text is not kept again through the save's end.
                    saved = payload.takeUnless { cleared }
                    run {
                        // P36.14: only what is still in the vault. One that left it can never be saved, so it would count as a change for ever.
                        val known = if (vault.isLocked) emptySet() else vault.manifest.items.mapTo(HashSet()) { it.id }
                        val added = links.filter { it !in sentLinks && it in known }
                        savedLinks = entry.linkedIds
                        links = entry.linkedIds + added
                    }
                    onSaved()
                    onDone(true)
                } else {
                    problem = if (locked) NoteProblem.LOCKED else NoteProblem.NOT_SAVED
                    if (locked) onLost()
                    onDone(false)
                }
                ranOut()
            }
            onSettled()
        }
    }

    /** Moves the note to Recently deleted (the screen asks first), P16.2. [onMoved] gets its id first (for the Undo bar); [then] runs on the main thread once it is gone. */
    fun delete(onMoved: (com.cairnlabs.core.format.ObjectId) -> Unit = {}, then: (Boolean) -> Unit) {
        val item = current
        if (item == null) {
            clear()
            then(true)
            return
        }
        saving = true
        running = null
        worker {
            val ok = runCatching { vault.moveToRecentlyDeleted(listOf(item.id), clock()) }.isSuccess
            main {
                saving = false
                if (ok) onMoved(item.id)
                if (ok) clear() else problem = NoteProblem.NOT_SAVED
                then(ok)
                ranOut()
            }
        }
    }

    /**
     * The text was dropped ([clear]): nothing here may be saved any more. The host keeps the last editor to save it when
     * the app leaves; without this, a closed note with an attachment was written over with an empty one (P33.12).
     */
    internal var cleared = false
        private set

    /** Drops the text: the editor closed or the vault locked. */
    fun clear() {
        cleared = true
        title = ""
        body = ""
        rows.clear()
        saved = null
        switched = null
        running = null
    }

    private fun bytesSource(bytes: ByteArray): ByteSource {
        var at = 0
        return ByteSource { into ->
            if (at >= bytes.size) return@ByteSource -1
            val n = minOf(into.size, bytes.size - at)
            bytes.copyInto(into, 0, at, at + n)
            at += n
            n
        }
    }
}

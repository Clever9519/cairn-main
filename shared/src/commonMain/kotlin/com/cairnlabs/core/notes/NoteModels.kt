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
import com.cairnlabs.core.io.ByteSource

/**
 * The Notes tab's list (P18.3): every note, most recently edited first, from
 * the index alone (title, preview and kind, spec §6.3): no note is opened to
 * list it. Main thread.
 */
class NotesLibrary(private val vault: UnlockedVaultV2) {
    /** The notes shown: all of them, or those the search finds. */
    var notes by mutableStateOf<List<ItemV2>>(emptyList())
        private set

    /** How many notes there are before the search (P16.3): tells "none yet" from "nothing matches". */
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
        notes = all.filter { ItemSearch.matches(it, terms) }
    }

    companion object {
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
                } else {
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
     * Leaving the app: saves now if it changed. [onSettled] runs on the worker
     * once the save is done or failed, so the host may wait for it. Returns
     * false, and never calls it, if there was nothing to save.
     */
    fun saveNow(onSettled: () -> Unit): Boolean {
        if (saving || !changed) return false
        save(onDone = {}, onSettled = onSettled)
        return true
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
        worker {
            val result = runCatching {
                val source = bytesSource(bytes)
                if (previous == null) vault.addItem(item, source, null) else vault.replaceItem(previous.id, item, source, null, links = sentLinks)
            }
            VaultCrypto.wipe(bytes)
            val locked = result.exceptionOrNull() is VaultLockedException || vault.isLocked
            main {
                saving = false
                val entry = result.getOrNull()
                if (entry != null) {
                    current = entry
                    saved = payload
                    run {
                        val added = links.filter { it !in sentLinks }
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
        worker {
            val ok = runCatching { vault.moveToRecentlyDeleted(listOf(item.id), clock()) }.isSuccess
            main {
                saving = false
                if (ok) onMoved(item.id)
                if (ok) clear() else problem = NoteProblem.NOT_SAVED
                then(ok)
            }
        }
    }

    /**
     * The text was dropped ([clear]): nothing here may be saved any more. The host keeps the last editor to save it when
     * the app leaves; without this, a closed note with an attachment was written over with an empty one (P33.12).
     */
    private var cleared = false

    /** Drops the text: the editor closed or the vault locked. */
    fun clear() {
        cleared = true
        title = ""
        body = ""
        rows.clear()
        saved = null
        switched = null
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

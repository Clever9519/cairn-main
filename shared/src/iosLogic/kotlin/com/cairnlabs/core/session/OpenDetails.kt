package com.cairnlabs.core.session

import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.notes.NoteProblem
import com.cairnlabs.core.ui.noteProblemText
import kotlin.concurrent.Volatile

/**
 * What is typed in an item's Details, or a photo's Info, and is not in the vault yet, **also after the sheet has gone**: its
 * save can wait behind an import. Beside [OpenNotes], for the note (and a photo's name) of any item. The sheet closing saves
 * by its tab's own way; a lock saves here first ([saveAtLock]) and then drops every text ([locked]). Main thread.
 */
internal class OpenDetails(
    /** The vault's worker, where every change of an item is made, one after the other. */
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val say: (area: Int, text: String) -> Unit,
) {
    /** [was]: what the vault has, or is being given; null once a save failed, so nothing is taken for saved. */
    internal class Field(var text: String) {
        private var was: String? = text
        private var given = false

        val due: Boolean get() = text != was

        /** The text to save now if it is new, or, [again], also what is being saved already. */
        fun take(again: Boolean): String? = text.takeIf { due || (again && given) }?.also {
            was = it
            given = true
        }

        fun failed() {
            was = null
        }

        /** Its save has ended; [holds]: whether the vault has this text now. */
        fun ended(holds: (String) -> Boolean) {
            if (was?.let(holds) == false) was = null
        }

        fun drop() {
            text = ""
            was = ""
            given = false
        }
    }

    /** What one save here carries: a lock that could not wait takes it back from the worker. */
    internal class Write(@Volatile var note: String?, @Volatile var name: String?)

    /** One item of one vault. */
    internal class Entry(val vault: UnlockedVaultV2, val id: ObjectId, val note: Field, val name: Field?) {
        val area = vault.area
        val pages = ArrayList<TypedDetails>()
        val writes = ArrayList<Write>()

        /** Saves the tab was asked for that have not ended. */
        var closing = 0
        var changed: () -> Unit = {}
        var save: (note: String?, name: String?, ended: () -> Unit) -> Unit = { _, _, _ -> }

        val running: Boolean get() = closing > 0 || writes.isNotEmpty()
        val due: Boolean get() = note.due || name?.due == true
    }

    private val entries = ArrayList<Entry>()

    /**
     * A sheet about item [id] is up; null if the vault is locked or the item gone. One item has one text: a sheet made anew
     * goes on with what the one before it had. [named]: its name is typed there too. [save]: the tab's own way, for the
     * sheet closing, which calls `ended` once it is done. [changed]: a save made here changed the item.
     */
    fun open(
        vault: UnlockedVaultV2,
        id: ObjectId,
        named: Boolean,
        changed: () -> Unit,
        save: (note: String?, name: String?, ended: () -> Unit) -> Unit,
    ): TypedDetails? {
        if (vault.isLocked) return null
        val item = itemIn(vault, id) ?: return null
        val entry = entries.firstOrNull { it.vault === vault && it.id == id && (it.name != null) == named }
            ?: Entry(vault, id, Field(item.caption), if (named) Field(item.originalName) else null).also { entries += it }
        entry.changed = changed
        entry.save = save
        return TypedDetails(this, entry).also { entry.pages += it }
    }

    /** [open] for a sheet with a note alone. [saveNote] leaves it on the worker, so it has ended once the worker is past it. */
    fun openNote(vault: UnlockedVaultV2, id: ObjectId, changed: () -> Unit, saveNote: (String) -> Unit): TypedDetails? =
        open(vault, id, named = false, changed) { note, _, ended ->
            if (note != null) saveNote(note)
            behind { main(ended) }
        }

    /** False once it was dropped: a field that still draws can't put the text back. */
    internal fun holds(entry: Entry): Boolean = entry in entries

    internal fun closed(page: TypedDetails) {
        val entry = page.entry
        if (!entry.pages.remove(page) || !holds(entry)) return
        if (entry.vault.isLocked) return drop(entry)
        giveToTab(entry)
    }

    /** One save of an entry at a time: two could end in the wrong order, the older text last. The next goes as the first ends. */
    private fun giveToTab(entry: Entry) {
        if (entry.closing > 0) return
        val note = entry.note.take(again = false)
        val name = entry.name?.take(again = false)
        if (note == null && name == null) return letGoIfDone(entry)
        entry.closing++
        var over = false
        entry.save(note, name) {
            if (!over) {
                over = true
                entry.closing--
                if (holds(entry) && !entry.vault.isLocked) {
                    entry.note.ended { text -> itemIn(entry.vault, entry.id)?.let { cleanNote(it, text) == it.caption } != false }
                    entry.name?.ended { text -> itemIn(entry.vault, entry.id)?.let { cleanName(text) == it.originalName } != false }
                    // Typed since, not only a save that failed: that one was said, and is not tried for ever.
                    val more = (entry.note.due && entry.note.text != note) || (entry.name?.due == true && entry.name.text != name)
                    if (more && entry.pages.isEmpty()) giveToTab(entry) else letGoIfDone(entry)
                }
            }
        }
    }

    private fun letGoIfDone(entry: Entry) {
        if (entry.pages.isEmpty() && !entry.running) entries -= entry
    }

    /**
     * The app is leaving, and the vault may stay open (a share sheet): all of it is saved. False if there is nothing to
     * save; else the caller waits [behind] it.
     */
    fun saveNow(): Boolean = saveAll(atLock = false)

    /** [block] once every save so far is done or failed, on the worker. */
    fun behind(block: () -> Unit): Boolean {
        worker(block)
        return true
    }

    /**
     * Inside a lock: also what was typed while a save was running, and what waits in one. [others] (the open notes) are
     * saved behind it on the same worker, so one wait is enough for all: [onSettled] once, behind the last. False if there
     * was nothing to save anywhere. What could not be saved is said, in its own vault only.
     */
    fun saveAtLock(others: (() -> Unit) -> Boolean = { false }, onSettled: () -> Unit): Boolean {
        val any = saveAll(atLock = true)
        if (others(onSettled)) return true
        return any && behind(onSettled)
    }

    private fun saveAll(atLock: Boolean): Boolean {
        val due = entries.filter { it.due || it.running }
        due.forEach { write(it, atLock) }
        return due.isNotEmpty()
    }

    /** The item gets this text unless it has it already, by the save that waited before this one. */
    private fun write(entry: Entry, atLock: Boolean) {
        val again = entry.running
        val write = Write(entry.note.take(again), entry.name?.take(again))
        val hasNote = write.note != null
        val hasName = write.name != null
        entry.writes += write
        worker {
            val note = !hasNote || change(entry, { write.note }, ::cleanNote, { it.caption }) { entry.vault.setCaption(entry.id, it) }
            val name = !hasName || change(entry, { write.name }, { _, it -> cleanName(it) }, { it.originalName }) { entry.vault.renameItem(entry.id, it) }
            main {
                entry.writes -= write
                when {
                    // The text is dropped already. A save as the app left is made again by the lock, which knows how it went.
                    entry.vault.isLocked -> if (atLock) lost(entry, note, name)
                    !holds(entry) -> Unit
                    else -> {
                        if (!note) entry.note.failed()
                        if (!name) entry.name?.failed()
                        entry.changed()
                        // Its sheet has gone meanwhile: the tab tries once more, and says so if it can't.
                        if (entry.pages.isEmpty() && entry.due) giveToTab(entry) else letGoIfDone(entry)
                    }
                }
            }
        }
    }

    /** Worker. False if it could not be saved. An item that is gone needs no note, and does not come back for one. */
    private fun change(entry: Entry, text: () -> String?, clean: (ItemV2, String) -> String, now: (ItemV2) -> String, save: (String) -> Unit) = runCatching {
        val item = itemIn(entry.vault, entry.id)
        if (entry.vault.isLocked) throw VaultLockedException()
        if (item != null) {
            val wanted = clean(item, checkNotNull(text()))
            if (wanted != now(item)) save(wanted)
        }
    }.isSuccess

    private fun lost(entry: Entry, note: Boolean, name: Boolean) {
        if (!note) say(entry.area, noteProblemText(NoteProblem.LOCKED)) else if (!name) say(entry.area, NAME_LOST)
    }

    /** Inside the lock, after [saveAtLock]: no text stays, here or in a sheet that is still up. */
    fun locked() = entries.toList().forEach(::drop)

    private fun drop(entry: Entry) {
        entries -= entry
        entry.note.drop()
        entry.name?.drop()
        entry.writes.forEach {
            it.note = null
            it.name = null
        }
        entry.save = { _, _, _ -> }
        entry.changed = {}
        val told = entry.pages.toList()
        entry.pages.clear()
        told.forEach { it.forget() }
    }

    private fun itemIn(vault: UnlockedVaultV2, id: ObjectId): ItemV2? = vault.items.firstOrNull { it.id == id }

    /** As every tab saves a note. */
    private fun cleanNote(item: ItemV2, text: String): String = ItemNotes.clean(text, ItemNotes.limitFor(item.caption))

    /** As `GalleryModel.setName`. */
    private fun cleanName(text: String): String = text.takeIf { it.isNotBlank() }?.let(::displayName).orEmpty()

    companion object {
        /** `GalleryModel`'s own words for a name that was not saved. */
        const val NAME_LOST = "The name could not be saved. Try again."
    }
}

/** What one sheet types, for Swift, which closes it with the sheet. Main thread. */
class TypedDetails internal constructor(private val details: OpenDetails, internal val entry: OpenDetails.Entry) {
    val note: String get() = entry.note.text

    /** Empty where the sheet has no field for it. */
    val name: String get() = entry.name?.text.orEmpty()

    /** What this sheet showed last: one that leaves as the next is up already says it again, and changes nothing. */
    private var lastNote: String? = entry.note.text
    private var lastName: String? = entry.name?.text

    /** Inside a lock: the sheet lets go of the text it shows. */
    var onForgotten: () -> Unit = {}

    fun typed(note: String) {
        if (note == lastNote || !details.holds(entry)) return
        lastNote = note
        entry.note.text = note
    }

    fun typedName(name: String) {
        if (name == lastName || !details.holds(entry)) return
        lastName = name
        entry.name?.text = name
    }

    /** The sheet has gone: what changed is saved. Again, or after a lock, it does nothing. */
    fun close() {
        details.closed(this)
        onForgotten = {}
    }

    internal fun forget() {
        lastNote = null
        lastName = null
        onForgotten()
        onForgotten = {}
    }
}

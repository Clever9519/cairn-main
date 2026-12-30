package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.notes.NoteEditorModel
import com.cairnlabs.core.notes.NoteProblem
import com.cairnlabs.core.ui.noteProblemText

/**
 * Every note on iPhone whose text is not in the vault yet, **also after its page has gone**: its tab can be left while it is
 * saved. One that could not be saved then is said, and keeps its text until its page opens again ([take]), so no other note
 * takes its place. A lock saves them all first ([saveAtLock]) and then drops every text ([locked]). Main thread.
 */
internal class OpenNotes(
    /** The vault's worker, where the notes are saved. */
    private val worker: (() -> Unit) -> Unit,
    private val say: (area: Int, text: String) -> Unit,
) {
    class Note internal constructor(val vault: UnlockedVaultV2, val model: NoteEditorModel) {
        internal val area = vault.area

        /** A save went through; for the page that is up. */
        var onSaved: () -> Unit = {}

        internal var pageUp = true
        internal val whenDropped = ArrayList<() -> Unit>()
    }

    private val notes = ArrayList<Note>()

    /** Those that could not be saved as their page closed. */
    private var waiting by mutableStateOf<List<Note>>(emptyList())

    val anyWaiting: Boolean get() = waiting.isNotEmpty()

    fun add(vault: UnlockedVaultV2, model: NoteEditorModel): Note =
        notes.firstOrNull { it.model === model } ?: Note(vault, model).also { notes += it }

    /**
     * The note of card [key] whose text is not in the vault yet, to go on with instead of a second editor over the same
     * note; without [key], the first that could not be saved. Null: none. Its page is up again.
     */
    fun take(vault: UnlockedVaultV2, key: String? = null): Note? {
        val note = if (key == null) {
            waiting.firstOrNull { it.vault === vault }
        } else {
            notes.firstOrNull { it.vault === vault && !it.pageUp && it.model.current?.id?.toHex() == key }
        } ?: return null
        note.pageUp = true
        waiting = waiting - note
        return note
    }

    /**
     * [take], or else the note [make] opens; null, and nothing is made, while the page of card [key] is still up or going:
     * two editors over one note would each save over the version the other knows.
     */
    fun open(vault: UnlockedVaultV2, key: String, make: () -> Note?): Note? = take(vault, key) ?: if (holds(vault, key)) null else make()

    private fun holds(vault: UnlockedVaultV2, key: String): Boolean =
        notes.any { it.vault === vault && !it.model.cleared && it.model.current?.id?.toHex() == key }

    /** [note]'s page has gone: what is typed is saved if it was not, then dropped, and [letGo] runs. */
    fun closed(note: Note, letGo: () -> Unit) {
        note.whenDropped += letGo
        note.pageUp = false
        if (note !in notes || note.vault.isLocked) return drop(note)
        note.model.finish { saved ->
            when {
                // The lock has dropped it; what was lost is said by [saveAtLock].
                note !in notes -> Unit
                note.pageUp -> Unit
                saved || note.vault.isLocked -> drop(note)
                note !in waiting -> {
                    waiting = waiting + note
                    say(note.area, noteProblemText(NoteProblem.NOT_SAVED))
                }
            }
        }
    }

    private fun drop(note: Note) {
        notes -= note
        waiting = waiting - note
        note.onSaved = {}
        note.model.clear()
        val told = note.whenDropped.toList()
        note.whenDropped.clear()
        told.forEach { it() }
    }

    /**
     * The app is leaving, and the vault may stay open (a share sheet): all of them are saved, as [NoteEditorModel.saveNow].
     * False if there is nothing to save; else [onSettled] once, on the vault's worker, behind every save, also one that was
     * already waiting there.
     */
    fun saveNow(onSettled: () -> Unit): Boolean = saveAll(onSettled) { note -> note.model.saveNow({ lost(note) }) {} }

    /** As [saveNow], inside a lock: also what was typed while a save was running, and a note that has no room is said. */
    fun saveAtLock(onSettled: () -> Unit): Boolean = saveAll(onSettled) { note -> note.model.saveAtLock { lost(note) } }

    private fun saveAll(onSettled: () -> Unit, save: (Note) -> Unit): Boolean {
        val due = notes.filter { it.model.unsaved }
        if (due.isEmpty()) return false
        due.forEach(save)
        worker(onSettled)
        return true
    }

    /** It could not be saved. While its vault is open the text is still here, and its page or [closed] says so. */
    private fun lost(note: Note) {
        if (note.vault.isLocked) say(note.area, noteProblemText(NoteProblem.LOCKED))
    }

    /** Inside the lock, after [saveAtLock]: no text stays, and nothing waits for the next vault. */
    fun locked() = notes.toList().forEach(::drop)
}

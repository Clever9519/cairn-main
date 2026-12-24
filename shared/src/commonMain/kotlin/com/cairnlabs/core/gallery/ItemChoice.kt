package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.ui.needsDeleteConfirm

/**
 * What is chosen in one list of Audio, Files or Notes (P36.7), by the rules the Photos grid has: "Select" in the menu
 * starts with nothing chosen ([start]), a long press starts with that one ([toggle]), and taking the last one out ends
 * it. The list drops what it no longer shows ([keepOnly]). Memory only, one per open vault. Main thread.
 */
class ItemChoice(
    /** Choosing begins or goes on: the Audio tab closes the recording that is playing. */
    private val onChoosing: () -> Unit = {},
) {
    var ids by mutableStateOf<Set<ObjectId>>(emptySet())
        private set

    /** "Select" was tapped and nothing is chosen yet. */
    var picking by mutableStateOf(false)
        private set

    /** Something is chosen. */
    val selecting: Boolean get() = ids.isNotEmpty()

    /** The list is choosing: something is chosen, or "Select" was tapped. */
    val choosing: Boolean get() = picking || selecting

    operator fun contains(id: ObjectId): Boolean = id in ids

    /** "Select" in the menu. */
    fun start() {
        onChoosing()
        picking = true
    }

    /** A long press, and a tap while choosing. */
    fun toggle(id: ObjectId) {
        onChoosing()
        picking = false
        ids = if (id in ids) ids - id else ids + id
    }

    /** "Select all": everything the list shows now, never what a filter or the search hides. */
    fun all(shown: Collection<ObjectId>) {
        onChoosing()
        picking = false
        ids = shown.toSet()
    }

    /** "None", Cancel, Back, an action that is done, and a lock. */
    fun clear() {
        picking = false
        ids = emptySet()
    }

    /** The list changed: what it no longer shows is no longer chosen, so no action reaches an item that is not on screen. */
    fun keepOnly(shown: Set<ObjectId>) {
        if (ids.any { it !in shown }) ids = ids.filterTo(LinkedHashSet()) { it in shown }
    }
}

/**
 * Deleting what is chosen in Audio or Notes (P36.7): the confirm rule and the delete of the Photos grid. Fewer than
 * five go at once, five or more ask first ([asking]); all go to Recently deleted through [GalleryModel.delete], in one
 * commit with one Undo. Main thread.
 */
class ChosenDelete(
    private val gallery: GalleryModel<*>,
    /** Something is open over the list that is making or changing an item (the recorder, the note editor): nothing is deleted then. */
    private val busy: () -> Boolean = { false },
    /** After the delete, whether or not it worked: the lists are read again. */
    private val after: () -> Unit = {},
) {
    private class Asked(val choice: ItemChoice, val ids: List<ObjectId>)

    private var asked by mutableStateOf<Asked?>(null)

    /** How many the confirm dialog is about; 0 when it is not up. */
    val asking: Int get() = asked?.ids?.size ?: 0

    /** Delete was tapped in [choice]'s bar. */
    fun request(choice: ItemChoice) {
        val ids = choice.ids.toList()
        if (ids.isEmpty() || asked != null || held()) return
        if (needsDeleteConfirm(ids.size)) asked = Asked(choice, ids) else go(choice, ids)
    }

    /** "Delete" in the dialog: exactly what it counted, whatever was chosen since. */
    fun confirm() {
        val a = asked ?: return
        asked = null
        go(a.choice, a.ids)
    }

    /** "Cancel" in the dialog (the choice stays), and a lock. */
    fun cancel() {
        asked = null
    }

    private fun held() = busy() || gallery.deleting

    private fun go(choice: ItemChoice, ids: List<ObjectId>) {
        // Still chosen, so it can be tried again: a delete that is running would swallow this one without a word.
        if (held()) return
        choice.clear()
        gallery.delete(ids) { after() }
    }
}

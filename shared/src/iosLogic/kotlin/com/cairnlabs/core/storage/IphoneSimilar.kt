package com.cairnlabs.core.storage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryOrder

/** One photo of a group of alike ones. [largest]: more pixels than every other of its group. */
/** [dateMillis]: when it was taken or added, for VoiceOver. */
class IphoneSimilarTile(val key: String, val chosen: Boolean, val largest: Boolean, val dateMillis: Long)

class IphoneSimilarGroup(val key: String, val tiles: List<IphoneSimilarTile>)

/** "Move 2 photos to Recently Deleted?" and what it says under that. */
class IphoneSimilarQuestion(val title: String, val body: String, val yes: String, val no: String)

/**
 * What the iPhone's page of similar photos draws from [SimilarPhotosModel] (Android ui/SimilarPhotosSection.kt): the groups,
 * the check marks and the question. Nothing moves without the question, only what it asked about moves, and only to
 * Recently Deleted. A photo that left the vault meanwhile ([alive] are those still in it) leaves its group and its check
 * mark, so the last one of a group is never moved as if it had a twin. Main thread.
 */
class IphoneSimilar<I>(val model: SimilarPhotosModel<I>, private val alive: () -> Set<ObjectId>) {
    /** The question that waits for an answer; kept here, so a fold or a turn does not lose it. */
    var question by mutableStateOf<IphoneSimilarQuestion?>(null)
        private set

    /** Goes up when the vault may have changed under the page ([refresh]). */
    private var version by mutableIntStateOf(0)

    fun refresh() {
        version++
    }

    /** The model's groups with what is no longer in the vault left out, and with it every group under two. */
    private fun here(): List<List<ItemV2>> {
        version
        val found = model.groups ?: return emptyList()
        val there = alive()
        return found.map { group -> group.filter { it.id in there } }.filter { it.size > 1 }
    }

    /** The check marks on what [here] still shows. */
    private fun picked(groups: List<List<ItemV2>> = here()): Set<ObjectId> {
        val chosen = model.chosen
        return groups.flatten().mapNotNullTo(HashSet()) { item -> item.id.takeIf { it in chosen } }
    }

    /** Takes the check mark off whatever [here] no longer shows, so the model moves only what is on the page. */
    private fun prune() {
        val shown = here().flatten().mapTo(HashSet()) { it.id }
        model.groups.orEmpty().flatten().filter { it.id in model.chosen && it.id !in shown }.forEach(model::toggle)
    }

    val running: Boolean get() = model.running

    /** "Looking at 3 of 12", or null while nothing runs. */
    val progressText: String? get() = model.progress?.let { (done, total) -> SimilarPhotosModel.looking(done, total) }

    /** 0 to 1. */
    val progress: Float get() = model.progress?.let { (done, total) -> if (total == 0) 0f else done.toFloat() / total } ?: 0f

    /** A run has ended. */
    val checked: Boolean get() = model.groups != null

    val groups: List<IphoneSimilarGroup>
        get() = here().map { group ->
            val largest = SimilarPhotos.largest(group)
            IphoneSimilarGroup(
                group.first().id.toHex(),
                group.map { IphoneSimilarTile(it.id.toHex(), it.id in model.chosen, it == largest, GalleryOrder.dateOf(it)) },
            )
        }

    fun toggle(key: String) {
        if (question != null) return
        here().flatten().firstOrNull { it.id.toHex() == key }?.let(model::toggle)
    }

    val chosenCount: Int get() = picked().size

    /** "Move 2 to Recently Deleted", or null while nothing is chosen. */
    val moveButton: String? get() = chosenCount.takeIf { it > 0 }?.let { iphone(SimilarPhotosModel.moveButton(it)) }

    /** What the question says now, of what is left; null when nothing is chosen any more. */
    private fun asking(): IphoneSimilarQuestion? {
        prune()
        val groups = here()
        val chosen = picked(groups)
        if (chosen.isEmpty()) return null
        val whole = groups.count { group -> group.all { it.id in chosen } }
        return IphoneSimilarQuestion(
            iphone(SimilarPhotosModel.moveQuestion(chosen.size)),
            (if (whole > 0) SimilarPhotosModel.wholeGroupsNote(whole) + " " else "") + KEPT,
            "Move",
            "Cancel",
        )
    }

    fun ask() {
        if (model.moving || model.running) return
        question = asking()
    }

    /**
     * Move, or Cancel. The count is taken once more: if a sync or a timer changed what the question said (the last photo
     * of a group is now among the chosen, say), it is asked again and nothing moves yet.
     */
    fun answer(yes: Boolean) {
        val shown = question ?: return
        question = null
        if (!yes) return
        val now = asking() ?: return
        if (now.title == shown.title && now.body == shown.body) model.moveChosen() else question = now
    }

    /** "2 photos moved to Recently Deleted", or null when there is nothing to undo. */
    val movedText: String? get() = model.moved.size.takeIf { it > 0 }?.let { iphone(SimilarPhotosModel.movedText(it)) }

    /** Reads everything the page draws, for its watch. */
    fun watched(): Any? {
        model.groups; model.progress; model.unread; model.chosen; model.moving; model.moved; model.failed; question; version
        return null
    }

    fun close() {
        question = null
        model.dispose()
    }

    private fun iphone(words: String) = words.replace("Recently deleted", "Recently Deleted")

    private companion object {
        const val KEPT = "They are kept in Recently Deleted for 30 days, then deleted for good."
    }
}

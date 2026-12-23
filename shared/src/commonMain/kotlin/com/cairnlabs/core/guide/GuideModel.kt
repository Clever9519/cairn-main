package com.cairnlabs.core.guide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * P23.6: Get started's five tasks, in order; the order is the bit in the `guide` file, so it only ever grows at the
 * end. [title] and [about] are the same in every area.
 */
enum class GuideTask(val title: String, val about: String) {
    WORDS(
        "Save your recovery words",
        "12 words that reset a forgotten PIN and restore a backup. Already ticked if you saved them during setup.",
    ),
    PHOTO("Take a private photo", "The vault camera never saves to your gallery."),
    SCAN("Scan a document", "An ID or a bill, saved as a PDF or as photos only you can open."),
    SHORTCUTS("Add Camera to home screen", "Take photos, videos and scans without unlocking. What you take goes straight into the vault."),
    BACKUP("Turn on automatic backup", "An encrypted copy to a folder or Google Drive, so losing the phone doesn't lose your vault."),
}

/** What the open area already holds, so nobody is told to do what they did. */
data class GuideDone(
    val wordsSaved: Boolean = false,
    val cameraPhoto: Boolean = false,
    val scan: Boolean = false,
    val shortcutPinned: Boolean = false,
    val backupOn: Boolean = false,
) {
    fun has(task: GuideTask): Boolean = when (task) {
        GuideTask.WORDS -> wordsSaved
        GuideTask.PHOTO -> cameraPhoto
        GuideTask.SCAN -> scan
        GuideTask.SHORTCUTS -> shortcutPinned
        GuideTask.BACKUP -> backupOn
    }
}

/** The tasks shown ticked: read or opened, or already done in the open area. */
fun guideTicks(state: GuideState, done: GuideDone): Set<GuideTask> =
    GuideTask.entries.filterTo(LinkedHashSet()) { it in state.ticked || done.has(it) }

/**
 * The `guide` file in memory, one per process. Main thread; the writes go to [io], in order. A write that fails keeps
 * what is in memory.
 */
class GuideModel(private val store: GuideStore, private val io: (() -> Unit) -> Unit) {
    var state by mutableStateOf(store.read())
        private set

    fun tick(task: GuideTask) = change(state.copy(ticked = state.ticked + task))

    /** All five were ticked: the button goes for good, whatever changes later. */
    fun finish() = change(state.copy(finished = true))

    fun closeFilesTip() = change(state.copy(filesTipClosed = true))

    /** The one-time value card (P26.3, D9) was answered: it never shows again on this install. */
    fun valueCardAnswered() = change(state.copy(valueCardSeen = true))

    /** The note editor's keyboard hint was closed (P26.7, M9): it never shows again on this install. */
    fun keyboardHintClosed() = change(state.copy(keyboardHintSeen = true))

    /** Setup made a new vault: Get started starts afresh; what was said once to this install stays said. */
    fun reset() = change(GuideState(valueCardSeen = state.valueCardSeen, keyboardHintSeen = state.keyboardHintSeen))

    private fun change(next: GuideState) {
        if (next == state) return
        state = next
        io { runCatching { store.write(next) } }
    }
}

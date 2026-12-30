package com.cairnlabs.core.guide

import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.ALL_SET
import com.cairnlabs.core.ui.GET_STARTED
import com.cairnlabs.core.ui.GUIDE_ALL_SET_MS
import com.cairnlabs.core.ui.GUIDE_TICK_MS
import com.cairnlabs.core.ui.goLabel
import com.cairnlabs.core.ui.guideCount
import com.cairnlabs.core.ui.iphoneCase

/** Get Started on iPhone (P33.22): Android's words, except where they name the phone's parts or a place it does not have. */
internal object IphoneGuideWords {
    /** No camera shortcut until P33.15, and not Android's Smart search step. Left out of what is shown, never out of [GuideTask]. */
    val TASKS: List<GuideTask> = GuideTask.entries.filter { it != GuideTask.SHORTCUTS && it != GuideTask.SMART }

    val TITLE = iphoneCase(GET_STARTED)

    fun line(task: GuideTask): String = when (task) {
        GuideTask.WORDS -> "12 words that reset a forgotten PIN and open a backup."
        GuideTask.PHOTO -> "The vault camera never saves to Photos."
        GuideTask.SCAN -> "An ID or a bill, saved so only you can open it."
        // Only a folder until P33.14b.
        GuideTask.BACKUP -> "An encrypted copy to a folder you choose."
        GuideTask.SHORTCUTS, GuideTask.SMART -> task.about
    }

    /** The SF Symbol beside the next step. */
    fun symbol(task: GuideTask): String = when (task) {
        GuideTask.WORDS -> "key.horizontal"
        GuideTask.PHOTO, GuideTask.SHORTCUTS -> "camera"
        GuideTask.SCAN -> "doc.viewfinder"
        GuideTask.BACKUP -> "externaldrive"
        GuideTask.SMART -> "sparkle.magnifyingglass"
    }

    fun button(task: GuideTask): String = iphoneCase(goLabel(task))

    /** What VoiceOver says the top line does. */
    const val SHOWS_ALL = "Shows all steps"
    const val DONE = "Done"
    const val NOT_DONE = "Not done"
    const val ALL_SET_TITLE = ALL_SET
    const val ALL_SET_LINE = "That was all four."
}

/**
 * P33.24: Get Started for a card another toolkit draws (iPhone). The card shows the next step only and never opens by
 * itself; [open] is the sheet with all of them. When the last task is done, the card shows its full bars first, then
 * "You're all set", and then it is gone for good, also if the owner leaves early.
 *
 * The owner sees it only between [appeared] and [left]; nothing happens unseen. Main thread.
 */
internal class GuideCard(
    private val guide: GuideModel,
    private val gallery: GalleryModel<*>,
    /** Runs a block after so many ms on the main thread; the answer cancels it. */
    private val schedule: (Long, () -> Unit) -> () -> Unit,
) {
    private var front = false

    /** The next step of the end: the cat after the last tick, or the card's going. */
    private var ending: (() -> Unit)? = null

    /** The cat was seen: leaving now ends the card. */
    private var seen = false

    val ticked: Set<GuideTask> get() = guideTicks(guide.state, gallery.guideHolds, guide.tasks)
    val allDone: Boolean get() = ticked.size == guide.tasks.size

    /** The first task not done; null once all are. */
    val next: GuideTask? get() = ticked.let { done -> guide.tasks.firstOrNull { it !in done } }

    val visible: Boolean get() = !guide.state.finished || gallery.guideAllSet

    /** The sheet with all the steps is open. */
    val open: Boolean get() = gallery.guideOpen && !allSet

    /** "You're all set" stands in the card's place. */
    val allSet: Boolean get() = gallery.guideAllSet
    val countText: String get() = guideCount(ticked.size, guide.tasks.size)

    fun appeared() {
        if (front) return
        front = true
        check()
    }

    /** Another tab, a page, the camera, a lock, or scrolled out of view: the sheet goes too. */
    fun left() {
        if (!front) return
        front = false
        gallery.guideOpen = false
        ending?.invoke()
        ending = null
        if (seen) over()
    }

    /** Something it shows may have changed: the last task may be done. */
    fun check() {
        if (!front || !allDone || guide.state.finished || ending != null || seen) return
        ending = schedule(GUIDE_TICK_MS, ::showAllSet)
    }

    fun openSheet() {
        if (allSet) return
        gallery.guideOpen = true
    }

    fun closeSheet() {
        gallery.guideOpen = false
        check()
    }

    /** A task's button: ticked, then [open] goes to its place. */
    fun go(task: GuideTask, open: (GuideTask) -> Unit) {
        if (task !in guide.tasks || allSet) return
        guide.tick(task)
        open(task)
    }

    private fun showAllSet() {
        // Noted as it is shown, so a lock in the middle does not bring it back.
        seen = true
        gallery.guideAllSetShown()
        guide.finish()
        ending = schedule(GUIDE_ALL_SET_MS) {
            ending = null
            over()
        }
    }

    private fun over() {
        seen = false
        gallery.guideAllSet = false
    }
}

package com.cairnlabs.core.guide

import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.ALL_SET
import com.cairnlabs.core.ui.GET_STARTED
import com.cairnlabs.core.ui.GUIDE_ALL_SET_MS
import com.cairnlabs.core.ui.GUIDE_PEEK_MS
import com.cairnlabs.core.ui.GUIDE_TICK_MS
import com.cairnlabs.core.ui.goLabel
import com.cairnlabs.core.ui.guideCount
import com.cairnlabs.core.ui.iphoneCase

/** Get Started on iPhone (P33.22): Android's words, except where they name the phone's parts or a place it does not have. */
internal object IphoneGuideWords {
    /** No camera shortcut until P33.15. Left out of what is shown, never out of [GuideTask]. */
    val TASKS: List<GuideTask> = GuideTask.entries.filter { it != GuideTask.SHORTCUTS }

    val TITLE = iphoneCase(GET_STARTED)

    fun line(task: GuideTask): String = when (task) {
        GuideTask.PHOTO -> "The vault camera never saves to Photos."
        // Only a folder until P33.14b.
        GuideTask.BACKUP -> "An encrypted copy to a folder you choose, so losing your iPhone doesn't lose your vault."
        else -> task.about
    }

    fun button(task: GuideTask): String = iphoneCase(goLabel(task))

    const val EXPANDED = "Expanded"
    const val COLLAPSED = "Collapsed"
    const val DONE = "Done"
    const val NOT_DONE = "Not done"
    const val ALL_SET_TITLE = ALL_SET
    const val ALL_SET_LINE = "That was all four."
}

/**
 * P33.22: what Get Started does by itself, for a card another toolkit draws (iPhone), exactly as Android's
 * `EmberGetStartedCard`: it opens once for a moment and folds unless it was touched; when the last task is done, the open
 * list shows its tick first, then "You're all set", and then it is gone for good, also if the owner leaves early.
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

    /** Folds the list that opened by itself. */
    private var peek: (() -> Unit)? = null

    /** The next step of the end: the cat after the last tick, or the card's going. */
    private var ending: (() -> Unit)? = null

    /** The cat was seen: leaving now ends the card. */
    private var seen = false

    val ticked: Set<GuideTask> get() = guideTicks(guide.state, gallery.guideHolds, guide.tasks)
    val allDone: Boolean get() = ticked.size == guide.tasks.size

    val visible: Boolean get() = !guide.state.finished || gallery.guideAllSet
    val open: Boolean get() = gallery.guideOpen && !allSet
    val about: GuideTask? get() = gallery.guideAbout

    /** "You're all set" stands in the card's place: at once if the list is folded. */
    val allSet: Boolean get() = gallery.guideAllSet || (allDone && !guide.state.finished && !gallery.guideOpen)
    val countText: String get() = guideCount(ticked.size, guide.tasks.size)

    fun appeared() {
        if (front) return
        front = true
        if (!allDone && !guide.state.finished && !guide.state.openedOnce) {
            guide.openedOnce()
            gallery.startGuidePeek()
            peek = schedule(GUIDE_PEEK_MS) {
                peek = null
                gallery.endGuidePeek()
            }
        }
        check()
    }

    /** Another tab, a page, the camera, a lock, or scrolled out of view. */
    fun left() {
        if (!front) return
        front = false
        endPeek()
        ending?.invoke()
        ending = null
        if (seen) over()
    }

    /** Something it shows may have changed: the last task may be done. */
    fun check() {
        if (!front || !allDone || guide.state.finished || ending != null || seen) return
        if (gallery.guideOpen) ending = schedule(GUIDE_TICK_MS, ::showAllSet) else showAllSet()
    }

    fun toggle() {
        if (allSet) return
        gallery.touchGuide()
        gallery.guideOpen = !gallery.guideOpen
        check()
    }

    /** A tap on a task: its line, or none if it shows. Reading it ticks it, as on Android. */
    fun read(task: GuideTask) {
        if (task !in guide.tasks || allSet) return
        gallery.touchGuide()
        gallery.guideAbout = task.takeIf { gallery.guideAbout != task }
        guide.tick(task)
        check()
    }

    /** A task's button: ticked, then [open] goes to its place. */
    fun go(task: GuideTask, open: (GuideTask) -> Unit) {
        if (task !in guide.tasks || allSet) return
        guide.tick(task)
        open(task)
    }

    private fun endPeek() {
        val running = peek ?: return
        running()
        peek = null
        gallery.endGuidePeek()
    }

    private fun showAllSet() {
        endPeek()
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

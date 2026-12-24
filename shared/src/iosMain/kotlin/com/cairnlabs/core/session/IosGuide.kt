package com.cairnlabs.core.session

import com.cairnlabs.core.AppScreen
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.Page
import com.cairnlabs.core.bridge.SwiftWatch
import com.cairnlabs.core.camera.CameraAsk
import com.cairnlabs.core.camera.iosSchedule
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.guide.GuideCard
import com.cairnlabs.core.guide.GuideTask
import com.cairnlabs.core.guide.IphoneGuideWords
import com.cairnlabs.core.ui.VaultGroup
import com.cairnlabs.core.ui.VaultTab

/** One task of Get Started. */
class IosGuideRow internal constructor(
    /** What Swift gives back to [IosGuide.tapRow] and [IosGuide.go], and the row's identity. */
    val id: Int,
    val title: String,
    /** The one line about it. */
    val line: String,
    /** "Save", "Take", "Scan", "Turn On"; null once it is done. */
    val button: String?,
    val done: Boolean,
    /** A tap on the row asked for [line]. */
    val lineShown: Boolean,
) {
    /** What VoiceOver says about the task: "Done" or "Not done". */
    val stateText: String get() = if (done) IphoneGuideWords.DONE else IphoneGuideWords.NOT_DONE

    /** What VoiceOver calls the button: "Save: Save your recovery words". */
    val buttonLabel: String get() = "${button.orEmpty()}: $title"
}

/**
 * P33.22: Get Started for the SwiftUI Photos tab ([IosPhotosTab.guide]). Swift draws the values and passes on the touches;
 * when it opens, folds, says "You're all set" and goes is decided here ([GuideCard]), as on Android. It is the same in
 * every vault: the ticks are the install's and what the open vault holds. Main thread.
 */
class IosGuide internal constructor(private val host: IosAppHost, private val gallery: GalleryModel<*>) {
    private val card = GuideCard(host.guide, gallery) { ms, block -> iosSchedule(ms, block) }
    private var closed = false

    /** Swift says the card is on screen: between [appeared] and [left]. */
    private var onScreen = false

    // Photos comes to the front, or a task is done: the card may open, or end.
    private val watch = SwiftWatch(
        read = {
            inFront
            card.allDone
        },
        changed = ::follow,
    )

    /** Photos is what the owner sees: no camera, page, album, selection or proof over it. */
    private val inFront: Boolean
        get() {
            val home = host.nav.home
            val photos = host.nav.screen == AppScreen.HOME && home.page == Page.HOME && home.tab == VaultTab.PHOTOS
            val opening = home.ready || home.start != null
            val camera = host.cameraNow != null || host.cameraPhotoNow != null
            return photos && !opening && !camera && gallery.openAlbumId == null && gallery.selection.isEmpty()
        }

    private fun follow() {
        if (closed) return
        if (onScreen && inFront) card.appeared() else card.left()
        card.check()
    }

    internal fun watched() {
        card.visible
        card.open
        card.about
        card.allSet
        card.ticked
    }

    /** There is a card: until all four were done once. */
    val visible: Boolean get() = !closed && card.visible

    /** The tasks show under the first line. */
    val open: Boolean get() = card.open

    /** What VoiceOver says about the first line: "Expanded" or "Collapsed". */
    val stateText: String get() = if (card.open) IphoneGuideWords.EXPANDED else IphoneGuideWords.COLLAPSED

    /** "Get Started". */
    val title: String get() = IphoneGuideWords.TITLE
    val done: Int get() = card.ticked.size
    val total: Int get() = host.guide.tasks.size

    /** "1 of 4". */
    val countText: String get() = card.countText

    val rows: List<IosGuideRow>
        get() {
            val ticked = card.ticked
            val about = card.about
            return host.guide.tasks.map { task ->
                IosGuideRow(
                    id = task.ordinal,
                    title = task.title,
                    line = IphoneGuideWords.line(task),
                    button = if (task in ticked) null else IphoneGuideWords.button(task),
                    done = task in ticked,
                    lineShown = about == task,
                )
            }
        }

    /** All four are done: the `saved` cat with [allSetTitle] and [allSetLine] stands in the card's place. */
    val allSet: Boolean get() = card.allSet
    val allSetTitle: String get() = IphoneGuideWords.ALL_SET_TITLE
    val allSetLine: String get() = IphoneGuideWords.ALL_SET_LINE

    /** The card came on screen (Swift's `onAppear`): it may open by itself, once. */
    fun appeared() {
        onScreen = true
        follow()
    }

    /** The card went (`onDisappear`), or something Kotlin does not know of covers it, such as the viewer. */
    fun left() {
        onScreen = false
        follow()
    }

    /** A tap on the first line opens or folds it. */
    fun toggle() {
        if (!closed) card.toggle()
    }

    /** A tap on a task shows its line, or hides it. */
    fun tapRow(id: Int) {
        val task = GuideTask.entries.getOrNull(id) ?: return
        if (!closed) card.read(task)
    }

    /** A task's button: to the words page, the camera, Doc Scan, or Backup and Recovery. */
    fun go(id: Int) {
        val task = GuideTask.entries.getOrNull(id) ?: return
        if (!closed) card.go(task, ::openPlace)
    }

    private fun openPlace(task: GuideTask) {
        val home = host.nav.home
        when (task) {
            GuideTask.WORDS -> home.askForWords()
            GuideTask.PHOTO -> host.askForCamera(CameraAsk(null))
            GuideTask.SCAN -> host.askForCamera(CameraAsk(null, scan = true))
            GuideTask.BACKUP -> home.openGroup(VaultGroup.BACKUP)
            // P33.15.
            GuideTask.SHORTCUTS -> Unit
        }
    }

    internal fun close() {
        if (closed) return
        card.left()
        closed = true
        watch.close()
    }
}

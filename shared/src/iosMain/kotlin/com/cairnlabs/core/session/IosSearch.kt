package com.cairnlabs.core.session

import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.IphoneSearch
import com.cairnlabs.core.find.IphoneSearchDates
import com.cairnlabs.core.find.IphoneSearchHold
import com.cairnlabs.core.find.IphoneSearchKind
import com.cairnlabs.core.find.IphoneSearchMark
import com.cairnlabs.core.find.IphoneNoteSort
import com.cairnlabs.core.find.IphoneSearchPlace
import com.cairnlabs.core.find.IphoneSearchSort
import com.cairnlabs.core.find.IphoneSearchSection
import com.cairnlabs.core.find.IphoneSearchStart
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.ui.SearchText
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.UIKit.UIImage
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/**
 * The one search page for SwiftUI, over [IphoneSearch]: photos, notes, files and audio of one open area. A tap on a photo
 * opens [openViewer]; on a note, file or recording the page reads the row's kind and opens it on its tab; on a person or a
 * category, [showInPhotos]. A lock drops the words and everything found. Main thread.
 */
class IosSearch internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** Who fits the words and who is offered; it shows nothing itself, so the Photos tab keeps its own search. */
    private val grid = host.newGallery(vault)

    /** Only for its `UIImage` thumbnails. */
    private val pictures = host.newSwiftDeleted(vault)
    private val audio = host.newAudioLibrary(vault)

    private val page = IphoneSearch(
        vault = vault,
        audioLabel = audio::label,
        fitting = grid::fitting,
        toTap = grid::toTap,
        features = { com.cairnlabs.core.searchFeatures(host) },
        anySmartOn = { com.cairnlabs.core.anySmartOn(host, vault) },
        later = { ms, block ->
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block)
        },
        meaning = { terms, done -> host.searchByMeaning(vault, terms) { done() } },
        noteText = { terms, done -> host.searchNoteText(vault, terms, done) },
        offsetMs = host::zoneOffset,
        is24Hour = {
            // As `PhoneSettings.ios.kt`: only a 12-hour clock adds am and pm ("a").
            NSDateFormatter.dateFormatFromTemplate("j", 0u, NSLocale.currentLocale)?.contains("a") != true
        },
    )

    private val unlisten: () -> Unit = host.addLockListener {
        // First, so that nothing is put back after the lock.
        page.close(locked = true)
        close()
    }

    fun watched(): Any? {
        page.watched()
        host.photoSearchProgress
        host.facesProgress
        host.coloursProgress
        return null
    }

    val hint: String get() = SearchText.HINT
    val query: String get() = page.query
    val active: Boolean get() = page.active
    val pending: Boolean get() = page.pending
    fun type(text: String) = page.type(text)

    /** How many photos stand across [width] points: 4 on a phone, more on a wide screen. */
    fun columns(width: Double): Int = com.cairnlabs.core.ui.searchColumns(width.toFloat().dp)

    val start: IphoneSearchStart get() = page.start
    fun sections(columns: Int): List<IphoneSearchSection> = page.sections(columns)
    fun usesList(columns: Int): Boolean = page.usesList(columns)
    fun nothingTitle(columns: Int): String? = page.nothingTitle(columns)
    val nothingBody: String get() = page.nothingBody
    fun notReadLine(columns: Int): String? = page.notReadLine(columns)
    fun announcement(columns: Int): String? = page.announcement(columns)

    // ---- Narrowing and order (the tabs' own filters) ----

    val kindLabels: List<String> get() = IphoneSearchKind.entries.map { it.label }
    val kindIndex: Int get() = page.kind.ordinal
    fun chooseKind(index: Int) = page.chooseKind(index)
    val sortLabels: List<String> get() = IphoneSearchSort.entries.map { it.label }
    val sortIndex: Int get() = page.sort.ordinal
    fun chooseSort(index: Int) = page.chooseSort(index)
    val noteSortLabels: List<String> get() = IphoneNoteSort.entries.map { it.label }
    val noteSortIndex: Int get() = page.noteSort.ordinal
    fun chooseNoteSort(index: Int) = page.chooseNoteSort(index)
    val favouritesOnly: Boolean get() = page.favouritesOnly
    fun showFavouritesOnly(on: Boolean) = page.showFavouritesOnly(on)
    val withNoteOnly: Boolean get() = page.withNoteOnly
    fun showWithNoteOnly(on: Boolean) = page.showWithNoteOnly(on)
    val places: List<IphoneSearchPlace> get() = page.places
    val placeKey: String? get() = page.place
    fun choosePlace(key: String?) = page.choosePlace(key)
    val narrowed: Boolean get() = page.narrowed

    /** The name of what the search is held to, for the page's title; null: the whole vault. */
    val placeName: String? get() = page.placeName

    internal fun holdOver(photos: IosPhotosTab) {
        page.hold = object : IphoneSearchHold {
            override val open: OpenAlbum.Smart? get() = photos.openSmart
            override fun hold(of: OpenAlbum.Smart?) = photos.holdSmart(of)
        }
    }

    internal fun startIn(photos: IosPhotosTab) {
        val smart = photos.openSmart
        page.startIn(if (smart == null) photos.openOwnKey else null, smart)
    }

    /** The Journal's calendar is to show only the entries with attachments, as the results do. */
    val journalWithAttachments: Boolean get() = page.journalWithAttachments

    /** Android's word for the albums. */
    val albumsWord: String get() = com.cairnlabs.core.ui.ALBUMS_CHIP

    // ---- Select ----

    val selecting: Boolean get() = page.selecting
    fun select(on: Boolean) = page.select(on)
    fun toggle(key: String) = page.toggle(key)
    fun isChosen(key: String): Boolean = page.isChosen(key)
    fun chosenKeys(columns: Int): List<String> = page.chosenKeys(columns)
    fun notOnPage(keys: List<String>, columns: Int): String? = page.notOnPage(keys, columns)
    fun inPlace(keys: List<String>): List<String> = page.inPlace(keys)
    fun draws(key: String, columns: Int): Boolean = page.draws(key, columns)
    fun selectAll(columns: Int) = page.selectAll(columns)
    fun canShare(keys: List<String>): Boolean = page.canShare(keys)
    fun allFiles(keys: List<String>): Boolean = page.allFiles(keys)

    fun mark(key: String): IphoneSearchMark? = page.mark(key)

    val seeAllWord: String get() = com.cairnlabs.core.ui.iphoneCase(SearchText.SEE_ALL)

    /** The key of the group whose "See all" is open, or null. */
    val allKey: String? get() = page.all
    fun seeAll(key: String) = page.seeAll(key)
    /** Everything found on one page; the button's words, or null when every bit of it is drawn already. */
    fun seeEverything() = page.seeEverything()
    fun everythingLine(columns: Int): String? = page.everythingLine(columns)
    fun allChosen(keys: List<String>): Boolean = page.allChosen(keys)
    fun toggleAll(keys: List<String>) = page.toggleAll(keys)
    fun showLessLikely() = page.showLessLikely()
    fun leaveAll(): Boolean = page.leaveAll()

    /** After a note, a file, a recording or a photo opened from the page has closed. */
    fun refresh() = page.refresh()

    internal fun smartOf(key: String): OpenAlbum.Smart? = page.smartOf(key)

    /** The vault's state: the page reads its results again when it moves. */
    val generation: Long get() = if (live) vault.manifest.generation else 0

    fun showEverything() = page.showEverything()

    // ---- On a Timer, Dates, drag to select (as the Photos grid's) ----

    val onTimerLabel: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.FindShow.ON_TIMER.label)
    val onTimerOnly: Boolean get() = page.onTimerOnly
    fun showOnTimerOnly(on: Boolean) = page.showOnTimerOnly(on)
    val dates: IosDateRange = IphoneSearchDates(page)
    fun allPictures(keys: List<String>): Boolean = page.allPictures(keys)
    fun dragStart(key: String) = page.dragStart(key)
    fun dragTo(key: String, columns: Int) = page.dragTo(key, columns)
    fun dragEnd() = page.dragEnd()
    fun resume() = page.resume()

    fun thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(pictures, page.item(key)?.id, onReady)

    /** The round picture of the person under [key]; [IosCancel.cancel] erases it. */
    fun face(key: String, onReady: (UIImage?) -> Unit): IosCancel {
        val face = (page.smartOf(key) as? OpenAlbum.Person)?.shown?.picture
        if (face == null) {
            onReady(null)
            return IosCancel {}
        }
        val release = host.swiftFaceCrop(vault, face, onReady)
        return IosCancel { release() }
    }

    /** Every photo found, also those not drawn: what the viewer pages through. */
    fun everyPhoto(columns: Int): List<String> = page.everyPhoto(columns)

    /** The actions on what was found, for the viewer and a person's page; null once locked. Swift closes it. */
    fun openFound(): IosFound? = if (live) IosFound(host, vault) else null

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        page.close()
        grid.dispose()
        pictures.dispose()
    }
}

/**
 * Everything the Search tab keeps while another tab is up, as the other tabs keep theirs: the search itself and what its
 * results open. So a filter, a choice and a See All stay, and a share, a combine or a split goes on. A lock closes it
 * all at once. Swift closes it when the tabs go. Main thread.
 */
class IosSearchTab internal constructor(
    private val host: IosAppHost,
    val search: IosSearch,
    val found: IosFound,
    val files: IosFilesTab,
    val notes: IosNotesTab,
    val audio: IosAudioTab,
    /** The Photos tab's viewer, actions, corrections and Add to Album, over what Search found. */
    val photos: IosPhotosTab,
) {
    private var closed = false
    private val unlisten: () -> Unit = host.addLockListener { close() }

    /** Goes up when a person's or a category's album, opened from Search, is left: Search comes back up. */
    var returns by mutableIntStateOf(0)
        private set

    /** Goes up when an album opens in Photos from here: Search steps aside, also when Photos is the tab under it already. */
    var leaves by mutableIntStateOf(0)
        private set

    init {
        // "See Photos" of a person in the viewer goes the same way.
        photos.seeAlbum = ::openAlbum
        search.holdOver(photos)
    }

    /** Goes up when a search starts from an open album: the page empties its field. */
    var starts by mutableIntStateOf(0)
        private set

    /** The search button of the album open in [photos], the Photos tab: Search from the start, held to that album. */
    fun holdTo(photos: IosPhotosTab) {
        if (closed) return
        search.startIn(photos)
        starts++
    }

    /** The person or category under [key] as an album in Photos, as from the People page. */
    fun showAlbum(key: String) {
        search.smartOf(key)?.let(::openAlbum)
    }

    private fun openAlbum(of: OpenAlbum.Smart) {
        val from = host.nav.home.tab
        host.openSmartAlbum(of) {
            host.nav.home.openTab(from)
            returns++
        }
        leaves++
    }

    fun watched(): Any? {
        returns
        starts
        leaves
        photos.watched()
        search.watched()
        found.watched()
        files.watched()
        notes.watched()
        audio.watched()
        return null
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        search.close()
        found.close()
        files.close()
        notes.close()
        audio.close()
        photos.close()
    }

    companion object {
        /** The Search tab's session, from Swift `IosSearchTab.companion.open(gallery:)`; null when locked. */
        fun open(gallery: IosGallery): IosSearchTab? {
            val audio = gallery.openAudio() ?: return null
            val files = gallery.openFiles()
            val notes = gallery.openNotes()
            val photos = gallery.openPhotos()
            val search = audio.openSearch()
            val found = search?.openFound()
            val host = audio.host
            if (files == null || notes == null || photos == null || search == null || found == null) {
                photos?.close()
                found?.close()
                search?.close()
                files?.close()
                notes?.close()
                audio.close()
                return null
            }
            return IosSearchTab(host, search, found, files, notes, audio, photos)
        }
    }
}

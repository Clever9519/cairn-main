package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.AppScreen
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.Page
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.IphoneListed
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GalleryOrder
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.gallery.GridZoom
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.gallery.RecentlyDeleted
import com.cairnlabs.core.gallery.RecentlyDeletedModel
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.imports.PickResult
import com.cairnlabs.core.ui.FindShow
import com.cairnlabs.core.ui.GalleryWords
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.findShowFilter
import com.cairnlabs.core.ui.findShowOf
import com.cairnlabs.core.ui.findShows
import com.cairnlabs.core.ui.iphoneCase
import com.cairnlabs.core.viewer.ViewerModel
import platform.UIKit.UIImage

/*
 * P33.10: what the SwiftUI Photos tab (`iosApp/Cairn/Photos`) needs from Kotlin. Swift sees plain values (keys,
 * strings, counts, `UIImage`s) and calls plain functions; the shared models (`GalleryModel`, `ImportModel`,
 * `ViewerModel`, `RecentlyDeletedModel`) do the work, as they do for Android's screens. Main thread throughout.
 *
 * A key is an item's or album's id as hex: Swift uses it as the identity of a tile and hands it back, never more.
 * Pictures are leased while a tile shows them ([IosCancel]); the vault wipes them at a lock, whoever holds them.
 */

/** Cancels a thumbnail load or lets go of its picture. Swift calls [cancel] when the tile goes. */
class IosCancel internal constructor(private val onCancel: () -> Unit) {
    private var done = false

    fun cancel() {
        if (done) return
        done = true
        onCancel()
    }
}

/** One tile of the grid. */
class IosTile internal constructor(
    val key: String,
    /** Its place in the grid's list, which the viewer pages through. */
    val index: Int,
    val isVideo: Boolean,
    val favourite: Boolean,
    /** "0:24" for a video, else null. */
    val durationText: String?,
    /** What VoiceOver says: "Photo, favourite". */
    val label: String,
    /** When it was taken (or added), ms since the epoch, for the viewer's title. */
    val dateMillis: Long,
    internal val item: ItemV2,
    /** P33.10b: an Auto-delete timer is set (the tile shows a timer mark). */
    val hasTimer: Boolean = false,
    /** The tile's own identity in the grid. A photo may stand under two headers, so [key] alone is not one. */
    val slot: String = key,
)

/** One month of the grid (a size, or a group of search results): "December 2026", "11 items", its tiles. */
class IosMonth internal constructor(
    val key: String,
    val title: String,
    val countText: String,
    val tiles: List<IosTile>,
    internal val section: com.cairnlabs.core.gallery.GridSection,
)

/** One album of the album row. */
class IosAlbum internal constructor(
    val key: String,
    val name: String,
    val count: Int,
    val countText: String,
    /** The cover's item key, or null when the album is empty. */
    val coverKey: String?,
    internal val id: ObjectId,
)

/** One fact of the Info sheet: "Taken", "December 9, 09:56". */
class IosFact internal constructor(val label: String, val value: String)

/** Why the grid shows no tiles. */
enum class IosEmpty { NOT_EMPTY, EMPTY_VAULT, IN_ALBUMS, NO_FIT, NO_FAVOURITES, NOTHING_MATCHES, EMPTY_ALBUM }

/** The Photos tab's place in the app: shown or not, the tab bar, the lock and the notes the SwiftUI layer must draw. */
class IosGallery internal constructor(private val host: IosAppHost) {
    private val nav get() = host.nav

    /** The grid's step from the last launch, or -1 for none (build 21). Only the size; nothing about the photos. */
    val savedGridStep: Int get() = host.savedGridStep ?: -1

    /** Keeps the grid's step for the next launch, after a pinch settles (build 21). */
    fun keepGridStep(step: Int) = host.keepGridStep(step)

    /** True while the SwiftUI layer draws the home: unlocked, no Compose page over it (P33.13: all five tabs). */
    val photosShown: Boolean
        get() = nav.screen == AppScreen.HOME && nav.home.page == Page.HOME

    /** The tab on screen, 0 to 4: Photos, Audio, Files, Notes, Vault. */
    val tabIndex: Int get() = nav.home.tab.ordinal

    /** A line to say once: a recording or a note the lock came before, or how the first camera ended; else null. */
    val notice: String? get() = nav.notice

    fun dismissNotice() {
        nav.notice = null
    }

    /** Reads what decides [photosShown] and the notes, for the root's watch. */
    fun watched(): Any? {
        nav.screen
        nav.home.page
        nav.home.tab
        host.importTroubleNow
        host.screenshotNoteDue
        host.cameraNow
        host.cameraPhotoNow
        host.firstActionNow
        nav.notice
        nav.home.group
        nav.home.wordsAsked
        nav.fingerprintBackDue
        nav.home.start?.step
        faceIdBackBusy
        return null
    }

    // ---- P33.22: the proof, once, after the first shot of a new vault ----

    private var proofFor: com.cairnlabs.core.ui.StartPages? = null
    private var proofMade: IosProof? = null

    /**
     * The proof page while it is due, else null: the same object until it is over. Only setup's first camera leads here
     * (`startPagesAfter`), and only once its shot is in the vault; a lock ends it for good (`HomeNav.locked`).
     */
    val proof: IosProof?
        get() {
            val start = nav.home.start?.takeIf { it.step == com.cairnlabs.core.ui.StartStep.PROOF && nav.screen == AppScreen.HOME }
            val shot = start?.shot
            val vault = host.openVault()
            if (start == null || shot == null || vault == null) {
                // No locked vault stays reachable from here.
                proofFor = null
                proofMade = null
                return null
            }
            if (start !== proofFor) {
                proofFor = start
                proofMade = IosProof(host, vault, start, shot)
            }
            return proofMade
        }

    // ---- P33.11: the camera, over everything while it is open ----

    /** True while the vault's camera is open, from whichever tab opened it: SwiftUI draws it over both layers. */
    val cameraShown: Boolean get() = host.cameraNow != null

    /** The open camera's number, 0 while none is: another camera is another screen. */
    val cameraKey: Int
        get() {
            val now = host.cameraNow ?: return 0
            if (now !== lastCamera) {
                lastCamera = now
                cameraCount++
            }
            return cameraCount
        }
    private var lastCamera: com.cairnlabs.core.camera.CameraHandoff? = null
    private var cameraCount = 0

    /** The open camera; null if it has just gone. Swift closes the result when its screen goes. */
    fun openCamera(): IosCamera? {
        val handoff = host.cameraNow ?: return null
        val vault = host.openVault() ?: return null
        return IosCamera(host, handoff, vault)
    }

    /** The photo opened from the camera's corner: its key while it is open, else null. */
    val cameraPhotoKey: String? get() = host.cameraPhotoNow?.item?.id?.toHex()

    /** The corner's photo was closed: back to the camera. */
    fun closeCameraPhoto() {
        host.cameraPhotoNow?.close()
    }

    /** Opens the Photos tab's models on the open vault; null if it is locked. Swift closes it when the tab goes. */
    fun openPhotos(): IosPhotosTab? {
        val vault = host.openVault() ?: return null
        return IosPhotosTab(host, vault)
    }

    /** The Audio, Files and Notes tabs on the open vault (P33.12); null if it is locked. Swift closes each. */
    fun openAudio(): IosAudioTab? = host.openVault()?.let { IosAudioTab(host, it) }

    fun openFiles(): IosFilesTab? = host.openVault()?.let { IosFilesTab(host, it) }

    fun openNotes(): IosNotesTab? = host.openVault()?.let { IosNotesTab(host, it) }

    // ---- P33.13: the Vault tab ----

    fun openVaultTab(): IosVaultTab? = host.openVault()?.let { IosVaultTab(host, it) }

    /** Something asked for a group page ("Turn On Face ID" after a restore opens Unlock and Lock). */
    val asksForLockPage: Boolean get() = nav.home.group == com.cairnlabs.core.ui.VaultGroup.LOCK

    /** The backup card on Photos asked for Backup and Recovery (P33.14a). */
    val asksForBackupPage: Boolean get() = nav.home.group == com.cairnlabs.core.ui.VaultGroup.BACKUP

    /** Get Started's "Save your recovery words" asked for the words page (P33.22). */
    val asksForWordsPage: Boolean get() = nav.home.wordsAsked

    /** The search field's Smart Features shortcut asked for Smart Features (2026-12-25). */
    val asksForSmartPage: Boolean get() = nav.home.group == com.cairnlabs.core.ui.VaultGroup.SMART

    // ---- Smart search (2026-12-25): what every tab's search field says, and its shortcut ----

    /** "Smart search", with how far reading is, while a smart feature is on in the open area; else [plain]. */
    fun searchPrompt(plain: String): String = host.openVault()?.let { smartSearchPrompt(host, it, plain) } ?: plain

    /** A smart feature is on: the search offers the Smart Features shortcut. */
    val smartShortcut: Boolean get() = host.openVault()?.let { com.cairnlabs.core.anySmartOn(host, it) } == true

    /** The shortcut: Vault > Smart Features. */
    fun openSmartFeatures() {
        if (host.openVault() != null) nav.home.openGroup(com.cairnlabs.core.ui.VaultGroup.SMART)
    }

    /** The Vault tab has opened the page asked for; it keeps its own place from here. */
    fun groupOpened() {
        nav.home.group = null
        nav.home.wordsAsked = false
    }

    /** P15.3: "Turn Face ID back on?" is due, once, after a lockdown and the next PIN unlock. */
    val faceIdBackDue: Boolean get() = nav.fingerprintBackDue && !faceIdBackBusy

    // Apple's own Face ID sheet is up: the question stays away under it.
    private var faceIdBackBusy by mutableStateOf(false)
    private var cancelFaceIdBack: (() -> Unit)? = null

    init {
        // A lock takes Apple's sheet down with it. The question stays due, since no answer was given.
        host.addLockListener {
            val cancel = cancelFaceIdBack
            cancelFaceIdBack = null
            faceIdBackBusy = false
            cancel?.invoke()
        }
    }

    fun turnFaceIdBackOn() {
        val vault = host.openVault() ?: return
        if (faceIdBackBusy) return
        faceIdBackBusy = true
        var answered = false
        val cancel = host.lockdownModel.turnBackOn(vault) { result ->
            answered = true
            // An answer that comes after a lock belongs to no vault that is open now.
            if (host.openVault() === vault) {
                cancelFaceIdBack = null
                faceIdBackBusy = false
                nav.fingerprintBackAnswered(result)
            }
        }
        if (!answered) cancelFaceIdBack = cancel
    }

    fun declineFaceIdBack() {
        if (faceIdBackBusy) return
        host.lockdownModel.declined()
        nav.fingerprintBackAnswered(null)
    }

    /** "Bring photos in" on the Ready page asked for the import: true once. */
    fun takeImportRequest(): Boolean {
        if (host.firstActionNow != com.cairnlabs.core.ui.FirstAction.IMPORT) return false
        host.firstActionTaken()
        return true
    }

    /** The "Memories" row of the Smart Search page; null once locked. */
    fun openMemorySwitch(): IosMemorySwitch? = host.openVault()?.let { IosMemorySwitch(host, it) }

    /** A tab of the tab bar, 0 to 4: Photos, Audio, Files, Notes, Vault. */
    fun openTab(index: Int) {
        VaultTab.entries.getOrNull(index)?.let { nav.home.openTab(it) }
    }

    fun lockNow() = host.lockNow()

    /** The Lock button held down: lockdown, as Android's long press (P15.3). */
    fun lockdown() = host.lockdown()

    /** The test build's note on why a photo was not added (P33.6), or null. */
    val importTrouble: String? get() = host.importTroubleNow

    fun dismissImportTrouble() = host.dismissImportTrouble()

    /** The note after a screenshot of vault content (rule 4 on iPhone), or null. */
    val screenshotNote: String? get() = if (host.screenshotNoteDue) ScreenshotNotice.TEXT else null

    fun dismissScreenshotNote() = host.dismissScreenshotNote()

    /** P33.10b: the slideshow keeps the screen on and the idle lock waiting until the returned [IosCancel] runs. */
    fun holdAwake(): IosCancel {
        val release = host.holdAwake()
        return IosCancel { release() }
    }
}

/**
 * The Photos tab on one open vault: the grid, albums, search, selection, delete and undo, and the import. Made by
 * [IosGallery.openPhotos]; [close] when the tab goes (a lock takes the tab away, so Swift closes it then too).
 */
class IosPhotosTab internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private val model: GalleryModel<UIImage> = host.newSwiftGallery(vault)
    private val import = host.newImport(vault, onAdded = model::added)
    private var closed = false

    init {
        host.importsOpen(import)
    }

    /** P33.22: Get Started, first on Photos. */
    val guide = IosGuide(host, model)

    /** P33.10b: sharing as stored, through Apple's share sheet. */
    private val share = host.newShare(vault)

    /** P33.10b: Auto-delete's timers; a change re-reads the grid. */
    private val timers = TimerHand(host.newSwiftTimers(vault), held = { share.running }) { if (!closed) model.refresh() }

    /** A change that did not work, said once (an alert); null otherwise. */
    var problem by mutableStateOf<String?>(null)
        private set

    /** The People and Categories folders, and their cards, of the albums row. */
    val folders = IosFolders(host, vault, model)

    /** The memories row, its player and its switch. */
    val memories = IosMemories(host, vault, model, ::watched)

    /** The date filter's months, count and button. */
    val dates = IosDateFilter(vault, model)

    private var albumBack: (() -> Unit)? = null

    private var corrections: IosCorrections? = null

    /**
     * People and Categories on the open album and the chosen photos: one for the tab, so that the grid, an album over it
     * and the viewer say the same message with the same Undo. Null once closed or locked; the tab closes it.
     */
    fun openCorrections(): IosCorrections? {
        if (closed || vault.isLocked) return null
        return corrections ?: IosCorrections(host, vault, model).also { corrections = it }
    }

    /** A lock: what the grid holds of the vault goes at once, inside it. */
    private val endLockWatch = host.addLockListener { forget() }

    /** The viewer that is up. Each tab has its own: Search's is over its own Photos, and never closed by the Photos tab. */
    private val viewers = LastGiven(IosViewer::close)

    private fun forget() {
        viewers.close()
        // Asked for in the vault that is open: another tab's bridge that closes (the camera's) must not take it away.
        if (!closed) LargestAsk.due = false
        albumBack = null
        corrections?.close()
        corrections = null
        monthsFor = null
        monthsMade = emptyList()
        byKey = emptyMap()
        listed.clear()
        albumsFor = null
        albumsMade = emptyList()
        memories.closePlayer()
        // It also lets go of what every gallery of the open vault shares (the order, the filter, who was found): for a lock only.
        if (!closed || vault.isLocked) model.locked()
    }

    init {
        model.start()
    }

    /** Reads everything the tab draws, for its watch. */
    fun watched(): Any? {
        model.arranged
        model.selection
        model.albums
        model.openAlbumId
        model.open
        model.folders
        model.row
        LargestAsk.due
        host.smartAlbumAsked
        model.anyWithNote
        model.anyOnTimer
        memories.watched()
        model.albumBusy
        model.albumError
        model.deleting
        model.lastDeleted
        model.lastMoved
        model.inScope
        model.everythingInAlbums
        model.totalItems
        model.deletedCount
        model.filter
        model.sort
        model.searchTerms
        host.photosSearchAsked
        import.running
        import.processed
        import.total
        import.finished
        import.unseen
        problem
        share.running
        share.done
        share.total
        share.itemProgress
        share.summary
        share.sheetOpen
        timers.watched()
        exportNote
        model.trouble
        model.backupDue
        guide.watched()
        return null
    }

    // ---- The backup cards (P10.4, P10.9; P33.14a) ---------------------------------------------

    /** The card above the grid: a backup failing for days, or the reminder; null when there is nothing to say. */
    val backupCard: IosBackupCard?
        get() {
            val trouble = model.trouble
            return when {
                trouble != null -> IosBackupCard(trouble.title, trouble.detail, failing = true)
                model.backupDue -> IosBackupCard(
                    if (model.neverBackedUp) com.cairnlabs.core.ui.VaultWords.NEVER_BACKED_UP else model.lastBackupText,
                    com.cairnlabs.core.ui.VaultWords.WHY_BACK_UP, failing = false,
                )
                else -> null
            }
        }

    fun closeBackupCard() {
        if (model.trouble != null) model.closeTrouble() else model.closeBackupReminder()
    }

    /** The card's button: the Vault tab opens on Backup and Recovery. */
    fun openBackup() {
        host.nav.home.openGroup(com.cairnlabs.core.ui.VaultGroup.BACKUP)
    }

    // ---- The grid -------------------------------------------------------------------------

    /** "Photos", or the open album's, person's or category's name. */
    val title: String get() = model.openAlbum?.name ?: model.openSmart?.name ?: GalleryWords.PHOTOS

    /** An album, a person or a category is open. */
    val inAlbum: Boolean get() = model.open != null

    /** The owner's own album is open: it can be renamed and deleted, and photos taken out of it. */
    val inOwnAlbum: Boolean get() = model.openAlbumId != null


    private var monthsFor: Any? = null
    private var monthsMade: List<IosMonth> = emptyList()
    private var byKey: Map<String, ItemV2> = emptyMap()

    /** What Search found, when this tab's viewer and actions work over it: wherever the items are, in an album or not. */
    private val listed = IphoneListed(vault, model) { why -> problem = why }

    private fun listedItems(): List<ItemV2> = if (closed) emptyList() else listed.items

    /** [keys] are chosen, for Add to Album over Search's results. */
    fun chooseListed(keys: List<String>) = listed.choose(keys)

    /**
     * The viewer over [keys] at [key], with everything it does over the grid. [album]: the key of the album the search is
     * held to. Null if the photo is gone. Swift closes it.
     */
    fun openViewerOver(key: String, keys: List<String>, album: String?): IosViewer? {
        if (closed || vault.isLocked) return null
        listed.show(keys, album)
        val start = listedItems().indexOfFirst { it.id.toHex() == key }
        if (start < 0) return null
        return viewers.give(IosViewer(::listedItems, model, host.newSwiftViewer(vault, ::listedItems, start), ::watched, listed::item, letGo = host.holdTimers(vault)) { host.newSwiftVideo(vault, it) })
    }

    /** What is open here, for Search to be held to it: an album of the owner's by its key, or a person or a category. */
    internal val openOwnKey: String? get() = model.openAlbumId?.toHex()
    internal val openSmart: OpenAlbum.Smart? get() = if (closed || vault.isLocked) null else model.openSmart

    /** Search is held to [of], or let go: open here, it is what the viewer over the results works in, and it follows. */
    internal fun holdSmart(of: OpenAlbum.Smart?) {
        if (closed) return
        if (of != null) model.openAlbum(of) else if (model.openSmart != null) model.closeAlbum()
    }

    /** The viewer stands over a search held to an album of the owner's: photos can be taken out of it. */
    val inListedAlbum: Boolean get() = !closed && listed.inAlbum

    /** The grid's months and tiles, made again only when the grid's list changes. */
    val months: List<IosMonth>
        get() {
            if (closed || vault.isLocked) return emptyList()
            val arranged = model.arranged
            if (arranged !== monthsFor) {
                val items = model.items
                byKey = items.associateBy { it.id.toHex() }
                monthsMade = model.sections.map { group ->
                    val section = group.section.gridKey
                    val tiles = (group.start until (group.start + group.count).coerceAtMost(items.size))
                        .map { i -> tile(items[i], i, section) }
                    IosMonth(
                        key = group.section.gridKey,
                        title = group.section.label,
                        countText = com.cairnlabs.core.ui.itemCount(group.count),
                        tiles = tiles,
                        section = group.section,
                    )
                }
                monthsFor = arranged
            }
            return monthsMade
        }

    /** P33.24: the sums for the grid as it is now; [header] is a month header's measured height. */
    fun gridZoom(width: Double, header: Double, wide: Boolean): GridZoom {
        val now = months
        return GridZoom(IntArray(now.size) { now[it].tiles.size }, width, header, wide)
    }

    /** P33.11: the Camera button. Inside an album, what the camera takes goes into it. */
    fun askForCamera() {
        if (!closed) host.askForCamera(model.openAlbumId)
    }

    /** Every tile in the grid's order, as the viewer pages through them. */
    val tiles: List<IosTile> get() = months.flatMap { it.tiles }

    private fun tile(item: ItemV2, index: Int, section: String): IosTile {
        val video = item.mediaType == ItemV2.MEDIA_VIDEO
        return IosTile(
            key = item.id.toHex(),
            index = index,
            isVideo = video,
            favourite = item.favourite,
            durationText = if (video && item.durationMs > 0) com.cairnlabs.core.ui.duration(item.durationMs) else null,
            label = (if (video) "Video" else "Photo") + (if (item.favourite) ", favourite" else "") +
                (if (item.hasTimer) ", auto-delete set" else ""),
            dateMillis = GalleryOrder.dateOf(item),
            item = item,
            hasTimer = item.hasTimer,
            slot = section + "|" + item.id.toHex(),
        )
    }

    /** The item of [key]: what Search found, or in the grid, or else in the memory that is playing, whose photos may lie in albums. */
    internal fun item(key: String): ItemV2? {
        listed.item(key)?.let { return it }
        months
        return byKey[key] ?: model.openMemory?.highlights?.firstOrNull { it.id.toHex() == key }
    }

    internal val items: List<ItemV2> get() = model.items

    /** Why the grid is empty, if it is. */
    val empty: IosEmpty
        get() {
            if (model.items.isNotEmpty()) return IosEmpty.NOT_EMPTY
            val filter = model.filter
            val searching = model.searchTerms.isNotEmpty()
            return when {
                model.openAlbumId != null && model.inScope == 0 -> IosEmpty.EMPTY_ALBUM
                // A filter that hides all of a person's or category's photos is not an empty vault or album.
                model.openSmart != null && !searching && !filter.favouritesOnly -> IosEmpty.NO_FIT
                model.totalItems == 0 -> IosEmpty.EMPTY_VAULT
                model.everythingInAlbums -> IosEmpty.IN_ALBUMS
                searching -> IosEmpty.NOTHING_MATCHES
                findShowOf(filter) == FindShow.FAVOURITES && !filter.hasRange -> IosEmpty.NO_FAVOURITES
                else -> IosEmpty.NO_FIT
            }
        }

    /** Item [key]'s thumbnail, given to [onReady] (at once if it is in memory); null if it has none. */
    fun thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(model, item(key)?.id, onReady)

    /** Re-reads the vault (after Recently Deleted, or when the tab comes back). */
    fun refresh() = model.refresh()

    // ---- Albums ---------------------------------------------------------------------------

    private var albumsFor: Any? = null
    private var albumsMade: List<IosAlbum> = emptyList()

    val albums: List<IosAlbum>
        get() {
            if (closed || vault.isLocked) return emptyList()
            val tiles = model.albums
            if (tiles !== albumsFor) {
                albumsMade = tiles.map { t ->
                    IosAlbum(
                        key = t.album.id.toHex(),
                        name = t.album.name,
                        count = t.count,
                        countText = com.cairnlabs.core.ui.itemCount(t.count),
                        coverKey = t.cover?.id?.toHex(),
                        id = t.album.id,
                    )
                }
                albumsFor = tiles
            }
            return albumsMade
        }

    private fun album(key: String): IosAlbum? = albums.firstOrNull { it.key == key }

    /** An album cover's thumbnail: its cover item's, which need not be in the grid now. */
    fun albumCover(albumKey: String, onReady: (UIImage?) -> Unit): IosCancel {
        val cover = model.albums.firstOrNull { it.album.id.toHex() == albumKey }?.cover
        return lease(model, cover?.id, onReady)
    }

    fun openAlbum(key: String) {
        albumBack = null
        album(key)?.let { model.openAlbum(it.id) }
    }

    /** The owner leaves the album: back to where a Smart page's album was opened from. */
    fun closeAlbum() {
        val back = albumBack.takeIf { model.openSmart != null }
        albumBack = null
        model.closeAlbum()
        back?.invoke()
    }

    /** An album that something else replaces: nothing goes back anywhere. */
    private fun dropAlbum() {
        albumBack = null
        model.closeAlbum()
    }

    /**
     * Makes an album, with item [itemKey] in it when it is not empty, else the selection if [withSelection]. Returns why
     * the name cannot be used, or null.
     */
    fun createAlbum(name: String, withSelection: Boolean, itemKey: String): String? {
        if (listed.active) return listed.createAlbum(name, withSelection, itemKey)
        val add = when {
            itemKey.isNotEmpty() -> listOfNotNull(item(itemKey)?.id)
            withSelection -> model.selection.toList()
            else -> emptyList()
        }
        return model.createAlbum(name, add) { made -> if (made == null) problem = model.albumError }?.let(AlbumNames::message)
    }

    /** Renames the open album. Returns why the name cannot be used, or null. */
    fun renameAlbum(name: String): String? {
        val id = model.openAlbumId ?: return null
        return model.renameAlbum(id, name) { ok -> if (!ok) problem = model.albumError }?.let(AlbumNames::message)
    }

    /** The open album's name, for the rename field. */
    val albumName: String get() = model.openAlbum?.name.orEmpty()

    /** Deletes the open album (its items stay in the vault). */
    fun deleteAlbum() {
        val id = model.openAlbumId ?: return
        model.deleteAlbum(id) { ok -> if (!ok) problem = model.albumError }
    }

    /** Puts the selection, or item [itemKey] when it is not empty, into album [albumKey]. */
    fun addToAlbum(albumKey: String, itemKey: String) {
        val target = album(albumKey) ?: return
        if (listed.active) return listed.addToAlbum(target.id, itemKey)
        val ids = if (itemKey.isNotEmpty()) listOfNotNull(item(itemKey)?.id) else model.selection.toList()
        if (ids.isEmpty()) return
        model.addToAlbum(target.id, ids) { ok -> if (!ok) problem = model.albumError }
    }

    /** Takes the selection, or item [itemKey] when it is not empty, out of the open album (over Search, [inListedAlbum]). */
    fun removeFromAlbum(itemKey: String) {
        if (listed.active) return listed.removeFromAlbum(itemKey)
        val id = model.openAlbumId ?: return
        val ids = if (itemKey.isNotEmpty()) listOfNotNull(item(itemKey)?.id) else model.selection.toList()
        if (ids.isEmpty()) return
        model.removeFromAlbum(id, ids) { ok -> if (!ok) problem = model.albumError }
    }

    /** Makes item [itemKey] the open album's cover. */
    fun useAsCover(itemKey: String) {
        val id = model.openAlbumId ?: return
        val item = item(itemKey) ?: return
        model.setAlbumCover(id, item.id) { ok -> if (!ok) problem = model.albumError }
    }

    // ---- Selection ------------------------------------------------------------------------

    val selectedCount: Int get() = model.selection.size

    fun isSelected(key: String): Boolean = item(key)?.id?.let { it in model.selection } ?: false

    fun toggle(key: String) {
        item(key)?.let { model.toggle(it.id) }
    }

    /** Selects or deselects [key] (a drag across tiles sets each to the same as the first). */
    fun setSelected(key: String, on: Boolean) {
        val id = item(key)?.id ?: return
        if ((id in model.selection) != on) model.toggle(id)
    }

    fun selectAll() = model.selectAll()

    fun clearSelection() = model.clearSelection()

    fun monthSelected(monthKey: String): Boolean = months.firstOrNull { it.key == monthKey }?.let { model.sectionSelected(it.section) } ?: false

    fun toggleMonth(monthKey: String) {
        months.firstOrNull { it.key == monthKey }?.let { model.toggleSection(it.section) }
    }

    /** Every selected item is a favourite already, so the button takes them out. */
    val selectionAllFavourite: Boolean get() = model.selectionAllFavourite

    /** The selection's videos, for the delete question's wording. */
    val selectionIsOneVideo: Boolean
        get() = model.selection.size == 1 && model.items.firstOrNull { it.id in model.selection }?.mediaType == ItemV2.MEDIA_VIDEO

    // ---- Changes --------------------------------------------------------------------------

    fun favouriteSelected() {
        val ids = model.selection.toList()
        if (ids.isEmpty()) return
        model.setFavourite(ids, !model.selectionAllFavourite) { ok -> if (!ok) problem = GalleryWords.CHANGE_FAILED }
    }

    fun setFavourite(key: String, on: Boolean) {
        val id = item(key)?.id ?: return
        model.setFavourite(listOf(id), on) { ok -> if (!ok) problem = GalleryWords.CHANGE_FAILED }
    }

    fun deleteSelected() {
        model.delete(model.selection.toList()) { ok -> if (!ok) problem = GalleryWords.CHANGE_FAILED }
    }

    fun delete(key: String) {
        val id = item(key)?.id ?: return
        model.delete(listOf(id)) { ok -> if (!ok) problem = GalleryWords.CHANGE_FAILED }
    }

    /** The undo bar's line, or null when there is nothing to undo. */
    val undoText: String?
        get() = when {
            model.lastDeleted.isNotEmpty() -> GalleryWords.MOVED_TO_DELETED
            model.lastMoved != null -> GalleryWords.movedTo(model.lastMoved!!.albumName)
            else -> null
        }

    fun undo() {
        if (model.lastDeleted.isNotEmpty()) {
            model.undoLastDelete { ok -> if (!ok) problem = GalleryWords.CHANGE_FAILED }
        } else if (model.lastMoved != null) {
            model.undoLastMove { ok -> if (!ok) problem = model.albumError }
        }
    }

    /** The undo bar timed out. */
    fun dismissUndo() {
        model.clearUndo()
        model.clearMoveUndo()
    }

    fun dismissProblem() {
        problem = null
        model.dismissAlbumError()
    }

    // ---- Sort, show, search ---------------------------------------------------------------

    /** 0 to 4: taken newest, taken oldest, added newest, added oldest, largest first. */
    val sortIndex: Int get() = model.sort.ordinal

    fun setSort(index: Int) {
        GallerySort.entries.getOrNull(index)?.let(model::setSort)
    }

    /** The fifth order's name. */
    val sortLargestLabel: String get() = iphoneCase(GallerySort.LARGEST.label)

    /** 0 all, 1 photos, 2 videos, 3 favourites, 4 with a note, 5 on a timer. */
    val showIndex: Int get() = findShowOf(model.filter).ordinal

    fun setShow(index: Int) {
        FindShow.entries.getOrNull(index)?.let { model.setShow(findShowFilter(it)) }
    }

    private val offered get() = findShows(findShowOf(model.filter), model.anyWithNote, model.anyOnTimer)

    /** Offered only when there is such an item, or while it is chosen. */
    val offersWithNote: Boolean get() = FindShow.WITH_NOTE in offered
    val offersOnTimer: Boolean get() = FindShow.ON_TIMER in offered
    val withNoteLabel: String get() = iphoneCase(FindShow.WITH_NOTE.label)
    val onTimerLabel: String get() = iphoneCase(FindShow.ON_TIMER.label)

    fun clearFilter() = model.clearFilter()

    private val smartSearch = IosSmartSearch(host, vault)

    /** The search, and Smart search's photos found by what is in them once the words settle (2026-12-25). */
    fun setSearch(text: String) {
        val terms = ItemSearch.terms(text)
        model.setSearch(terms)
        smartSearch.photos(terms) { if (!closed) model.refresh() }
    }

    /**
     * A category or a person from Smart features asked to be shown here (its name as the search, its photos already
     * found): once, then null. An open album closes first, so the whole vault is searched.
     */
    fun takeAskedSearch(): String? {
        if (closed || host.photosSearchAsked == null) return null
        if (model.open != null) dropAlbum()
        val asked = host.takePhotosSearch() ?: return null
        // A named person or a category that the albums row holds opens as its album, not as a search by its name.
        val cards = model.row.filter { it.smart && it.name.equals(asked, ignoreCase = true) }
        val found = ItemSearch.meaning?.best?.size
        val card = cards.firstOrNull { it.count == found } ?: cards.firstOrNull() ?: return asked
        ItemSearch.meaning = null
        model.openAlbum(card)
        return null
    }

    /**
     * Storage's "Largest Photos and Videos": true once, after the grid has closed what was open, dropped the search and
     * the selection and put the largest first. Swift then clears its search field and goes to the top.
     */
    fun takeAskedLargest(): Boolean {
        if (closed || vault.isLocked || !LargestAsk.take()) return false
        albumBack = null
        model.showLargest()
        return true
    }

    /** The album screen's part of it: the album closes (so its screen pops), and the grid takes the order. */
    fun closeAlbumIfLargestAsked() {
        if (!closed && LargestAsk.due && model.open != null) dropAlbum()
    }

    /** A Smart page asks for an album: Swift takes its own pushed page away first, then [takeSmartAlbum]. */
    val smartAlbumWaiting: Boolean get() = !closed && !vault.isLocked && host.smartAlbumAsked != null

    /**
     * A person or a category that a Smart page asked to be shown as an album: opened once. True: Swift clears its search.
     * Where leaving it goes is kept here, since the Photos screen stays where Android's goes with it.
     */
    fun takeSmartAlbum(): Boolean {
        if (closed || vault.isLocked || host.smartAlbumAsked == null) return false
        val asked = host.takeSmartAlbum() ?: return false
        ItemSearch.meaning = null
        model.setSearch(emptyList())
        model.openAlbum(asked.album)
        albumBack = asked.back
        return true
    }

    /** The album screen's part of an asked search: the album closes (so its screen pops), and the grid takes the words. */
    fun closeAlbumIfSearchAsked() {
        if (!closed && host.photosSearchAsked != null && model.open != null) dropAlbum()
    }

    // ---- Import ---------------------------------------------------------------------------

    /** Opens Apple's photo picker (pictures only, no library access) and adds what is picked. */
    fun importPhotos() {
        if (!host.canAdd()) return
        if (model.openAlbumId != null) model.startAlbumFill(model.openAlbumId!!)
        host.pickMedia { result ->
            if (result is PickResult.Picked && !closed && !vault.isLocked) import.start(result.items) else model.endAlbumFill()
        }
    }

    /** The import card's line while adding, then once its summary; null when there is no card. */
    val importLine: String?
        get() = when {
            import.running -> GalleryWords.adding(minOf(import.processed + 1, import.total), import.total)
            import.finished && import.unseen -> com.cairnlabs.core.ui.importSummary(import)
            else -> null
        }

    /** The card's second line once the import ends: the originals are still in Photos. */
    val importNote: String?
        get() = if (import.finished && import.unseen && import.added > 0) GalleryWords.ORIGINALS_IN_PHOTOS else null

    /** 0 to 1 while adding. */
    val importProgress: Double
        get() = if (import.total > 0) import.processed.toDouble() / import.total else 0.0

    val importing: Boolean get() = import.running

    fun stopImport() = import.cancel()

    fun dismissImport() {
        import.dismiss()
        model.endAlbumFill()
    }

    // ---- Info -----------------------------------------------------------------------------

    /** The Info sheet's facts for item [key], as Android's details (name and note are the sheet's own fields). */
    fun facts(key: String): List<IosFact> {
        val item = item(key) ?: return emptyList()
        // The note and the name are the sheet's own fields, not facts.
        return com.cairnlabs.core.ui.detailFacts(item).filter { it.label != "Note" && it.label != "Name" }.map { IosFact(it.label, it.value) }
    }

    fun saveNote(key: String, text: String) {
        val id = item(key)?.id ?: return
        model.setNote(id, text) { ok -> if (!ok) problem = model.albumError }
    }

    fun saveName(key: String, text: String) {
        val id = item(key)?.id ?: return
        model.setName(id, text) { ok -> if (!ok) problem = model.albumError }
    }

    // ---- P33.10b: Share, Save to Device, Auto-delete, Edit --------------------------------

    /** The selection's keys, in the grid's order. */
    val selectedKeys: List<String>
        get() = if (listed.active) listed.chosenKeys else model.items.filter { it.id in model.selection }.map { it.id.toHex() }

    private fun itemsFor(keys: List<String>): List<ItemV2> = keys.mapNotNull { item(it) }

    /** "Share this photo?", "Share 3 items?" */
    fun shareTitle(keys: List<String>): String {
        val items = itemsFor(keys)
        return GalleryWords.shareTitle(items.size, items.size == 1 && items[0].mediaType == ItemV2.MEDIA_VIDEO)
    }

    /** Copies [keys] as stored into `share/` and opens Apple's share sheet. False if nothing started. */
    fun share(keys: List<String>): Boolean {
        if (closed || vault.isLocked) return false
        return share.start(itemsFor(keys))
    }

    /** Copies are being made (the progress sheet shows). */
    val sharing: Boolean get() = share.running

    val shareProgressTitle: String get() = GalleryWords.preparing(share.done, share.total)

    /** 0 to 1 over every copy. */
    val shareProgress: Double
        get() = if (share.total > 0) ((share.done + share.itemProgress) / share.total).toDouble().coerceIn(0.0, 1.0) else 0.0

    fun stopShare() = share.cancel()

    /** After a share that left something out, was stopped or found no app: the alert's title; null otherwise. */
    val shareSummaryTitle: String?
        get() {
            val summary = share.summary ?: return null
            val left = summary.notShared.size
            return when {
                summary.cancelled -> "Sharing stopped. Nothing was shared."
                summary.noApp -> "Nothing to share with"
                summary.shared == 0 -> if (left == 1) "It could not be shared" else "None could be shared"
                else -> "${summary.shared} shared, $left not shared"
            }
        }

    /** The alert's lines: why each item was not shared. */
    val shareSummaryText: String
        get() {
            val summary = share.summary ?: return ""
            val lines = ArrayList<String>()
            if (summary.noApp) lines += "No app on this phone takes these files. Nothing was shared."
            for (n in summary.notShared) {
                val kind = if (n.item.mediaType == ItemV2.MEDIA_VIDEO) "A video" else "A photo"
                lines += "$kind from ${com.cairnlabs.core.ui.formatDate(GalleryOrder.dateOf(n.item))}: ${n.reason}."
            }
            return lines.joinToString("\n")
        }

    fun dismissShareSummary() = share.dismissSummary()

    /** Save to Device's line once it ends (saved, or could not be), or null. */
    var exportNote by mutableStateOf<String?>(null)
        private set

    /** Save to Device: a copy as stored, through Apple's Files picker; the copy in the app goes after. */
    fun saveToDevice(key: String) {
        val item = item(key) ?: return
        if (closed || vault.isLocked) return
        host.exportFile(vault, item) { outcome ->
            exportNote = when (outcome) {
                com.cairnlabs.core.files.ExportOutcome.SAVED -> GalleryWords.SAVED_TO_DEVICE
                com.cairnlabs.core.files.ExportOutcome.FAILED -> GalleryWords.SAVE_FAILED
                else -> null
            }
        }
    }

    fun dismissExportNote() {
        exportNote = null
    }

    /** Auto-delete's choices: "1 day", "7 days", "30 days" (then Pick a Date). */
    val timerChoices: List<String> get() = com.cairnlabs.core.gallery.Timers.Preset.entries.map { it.label }

    /** "Deleted for good on 25 Nov 2026, 00:00." for item [key]'s timer, or null when it has none. */
    fun timerText(key: String): String? {
        timers.watched()
        val id = item(key)?.id ?: return null
        val at = timers.timerOf(id) ?: return null
        return GalleryWords.timerLine(com.cairnlabs.core.gallery.Timers.describe(at, host.zoneOffset(at)))
    }

    /** One of [keys] has a timer, so Remove Timer shows. */
    fun anyTimer(keys: List<String>): Boolean {
        timers.watched()
        return itemsFor(keys).any { timers.timerOf(it.id) != null }
    }

    /** Android's line when some of [keys] are attached to a note, or null. */
    fun timerWarning(keys: List<String>): String? =
        com.cairnlabs.core.gallery.Timers.linkWarning(timers.attachedCount(itemsFor(keys)))

    /** Sets [keys] to go for good after choice [index] of [timerChoices]. */
    fun setTimer(keys: List<String>, index: Int) {
        val preset = com.cairnlabs.core.gallery.Timers.Preset.entries.getOrNull(index) ?: return
        timers.set(itemsFor(keys), preset)
    }

    /** Sets [keys] to go for good as the day of [millis] begins; false if that day is not after today. */
    fun setTimerDate(keys: List<String>, millis: Long): Boolean = timers.setDay(itemsFor(keys), host.dayOf(millis))

    fun removeTimer(keys: List<String>) = timers.keep(itemsFor(keys))

    val timerProblem: String? get() = timers.problem

    fun dismissTimerProblem() = timers.dismissProblem()

    /**
     * Where "See Photos" of a person goes: their album, here in Photos. From inside an album that goes back somewhere
     * (Search, a Smart page), theirs goes back there too. Search has its own way there, which comes back to it.
     */
    internal var seeAlbum: (OpenAlbum.Smart) -> Unit = { host.openSmartAlbum(it, albumBack.takeIf { model.openSmart != null }) }

    /** "Who is this?" and Info's people and "Kept", for the viewer. */
    fun openWho(): IosWho? = openCorrections()?.let {
        newSwiftWho(host, vault, model, itemFor = ::item, see = { of -> seeAlbum(of) }, shared = it.all, uploads = host.pendingUploads(vault))
    }

    /** The viewer's Info is up on photo [key]: its note and name are saved as it closes, or first of all at a lock. Null: it is gone. */
    fun openDetails(key: String): TypedDetails? = item(key)?.let { photo ->
        host.openDetails.open(vault, photo.id, named = true, changed = { if (!closed) model.refresh() }) { note, name, ended ->
            // By its id: it may have left the list on screen (taken out of the album) and is still in the vault.
            saveInfoFromViewer(host, vault, model, photo.id, note, name, { problem = model.albumError }, ended)
        }
    }

    /** The "Text" button shows: words were read in photo [key]. */
    fun hasPhotoText(key: String): Boolean = !closed && item(key)?.let { showsPhotoText(vault, it) } == true

    fun openPhotoText(key: String): IosPhotoText? =
        item(key)?.takeIf { !closed && showsPhotoText(vault, it) }?.let { newSwiftPhotoText(host, vault, it) }

    /**
     * The crop and turn screen for photo [key], whose decoded picture is [width] × [height] (upright). Null for a
     * video or a photo that is gone. Swift closes it.
     */
    fun openEditor(key: String, width: Double, height: Double): IosEditor? {
        val item = item(key) ?: return null
        if (item.mediaType != ItemV2.MEDIA_PHOTO || closed || vault.isLocked || width <= 0 || height <= 0) return null
        val editor = IosEditor()
        editor.model = host.newPhotoEdit(vault, item, width.toFloat(), height.toFloat()) { saved ->
            listed.edited(key, saved.id.toHex())
            model.refresh()
            editor.saved(saved.id.toHex())
        }
        return editor
    }

    // ---- Pages over the tab ---------------------------------------------------------------

    /**
     * The viewer, from tile [key] at [index] of the grid's list (which may hold a photo twice); elsewhere if the list
     * has changed. Null if it is no longer in the grid. Swift closes it.
     */
    fun openViewer(key: String, index: Int): IosViewer? {
        val here = model.items.getOrNull(index)?.id?.toHex() == key
        val start = if (here) index else model.items.indexOfFirst { it.id.toHex() == key }
        if (start < 0 || closed || vault.isLocked) return null
        return viewers.give(IosViewer({ model.items }, model, host.newSwiftViewer(vault, { model.items }, start), ::watched, letGo = host.holdTimers(vault)) { host.newSwiftVideo(vault, it) })
    }

    /** Recently Deleted; null if the vault is locked. Swift closes it, then calls [refresh]. */
    fun openDeleted(): IosDeleted? {
        if (closed || vault.isLocked) return null
        return IosDeleted(host, vault, host.newSwiftDeleted(vault))
    }

    /** How many items wait in Recently Deleted. */
    val deletedCount: Int get() = model.deletedCount

    /** The tab is gone: the import stops and the thumbnails are let go. */
    fun close() {
        if (closed) return
        closed = true
        endLockWatch()
        forget()
        memories.close()
        smartSearch.stop()
        import.cancel()
        host.importsClosed(import)
        share.dispose()
        timers.close()
        guide.close()
        model.endAlbumFill()
        model.dispose()
        // What it alone held; nothing is read again for it once it is disposed.
        model.closeAlbum()
        model.clearSelection()
        model.clearUndo()
        model.clearMoveUndo()
    }
}

/** The card about backups above the grid ([IosPhotosTab.backupCard]). */
class IosBackupCard internal constructor(val title: String, val detail: String, val failing: Boolean)

/** Recently Deleted ([IosPhotosTab.openDeleted]). */
class IosDeleted internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    private val model: RecentlyDeletedModel<UIImage>,
) {
    private var closed = false

    /** A lock lets go of every name inside it; the page goes later. */
    private val unlisten: () -> Unit = host.addLockListener {
        close()
        model.locked()
    }

    init {
        model.start()
    }

    fun watched(): Any? {
        model.items
        model.selection
        model.busy
        model.failures
        return null
    }

    val tiles: List<IosTile>
        get() = if (closed || vault.isLocked) emptyList() else model.items.mapIndexed { i, item ->
            val video = item.mediaType == ItemV2.MEDIA_VIDEO
            IosTile(
                key = item.id.toHex(),
                index = i,
                isVideo = video,
                favourite = false,
                durationText = GalleryWords.daysLeft(RecentlyDeleted.daysLeft(item.deletedAt, model.now())),
                label = deletedKindWord(item) + ", " + GalleryWords.daysLeft(RecentlyDeleted.daysLeft(item.deletedAt, model.now())),
                dateMillis = item.deletedAt,
                item = item,
            )
        }

    private fun id(key: String): ObjectId? = model.items.firstOrNull { it.id.toHex() == key }?.id

    /**
     * Build 15 (Owner: deleted notes were not in Recently Deleted): every kind is listed, but only photos and videos
     * have a picture. The rest show a symbol and their name: 0 photo, 1 video, 2 recording, 3 file, 4 note.
     */
    fun kind(key: String): Int = when (model.items.firstOrNull { it.id.toHex() == key }?.mediaType) {
        ItemV2.MEDIA_VIDEO -> 1
        ItemV2.MEDIA_AUDIO -> 2
        ItemV2.MEDIA_FILE -> 3
        ItemV2.MEDIA_NOTE -> 4
        else -> 0
    }

    /** The name a recording, file or note goes by (its title, else its original name, else its kind). */
    fun name(key: String): String {
        val item = model.items.firstOrNull { it.id.toHex() == key } ?: return ""
        return item.title.ifBlank { item.originalName }.ifBlank { deletedKindWord(item) }
    }

    fun thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(model, id(key), onReady)

    val selectedCount: Int get() = model.selection.size

    fun isSelected(key: String): Boolean = id(key)?.let { it in model.selection } ?: false

    fun toggle(key: String) {
        id(key)?.let(model::toggle)
    }

    fun clearSelection() = model.clearSelection()

    val busy: Boolean get() = model.busy

    fun restoreSelected() = model.restoreSelected()

    fun deleteNowSelected() = model.deleteNowSelected()

    /** For good: only what the owner was [asked] about, the keys as the question was shown; what came in since stays. */
    fun empty(asked: List<String>) = model.empty(asked.mapNotNullTo(HashSet(), ::id))

    /** Brings back item [key] (from its viewer). */
    fun restore(key: String) {
        id(key)?.let { model.restore(listOf(it)) }
    }

    /** Deletes item [key] for good (from its viewer; the screen asks first). */
    fun deleteNow(key: String) {
        id(key)?.let { model.deleteNow(listOf(it)) }
    }

    /** The viewer over Recently Deleted's photos and videos, from tile [key]; null if it is gone. Swift closes it. */
    fun openViewer(key: String): IosViewer? {
        val start = model.viewable.indexOfFirst { it.id.toHex() == key }
        if (start < 0 || closed || vault.isLocked) return null
        return IosViewer({ model.viewable }, model, host.newSwiftViewer(vault, { model.viewable }, start), ::watched) { host.newSwiftVideo(vault, it) }
    }

    /** "3 could not be deleted." after a delete that partly failed; null otherwise. */
    val failureText: String?
        get() = model.failures.takeIf { it > 0 }?.let { if (it == 1) "1 could not be deleted." else "$it could not be deleted." }

    fun dismissFailures() = model.dismissFailures()

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        model.dispose()
    }
}

/** Pictures lent to a page that may outlast the lock: once let go of, there are none, and the list behind them is not held. */
internal class LentPictures(private var source: ThumbnailRequests<UIImage>?) : ThumbnailRequests<UIImage> {
    override fun cachedThumbnail(id: ObjectId): ThumbnailLease<UIImage>? = source?.cachedThumbnail(id)

    override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<UIImage>?) -> Unit): () -> Unit =
        source?.requestThumbnail(id, onReady) ?: {}

    fun letGo() {
        source = null
    }
}

/**
 * Item [id]'s thumbnail from [source], to [onReady] on the main thread: at once if it is in memory, else after the
 * worker loads it. The lease is held until the returned [IosCancel] runs, then closed.
 */
internal fun lease(source: ThumbnailRequests<UIImage>, id: ObjectId?, onReady: (UIImage?) -> Unit): IosCancel {
    if (id == null) {
        onReady(null)
        return IosCancel {}
    }
    var held: ThumbnailLease<UIImage>? = source.cachedThumbnail(id)
    if (held != null) {
        onReady(held.value)
        return IosCancel { held?.close(); held = null }
    }
    var gone = false
    val cancelLoad = source.requestThumbnail(id) { lease ->
        if (gone) {
            lease?.close()
        } else {
            held = lease
            onReady(lease?.value)
        }
    }
    return IosCancel {
        gone = true
        cancelLoad()
        held?.close()
        held = null
    }
}

/** The kind of a deleted item, in a word, for its tile's name and VoiceOver. */
private fun deletedKindWord(item: ItemV2): String = when (item.mediaType) {
    ItemV2.MEDIA_VIDEO -> "Video"
    ItemV2.MEDIA_AUDIO -> "Recording"
    ItemV2.MEDIA_FILE -> "File"
    ItemV2.MEDIA_NOTE -> "Note"
    else -> "Photo"
}

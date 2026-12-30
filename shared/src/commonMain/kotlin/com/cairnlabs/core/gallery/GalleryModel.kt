package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.cloudItemsAway
import com.cairnlabs.core.engine.v2.isAway
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.memoriesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.showsSmart
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.memories.Memories
import com.cairnlabs.core.memories.Memory
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.guide.GuideDone
import com.cairnlabs.core.guide.GuideTask

/**
 * Where the grid gets thumbnails: the vault's own cache (on Android,
 * `BitmapThumbnails`, P4.6), never one of the grid's own. [I] is the platform
 * image. [lease] runs on the worker thread.
 */
interface ThumbnailSource<I> {
    /** Item [id]'s thumbnail pinned until the lease is closed, or null if it has none. */
    fun lease(id: ObjectId): ThumbnailLease<I>?

    /** As [lease], but only if it is already in memory: never loads, so the main thread may ask (P22 B2). */
    fun leaseIfCached(id: ObjectId): ThumbnailLease<I>? = null

    /** Drops everything not on screen; for memory pressure. */
    fun clear()

    /** Wipes everything; the vault stays open. */
    fun close()
}

/** What the last "Move to album" from the main grid put where, for the Undo bar (albums rework). */
data class MovedToAlbum(val albumId: ObjectId, val albumName: String, val ids: List<ObjectId>)

/** The grid's order (P6.1 decision 2): newest first by capture date, or by the date added when there is none. */
object GalleryOrder {
    fun dateOf(item: ItemV2): Long = if (item.createdAt > 0) item.createdAt else item.addedAt

    fun sort(items: List<ItemV2>): List<ItemV2> =
        items.sortedWith(
            compareByDescending<ItemV2> { dateOf(it) }
                .thenByDescending { it.addedAt }
                .thenBy { it.id.toHex() },
        )
}

/**
 * The gallery's state and work (P6.1), kept apart from the composables so
 * the JVM tests reach it. Public calls on the main thread; vault work through
 * [worker], results through [main].
 *
 * - **Tiles lease their thumbnails** from [thumbnails] while on screen
 *   ([requestThumbnail]); a lock wipes them at once (decision 1).
 * - **Missing thumbnails are made after the unlock** ([start], decision 4),
 *   one item at a time, each as its own worker task, and the grid refreshes
 *   as each lands. A lock stops it at the next item.
 * - **Selection and delete** (decision 3): long-press to select, then delete,
 *   which the engine does by destroying each item's key first (spec §9.1).
 */
class GalleryModel<I>(
    private val vault: UnlockedVaultV2,
    private val thumbnails: ThumbnailSource<I>,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Makes one item's missing thumbnail; true if it did. Worker thread. */
    private val makeThumbnail: (UnlockedVaultV2, ItemV2) -> Boolean,
    /**
     * Items whose thumbnail could not be made (P8.8): a file that will not
     * decode, or a photo too large to decrypt whole. The app keeps one set for
     * as long as the vault is open, so they are not decrypted again each time
     * the gallery comes back; it must be safe to use from both threads. They
     * are tried once more after the next unlock.
     */
    private val noThumbnail: MutableSet<ObjectId> = HashSet(),
    /** Milliseconds since the epoch: a new album's `created_at` (P16.1). */
    private val now: () -> Long,
    /**
     * The sort and filter (P16.4). The app keeps one per open vault, so they
     * survive a visit to Settings, and a lock forgets them.
     */
    private val view: GalleryView = GalleryView(),
    /** How far the phone's clock is ahead of UTC at a moment, in ms: for month headers (P16.4). */
    private val zoneOffsetMs: (Long) -> Int = { 0 },
    /** When the last automatic backup succeeded (0 if none or not this area's); main thread (P10.7d). */
    private val lastAutoBackupAt: () -> Long = { 0L },
    /** An automatic backup failing for 3 days, for the owner only (null otherwise); main thread (P10.9). */
    private val autoBackupTrouble: () -> com.cairnlabs.core.backup.auto.BackupTrouble? = { null },
    /** Automatic backup is on for this area, for Get started on iPhone (P33.22); on Android the screen adds it. Main thread. */
    private val autoBackupOn: () -> Boolean = { false },
) : ThumbnailRequests<I> {
    /**
     * The album open in the grid (P16.1): one of the owner's, a category or a person; null for the whole vault. The
     * grid, its selection and the viewer then work on that album's items only.
     */
    var open by mutableStateOf<OpenAlbum?>(null)
        private set

    /** The open album when it is the owner's own: what is added goes into it, and items can be taken out of it. */
    val openAlbumId: ObjectId? get() = (open as? OpenAlbum.Own)?.id

    /** The open category or person; null for an own album and for the whole vault. */
    val openSmart: OpenAlbum.Smart? get() = open as? OpenAlbum.Smart

    /** The grid's order (P16.4). */
    val sort: GallerySort get() = view.sort

    /** The grid's filter (P16.4). */
    val filter: GalleryFilter get() = view.filter

    /** The search text and its open/closed state, shared by the four tabs (P16.3). */
    val search: com.cairnlabs.core.find.VaultSearch get() = view.search

    /**
     * The words searched for (P16.3); empty when there is no search. Not part of [filter], so Clear leaves it. A category
     * or a person has no search: one left open waits under it.
     */
    val searchTerms: List<String> get() = if (openSmart != null) emptyList() else view.searchTerms

    /**
     * The grid's items and their months, **one value, replaced as a whole**.
     * The grid slices [Arranged.items] by [Arranged.sections]; read as two
     * states, the lazy grid could see the new months (an item just added)
     * with the old items and slice past the end (the crash on the S25,
     * 2026-11-16).
     */
    class Arranged(
        val items: List<ItemV2>,
        val sections: List<SectionGroup>,
        /** Less likely results waiting behind the button. */
        val lessHidden: Int = 0,
        /** The search by what is in photos has not answered for these words yet. */
        val meaningPending: Boolean = false,
        /** False: the order says nothing that a heading could ([CloudSort.LARGEST]). [sections] is then one run of all, and its month means nothing. */
        val headed: Boolean = true,
        /** What a search found, in all its groups, also while [items] is one of them. */
        val runs: List<com.cairnlabs.core.find.ResultRun> = emptyList(),
    )

    var arranged by mutableStateOf(arrange(vault.items))
        private set

    val items: List<ItemV2> get() = arranged.items

    /** [items] cut into months (or sizes), for the grid's headers and the fast-scroll label (P16.4). */
    val sections: List<SectionGroup> get() = arranged.sections

    private fun arrange(all: List<ItemV2>): Arranged {
        val terms = searchTerms
        val inCloud = cloud.showing == Shelf.CLOUD
        val pool = visible(cloud.shown(all)).let { if (inCloud) cloud.ordered(it) else it }
        if (terms.isEmpty()) {
            val sections = GalleryArrange.sections(pool, shownSort, zoneOffsetMs)
            if (!inCloud || cloud.sort == CloudSort.NEWEST || sections.isEmpty()) return Arranged(pool, sections)
            return Arranged(pool, listOf(SectionGroup(sections.first().section, 0, pool.size)), headed = false)
        }
        val found = results(pool)
        val shown = found.runs.flatMap { it.items }
        var start = 0
        val groups = found.runs.map { run -> SectionGroup(ResultSection(run.key, run.title), start, run.items.size).also { start += run.items.size } }
        val answered = view.meaningAnswered == terms || ItemSearch.meaning?.terms == terms
        return Arranged(shown, groups, found.lessHidden, !answered, runs = found.all)
    }

    /**
     * The new look: results stand in groups ([com.cairnlabs.core.find.PhotoSearchResults.grouped]), whatever the grid's filter. Set once, as
     * the model is made. A search can be open already then, with its words and "See all": they outlive the model.
     */
    var grouped = false
        set(value) {
            if (field == value) return
            field = value
            shownGroup = search.all
            search.onOpen = ::setAside
            search.onClosed = ::takeBack
            if (view.searchTerms.isNotEmpty()) refresh()
        }

    /** The new look's search looks through the whole vault, so the own album it was opened over waits, and is back once it closed. */
    var aside by mutableStateOf<ObjectId?>(null)
        private set

    private fun setAside() {
        val album = openAlbumId ?: return
        closeAlbum()
        aside = album
    }

    private fun takeBack() {
        val album = aside ?: return
        aside = null
        if (open == null) openAlbum(album)
    }

    private fun results(pool: List<ItemV2>): com.cairnlabs.core.find.PhotoResults {
        val terms = searchTerms
        val typed = search.query.trim().split(Regex("\\s+")).joinToString(" ")
        val words = typed.takeIf { ItemSearch.terms(it) == terms } ?: terms.joinToString(" ")
        if (grouped) {
            val people = fitting(terms).filterIsInstance<OpenAlbum.Person>()
            return com.cairnlabs.core.find.PhotoSearchResults.grouped(pool, terms, words, people, search.all, view.lessShown)
        }
        return com.cairnlabs.core.find.PhotoSearchResults.of(pool, terms, words, view.searchKind, view.lessShown)
    }

    /** The chip chosen for the search. */
    val searchKind: com.cairnlabs.core.find.SearchKind get() = view.searchKind

    fun setSearchKind(kind: com.cairnlabs.core.find.SearchKind) {
        if (view.searchKind == kind) return
        view.searchKind = kind
        refresh()
    }

    fun showLessLikely(on: Boolean = true) {
        view.lessShown = on
        refresh()
    }

    private var shownGroup: String? = null

    /** "See all" of the group with [key], with the less likely ones or not; null: every group again. */
    fun showGroup(key: String?, less: Boolean = false) {
        search.all = key
        if (view.lessShown == less && shownGroup == key) return
        shownGroup = key
        view.lessShown = less
        refresh()
    }

    /** The named people and the categories that [terms] are the name of, or the start of it, each with a photo here. */
    fun fitting(terms: List<String>): List<OpenAlbum.Smart> = view.smart.fitting(smartInRow(), terms)

    /**
     * The people with a name and the categories with photos, for the rows before anything is typed, without what the owner hid
     * there ([SmartPlace]; [fitting] finds both all the same). They follow [arranged].
     */
    fun toTap(): List<OpenAlbum.Smart> {
        if (disposed || vault.isLocked) return emptyList()
        val here = GalleryArrange.scope(vault.items, null).mapTo(HashSet()) { it.id }
        return smartInRow().filter { of ->
            vault.showsSmart(if (of is OpenAlbum.Person) SmartPlace.PEOPLE_IN_SEARCH else SmartPlace.CATEGORIES_IN_SEARCH) && of.photos.any { it in here }
        }
    }

    /** The categories that [photo] is in now, in the owner's order. Empty while photo search is off. */
    fun categoriesOf(photo: ObjectId): List<String> =
        if (disposed || vault.isLocked || !vault.photoSearchOn) emptyList() else view.smart.categoriesOf(photo, vault.smartCategories)

    /** Changes when an open search has to look in photos again. */
    val smartChanges: Int get() = view.smartChanges

    /** The search by what is in photos is done with [terms], whether it found anything or could not run. */
    fun meaningAnswered(terms: List<String>) {
        view.meaningAnswered = terms
        refresh()
    }

    /** On this phone, Cloud or All (docs/PLAN_CLOUD_3.md), the same for Photos, Files and Audio. */
    val cloud: CloudView get() = view.cloud

    /** The order of what shows. Cloud has its own, newest first by the date that the grid goes by, so that a range of months means the same there. */
    private val shownSort: GallerySort get() = shownSort(view.sort)

    private fun shownSort(sort: GallerySort): GallerySort =
        if (cloud.showing != Shelf.CLOUD) sort else if (sort.byAdded) GallerySort.ADDED_NEWEST else GallerySort.TAKEN_NEWEST

    /**
     * The main grid shows only items in no album: no album is open, and nothing that looks everywhere is on (a
     * search, Favourites, With a note, On a timer, or the largest-first order: a big video in an album counts too).
     * Cloud looks everywhere too: a photo in an album would not be found there at all.
     */
    val looseOnly: Boolean get() = looseOnly(view.filter, view.sort)

    private fun looseOnly(filter: GalleryFilter, sort: GallerySort): Boolean =
        open == null && view.searchTerms.isEmpty() && !filter.looksEverywhere && sort != GallerySort.LARGEST && cloud.showing != Shelf.CLOUD

    /** What is open holds, before any filter. */
    private fun scope(all: List<ItemV2>, loose: Boolean = looseOnly): List<ItemV2> = GalleryArrange.scope(all, openAlbumId, loose, openSmart?.photos)

    /** How many items the album (or the vault) holds before the filter: tells "empty" from "nothing matches". Loose items only when [looseOnly]. */
    var inScope by mutableStateOf(scope(cloud.shown(vault.items)).size)
        private set

    /** Photos and videos in at least one album, for the subtitle ("12 items · 40 in albums"). */
    var inAlbumsCount by mutableStateOf(countInAlbums(vault.items))
        private set

    /** Whether With a note and On a timer would find anything here (in the open album, or everywhere): the Show menu offers them only then. */
    var anyWithNote by mutableStateOf(false)
        private set
    var anyOnTimer by mutableStateOf(false)
        private set

    init {
        findShows(vault.items)
    }

    private fun findShows(all: List<ItemV2>) {
        val here = scope(cloud.shown(all), loose = false)
        anyWithNote = here.any { it.caption.isNotBlank() }
        anyOnTimer = here.any { it.hasTimer }
    }

    /** Browsing loose items, none are left, and albums hold some: the grid says "Everything is in albums". */
    var everythingInAlbums by mutableStateOf(allInAlbums(vault.items))
        private set

    /** Wherever the photos are: one that is only in the cloud and in no album is in no album all the same. */
    private fun allInAlbums(all: List<ItemV2>): Boolean = looseOnly && inScope == 0 && inAlbumsCount > 0 && GalleryArrange.scope(all, null, looseOnly = true).isEmpty()

    /** What there is to say about On this phone, Cloud and All with the album, the filter and the search of now. */
    var shelfPage by mutableStateOf(pageOf(vault.items))
        private set

    private fun pageOf(all: List<ItemV2>): ShelfPage {
        val away = cloud.inCloud(all)
        // As Cloud shows them: in every album, unless one is open, and what a search finds in photos too.
        val there = if (cloud.showing == Shelf.CLOUD) items else visible(away, loose = false).let { if (searchTerms.isEmpty()) it else results(it).runs.flatMap { run -> run.items } }
        return cloud.page(items.size, inScope, scope(all).size, scope(away, loose = false).size, there)
    }

    private fun countInAlbums(all: List<ItemV2>): Int = GalleryArrange.scope(all, null).count { it.albumIds.isNotEmpty() }

    /** Everything the open area holds (photos, videos, files, audio, notes); observable, for the one-time value card (P26.10, B3). */
    var totalItems by mutableStateOf(vault.items.size)
        private set

    /** The memories at the top of Photos, from everything on this phone in the open area, albums too; empty while they are off here (§27.3). */
    var memories by mutableStateOf(computeMemories(vault.items))
        private set

    /** The memory in the player, with its highlights as they are now. One that is deleted leaves it; the last one closes it. */
    var openMemory by mutableStateOf<Memory?>(null)
        private set

    private fun computeMemories(all: List<ItemV2>): List<Memory> = if (vault.memoriesOn) Memories.of(all.filter { !cloud.isInCloud(it.id) }, now(), zoneOffsetMs) else emptyList()

    fun openMemory(memory: Memory) {
        if (!disposed && !vault.isLocked) openMemory = memory
    }

    fun closeMemory() {
        openMemory = null
    }

    /** How many items are in Recently deleted, for the ⋮ menu's entry (P16.2). */
    var deletedCount by mutableStateOf(vault.recentlyDeleted.size)
        private set

    // ---- Get started (P23.6) ----------------------------------------------------------

    /** What this area already holds of Get started's tasks; the shortcuts and the backup are the screen's to add. */
    var guideHolds by mutableStateOf(computeGuideHolds())
        private set

    private fun computeGuideHolds(): GuideDone {
        if (vault.isLocked) return GuideDone()
        val all = vault.items
        return GuideDone(
            wordsSaved = vault.wordsSaved,
            // P36.11: a photo from the phone's own camera app (the first one in setup may be) is a private photo taken too.
            cameraPhoto = all.any { (it.source == ItemV2.SOURCE_VAULT_CAMERA || it.source == ItemV2.SOURCE_PHONE_CAMERA) && it.mediaType == ItemV2.MEDIA_PHOTO },
            scan = all.any { it.source == ItemV2.SOURCE_SCANNER },
            backupOn = autoBackupOn(),
        )
    }

    var guideOpen: Boolean
        get() = view.guideOpen
        set(value) {
            view.guideOpen = value
            if (!value) view.guideAbout = null
        }

    /** P36.11: Get started opens by itself; [endGuidePeek] folds it again, unless it was touched meanwhile. */
    fun startGuidePeek() {
        view.guideTouched = false
        guideOpen = true
    }

    fun endGuidePeek() {
        if (!view.guideTouched) guideOpen = false
    }

    fun touchGuide() {
        view.guideTouched = true
    }

    var guideAllSet: Boolean
        get() = view.guideAllSet
        set(value) {
            view.guideAllSet = value
        }

    /** P36.16: the cat is seen: the list is closed and finished with. */
    fun guideAllSetShown() {
        guideAllSet = true
        guideOpen = false
    }

    var guideAbout: GuideTask?
        get() = view.guideAbout
        set(value) {
            view.guideAbout = value
        }

    // ---- Into the open album (P23.6) ---------------------------------------------------

    /** The album that Camera or Import was tapped in, and the pictures there were then; null when neither is out. */
    private class AlbumFill(val albumId: ObjectId, val known: MutableSet<ObjectId>)

    private var albumFill: AlbumFill? = null

    private fun pictureIds(): Set<ObjectId> = vault.items
        .filter { it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO }
        .mapTo(HashSet()) { it.id }

    /** Camera or Import was tapped inside [albumId]: what they add goes into it, until [endAlbumFill]. */
    fun startAlbumFill(albumId: ObjectId) {
        if (disposed || vault.isLocked) return
        albumFill = AlbumFill(albumId, HashSet(pictureIds()))
    }

    /** Something was saved by the camera or the picker: re-read, and file it if it was meant for an album. */
    fun added() {
        refresh()
        albumFill?.let(::file)
    }

    /** The camera or the import is done: what is left is filed, and nothing later is. */
    fun endAlbumFill() {
        val fill = albumFill ?: return
        albumFill = null
        file(fill)
    }

    /** Filed as each one lands, so a lock part way leaves what was already saved in the album. */
    private fun file(fill: AlbumFill) {
        worker {
            if (vault.isLocked) return@worker
            val fresh = pictureIds() - fill.known
            if (fresh.isEmpty()) return@worker
            // A failure (the album was deleted meanwhile) leaves them on the main grid.
            runCatching { vault.addToAlbum(fill.albumId, fresh) }
            fill.known.addAll(fresh)
            main { refresh() }
        }
    }

    // ---- The backup reminder (P10.4) ---------------------------------------------------

    /**
     * The trouble card (P10.9 decision 8): an automatic backup has been failing
     * for 3 days, and the card was not closed in this unlock. It shows instead
     * of the reminder card.
     */
    var trouble by mutableStateOf(computeTrouble())
        private set

    /**
     * The reminder card shows: the rules say a backup is due, it was not closed
     * in this unlock, and the trouble card is not showing in its place.
     */
    var backupDue by mutableStateOf(computeBackupDue())
        private set

    /** For the card: "Last backup 12 days ago" and the like. */
    var lastBackupText by mutableStateOf(BackupReminder.lastBackupText(lastBackup(), now()))
        private set

    /** The vault has never been backed up (`last_backup_at` is 0). */
    var neverBackedUp by mutableStateOf(lastBackup() == 0L)
        private set

    /** The later of the sealed last backup and the last automatic one (P10.7d); the sealed date is not rewritten. */
    private fun lastBackup(): Long = maxOf(vault.manifest.lastBackupAt, lastAutoBackupAt())

    private fun computeTrouble(): com.cairnlabs.core.backup.auto.BackupTrouble? =
        if (view.backupTroubleClosed) null else autoBackupTrouble()

    private fun computeBackupDue(): Boolean = trouble == null && !view.backupReminderClosed && BackupReminder.due(
        lastBackup(), vault.manifest.areaSettings?.backupReminderDays ?: 0L, vault.items, now(),
    )

    /** The card that the backup is paused was closed: hidden until the next unlock, and no other card about the backup takes its place. */
    val pausedBackupClosed: Boolean get() = view.backupPausedClosed

    fun closePausedBackup() {
        view.backupPausedClosed = true
    }

    /** Close on the card: hidden until the next unlock. */
    fun closeBackupReminder() {
        view.backupReminderClosed = true
        backupDue = false
    }

    /**
     * Close on the trouble card: hidden until the next unlock. The reminder
     * card does not take its place in this unlock either; the owner has just
     * dismissed a card about the backup.
     */
    fun closeTrouble() {
        view.backupTroubleClosed = true
        view.backupReminderClosed = true
        trouble = null
        backupDue = false
    }

    /** Every month with an item in scope (kind applied, range not), oldest first, for the date range dialog. */
    var monthsAvailable by mutableStateOf(months(vault.items))
        private set

    private fun months(all: List<ItemV2>): List<MonthKey> {
        val scope = scope(cloud.shown(all)).filter { view.filter.kind.admits(it) }
        val shown = if (searchTerms.isEmpty()) scope else results(scope).runs.flatMap { it.items }
        return GalleryArrange.monthsPresent(shown, view.sort, zoneOffsetMs)
    }

    /** Every album the owner made, newest first: what a photo can be put into. Never a category or a person. */
    var albums by mutableStateOf(AlbumCovers.tiles(vault.manifest.albums.filter { !it.forFiles }, vault.items))
        private set

    /** The cards of the Albums row: the owner's own, then the people named, then the categories with photos. */
    var row by mutableStateOf(computeRow(vault.items))
        private set

    /** The new look's folders in that row, in place of its people and categories. One the owner hid in Photos is empty ([SmartPlace]). */
    var folders by mutableStateOf(computeFolders(vault.items))
        private set

    private fun computeFolders(live: List<ItemV2>): RowFolders =
        view.smart.folders(
            vault.smartPeople.takeIf { vault.facesOn && vault.showsSmart(SmartPlace.PEOPLE_IN_PHOTOS) },
            vault.smartCategories.takeIf { vault.photoSearchOn && vault.showsSmart(SmartPlace.CATEGORIES_IN_PHOTOS) },
            GalleryArrange.scope(live, null).associateBy { it.id },
        )

    /** The picture of each category that has photos, by its name in small letters. */
    val categoryCovers: Map<String, ItemV2> get() = row.filter { it.smart }.mapNotNull { r -> r.cover?.let { r.name.trim().lowercase() to it } }.toMap()

    /**
     * The photo or video the owner chose to show for the open person or category, whether it can be shown now or not: "Use the
     * automatic one" is offered. Null: none, or no such page is open.
     */
    val chosenThumb: ObjectId?
        get() = if (disposed || vault.isLocked) null else when (val of = openSmart) {
            is OpenAlbum.Person -> com.cairnlabs.core.smart.face.PeopleCorrections.find(vault.smartPeople, of.shown.person)?.thumb
            is OpenAlbum.Category -> vault.smartCategories.firstOrNull { it.name.trim().equals(of.name.trim(), ignoreCase = true) }?.thumb
            null -> null
        }

    /** What the open person's or category's "Choose thumbnail" offers: all of theirs, whatever the grid's filter or shelf (every item has its preview here). */
    val thumbChoices: List<ItemV2>
        get() {
            val only = openSmart?.photos
            if (only == null || disposed || vault.isLocked) return emptyList()
            return GalleryArrange.arrange(vault.items, null, shownSort, GalleryFilter(), emptyList(), false, only, zoneOffsetMs)
        }

    /** The people and categories to show now; none while their feature is off here. */
    private fun smartInRow(): List<OpenAlbum.Smart> =
        view.smart.inRow(vault.smartPeople.takeIf { vault.facesOn }, vault.smartCategories.takeIf { vault.photoSearchOn })

    private fun computeRow(live: List<ItemV2>): List<RowAlbum> {
        val own = albums.map { RowAlbum(it.album.id.toHex(), it.album.name, it.count, it.cover) }
        val smart = smartInRow()
        if (smart.isEmpty()) return own
        val pictures = GalleryArrange.scope(live, null).associateBy { it.id }
        return own + smart.mapNotNull { rowAlbum(it, pictures) }
    }

    /** The open album, as it is now; null when none is open (or it was deleted). */
    val openAlbum: com.cairnlabs.core.format.Album?
        get() = openAlbumId?.let { id -> albums.firstOrNull { it.album.id == id }?.album }

    /** An album change is running; the screen disables album actions meanwhile. */
    var albumBusy by mutableStateOf(false)
        private set

    /** What went wrong with the last album change, for one line on screen; null if it worked. */
    var albumError by mutableStateOf<String?>(null)
        private set

    /** In scope, filtered and in order; the search's words are applied by [results]. */
    private fun visible(all: List<ItemV2>, loose: Boolean = looseOnly): List<ItemV2> =
        GalleryArrange.arrange(all, openAlbumId, shownSort, if (grouped && searchTerms.isNotEmpty()) GalleryFilter() else view.filter, emptyList(), loose, openSmart?.photos, zoneOffsetMs)

    var selection by mutableStateOf<Set<ObjectId>>(emptySet())
        private set

    val selecting: Boolean get() = selection.isNotEmpty()

    /** P36.6: "Select" in the Photos menu, before anything is chosen. The first choice ends it; [selecting] then rules. */
    var picking by mutableStateOf(false)
        private set

    /** Whether the grid is choosing: something is chosen, or "Select" was tapped. */
    val choosing: Boolean get() = picking || selecting

    fun startChoosing() {
        picking = true
    }

    var deleting by mutableStateOf(false)
        private set

    /** How many deletes failed in the last delete, for one line on screen. */
    var deleteFailures by mutableStateOf(0)
        private set

    @kotlin.concurrent.Volatile
    private var disposed = false

    /**
     * After the unlock: make missing thumbnails in the background.
     *
     * **One item per worker task** (P8.8): the vault has a single worker, so
     * one long task for every item kept the grid's own thumbnails, imports,
     * deletes and camera saves waiting until the last one was made (minutes,
     * after a repair that took hundreds of items back in). Each item now
     * queues the next behind whatever else is waiting. A lock, or this
     * gallery going away, stops it at the next item. Items in [noThumbnail]
     * are not tried again.
     */
    fun start() {
        // Only pictures and videos: a recording's thumbnail is made when it is saved, and a note has none (P18.3).
        makeNext(
            vault.items.filter {
                it.id !in noThumbnail && (it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO)
            }.iterator(),
        )
    }

    /**
     * P16.2: what has been in Recently deleted for 30 days goes for good, on
     * the worker, once the gallery is drawn (not inside the unlock). Never
     * while a duress erase is due.
     */
    fun purgeExpired() = RecentlyDeleted.purgeInBackground(vault, worker, main, now) { refresh() }

    /** [away]: the items that are only in a backup, asked for once, when the first item without a preview comes up (null until then). */
    private fun makeNext(rest: Iterator<ItemV2>, away: Set<ObjectId>? = null) {
        if (!rest.hasNext()) return
        val item = rest.next()
        worker {
            if (disposed || vault.isLocked) return@worker
            // v2 (P14.7): every item has a thumbnail container; only a placeholder (empty) needs one made.
            // §8.4: an item only in a backup is not tried, nor remembered as one that would not decode.
            if (runCatching { vault.hasThumbnailPicture(item.id) }.getOrDefault(true)) return@worker makeNext(rest, away)
            val gone = away ?: runCatching { vault.cloudItemsAway().keys }.getOrDefault(emptySet())
            if (item.id in gone) return@worker makeNext(rest, gone)
            val made = runCatching { makeThumbnail(vault, item) }.getOrDefault(false)
            if (made) {
                main { refresh() }
            } else if (!vault.isLocked && !runCatching { vault.isAway(item.id) }.getOrDefault(false)) {
                // Not one whose file left the phone since [gone] was asked for.
                noThumbnail += item.id
            }
            makeNext(rest, gone)
        }
    }

    /** Re-reads the vault's index. */
    fun refresh() {
        if (disposed || vault.isLocked) return
        val live = vault.items
        val manifest = vault.manifest
        // Text search: words read from an item that has left (deleted, timer, replaced) are zero-filled now, not at the lock.
        ItemSearch.pictureWords?.retain(live.mapTo(HashSet()) { it.id })
        deletedCount = vault.recentlyDeleted.size
        totalItems = live.size
        memories = computeMemories(live)
        openMemory?.let { open ->
            val ids = open.highlights.mapTo(HashSet()) { it.id }
            val now = live.filter { it.id in ids }.associateBy { it.id }
            openMemory = open.copy(highlights = open.highlights.mapNotNull { now[it.id] }).takeIf { it.highlights.isNotEmpty() && vault.memoriesOn }
        }
        trouble = computeTrouble()
        guideHolds = computeGuideHolds()
        backupDue = computeBackupDue()
        lastBackupText = BackupReminder.lastBackupText(lastBackup(), now())
        neverBackedUp = lastBackup() == 0L
        // P20.4: a folder of the Files tab is not an album.
        albums = AlbumCovers.tiles(manifest.albums.filter { !it.forFiles }, live)
        row = computeRow(live)
        folders = computeFolders(live)
        // An album deleted meanwhile closes, back to the whole vault; so does a category or person whose feature is off.
        if (open?.let(::isHere) == false) close()
        arranged = arrange(live)
        inScope = scope(cloud.shown(live)).size
        inAlbumsCount = countInAlbums(live)
        findShows(live)
        everythingInAlbums = allInAlbums(live)
        shelfPage = pageOf(live)
        monthsAvailable = months(live)
        val shown = items.mapTo(HashSet()) { it.id }
        selection = selection.filterTo(mutableSetOf()) { it in shown }
    }

    // ---- On this phone, Cloud, All (docs/PLAN_CLOUD_3.md) ---------------------------

    fun setShelf(shelf: Shelf) = cloud.choose(shelf)

    fun setCloudSort(sort: CloudSort) = cloud.choose(sort)

    /** Another tab, or where the items are, can change it too. What was chosen goes with the shelf. */
    private val endFollowing = cloud.follow { shelfChanged ->
        if (shelfChanged) clearSelection()
        refresh()
    }

    // ---- Find things (P16.4) ------------------------------------------------------

    fun setSort(sort: GallerySort) {
        if (view.sort == sort) return
        // The range is in months of the sort's date; it would mean something else under another date.
        val byAddedChanged = view.sort.byAdded != sort.byAdded
        view.sort = sort
        if (byAddedChanged && view.filter.hasRange) view.filter = view.filter.copy(from = null, to = null)
        refresh()
    }

    /** The filter sheet's button: exactly [filter] and [sort], in one refresh. The range is in months of that order's date. */
    fun setLook(filter: GalleryFilter, sort: GallerySort) {
        if (view.filter == filter && view.sort == sort) return
        view.filter = filter
        view.sort = sort
        refresh()
    }

    /** How many this page would show with [filter] and [sort], for the sheet's button before it is pressed. */
    fun countWith(filter: GalleryFilter, sort: GallerySort): Int {
        if (disposed || vault.isLocked) return 0
        val pool = GalleryArrange.arrange(
            cloud.shown(vault.items), openAlbumId, shownSort(sort), filter, emptyList(), looseOnly(filter, sort), openSmart?.photos, zoneOffsetMs,
        )
        return if (searchTerms.isEmpty()) pool.size else results(pool).runs.sumOf { it.items.size }
    }

    /** Every month with a photo or video here by [sort]'s date, whatever the filter, oldest first: how far back the sheet's dates go. */
    fun monthsWith(sort: GallerySort): List<MonthKey> =
        if (disposed || vault.isLocked) emptyList() else GalleryArrange.monthsPresent(scope(cloud.shown(vault.items), loose = false), sort, zoneOffsetMs)

    fun setKind(kind: GalleryKind) {
        if (view.filter.kind == kind) return
        view.filter = view.filter.copy(kind = kind)
        refresh()
    }

    /** Shows only [from] to [to], inclusive; either may be null for an open end. A reversed range is put the right way round. */
    fun setRange(from: MonthKey?, to: MonthKey?) {
        val (a, b) = if (from != null && to != null && from > to) to to from else from to to
        view.filter = view.filter.copy(from = a, to = b)
        refresh()
    }

    /** Shows only favourites, or everything again. Combines with the kind. */
    fun setFavouritesOnly(on: Boolean) {
        if (view.filter.favouritesOnly == on) return
        view.filter = view.filter.copy(favouritesOnly = on)
        refresh()
    }

    /** The find bar's Show menu (P32.6): what [show] picks, all at once in one refresh; the month range stays. */
    fun setShow(show: GalleryFilter) {
        val next = show.copy(from = view.filter.from, to = view.filter.to)
        if (next == view.filter) return
        view.filter = next
        refresh()
    }

    /** Storage's "Largest photos and videos": the whole vault, largest first, with nothing else narrowing it. */
    fun showLargest() {
        search.close()
        closeAlbum()
        closeMemory()
        picking = false
        selection = emptySet()
        view.searchTerms = emptyList()
        view.searchKind = com.cairnlabs.core.find.SearchKind.ALL
        view.lessShown = false
        view.filter = GalleryFilter()
        view.sort = GallerySort.LARGEST
        refresh()
    }

    /** Searches by [terms] (from [ItemSearch.terms]); empty ends the search. Kept apart from the filter. */
    fun setSearch(terms: List<String>) {
        if (view.searchTerms == terms) return
        // All at every new search; less likely is asked again for new words.
        if (view.searchTerms.isEmpty() || terms.isEmpty()) view.searchKind = com.cairnlabs.core.find.SearchKind.ALL
        view.lessShown = false
        view.meaningAnswered = null
        view.searchTerms = terms
        refresh()
    }

    /** Back to every item in scope; the sort and the search stay. */
    fun clearFilter() {
        if (!view.filter.active) return
        view.filter = GalleryFilter()
        refresh()
    }

    /** True if every selected item the grid shows is a favourite (the menu then offers to remove). False with nothing selected. */
    val selectionAllFavourite: Boolean
        get() = items.filter { it.id in selection }.let { s -> s.isNotEmpty() && s.all { it.favourite } }

    /** Stars or un-stars [ids] (the selection, or the photo in the viewer) in one commit (P16.3). */
    fun setFavourite(ids: Collection<ObjectId>, favourite: Boolean, onDone: (Boolean) -> Unit = {}) {
        val list = ids.toList()
        if (list.isEmpty()) return
        albumChange("Favourites could not be changed. Try again.", clearSelection = true, work = { vault.setFavourite(list, favourite) }) {
            onDone(it != null)
        }
    }

    /**
     * Sets item [id]'s note to [text], cleaned by [ItemNotes.clean]; blank removes it (P16.3). A note
     * that comes out as the item's current one commits nothing. [onDone] gets whether it worked.
     */
    fun setNote(id: ObjectId, text: String, onDone: (Boolean) -> Unit = {}) {
        val current = vault.manifest.items.firstOrNull { it.id == id }?.caption
        val clean = ItemNotes.clean(text, ItemNotes.limitFor(current.orEmpty()))
        if (current == clean) {
            onDone(true)
            return
        }
        albumChange("The note could not be saved. Try again.", work = { vault.setCaption(id, clean) }) { onDone(it != null) }
    }

    /**
     * Names photo or video [id] (P21.24): the index only, the picture is not rewritten. [name] is cleaned as every shown
     * name is ([displayName]); blank leaves it with no name. The item's current name commits nothing.
     */
    fun setName(id: ObjectId, name: String, onDone: (Boolean) -> Unit = {}) {
        val clean = name.takeIf { it.isNotBlank() }?.let(::displayName).orEmpty()
        val current = vault.manifest.items.firstOrNull { it.id == id }?.originalName
        if (current == clean) {
            onDone(true)
            return
        }
        albumChange("The name could not be saved. Try again.", work = { vault.renameItem(id, clean) }) { onDone(it != null) }
    }

    /** Selects every item the grid shows. */
    fun selectAll() {
        picking = false
        selection = items.mapTo(LinkedHashSet()) { it.id }
    }

    /** True if every item of [section] the grid shows is selected. */
    fun sectionSelected(section: GridSection): Boolean {
        val group = sections.firstOrNull { it.section == section } ?: return false
        return (group.start until group.start + group.count).all { items[it].id in selection }
    }

    /** Selects every item of [section], or, if all are selected already, takes them out. */
    fun toggleSection(section: GridSection) {
        val group = sections.firstOrNull { it.section == section } ?: return
        val ids = (group.start until group.start + group.count).map { items[it].id }
        picking = false
        selection = if (ids.all { it in selection }) selection - ids.toSet() else selection + ids
    }

    /** The header the item at [index] in [items] is under, for the fast-scroll label; null when out of range, or when there are no headers. */
    fun sectionAt(index: Int): GridSection? = sections.takeIf { arranged.headed }?.lastOrNull { it.start <= index }?.section

    // ---- Albums (P16.1) -----------------------------------------------------------

    /** Shows album [id] in the grid. The selection is cleared. */
    fun openAlbum(id: ObjectId) {
        if (albums.none { it.album.id == id }) return
        show(OpenAlbum.Own(id), null)
    }

    /** Shows the category or person [of] in the grid, as an album. [back]: where [leaveAlbum] goes, from a page of its own. */
    fun openAlbum(of: OpenAlbum.Smart, back: (() -> Unit)? = null) {
        if (disposed || vault.isLocked) return
        goneAtOpen = view.smart.goneCount(of.kind)
        show(view.smart.keyed(of), back)
    }

    /** A card of the row was tapped. What it opens is looked up now, never taken from the card. */
    fun openAlbum(card: RowAlbum) {
        if (card.smart) smartInRow().firstOrNull { it.key == card.key }?.let { openAlbum(it) }
        else albums.firstOrNull { it.album.id.toHex() == card.key }?.let { openAlbum(it.album.id) }
    }

    private var goneAtOpen = 0
    private var openedFrom: (() -> Unit)? = null

    private fun show(album: OpenAlbum, back: (() -> Unit)?) {
        open = album
        openedFrom = back
        left = false
        picking = false
        selection = emptySet()
        albumError = null
        refresh()
    }

    private fun close() {
        open = null
        openedFrom = null
    }

    private fun isHere(album: OpenAlbum): Boolean = when (album) {
        is OpenAlbum.Own -> albums.any { it.album.id == album.id }
        is OpenAlbum.Category -> vault.photoSearchOn && view.smart.goneCount(album.kind) == goneAtOpen &&
            vault.smartCategories.any { it.name.trim().equals(album.name.trim(), ignoreCase = true) }
        is OpenAlbum.Person -> vault.facesOn && view.smart.goneCount(album.kind) == goneAtOpen
    }

    /** People were worked out again: the row and an open person follow. The host calls it after [SmartAlbums.foundPeople]. */
    fun peopleFound() = follow { it is OpenAlbum.Person }

    /** As [peopleFound], for the categories. */
    fun categoriesFound() = follow { it is OpenAlbum.Category }

    private fun follow(of: (OpenAlbum.Smart) -> Boolean) {
        if (disposed || vault.isLocked) return
        openSmart?.takeIf(of)?.let { now -> view.smart.followed(now).let { if (it == null) close() else open = it } }
        refresh()
    }

    /** What a correction or its Undo makes of the open category or person, if it is still the one open. */
    fun showCorrected(next: OpenAlbum.Smart) {
        if (disposed || vault.isLocked || open?.key != next.key) return
        open = next
        refresh()
    }

    /** Whether [leaveAlbum] goes to another page, not to Photos. */
    val leavesToPage: Boolean get() = openedFrom != null

    private var left = false

    /**
     * Back, or the arrow: out of the album, to where it was opened. On the way to a page of its own it stays as it is, since
     * this screen goes with it and Photos would show for a moment; should that not happen, the next Back closes it.
     */
    fun leaveAlbum() {
        val back = openedFrom
        if (back == null || left) return closeAlbum()
        left = true
        back()
    }

    /** Back to the whole vault. */
    fun closeAlbum() {
        if (open == null) return
        close()
        picking = false
        selection = emptySet()
        albumError = null
        refresh()
    }

    fun dismissAlbumError() {
        albumError = null
    }

    /**
     * Creates an album named [name] (trimmed) and puts [add] in it (the
     * selection, when "New album" is chosen from "Add to album"). Returns why
     * the name cannot be used, without doing anything, or null once it has
     * started; [onDone] then gets the new album, or null if it failed.
     */
    fun createAlbum(name: String, add: Collection<ObjectId> = emptyList(), onDone: (com.cairnlabs.core.format.Album?) -> Unit = {}): AlbumNames.Problem? {
        AlbumNames.check(name, vault.manifest.albums.filter { !it.forFiles })?.let { return it }
        val trimmed = name.trim()
        val ids = add.toList()
        val loose = looseOnly
        albumChange(
            failure = if (ids.isEmpty()) "The album could not be made." else "The album could not be made, or not everything went into it.",
            clearSelection = ids.isNotEmpty(),
            work = {
                val album = vault.createAlbum(trimmed, now())
                if (ids.isNotEmpty()) vault.addToAlbum(album.id, ids)
                album
            },
            onDone = { album ->
                if (album != null && ids.isNotEmpty() && loose) offerMoveUndo(MovedToAlbum(album.id, album.name, ids))
                onDone(album)
            },
        )
        return null
    }

    /** As [createAlbum]: returns why the name cannot be used, or null once it has started. */
    fun renameAlbum(id: ObjectId, name: String, onDone: (Boolean) -> Unit = {}): AlbumNames.Problem? {
        AlbumNames.check(name, vault.manifest.albums.filter { !it.forFiles }, renaming = id)?.let { return it }
        val trimmed = name.trim()
        albumChange("The album could not be renamed.", work = { vault.renameAlbum(id, trimmed) }) { onDone(it != null) }
        return null
    }

    /** Deletes album [id]; its items stay in the vault. The screen asks first. */
    fun deleteAlbum(id: ObjectId, onDone: (Boolean) -> Unit = {}) {
        albumChange("The album could not be deleted.", work = { vault.deleteAlbum(id) }) { onDone(it != null) }
    }

    /**
     * Puts [ids] (the selection, or the item in the viewer) into album [albumId]. Called from the
     * main grid (or its viewer) the items leave the grid, so [lastMoved] offers an Undo; inside an
     * album, or in a search, they stay where they are and there is none.
     */
    fun addToAlbum(albumId: ObjectId, ids: Collection<ObjectId>, onDone: (Boolean) -> Unit = {}) {
        val list = ids.toList()
        if (list.isEmpty()) return
        val loose = looseOnly
        albumChange("Could not add to the album. Try again.", clearSelection = true, work = { vault.addToAlbum(albumId, list) }) {
            if (it != null && loose) {
                val name = vault.manifest.albums.firstOrNull { a -> a.id == albumId }?.name
                if (name != null) offerMoveUndo(MovedToAlbum(albumId, name, list))
            }
            onDone(it != null)
        }
    }

    /**
     * What the last move from the main grid did, for the Undo bar. Replaced by the next move, and
     * cleared by [clearMoveUndo], by a delete, when the camera opens and when the vault locks.
     */
    var lastMoved by mutableStateOf<MovedToAlbum?>(null)
        private set

    private fun offerMoveUndo(moved: MovedToAlbum) {
        if (vault.isLocked) return
        lastMoved = moved
        lastDeleted = emptyList() // the newer action wins: one Undo bar at a time
    }

    /** Takes the last move's items out of that album again (the Undo bar). The album itself stays, even a new one. */
    fun undoLastMove(onDone: (Boolean) -> Unit = {}) {
        val moved = lastMoved ?: return
        if (albumBusy) return
        lastMoved = null
        if (vault.isLocked) return
        albumChange("Could not undo the move. Try again.", work = { vault.removeFromAlbum(moved.albumId, moved.ids) }) {
            onDone(it != null)
        }
    }

    /** The move's Undo bar timed out or was dismissed. */
    fun clearMoveUndo() {
        lastMoved = null
    }

    /** Takes [ids] out of album [albumId]; they stay in the vault. */
    fun removeFromAlbum(albumId: ObjectId, ids: Collection<ObjectId>, onDone: (Boolean) -> Unit = {}) {
        val list = ids.toList()
        if (list.isEmpty()) return
        albumChange("Could not remove from the album. Try again.", clearSelection = true, work = { vault.removeFromAlbum(albumId, list) }) {
            onDone(it != null)
        }
    }

    /** Makes [itemId] album [albumId]'s cover. */
    fun setAlbumCover(albumId: ObjectId, itemId: ObjectId, onDone: (Boolean) -> Unit = {}) {
        albumChange("The cover could not be changed.", clearSelection = true, work = { vault.setAlbumCover(albumId, itemId) }) {
            onDone(it != null)
        }
    }

    /**
     * Runs one album change on the worker, one at a time. On the main thread
     * afterwards: the grid and album row are re-read, the selection is
     * cleared if [clearSelection], and [onDone] gets the result (null if it
     * failed, when [failure] is shown). A lock meanwhile ends the screen, so
     * nothing more is said.
     */
    private fun <R : Any> albumChange(
        failure: String,
        clearSelection: Boolean = false,
        work: () -> R,
        onDone: (R?) -> Unit,
    ) {
        if (albumBusy) return
        albumBusy = true
        albumError = null
        worker {
            val result = if (vault.isLocked) null else runCatching(work).getOrNull()
            main {
                albumBusy = false
                if (result == null && !vault.isLocked) albumError = failure
                if (clearSelection && result != null) selection = emptySet()
                refresh()
                onDone(result)
            }
        }
    }

    override fun cachedThumbnail(id: ObjectId): ThumbnailLease<I>? =
        if (disposed || vault.isLocked) null else runCatching { thumbnails.leaseIfCached(id) }.getOrNull()

    /**
     * Loads item [id]'s thumbnail on the worker and hands the lease to
     * [onReady] on the main thread; the tile closes it when it leaves the
     * screen. Returns a function that cancels: a load that finishes after it
     * closes its own lease.
     */
    override fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<I>?) -> Unit): () -> Unit {
        var cancelled = false
        worker {
            if (cancelled || vault.isLocked) return@worker
            val lease = runCatching { thumbnails.lease(id) }.getOrNull()
            main {
                if (cancelled || disposed) lease?.close() else onReady(lease)
            }
        }
        return { cancelled = true }
    }

    fun toggle(id: ObjectId) {
        picking = false
        selection = if (id in selection) selection - id else selection + id
    }

    fun clearSelection() {
        picking = false
        selection = emptySet()
    }

    /** Deletes every selected item. The screen asks for confirmation first. */
    fun deleteSelected() = delete(selection.toList())

    /**
     * What the last delete moved to Recently deleted, for the Undo bar (P16.2).
     * Replaced by the next delete that works (one that fails keeps it, so the
     * earlier Undo is not lost); cleared when the bar times out, after an
     * Undo, when the camera opens and when the vault locks.
     */
    var lastDeleted by mutableStateOf<List<ObjectId>>(emptyList())
        private set

    /**
     * Moves [ids] (the selection, or the photo open in the viewer, P6.3) to
     * Recently deleted in one commit, dated by [now] (P16.2). P36.7: an id that
     * is no longer here (its timer ran out, another phone's delete arrived, an
     * edit replaced the note) does not stop the others; [lastDeleted] is then
     * exactly what this delete moved, and [deleteFailures] how many it did not.
     * [onDone] runs on the main thread with true if anything moved.
     */
    fun delete(ids: List<ObjectId>, onDone: (Boolean) -> Unit = {}) {
        if (ids.isEmpty() || deleting) return
        deleting = true
        deleteFailures = 0
        worker {
            val moved = if (vault.isLocked) emptyList() else runCatching {
                val here = vault.items.mapTo(HashSet()) { it.id }
                ids.distinct().filter { it in here }.also { if (it.isNotEmpty()) vault.moveToRecentlyDeleted(it, now()) }
            }.getOrDefault(emptyList())
            main {
                deleting = false
                deleteFailures = ids.distinct().size - moved.size
                if (moved.isNotEmpty() && !vault.isLocked) {
                    lastDeleted = moved
                    lastMoved = null // the newer action wins: one Undo bar at a time
                }
                selection = emptySet()
                refresh()
                onDone(moved.isNotEmpty())
            }
        }
    }

    /** Brings back exactly the last batch (the Undo bar). A lock since then forgets it instead. */
    fun undoLastDelete(onDone: (Boolean) -> Unit = {}) {
        val ids = lastDeleted
        lastDeleted = emptyList()
        if (ids.isEmpty() || vault.isLocked) return
        worker {
            // P18.9 fix round (M3): an Undo seconds later also brings back the auto-delete timer the delete ended.
            val ok = !vault.isLocked && runCatching { vault.undoDelete(ids, now()) }.isSuccess
            main {
                refresh()
                onDone(ok)
            }
        }
    }

    /** Shows the Undo bar for a delete done elsewhere (a note deleted in its editor); the items are already in Recently deleted. */
    fun offerUndo(ids: List<ObjectId>) {
        lastDeleted = ids
        lastMoved = null
        refresh()
    }

    /** The Undo bar timed out or was dismissed. */
    fun clearUndo() {
        lastDeleted = emptyList()
    }

    /** The vault locked (P36.7): the choice, both Undo offers, the order and the filter go at once. */
    fun locked() {
        clearSelection()
        lastDeleted = emptyList()
        lastMoved = null
        openMemory = null
        memories = emptyList()
        view.sort = GallerySort.DEFAULT
        view.filter = GalleryFilter()
        view.cloud.locked()
        view.searchKind = com.cairnlabs.core.find.SearchKind.ALL
        view.lessShown = false
        view.meaningAnswered = null
        close()
        view.smart.clear()
        row = emptyList()
        folders = RowFolders()
    }

    /** Memory pressure: drop thumbnails not on screen. */
    fun trimMemory() = thumbnails.clear()

    /**
     * The gallery is gone (the vault may still be open): its source is closed. The app's gallery has a borrowed
     * source ([KeptThumbnails], P22 B2), whose close does nothing, so its thumbnails stay until the lock.
     */
    fun dispose() {
        disposed = true
        endFollowing()
        runCatching { thumbnails.close() }
    }
}

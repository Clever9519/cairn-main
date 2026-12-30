package com.cairnlabs.core.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.CloudSort
import com.cairnlabs.core.gallery.CloudView
import com.cairnlabs.core.gallery.ItemChoice
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.gallery.Shelf
import com.cairnlabs.core.gallery.ShelfPage
import kotlin.math.roundToInt

enum class FilesChip { ALL, SCANS, PDFS, OTHER }

/** The Files tab's order (P36.7). [label] is the menu's line, [short] the word on the button. */
enum class FilesSort(val label: String, val short: String) {
    NEWEST("Newest first", "Newest"),
    OLDEST("Oldest first", "Oldest"),
    LARGEST("Largest first", "Largest"),
    NAME("Name, A to Z", "Name"),
}

/** What the filter menu of the Files tab offers (P36.7), one at a time, as on Photos. */
enum class FilesShow(val label: String) {
    ALL("All files"),
    SCANS("Doc scans"),
    PDFS("PDFs"),
    OTHER("Other"),
    FAVOURITES("Favourites"),
    WITH_NOTE("With a note"),
}

/**
 * The Files tab's order and filters while the vault is open (P36.7). **Memory only**: never in the index, a setting or
 * a file. The app keeps it in `GalleryView`, which is made again at every lock, so each unlock starts fresh.
 */
class FilesView(
    /** On this phone, Cloud or All: the one that Photos and Audio have too. */
    val cloud: CloudView = CloudView(),
) {
    var sort by mutableStateOf(FilesSort.NEWEST)
    var chip by mutableStateOf(FilesChip.ALL)
    var favouritesOnly by mutableStateOf(false)
    var withNoteOnly by mutableStateOf(false)
    var range by mutableStateOf(MonthRange())

    /** Every filter off; the order stays. */
    fun showEverything() {
        showEveryKind()
        range = MonthRange()
    }

    /** As [showEverything], but for the months. */
    fun showEveryKind() {
        chip = FilesChip.ALL
        favouritesOnly = false
        withNoteOnly = false
    }

    fun choose(show: FilesShow) {
        showEveryKind()
        when (show) {
            FilesShow.ALL -> {}
            FilesShow.SCANS -> chip = FilesChip.SCANS
            FilesShow.PDFS -> chip = FilesChip.PDFS
            FilesShow.OTHER -> chip = FilesChip.OTHER
            FilesShow.FAVOURITES -> favouritesOnly = true
            FilesShow.WITH_NOTE -> withNoteOnly = true
        }
    }

    fun reset() {
        sort = FilesSort.NEWEST
        showEverything()
    }
}

/** One folder of the Files tab (P20.4): the folder and how many files are in it. */
data class FolderRow(val folder: com.cairnlabs.core.format.Album, val count: Int)

/** One row of the Files list. [line] is the grey line under the [name]. */
data class FileRow(val item: ItemV2, val kind: FileKind, val name: String, val line: String)

/**
 * The Files tab's list (P16.5): every file in the vault, newest added first unless another order is chosen (P36.7),
 * from the index alone. Main thread.
 */
class FilesLibrary(
    private val vault: UnlockedVaultV2,
    private val now: () -> Long,
    /** How far the phone's clock is ahead of UTC at a moment, in ms. */
    private val zoneOffsetMs: (Long) -> Int = { 0 },
    /** The order and the filters (P36.7); the app keeps one per open vault. */
    private val view: FilesView = FilesView(),
) {
    val chip: FilesChip get() = view.chip

    /** The order (P36.7). It holds in a folder and in a search too. */
    val sort: FilesSort get() = view.sort

    /** What is chosen (P16.5, P36.7), always among [rows]. */
    val choice = ItemChoice()

    var rows by mutableStateOf<List<FileRow>>(emptyList())
        private set

    /** Only favourites are shown (P16.3). Combines with the kind chip; not saved. */
    val favouritesOnly: Boolean get() = view.favouritesOnly

    /** Only files with a note are shown (P36.7). As Favourites, it looks in every folder. */
    val withNoteOnly: Boolean get() = view.withNoteOnly

    /** The filter menu's choice (P36.7); Favourites, then With a note, win over the kind. */
    val show: FilesShow
        get() = when {
            view.favouritesOnly -> FilesShow.FAVOURITES
            view.withNoteOnly -> FilesShow.WITH_NOTE
            else -> when (view.chip) {
                FilesChip.ALL -> FilesShow.ALL
                FilesChip.SCANS -> FilesShow.SCANS
                FilesChip.PDFS -> FilesShow.PDFS
                FilesChip.OTHER -> FilesShow.OTHER
            }
        }

    /** The months shown, by when each was added. */
    val range: MonthRange get() = view.range

    /** Something other than everything is shown. */
    val filtered: Boolean get() = show != FilesShow.ALL || !view.range.any

    private var terms: List<String> = emptyList()

    /** Every file in the vault, whatever the chip, the favourites chip and the search. */
    var total by mutableStateOf(0)
        private set

    /** Every folder (P20.4), newest first, with its count. */
    var folders by mutableStateOf<List<FolderRow>>(emptyList())
        private set

    /** The folder open now (P20.4); null at the top of the tab. */
    var openFolderId by mutableStateOf<com.cairnlabs.core.format.ObjectId?>(null)
        private set

    /** The open folder as it is now; null when none is (or it was deleted). */
    val openFolder: com.cairnlabs.core.format.Album? get() = folders.firstOrNull { it.folder.id == openFolderId }?.folder

    /**
     * As the photo grid with its albums (P16.1): at the top of the tab, with no search and neither the favourites nor
     * the note filter, a file in a folder is shown in its folder only (P20.4). Cloud looks in every folder (docs/PLAN_CLOUD_3.md).
     */
    val looseOnly: Boolean get() = looseOnly(view)

    private fun looseOnly(by: FilesView): Boolean =
        openFolderId == null && terms.isEmpty() && !by.favouritesOnly && !by.withNoteOnly && cloud.showing != Shelf.CLOUD

    /** Whether [item] is in the open folder, or with [loose] in none of [folderIds]. */
    private fun inPlace(item: ItemV2, loose: Boolean, folderIds: Set<com.cairnlabs.core.format.ObjectId>): Boolean = openFolderId.let { open ->
        when {
            open != null -> open in item.albumIds
            loose -> item.albumIds.none { it in folderIds }
            else -> true
        }
    }

    /** The folder rows are shown: at the top of the tab, with no search and neither the favourites nor the note filter. */
    val showFolders: Boolean get() = looseOnly && folders.isNotEmpty()

    /** Every file at the top of the tab is in a folder (the list is empty but the folders are not). */
    var everythingInFolders by mutableStateOf(false)
        private set

    /** On this phone, Cloud or All (docs/PLAN_CLOUD_3.md), the same for Photos, Files and Audio. */
    val cloud: CloudView get() = view.cloud

    /** What there is to say about them with the folder, the filters and the search of now. */
    var shelfPage by mutableStateOf(ShelfPage())
        private set

    fun setShelf(shelf: Shelf) = cloud.choose(shelf)

    fun setCloudSort(sort: CloudSort) = cloud.choose(sort)

    fun openFolder(id: com.cairnlabs.core.format.ObjectId) {
        openFolderId = id
        refresh()
    }

    /** P21.34: every file of [id] (the top of the tab for null), whatever kind chip or favourites filter was on. */
    fun showAll(id: com.cairnlabs.core.format.ObjectId?) {
        view.showEverything()
        openFolderId = id
        refresh()
    }

    fun closeFolder() {
        if (openFolderId == null) return
        openFolderId = null
        refresh()
    }

    init {
        refresh()
    }

    private val endFollowing = cloud.follow { shelfChanged ->
        if (shelfChanged) choice.clear()
        refresh()
    }

    /** This list is gone, while the vault may stay open: it hears no more of the choice between this phone and the cloud. */
    fun dispose() = endFollowing()

    fun select(chip: FilesChip) {
        view.chip = chip
        refresh()
    }

    fun setFavouritesOnly(on: Boolean) {
        if (view.favouritesOnly == on) return
        view.favouritesOnly = on
        refresh()
    }

    /** The filter menu (P36.7): exactly [show], every other filter but the months off, in one refresh. */
    fun setShow(show: FilesShow) {
        view.choose(show)
        refresh()
    }

    /** The filter sheet's button: exactly these, in one refresh. */
    fun setLook(show: FilesShow, range: MonthRange, sort: FilesSort) {
        view.choose(show)
        view.range = range.inOrder()
        view.sort = sort
        refresh()
    }

    /** Back to every file; the order, the folder and the search stay. */
    fun clearFilter() = setLook(FilesShow.ALL, MonthRange(), view.sort)

    /** How many would show with [show] and [range], for the sheet's button before it is pressed. */
    fun countWith(show: FilesShow, range: MonthRange): Int {
        if (vault.isLocked) return 0
        val wish = FilesView(cloud).also { it.choose(show); it.range = range }
        val folderIds = folders.mapTo(HashSet()) { it.folder.id }
        return cloud.shown(vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }).count { item ->
            inPlace(item, looseOnly(wish), folderIds) && passes(item, wish)
        }
    }

    /** Every month with a file, oldest first: how far back the sheet's dates go. */
    fun monthsHere(): List<MonthKey> =
        if (vault.isLocked) emptyList() else vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }.map(::monthOf).distinct().sorted()

    private fun monthOf(item: ItemV2) = MonthKey.of(item.addedAt, zoneOffsetMs(item.addedAt))

    fun setSort(sort: FilesSort) {
        if (view.sort == sort) return
        view.sort = sort
        refresh()
    }

    /** The vault locked (P36.7): the choice, the order and the filters go at once. */
    fun locked() {
        choice.clear()
        view.reset()
        cloud.locked()
    }

    /** Searches names and notes by [terms] (from [ItemSearch.terms]); empty ends the search (P16.3). */
    fun setSearch(terms: List<String>) {
        if (this.terms == terms) return
        this.terms = terms
        refresh()
    }

    fun refresh() {
        if (vault.isLocked) return
        val nowMs = now()
        val files = vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }
        total = files.size
        val folderAlbums = vault.manifest.albums.filter { it.forFiles }
        val folderIds = folderAlbums.mapTo(HashSet()) { it.id }
        folders = folderAlbums
            .sortedWith(compareByDescending<com.cairnlabs.core.format.Album> { it.createdAt }.thenBy { it.id.toHex() })
            .map { f -> FolderRow(f, files.count { f.id in it.albumIds }) }
        // A folder deleted meanwhile closes, back to the top of the tab.
        if (openFolderId != null && openFolderId !in folderIds) openFolderId = null
        val loose = looseOnly
        val anywhere = files.filter { inPlace(it, loose, folderIds) }
        val scoped = cloud.shown(anywhere)
        everythingInFolders = loose && anywhere.isEmpty() && files.isNotEmpty()
        val fromCloud = cloud.showing == Shelf.CLOUD
        val wanted = scoped.filter { passes(it) }
        rows = (if (fromCloud) cloud.ordered(wanted.sortedWith(order(FilesSort.NEWEST))) else wanted.sortedWith(order(view.sort)))
            .map { it to fileKindOf(it) }
            .map { (item, kind) -> FileRow(item, kind, displayName(item.originalName), rowLine(item, kind, nowMs, zoneOffsetMs)) }
        choice.keepOnly(rows.mapTo(HashSet()) { it.item.id })
        // As Cloud shows them: in every folder, unless one is open.
        val away = cloud.inCloud(files).filter { inPlace(it, loose = false, folderIds) }
        shelfPage = cloud.page(rows.size, scoped.size, anywhere.size, away.size, if (fromCloud) wanted else away.filter { passes(it) })
    }

    /** The kind chip, the two filters, the months and the search. */
    private fun passes(item: ItemV2, by: FilesView = view): Boolean =
        admits(by.chip, fileKindOf(item)) && (!by.favouritesOnly || item.favourite) && (!by.withNoteOnly || item.caption.isNotBlank()) &&
            (by.range.any || by.range.admits(monthOf(item))) &&
            ItemSearch.matches(item, terms, displayName(item.originalName))

    /** Equal sizes and names stay newest first. */
    private fun order(sort: FilesSort): Comparator<ItemV2> {
        val newest = compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() }
        return when (sort) {
            FilesSort.NEWEST -> newest
            FilesSort.OLDEST -> newest.reversed()
            FilesSort.LARGEST -> compareByDescending<ItemV2> { it.plaintextSize }.then(newest)
            FilesSort.NAME -> compareBy<ItemV2> { displayName(it.originalName).lowercase() }.then(newest)
        }
    }

    /** [fileDetails] for [item], in the phone's time zone. */
    fun details(item: ItemV2): List<Pair<String, String>> = fileDetails(item, fileKindOf(item), now(), zoneOffsetMs)

    private fun admits(chip: FilesChip, kind: FileKind): Boolean = when (chip) {
        FilesChip.ALL -> true
        FilesChip.SCANS -> kind == FileKind.SCAN
        FilesChip.PDFS -> kind == FileKind.PDF
        FilesChip.OTHER -> kind == FileKind.TEXT || kind == FileKind.OTHER
    }
}

/** "PDF · 3 pages · 12 Nov", "Text · 4 KB · Today", "Opens in another app · 12 Nov". */
fun rowLine(item: ItemV2, kind: FileKind, now: Long, zoneOffsetMs: (Long) -> Int = { 0 }): String {
    val date = AudioDays.dayLabel(item.addedAt, now, zoneOffsetMs)
    val pages = when (item.pageCount) {
        0L -> null
        1L -> "1 page"
        else -> "${item.pageCount} pages"
    }
    val parts = when (kind) {
        FileKind.PDF -> listOf("PDF", pages, date)
        FileKind.SCAN -> listOf("Doc scan", pages, date)
        FileKind.TEXT -> listOf("Text", fileSize(item.plaintextSize), date)
        FileKind.OTHER -> listOf("Opens in another app", date)
    }
    return parts.filterNotNull().joinToString(" · ")
}

/**
 * A file's details sheet (P16.5), from the index alone: name, kind, size,
 * pages (when known), when it was added and where it came from (when
 * recorded). Label to value, in order.
 */
fun fileDetails(item: ItemV2, kind: FileKind, now: Long, zoneOffsetMs: (Long) -> Int = { 0 }): List<Pair<String, String>> {
    val kindName = when (kind) {
        FileKind.PDF -> "PDF"
        FileKind.SCAN -> "Doc scan"
        FileKind.TEXT -> "Text"
        FileKind.OTHER -> extensionForMime(item.mimeType)?.let { "${it.uppercase()} file" } ?: "File"
    }
    val local = item.addedAt + zoneOffsetMs(item.addedAt)
    val minuteOfDay = ((local % DAY_MS + DAY_MS) % DAY_MS) / 60_000
    val time = "${(minuteOfDay / 60).toString().padStart(2, '0')}:${(minuteOfDay % 60).toString().padStart(2, '0')}"
    val from = when (item.source) {
        ItemV2.SOURCE_IMPORT -> "Added from this phone"
        ItemV2.SOURCE_SHARE_IN -> "Shared from another app"
        ItemV2.SOURCE_SCANNER -> "Scanned in the vault"
        else -> null
    }
    return listOfNotNull(
        item.caption.takeIf { it.isNotEmpty() }?.let { "Note" to it },
        "Name" to displayName(item.originalName),
        "Kind" to kindName,
        "Size" to fileSize(item.plaintextSize),
        item.pageCount.takeIf { it > 0 }?.let { "Pages" to it.toString() },
        "Added" to "${AudioDays.dayLabel(item.addedAt, now, zoneOffsetMs)}, $time",
        from?.let { "From" to it },
    )
}

private const val DAY_MS = 86_400_000L

/** "999 B", "1.5 KB", "12 KB", "2.5 MB": one decimal under 10 (and only when it is not .0), 1024 to a step. */
fun fileSize(bytes: Long): String {
    if (bytes < 1024) return "${bytes.coerceAtLeast(0)} B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val tenths = (value * 10).roundToInt()
    val text = if (value < 10 && tenths % 10 != 0) "${tenths / 10}.${tenths % 10}" else value.roundToInt().toString()
    return "$text ${units[unit]}"
}

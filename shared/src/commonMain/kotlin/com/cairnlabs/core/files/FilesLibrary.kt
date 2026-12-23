package com.cairnlabs.core.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.math.roundToInt

enum class FilesChip { ALL, SCANS, PDFS, OTHER }

/** One folder of the Files tab (P20.4): the folder and how many files are in it. */
data class FolderRow(val folder: com.cairnlabs.core.format.Album, val count: Int)

/** One row of the Files list. [line] is the grey line under the [name]. */
data class FileRow(val item: ItemV2, val kind: FileKind, val name: String, val line: String)

/**
 * The Files tab's list (P16.5): every file in the vault, newest added first,
 * from the index alone. Main thread.
 */
class FilesLibrary(
    private val vault: UnlockedVaultV2,
    private val now: () -> Long,
    /** How far the phone's clock is ahead of UTC at a moment, in ms. */
    private val zoneOffsetMs: (Long) -> Int = { 0 },
) {
    var chip by mutableStateOf(FilesChip.ALL)
        private set

    var rows by mutableStateOf<List<FileRow>>(emptyList())
        private set

    private var favouritesOnlyState by mutableStateOf(false)

    /** Only favourites are shown (P16.3). Combines with the kind chip; not saved. */
    val favouritesOnly: Boolean get() = favouritesOnlyState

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
     * As the photo grid with its albums (P16.1): at the top of the tab, with no search and no favourites filter, a file
     * in a folder is shown in its folder only (P20.4).
     */
    val looseOnly: Boolean get() = openFolderId == null && terms.isEmpty() && !favouritesOnlyState

    /** The folder rows are shown: at the top of the tab, with no search and no favourites filter. */
    val showFolders: Boolean get() = looseOnly && folders.isNotEmpty()

    /** Every file at the top of the tab is in a folder (the list is empty but the folders are not). */
    var everythingInFolders by mutableStateOf(false)
        private set

    fun openFolder(id: com.cairnlabs.core.format.ObjectId) {
        openFolderId = id
        refresh()
    }

    /** P21.34: every file of [id] (the top of the tab for null), whatever kind chip or favourites filter was on. */
    fun showAll(id: com.cairnlabs.core.format.ObjectId?) {
        chip = FilesChip.ALL
        favouritesOnlyState = false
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

    fun select(chip: FilesChip) {
        this.chip = chip
        refresh()
    }

    fun setFavouritesOnly(on: Boolean) {
        if (favouritesOnlyState == on) return
        favouritesOnlyState = on
        refresh()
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
        val open = openFolderId
        val loose = looseOnly
        val scoped = files.filter { item ->
            when {
                open != null -> open in item.albumIds
                loose -> item.albumIds.none { it in folderIds }
                else -> true
            }
        }
        everythingInFolders = loose && scoped.isEmpty() && files.isNotEmpty()
        rows = scoped
            .sortedWith(compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() })
            .map { it to fileKindOf(it) }
            .filter { (item, kind) ->
                admits(chip, kind) && (!favouritesOnlyState || item.favourite) &&
                    ItemSearch.matches(item, terms, displayName(item.originalName))
            }
            .map { (item, kind) -> FileRow(item, kind, displayName(item.originalName), rowLine(item, kind, nowMs, zoneOffsetMs)) }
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

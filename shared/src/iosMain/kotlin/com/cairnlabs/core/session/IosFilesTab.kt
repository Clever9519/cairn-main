package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.camera.CameraAsk
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.files.FileRow
import com.cairnlabs.core.files.FilesChip
import com.cairnlabs.core.files.FolderRow
import com.cairnlabs.core.files.IosPdf
import com.cairnlabs.core.files.OpenFile
import com.cairnlabs.core.files.PdfOpen
import com.cairnlabs.core.files.StarterFolder
import com.cairnlabs.core.files.StarterFolders
import com.cairnlabs.core.files.fileKindOf
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.scan.ScanToolsModel
import com.cairnlabs.core.ui.COMBINE_LINE
import com.cairnlabs.core.ui.OPEN_ELSEWHERE
import com.cairnlabs.core.ui.SPLIT_LINE
import com.cairnlabs.core.ui.countOf
import com.cairnlabs.core.ui.elsewhereReason
import com.cairnlabs.core.ui.fileProblemText
import com.cairnlabs.core.ui.filesChipLabel
import com.cairnlabs.core.ui.kindTileLabel
import com.cairnlabs.core.ui.openInAppProblem
import com.cairnlabs.core.ui.readerSubtitle
import com.cairnlabs.core.ui.scanNameFor
import com.cairnlabs.core.ui.textBlocks

/** One file in the list. */
class IosFileRow internal constructor(
    val key: String,
    val name: String,
    /** "PDF · 3 pages · 9 Dec". */
    val line: String,
    /** The tile's letters: "PDF", "SCAN", "DOCX". */
    val tile: String,
    /** 0 a PDF, 1 a doc scan, 2 text, 3 anything else. */
    val kind: Int,
    val favourite: Boolean,
    val hasTimer: Boolean,
    val note: String,
)

/** One folder. */
class IosFolderRow internal constructor(
    val key: String,
    val name: String,
    val count: Int,
    val countText: String,
    /** 0 IDs, 1 health, 2 money, 3 work; -1 for any other folder. */
    val starter: Int,
)

/** What an empty starter folder says: what it is for, and four papers to scan into it. */
class IosStarterHelp internal constructor(val heading: String, val body: String, val examples: List<String>)

/** Another scan to combine with. */
class IosCombineRow internal constructor(val index: Int, val name: String, val detail: String, val enabled: Boolean)

/**
 * The Files tab on one open vault (P33.12), on Android's `FilesLibrary`, `FilesTabModel` and `ScanToolsModel`: folders,
 * files, search, sort, selection, the readers and the scan tools. Made by [IosGallery.openFiles]; Swift closes it. Main
 * thread.
 */
class IosFilesTab internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var library = host.newFilesLibrary(vault)
    private var closed = false

    /** A lock lets go of every name and of the open file inside it; the page goes later. */
    private val unlisten: () -> Unit = host.addLockListener { atLock() }

    /** The PDF opened last, for Apple's viewer; the shared model closes it. */
    private val lastPdf = kotlin.concurrent.AtomicReference<IosPdf?>(null)

    val adding: IosFileAdding =
        IosFileAdding(host, vault, host.newFileImport(vault, onAdded = { refresh() }), host::pickFiles, fromFiles = true, onEnded = { refresh() })

    private var tab = newTab()

    private fun newTab() = host.newSwiftFiles(vault, library, adding.import) { item ->
        host.openPdf(vault, item).also { opened -> lastPdf.value = (opened as? PdfOpen.Opened)?.doc as? IosPdf }
    }
    private val tools = host.newScanTools(vault, host.itemAllowance(vault)) { refresh() }
    private val elsewhere = host.newOpenInApp(vault)

    /** The owner chose "Open in Another App" from a file's menu. */
    private var askedElsewhere by mutableStateOf<ItemV2?>(null)
    private var sort by mutableStateOf(0)

    val actions = IosItemActions(
        host, vault,
        nameOf = { com.cairnlabs.core.files.displayName(it.originalName) },
        noun = "file",
        inUse = { tab.reader != null || tab.opening != null || tools.combine != null || tools.split != null || elsewhere.running },
        onChanged = { refresh() },
    )

    fun watched(): Any? {
        library.rows
        library.folders
        library.openFolderId
        library.chip
        library.favouritesOnly
        library.total
        library.everythingInFolders
        tab.opening
        tab.reader
        tab.elsewhere
        tab.problem
        tab.selection
        tools.combine
        tools.split
        tools.picked
        tools.checking
        tools.working
        tools.notice
        elsewhere.running
        elsewhere.noApp
        elsewhere.failure
        askedElsewhere
        sort
        actions.watched()
        adding.watched()
        host.filesShowNow
        return null
    }

    /** How many items wait in Recently Deleted, for the menu's "Recently Deleted (N)" (build 16). */
    val deletedCount: Int get() = if (closed || vault.isLocked) 0 else vault.recentlyDeleted.size

    /** Recently Deleted, from this tab's menu (build 15); null once locked. Swift closes it, then calls [refresh]. */
    fun openDeleted(): IosDeleted? = if (closed || vault.isLocked) null else IosDeleted(host, vault, host.newSwiftDeleted(vault))

    fun refresh() {
        if (!closed) tab.refresh()
    }

    // ---- The list ----

    private var rowsFor: Any? = null
    private var rowsSort = -1
    private var rowsMade: List<IosFileRow> = emptyList()

    /** The files, in the chosen order. */
    val rows: List<IosFileRow>
        get() {
            val now = library.rows
            if (now !== rowsFor || sort != rowsSort) {
                val sorted = when (sort) {
                    1 -> now.asReversed()
                    2 -> now.sortedBy { it.name.lowercase() }
                    3 -> now.sortedByDescending { it.item.plaintextSize }
                    else -> now
                }
                rowsMade = sorted.map(::row)
                rowsFor = now
                rowsSort = sort
            }
            return rowsMade
        }

    private fun row(r: FileRow) = IosFileRow(
        key = r.item.id.toHex(),
        name = r.name,
        line = r.line,
        tile = kindTileLabel(r.kind, r.name),
        kind = when (r.kind) {
            com.cairnlabs.core.files.FileKind.PDF -> 0
            com.cairnlabs.core.files.FileKind.SCAN -> 1
            com.cairnlabs.core.files.FileKind.TEXT -> 2
            else -> 3
        },
        favourite = r.item.favourite,
        hasTimer = r.item.hasTimer,
        note = r.item.caption,
    )

    /** 0 newest first, 1 oldest first, 2 by name, 3 largest first. */
    val sortIndex: Int get() = sort

    fun setSort(index: Int) {
        sort = index.coerceIn(0, 3)
    }

    val chipLabels: List<String> get() = FilesChip.entries.map(::filesChipLabel)
    val chipIndex: Int get() = library.chip.ordinal

    fun selectChip(index: Int) {
        FilesChip.entries.getOrNull(index)?.let(library::select)
    }

    val favouritesOnly: Boolean get() = library.favouritesOnly

    fun setFavouritesOnly(on: Boolean) = library.setFavouritesOnly(on)

    fun setSearch(text: String) = library.setSearch(ItemSearch.terms(text))

    /** How many files the vault has. */
    val total: Int get() = library.total
    val everythingInFolders: Boolean get() = library.everythingInFolders
    val showFolders: Boolean get() = library.showFolders

    private fun item(key: String): ItemV2? = if (closed || vault.isLocked) null else vault.items.firstOrNull { it.id.toHex() == key }

    private fun ids(keys: List<String>): List<ObjectId> = keys.mapNotNull { item(it)?.id }

    // ---- Folders ----

    private fun folder(row: FolderRow) = IosFolderRow(
        key = row.folder.id.toHex(),
        name = row.folder.name,
        count = row.count,
        countText = countOf(row.count, "file"),
        starter = StarterFolders.of(row.folder)?.ordinal ?: -1,
    )

    val folders: List<IosFolderRow> get() = library.folders.map(::folder)
    val inFolder: Boolean get() = library.openFolderId != null
    val folderName: String get() = library.openFolder?.name.orEmpty()

    private fun folderId(key: String): ObjectId? = library.folders.firstOrNull { it.folder.id.toHex() == key }?.folder?.id

    fun openFolder(key: String) {
        folderId(key)?.let { id ->
            tab.clearSelection()
            library.openFolder(id)
        }
    }

    fun closeFolder() {
        tab.clearSelection()
        library.closeFolder()
    }

    /** The open folder is a starter with nothing in it. */
    val starterHelp: IosStarterHelp?
        get() {
            val open = library.openFolder ?: return null
            if (library.rows.isNotEmpty()) return null
            val starter: StarterFolder = StarterFolders.of(open) ?: return null
            return IosStarterHelp(starter.heading, starter.body, starter.examples)
        }

    /** "Home & vehicle"…: names that fill in the field. */
    val folderIdeas: List<String> get() = StarterFolders.IDEAS

    /** Makes a folder with [keys] in it; why the name cannot be used, or null. */
    fun createFolder(name: String, keys: List<String>): String? = tab.createFolder(name, ids(keys))?.let { AlbumNames.message(it, "folder") }

    fun renameFolder(name: String): String? {
        val id = library.openFolderId ?: return null
        return tab.renameFolder(id, name)?.let { AlbumNames.message(it, "folder") }
    }

    fun deleteFolder() {
        val id = library.openFolderId ?: return
        library.closeFolder()
        tab.deleteFolder(id)
    }

    fun moveToFolder(folderKey: String, keys: List<String>) {
        folderId(folderKey)?.let { tab.addToFolder(it, ids(keys)) }
    }

    fun removeFromFolder(keys: List<String>) = tab.removeFromFolder(ids(keys))

    // ---- Selection ----

    val selectedKeys: List<String> get() = tab.selectedItems.map { it.id.toHex() }
    val selectedCount: Int get() = tab.selection.size

    fun isSelected(key: String): Boolean = tab.selection.any { it.toHex() == key }

    fun toggle(key: String) {
        item(key)?.let { tab.toggle(it.id) }
    }

    fun selectAll() = tab.selectAll()

    fun clearSelection() = tab.clearSelection()

    val selectionAllFavourite: Boolean get() = tab.selectedItems.let { s -> s.isNotEmpty() && s.all { it.favourite } }

    // ---- Changes ----

    fun setFavourite(keys: List<String>, on: Boolean) = tab.setFavourite(ids(keys), on)

    fun rename(key: String, name: String) {
        item(key)?.let { tab.rename(it, name) }
    }

    fun name(key: String): String = item(key)?.let { com.cairnlabs.core.files.displayName(it.originalName) }.orEmpty()

    /** The file's Details are up: what is typed there is saved as the sheet closes, or first of all at a lock. Null: it is gone. */
    fun openDetails(key: String): TypedDetails? = item(key)?.let { file ->
        host.openDetails.openNote(vault, file.id, changed = ::refresh) { text -> item(key)?.let { tab.setNote(it, text) } }
    }

    fun facts(key: String): List<IosFact> {
        val item = item(key) ?: return emptyList()
        return library.details(item).filter { it.first != "Name" && it.first != "Note" }.map { IosFact(it.first, it.second) }
    }

    /** What did not work, said once; null otherwise. */
    val problem: String?
        get() = tab.problem?.let(::fileProblemText) ?: openInAppProblem(elsewhere.failure, elsewhere.noApp) ?: tools.notice

    fun dismissProblem() {
        tab.dismissProblem()
        elsewhere.dismiss()
        tools.dismissNotice()
    }

    // ---- Adding and scanning ----

    /** Files from the Files app, into the open folder if there is one. */
    fun addFiles() = adding.pick { tab.add(it) }

    /** The scanner, into the open folder; [example] is a starter folder's paper ("Prescriptions"), or empty. */
    fun scan(example: String) {
        if (closed) return
        host.askForCamera(
            CameraAsk(album = null, scan = true, folder = library.openFolderId, scanName = example.takeIf { it.isNotEmpty() }?.let(::scanNameFor)),
        )
    }

    /** A scan was just saved: [takeShow] shows it. */
    val showWaiting: Boolean get() = host.filesShowNow != null

    fun takeShow() {
        val show = host.filesShowNow ?: return
        host.filesShowTaken()
        // After the shared screens' own change on the same worker, which puts the scan into its folder.
        host.onWorker({}) {
            if (closed || vault.isLocked) return@onWorker
            tab.refresh()
            tab.showSaved(show.folder)
            show.open?.let(::openOne)
        }
    }

    // ---- The readers ----

    fun open(key: String) {
        item(key)?.let(::openOne)
    }

    /**
     * One file in the reader at a time: beside the list (iPhone Duo open) a row can be tapped with one open. It goes
     * first, so its PDF is let go of; it stays for a file that can't be shown here, which only asks its question.
     */
    private fun openOne(item: ItemV2) {
        tab.reader?.let { open ->
            if (open.item.id == item.id || tab.opening != null) return
            if (fileKindOf(item) != FileKind.OTHER) closeReader()
        }
        tab.open(item)
    }

    /** The file being opened, or null. */
    val openingKey: String? get() = tab.opening?.id?.toHex()

    /** The file in the reader, or null. */
    val readerKey: String? get() = tab.reader?.item?.id?.toHex()
    /** The open file's row for its menu, also when the list beside it has moved to a folder that doesn't have it. */
    val readerRow: IosFileRow?
        get() = tab.reader?.item?.let { row(FileRow(it, fileKindOf(it), com.cairnlabs.core.files.displayName(it.originalName), "")) }

    val readerTitle: String get() = tab.reader?.let { com.cairnlabs.core.files.displayName(it.item.originalName) }.orEmpty()
    val readerSubtitle: String
        get() = when (val r = tab.reader) {
            is OpenFile.Pdf -> readerSubtitle(r.item, r.aspects.size)
            is OpenFile.Text -> readerSubtitle(r.item)
            null -> ""
        }

    /** Apple's `PDFDocument`, from memory, while a PDF is open; null for text, or once it is closed or locked. */
    val pdf: Any? get() = if (tab.reader is OpenFile.Pdf) lastPdf.value?.document else null

    private var blocksFor: Any? = null
    private var blocksMade: List<String> = emptyList()

    /** A text file in blocks for a lazy list. */
    val textParts: List<String>
        get() {
            val content = (tab.reader as? OpenFile.Text)?.content ?: return emptyList()
            if (content !== blocksFor) {
                blocksMade = textBlocks(content.text)
                blocksFor = content
            }
            return blocksMade
        }

    /** Said over a text file that is longer than what is shown. */
    val textCut: String? get() = if ((tab.reader as? OpenFile.Text)?.content?.truncated == true) com.cairnlabs.core.ui.TEXT_TRUNCATED else null

    /** Show Text (2026-12-25): the open PDF's text, page by page, to read and copy; null for a text file or once locked. Swift closes it. */
    fun openPdfText(): IosShownText? {
        val reader = tab.reader as? OpenFile.Pdf ?: return null
        if (closed || vault.isLocked) return null
        return IosShownText(host, vault, reader.item, recording = false, name = readerTitle)
    }

    fun closeReader() {
        tab.closeReader()
        lastPdf.value = null
        blocksFor = null
        blocksMade = emptyList()
    }

    /** The tab is left: the open file goes, and one still being opened doesn't turn up out of sight. */
    fun leaveReader() {
        tab.leave()
        askedElsewhere = null
        closeReader()
    }

    // ---- Open in another app ----

    /** The file the question "Open in another app?" is about, or null. */
    val elsewhereKey: String? get() = (askedElsewhere ?: tab.elsewhere?.item)?.id?.toHex()

    fun askElsewhere(key: String) {
        askedElsewhere = item(key)
    }

    /** Why the vault cannot show it (if so), what the other app gets, and the 60 s. */
    val elsewhereText: String
        get() = listOfNotNull(if (askedElsewhere == null) elsewhereReason(tab.elsewhere?.reason) else null, OPEN_ELSEWHERE.body).joinToString("\n")

    fun openElsewhere() {
        val item = askedElsewhere ?: tab.elsewhere?.item
        dismissElsewhere()
        if (item != null && !closed && !vault.isLocked) elsewhere.open(item)
    }

    fun dismissElsewhere() {
        askedElsewhere = null
        tab.dismissElsewhere()
    }

    /** The copy for the other app is being made. */
    val preparing: Boolean get() = elsewhere.running

    // ---- Scan tools ----

    fun offersCombine(key: String): Boolean = item(key)?.let(tools::offersCombine) ?: false

    fun offersSplit(key: String): Boolean = item(key)?.let(tools::offersSplit) ?: false

    fun openCombine(key: String) {
        item(key)?.let(tools::openCombine)
    }

    fun openSplit(key: String) {
        item(key)?.let(tools::openSplit)
    }

    /** 0 no sheet, 1 combine, 2 split. */
    val toolSheet: Int get() = if (tools.combine != null) 1 else if (tools.split != null) 2 else 0
    val toolWorking: String? get() = tools.working
    val toolLine: String get() = if (tools.combine != null) COMBINE_LINE else SPLIT_LINE
    val combineRows: List<IosCombineRow>
        get() = tools.combine?.rows.orEmpty().mapIndexed { i, r -> IosCombineRow(i, r.name, r.detail, r.enabled) }
    val combineEmpty: String get() = ScanToolsModel.EMPTY

    fun combineWith(index: Int) {
        tools.combine?.rows?.getOrNull(index)?.takeIf { it.enabled }?.let(tools::combineWith)
    }

    val splitPages: Int get() = tools.split?.pages ?: 0

    fun splitPicked(page: Int): Boolean = page in tools.picked

    val splitAnyPicked: Boolean get() = tools.picked.isNotEmpty()

    fun splitToggle(page: Int) = tools.toggle(page)

    fun splitSecondHalf() = tools.secondHalf()

    fun splitClear() = tools.clearPicked()

    val splitButton: String get() = tools.moveLabel
    val splitReady: Boolean get() = tools.canMove

    fun splitMove() = tools.move()

    fun closeTool() = tools.closeSheet()

    /** The lists keep what they last read, so they make way for new ones: on a locked vault those are empty. */
    private fun atLock() {
        close()
        rowsFor = null
        rowsMade = emptyList()
        blocksFor = null
        blocksMade = emptyList()
        askedElsewhere = null
        library.dispose()
        library = host.newFilesLibrary(vault)
        tab = newTab()
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        tools.end()
        adding.close()
        tab.dispose()
        lastPdf.value = null
        elsewhere.dispose()
        actions.close()
    }
}

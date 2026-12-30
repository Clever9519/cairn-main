package com.cairnlabs.core.ui

import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.ui.ember.EmberBarButtons
import com.cairnlabs.core.ui.ember.emberTabButtons
import com.cairnlabs.core.ui.ember.emberTabPage
import com.cairnlabs.core.ui.ember.EmberMove
import com.cairnlabs.core.ui.ember.EmberPlace
import com.cairnlabs.core.ui.ember.EmberStage
import com.cairnlabs.core.ui.ember.emberChildMove
import com.cairnlabs.core.ui.theme.IdCard
import com.cairnlabs.core.ui.theme.Heart
import com.cairnlabs.core.ui.theme.Cash
import com.cairnlabs.core.ui.theme.Briefcase
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.files.ExportOutcome
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.files.FileProblem
import com.cairnlabs.core.files.FileRow
import com.cairnlabs.core.files.FilesChip
import com.cairnlabs.core.files.FilesTabModel
import com.cairnlabs.core.files.OpenFile
import com.cairnlabs.core.files.PageInView
import com.cairnlabs.core.files.PdfOpen
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.fileKindOf
import com.cairnlabs.core.files.fileSize
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.share.OpenInAppModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberEmptyState
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.files.FilesShow
import com.cairnlabs.core.files.FilesSort
import com.cairnlabs.core.gallery.TimerActions
import com.cairnlabs.core.ui.ember.EmberKeys
import com.cairnlabs.core.ui.ember.EmberTint
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.GroupPos
import com.cairnlabs.core.ui.ember.emberFloating
import com.cairnlabs.core.ui.ember.emberOrigin
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.LocalOpenItem
import com.cairnlabs.core.ui.ember.emberListEdge
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.ember.groupPos
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.DarkChrome
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// ---- Words (P16.5; the fixed ones are the plan's) ------------------------------------

/** A confirm's words: a title, a body and its two buttons. */
internal data class ConfirmText(val title: String, val body: String, val confirm: String, val dismiss: String)

internal val OPEN_ELSEWHERE = ConfirmText(
    "Open in another app?",
    "That app will see this file and may keep a copy. The vault locks after 60 s.",
    "Open",
    "Cancel",
)

internal val DELETE_ORIGINALS = ConfirmText(
    "Delete the originals?",
    "The originals are still on the phone, unencrypted.",
    "Delete",
    "Keep",
)

internal fun notDeletedText(names: List<String>): String =
    "These could not be deleted here. Delete them in your file app: ${names.joinToString(", ")}"

internal const val TEXT_TRUNCATED = "Showing the first 1 MB."
internal const val NO_FILES_TITLE = "No files yet"
internal const val NO_FILES_BODY = "Add documents from your phone with +."
internal const val EMPTY_FOLDER_TITLE = "Nothing in this folder yet"
internal const val EMPTY_FOLDER_BODY = "Add files or scan a document."
internal const val STARTER_FOLDER_NOTE = "Rename or delete this folder from its ⋮ menu."

/** The words of a Files chip. */
internal fun filesChipLabel(chip: FilesChip): String = when (chip) {
    FilesChip.ALL -> "All"
    FilesChip.SCANS -> "Doc scans"
    FilesChip.PDFS -> "PDFs"
    FilesChip.OTHER -> "Other"
}

/** The few letters in a file's tile: its kind, or for any other file its extension (at most four letters). */
internal fun kindTileLabel(kind: FileKind, name: String): String {
    val extension = name.substringAfterLast('.', "").takeIf { it.length in 1..4 && it.all(Char::isLetterOrDigit) }?.uppercase()
    return when (kind) {
        FileKind.PDF -> "PDF"
        FileKind.SCAN -> "SCAN"
        FileKind.TEXT -> extension ?: "TXT"
        FileKind.OTHER -> extension ?: "FILE"
    }
}

/** The line under a reader's title: "PDF · 3 pages", "Text · 4 KB". */
internal fun readerSubtitle(item: ItemV2, pdfPages: Int? = null): String = when {
    pdfPages != null -> (if (fileKindOf(item) == FileKind.SCAN) "Doc scan" else "PDF") + " · " + countOf(pdfPages, "page")
    else -> "Text · " + fileSize(item.plaintextSize)
}

/** A file's details as the sheet's rows: the name and the note, which the owner wrote, have their own lines. */
internal fun fileFacts(details: List<Pair<String, String>>, timer: String?): List<DetailFact> =
    details.map { (label, value) -> DetailFact(label, value, stacked = label == "Name" || label == "Note") } +
        listOfNotNull(timer?.let { DetailFact("Auto-delete", it, stacked = true) })

internal fun pageCounter(current: Int, total: Int): String = "$current / $total"

internal fun addingText(total: Int): String = if (total == 1) "Adding 1 file…" else "Adding $total files…"

/** Why a PDF is offered to another app instead of the vault's reader; null for any other file. */
internal fun elsewhereReason(reason: PdfOpen?): String? = when (reason) {
    PdfOpen.TooLarge -> "This PDF is too large to read inside the vault."
    PdfOpen.Unsupported -> "This phone cannot read PDFs inside the vault."
    PdfOpen.CannotRead -> "The vault cannot read this PDF. It may be damaged or protected by a password."
    is PdfOpen.Opened, null -> null
}

/** What to say when another app did not get the file; null when nothing went wrong. */
internal fun openInAppProblem(failure: String?, noApp: Boolean): String? = when {
    noApp -> "No app on this phone opens this kind of file."
    failure == OpenInAppModel.STILL_OPEN -> "Another app is still open."
    failure != null -> "The file could not be opened."
    else -> null
}

internal const val OPEN_IN_APP_PREPARING = "Getting the file ready for the other app…"

/**
 * "Open in another app?" for the file [tab] offers. Drawn once, by the app, over whatever asked: the Files tab, or an
 * open note (P36.18).
 */
@Composable
internal fun OpenElsewhereOffer(tab: FilesTabModel, openInApp: OpenInAppModel) {
    tab.elsewhere?.let { offer ->
        OpenElsewhereSheet(
            item = offer.item,
            reason = elsewhereReason(offer.reason),
            onOpen = {
                tab.dismissElsewhere()
                openInApp.open(offer.item)
            },
            onCancel = tab::dismissElsewhere,
        )
    }
}

/** What to say after an export; null for a cancelled picker. */
internal fun exportNotice(outcome: ExportOutcome): String? = when (outcome) {
    ExportOutcome.SAVED -> "The file was saved where you chose. That copy is not encrypted."
    ExportOutcome.CANCELLED -> null
    ExportOutcome.FAILED -> "The file could not be exported."
    ExportOutcome.LOCKED -> "The vault locked before the file was exported, so it was not saved."
}

internal fun fileProblemText(problem: FileProblem): String = when (problem) {
    FileProblem.NOT_OPENED -> "The file could not be opened."
    FileProblem.NOT_RENAMED -> "The file could not be renamed. Try again."
    FileProblem.NOT_CHANGED -> "This file could not be changed. Try again."
    FileProblem.FOLDER_NOT_CHANGED -> "The folder could not be changed. Try again."
}

/**
 * [text] in blocks of at most [max] characters, for a lazy list: a block ends
 * at a line end when one is in its second half, and never between the two
 * halves of a surrogate pair. Joined, the blocks are [text].
 */
internal fun textBlocks(text: String, max: Int = 4000): List<String> {
    if (text.isEmpty()) return listOf("")
    val blocks = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + max, text.length)
        if (end < text.length) {
            val lineEnd = text.lastIndexOf('\n', end - 1)
            if (lineEnd >= start + max / 2) {
                end = lineEnd + 1
            } else if (text[end - 1].isHighSurrogate()) {
                end--
            }
        }
        blocks += text.substring(start, end)
        start = end
    }
    return blocks
}

// ---- The tab -------------------------------------------------------------------------

/** Which file dialog is up; shared by the list and the readers (P16.5). */
internal class FileActionsState {
    /**
     * The folder picker's state (P24.8), kept here rather than as its own local in the gallery: a further local there
     * broke the gallery's first frame on Android (P24.9 fix). Shared by the list's ⋮, the selection bar and the reader.
     */
    val folders = FolderDialogsState()

    var renaming by mutableStateOf<ItemV2?>(null)
    var details by mutableStateOf<ItemV2?>(null)

    /** The file whose note is being edited (P16.3). */
    var noting by mutableStateOf<ItemV2?>(null)

    /** The files to delete, and whether they came from the selection (the gallery's confirm) or one ⋮. */
    var deleting by mutableStateOf<Pair<List<ItemV2>, Boolean>?>(null)

    /**
     * ⋮ on a row: Share, Rename, Add to favourites, Add note, Details, Export, Delete. A reader's ⋮ passes
     * no [onShare], since its bar already has the Share button.
     */
    fun menu(
        item: ItemV2,
        onExport: (ItemV2) -> Unit,
        onFavourite: (ItemV2) -> Unit,
        onShare: ((List<ItemV2>) -> Unit)? = null,
        /** P18.9: "Delete after…" and "Keep" for this file ([TimerActions.entries]). */
        timers: List<Pair<String, (() -> Unit)?>> = emptyList(),
        /** P24.8: "Move to folder" ("Add to folder" inside one) for this file; null hides it (a reader has no folder list). */
        onMoveToFolder: ((ItemV2) -> Unit)? = null,
        inFolder: Boolean = false,
        /** P34.5 (spec S9, S10): "Combine with another scan" and "Move pages to a new PDF", for a PDF the scanner made. */
        scanTools: com.cairnlabs.core.scan.ScanToolsModel? = null,
    ): List<Pair<String, (() -> Unit)?>> = listOfNotNull(
        onShare?.let { share -> "Share" to { share(listOf(item)) } },
        "Rename" to { renaming = item },
        (if (item.favourite) "Remove from favourites" else "Add to favourites") to { onFavourite(item) },
        noteMenuLabel(item) to { noting = item },
        onMoveToFolder?.let { move -> folderMoveLabel(inFolder, 1) to { move(item) } },
        scanTools?.takeIf { it.offersCombine(item) }?.let { tools -> COMBINE_ROW to { tools.openCombine(item) } },
        scanTools?.takeIf { it.offersSplit(item) }?.let { tools -> SPLIT_ROW to { tools.openSplit(item) } },
        "Details" to { details = item },
        "Export" to { onExport(item) },
        "Delete" to { deleting = listOf(item) to false },
    ) + timers
}

/**
 * The Files tab (P16.5; spec §6.2, DESIGN.md "Files"): the chips All, Scans,
 * PDFs and Other, the folders, then every file, newest first, with a tile per
 * kind and a line under each name, from the index alone. The gradient **Scan**
 * opens the camera; the small **+** beside it opens the file picker. A tap
 * opens a file; a long-press selects (Share, Export, Delete); ⋮ on a row has
 * Share, Rename, Details, Export and Delete.
 */
@Composable
internal fun FilesScreen(
    tab: FilesTabModel,
    actions: FileActionsState,
    /** P34.5: combine and split for a scan's menu; null leaves the two rows out. */
    scanTools: com.cairnlabs.core.scan.ScanToolsModel? = null,
    /** The folder dialogs' state, kept by the caller, which draws [FolderDialogs] so the file reader's ⋮ can open the same picker (P24.8). */
    folders: FolderDialogsState,
    openInApp: OpenInAppModel,
    /** No import runs, so + may add. */
    canAdd: Boolean,
    onAdd: () -> Unit,
    onLock: () -> Unit,
    /** A long press on the Lock button: lockdown (P15.3). */
    onLockdown: () -> Unit = {},
    onShare: (List<ItemV2>) -> Unit,
    onExport: (ItemV2) -> Unit,
    /** How many of the last delete failed (the gallery's count). */
    deleteFailures: Int,
    tabs: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    /** The search text shared by the tabs (P16.3). Null: no search button. */
    search: com.cairnlabs.core.find.VaultSearch? = null,
    /** What matches in the other tabs, drawn under the title while a search has words (P16.3). */
    searchExtras: @Composable () -> Unit = {},
    /** P20.4: opens the camera in scan mode; null hides the Scan button. */
    onScan: (() -> Unit)? = null,
    /** P26.6 (M6): a starter folder's example chip opens Doc scan named for it, saving here; null: the chips only say it. */
    onScanNamed: ((String) -> Unit)? = null,
    /** A tap on a file. P36.13: beside an open one, the caller closes that first. */
    onOpen: (ItemV2) -> Unit = tab::open,
    /** The list's place and the folder it last showed, kept by the caller so both outlive this screen (P22 B2). */
    files: LazyListState = rememberLazyListState(),
    shownFolder: ShownScope = remember { ShownScope() },
    /** The free limit's card was closed ([ListPlaces]); kept by the caller too. */
    counterClosed: androidx.compose.runtime.MutableState<Boolean> = remember { mutableStateOf(false) },
    /** The area's free limits, for the counter and Get Pro (Phase 11 §4.2). Null: neither. */
    allowance: com.cairnlabs.core.limits.ItemAllowance? = null,
    /** P23.6: closes "Start with your most private papers."; null shows no tip. */
    onCloseTip: (() -> Unit)? = null,
) {
    val library = tab.library
    val folder = library.openFolder
    // Android's Ember look (docs/android-ember-plan.md); every other platform keeps the look below unchanged.
    val ember = emberUi()
    var getPro by remember { mutableStateOf(false) }
    if (getPro) ProSheet(ProReason.None) { getPro = false }
    val onGetPro = proUpsell { getPro = true }
    val counter = proCounter(allowance, FILE_COUNTERS, library.total)
    // P26.3 (#8): its ✕ hides the card until the vault locks; nothing is stored.
    var counterHidden by counterClosed
    // Another folder, or the open one gone, starts at the top, as an album does on Photos.
    if (shownFolder.startsAtTop(folder?.id)) files.requestScrollToItem(0)
    val import = tab.import
    val selecting = tab.choosing
    val appBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val importShown = import.running || import.finished
    val openProblem = openInAppProblem(openInApp.failure, openInApp.noApp)
    val empty = library.total == 0 && library.folders.isEmpty() && notice == null && !importShown && tab.notDeleted == null &&
        tab.problem == null && !openInApp.running && openProblem == null && deleteFailures == 0

    // P36.1: while searching only the field, its filters and the results show. Selecting keeps its own bar.
    val searching = search?.open == true && !selecting
    val results = remember(search?.open == true) { LazyListState() }
    val shownList = if (search?.open == true) results else files
    // P36.7: Doc scan and "+" slide away while scrolling down, as on Photos.
    val buttons = rememberFloatingHide(shownList, folder?.id)
    fun countLine(): String {
        // Ember's filter menu has the kinds too, so any filter counts there, as on Photos.
        val filtered = library.favouritesOnly || library.withNoteOnly || search?.active == true || (ember && library.filtered)
        return when {
            folder != null && !filtered -> countOf(library.rows.size, "file")
            filtered -> "${library.rows.size} of ${countOf(library.total, "file")}"
            else -> countOf(library.total, "file")
        }
    }
    // A folder's; on the tab itself they are in the top row.
    val heading: @Composable () -> Unit = { if (folder != null) EmberGalleryTitle(folder.name, countLine(), inset = 0.dp) }
    // The menu lines of a folder, and of the top of the tab; the same in both looks.
    val folderLines: List<Pair<String, (() -> Unit)?>> = if (folder != null) {
        listOf("Rename folder" to { folders.renaming = folder }, "Delete folder" to { folders.deleting = folder })
    } else {
        listOf("New folder" to { folders.newWith = emptyList() })
    }

    // P36.13: rows stay readable in a wide window.
    val edge = emberListEdge(twoSides = true)

    // Search, Lock and the ⋮, the same in both looks.
    val topButtons: @Composable (List<Pair<String, (() -> Unit)?>>) -> Unit = { entries ->
        // On the tab itself the new look has Search in the bottom bar.
        if (search != null && !search.open && (!ember || folder != null)) {
            VaultIconButton(onClick = search::openSearch, modifier = Modifier.emberOrigin(EmberKeys.search(VaultTab.FILES), corner = 24.dp)) {
                Icon(VaultIcons.Search, contentDescription = "Search")
            }
        }
        LockButton(onLock = onLock, onLockdown = onLockdown)
        MoreMenu(entries = entries)
    }
    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .then(if (searching || ember) Modifier else Modifier.nestedScroll(appBar.nestedScrollConnection)),
    ) {
        val titleFade = VaultMotion.fade().together
        // Ember: a folder is a page of its own (P36.4).
        EmberStage(
            EmberPlace.FOLDER,
            key = folder?.id?.toHex() ?: "",
            move = { from, to -> emberChildMove(from, to, open = EmberMove.PUSH, close = EmberMove.BACK) },
        ) { Column(Modifier.fillMaxSize().emberTabPage().aboveKeyboard(searching).glassSource()) {
            val chosenTimers = if (selecting) timerEntries(tab.selectedItems) else emptyList()
            if (ember && !searching) {
                val places = LocalTabPlaces.current
                val chosen = tab.selectedItems
                EmberPhotosTopRow(
                    selected = if (selecting) tab.selection.size else null,
                    navigation = {
                        val edge = Modifier.padding(start = 16.dp, end = 12.dp)
                        if (selecting) {
                            EmberCircleButton(VaultIcons.Close, "Cancel selection", tab::clearSelection, edge)
                        } else if (folder != null) {
                            EmberCircleButton(VaultIcons.ArrowBack, "All files", library::closeFolder, edge)
                        }
                    },
                    head = if (folder == null) TabHead("Files", shownNumber(library.rows.size, "file")) else null,
                    actions = { EmberBarButtons {
                        if (selecting) {
                            // Share, Favourite, Folder and Delete are in the bar at the bottom; the rest is here.
                            val rest: List<Pair<String, (() -> Unit)?>> = listOf(
                                // Export saves one file at a time, through the system's "save as".
                                "Export" to chosen.singleOrNull()?.let { one -> { tab.clearSelection(); onExport(one) } },
                                "Remove from folder" to (if (folder != null && chosen.isNotEmpty()) ({ tab.removeFromFolder(chosen.map { it.id }) }) else null),
                            ) + chosenTimers.filterNot { it.first == TimerActions.DELETE_AFTER }
                            if (rest.any { it.second != null }) MoreMenu(entries = rest)
                        } else {
                            topButtons(
                                tabMenu(
                                    select = if (library.rows.isNotEmpty()) tab::startChoosing else null,
                                    own = folderLines,
                                    places = places,
                                    settings = settingsEntry(),
                                    inFolder = folder != null,
                                ),
                            )
                        }
                    } },
                )
                if (selecting) {
                    EmberChoosingPills(
                        all = library.rows.isNotEmpty() && tab.selection.size >= library.rows.size,
                        busy = false,
                        onAll = tab::selectAll,
                        onNone = tab::clearSelection,
                        deleteAfter = chosenTimers.firstOrNull { it.first == TimerActions.DELETE_AFTER }?.second,
                        hasTimers = LocalTimerActions.current != null,
                    )
                }
            } else if (search != null && searching) SearchTopBar(search, onLock, onLockdown) else LargeFlexibleTopAppBar(
                title = {
                    AnimatedContent(selecting, transitionSpec = { titleFade }, label = "title") { sel ->
                        Text(if (sel) "${tab.selection.size} selected" else folder?.name ?: "Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                subtitle = {
                    Text(if (selecting) "Tap to add or remove" else countLine(), maxLines = if (largeText()) 2 else 1)
                },
                navigationIcon = { EmberBarButtons {
                    if (selecting) {
                        VaultIconButton(onClick = tab::clearSelection) {
                            Icon(VaultIcons.Close, contentDescription = "Cancel selection")
                        }
                    } else if (folder != null) {
                        // P20.4: back to every file.
                        VaultIconButton(onClick = library::closeFolder) {
                            Icon(VaultIcons.ArrowBack, contentDescription = "All files")
                        }
                    }
                }},
                actions = { EmberBarButtons {
                    if (selecting) {
                        val chosen = tab.selectedItems
                        VaultIconButton(onClick = { onShare(chosen) }, enabled = chosen.isNotEmpty()) {
                            Icon(VaultIcons.Share, contentDescription = "Share")
                        }
                        VaultIconButton(
                            onClick = { actions.deleting = chosen to true },
                            enabled = chosen.isNotEmpty(),
                        ) { Icon(VaultIcons.Delete, contentDescription = "Delete") }
                        MoreMenu(
                            entries = listOf(
                                "Select all" to (if (tab.selection.size < library.rows.size) tab::selectAll else null),
                                if (chosen.isNotEmpty() && chosen.all { it.favourite }) {
                                    "Remove from favourites" to { tab.setFavourite(chosen.map { it.id }, false) }
                                } else {
                                    "Add to favourites" to { tab.setFavourite(chosen.map { it.id }, true) }
                                },
                                // Export saves one file at a time, through the system's "save as".
                                "Export" to chosen.singleOrNull()?.let { one -> { tab.clearSelection(); onExport(one) } },
                                // P20.4: as albums on Photos.
                                folderMoveLabel(inFolder = folder != null, chosen.size) to
                                    (if (chosen.isNotEmpty()) ({ folders.addTo = chosen.map { it.id } }) else null),
                                "Remove from folder" to (if (folder != null && chosen.isNotEmpty()) ({ tab.removeFromFolder(chosen.map { it.id }) }) else null),
                            ) + chosenTimers,
                        )
                    } else {
                        topButtons(folderLines + settingsEntry())
                    }
                }},
                scrollBehavior = appBar,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    // Ember: no bar fill when the list scrolls under the title; the canvas stays quiet.
                    scrolledContainerColor = if (ember) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
            if (search?.active == true) Box(Modifier.fadeArrive()) { searchExtras() }
            if (empty && !searching) {
                if (ember) Box(Modifier.padding(horizontal = edge)) { heading() }
                NoFiles()
            } else {
                BringImportCardIntoView(import, importShown) { files.scrollToItem(0) }
                ShowTopRowsAfterSelecting(selecting, { shownList.firstVisibleItemIndex }) { shownList.requestScrollToItem(0) }
                val showFolderSection = !selecting && !searching && library.looseOnly && (library.folders.isNotEmpty() || library.total > 0)
                val filter = filesFilter(library, searching, selecting, header = showFolderSection && library.rows.isNotEmpty())
                LazyColumn(
                    state = shownList,
                    contentPadding = PaddingValues(start = edge, end = edge, bottom = listBottom(searching, navBottom + tabsHeight() + 104.dp)),
                    // Folders and files sit 2 dp apart, as the rows of one card; everything else has its own padding.
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize().nestedScroll(buttons.connection),
                ) {
                    if (ember && folder != null && !searching && !selecting) item(key = "title") { heading() }
                    val cardPadding = Modifier.padding(vertical = 4.dp)
                    if (notice != null && !searching) {
                        item(key = "notice") { NoticeCard(notice, onDismiss = onDismissNotice, modifier = cardPadding) }
                    }
                    // Phase 11 §4.2: past 80 % of the free files limit, on the whole list only.
                    if (counter != null && folder == null && !selecting && !searching && !counterHidden) {
                        item(key = "pro-counter") { ProCounterCard(counter, onGetPro, cardPadding, onDismiss = { counterHidden = true }) }
                    }
                    if (importShown && !searching) {
                        item(key = "import") { FilesImportStatus(tab, cardPadding, onGetPro) }
                    }
                    tab.notDeleted?.let { names ->
                        item(key = "not-deleted") {
                            NoticeCard(notDeletedText(names), tone = Tone.WARN, onDismiss = tab::dismissNotDeleted, modifier = cardPadding)
                        }
                    }
                    tab.problem?.let { problem ->
                        item(key = "problem") {
                            NoticeCard(fileProblemText(problem), tone = Tone.ERROR, onDismiss = tab::dismissProblem, modifier = cardPadding)
                        }
                    }
                    if (openInApp.running) {
                        item(key = "open-in-app") {
                            NoticeCard(
                                OPEN_IN_APP_PREPARING,
                                tone = Tone.NEUTRAL,
                                icon = VaultIcons.Encrypted,
                                modifier = cardPadding,
                                action = {
                                    Spacer(Modifier.height(6.dp))
                                    WavyBar(progress = { openInApp.progress }, modifier = Modifier.fillMaxWidth())
                                },
                            )
                        }
                    }
                    openProblem?.let { text ->
                        item(key = "open-in-app-problem") {
                            NoticeCard(text, tone = Tone.ERROR, onDismiss = openInApp::dismiss, modifier = cardPadding)
                        }
                    }
                    if (deleteFailures > 0) {
                        item(key = "delete-failures") {
                            NoticeCard(deleteFailedText(deleteFailures), tone = Tone.ERROR, modifier = cardPadding)
                        }
                    }
                    if (!selecting && (library.total > 0 || filter?.places != null) && filter?.inHeader != true) {
                        item(key = "chips") {
                            if (filter != null) {
                                FilterRow(filter.chosen, filter.button, places = filter.places)
                            } else {
                                FileChips(library.chip, library.favouritesOnly, onSelect = library::select, onFavourites = { library.setFavouritesOnly(!library.favouritesOnly) })
                            }
                        }
                    }
                    // P20.4: the folders, at the top of the tab, as the album row on Photos.
                    // P23.6: while the two starter folders are both there and empty.
                    if (showFolderSection && folder == null && onCloseTip != null && com.cairnlabs.core.files.StarterFolders.startersEmpty(library.folders)) {
                        item(key = "folders-tip") { FoldersTip(onCloseTip, cardPadding) }
                    }
                    if (showFolderSection) {
                        item(key = "folders-head") { FoldersHeader(onNew = { folders.newWith = emptyList() }, count = library.folders.size) }
                        itemsIndexed(library.folders, key = { _, f -> "folder-" + f.folder.id.toHex() }) { index, f ->
                            FolderRowCard(
                                f,
                                shape = groupShape(index, library.folders.size),
                                onClick = { library.openFolder(f.folder.id) },
                                modifier = Modifier.animateItem(),
                                pos = groupPos(index, library.folders.size),
                            )
                        }
                    }
                    val shelf = library.shelfPage
                    if (shelf.empty.ofCloud()) {
                        item(key = "cloud-empty") { CloudEmpty(shelf.empty, "files", { library.cloud.choose(com.cairnlabs.core.gallery.Shelf.CLOUD) }) }
                    } else if (library.rows.isEmpty() && (library.total > 0 || searching) && (library.favouritesOnly || library.withNoteOnly || !library.range.any || search?.active == true)) {
                        item(key = "nothing-matches") {
                            NothingMatches(
                                onClear = { library.clearFilter(); search?.close() },
                                why = noMatch(search?.active == true, library.favouritesOnly, otherFilter = library.chip != FilesChip.ALL || library.withNoteOnly || !library.range.any),
                                searchWords = search?.terms?.joinToString(" ").orEmpty(),
                                onClearSearch = { search?.close() },
                            )
                        }
                    } else if (library.rows.isEmpty() && folder != null) {
                        item(key = "empty-folder") {
                            val starter = folder?.let(com.cairnlabs.core.files.StarterFolders::of)
                            if (library.chip == FilesChip.ALL && starter != null) {
                                StarterFolderEmpty(starter, onScanNamed)
                            } else if (library.chip == FilesChip.ALL) {
                                if (ember) {
                                    // Ember: the folder's empty state, still (it shares the screen with the list).
                                    EmberEmptyState(VaultIcons.Folder, EMPTY_FOLDER_TITLE, Modifier.padding(vertical = 24.dp), body = EMPTY_FOLDER_BODY, pose = CatPose.Mood(CatMood.ON_GUARD))
                                } else {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.TopCenter) {
                                        EmptyState(CatPose.Peeking(), EMPTY_FOLDER_TITLE, body = EMPTY_FOLDER_BODY, bubble = VaultIcons.Folder, rises = false)
                                    }
                                }
                            } else {
                                FilesLine("No files of this kind here.")
                            }
                        }
                    } else if (library.rows.isEmpty() && library.everythingInFolders && library.chip == FilesChip.ALL) {
                        item(key = "all-in-folders") { FilesLine("Every file is in a folder.") }
                    } else if (library.rows.isEmpty() && library.total > 0) {
                        item(key = "nothing-here") { FilesLine("No files of this kind.") }
                    }
                    if (showFolderSection && library.rows.isNotEmpty()) {
                        item(key = "files-head") { if (ember) EmberLibraryHeader("Files", library.rows.size, end = filter?.button?.takeIf { filter.inHeader }) else GroupLabel("Files") }
                    }
                    itemsIndexed(library.rows, key = { _, row -> row.item.id.toHex() }) { index, row ->
                        val selected = row.item.id in tab.selection
                        FileRowCard(
                            row = row,
                            shape = groupShape(index, library.rows.size),
                            selected = selected,
                            selecting = selecting,
                            opening = tab.opening?.id == row.item.id,
                            onClick = { if (selecting) tab.toggle(row.item.id) else onOpen(row.item) },
                            onLongClick = { tab.toggle(row.item.id) },
                            menu = actions.menu(row.item, onExport, { tab.setFavourite(listOf(it.id), !it.favourite) }, onShare, timerEntries(listOf(row.item)), { folders.addTo = listOf(it.id) }, folder != null, scanTools),
                            modifier = Modifier.animateItem(),
                            pos = groupPos(index, library.rows.size),
                            inCloud = library.cloud.isInCloud(row.item.id),
                        )
                    }
                    if (ember && shelf.more > 0 && !selecting && !searching) {
                        item(key = "more-in-cloud") { MoreInCloud(shelf.more, { library.cloud.choose(com.cairnlabs.core.gallery.Shelf.CLOUD) }) }
                    }
                }
            }
        } }

        // P20.4, P21.7: the gradient Scan (the camera in scan mode; a scan made in a folder goes into it), with the
        // small + beside it. Hidden while an import runs.
        val pop = VaultMotion.pop()
        AnimatedVisibility(
            visible = !selecting && canAdd && !searching && buttons.shown,
            enter = if (ember) EmberMotion.riseUp(emberReduced()) else pop.enter,
            exit = if (ember) EmberMotion.dropDown() else pop.exit,
            modifier = Modifier.align(Alignment.BottomEnd).emberTabButtons().navigationBarsPadding()
                .padding(end = edge, bottom = FLOATING_GAP + tabsHeight()),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ember) EmberAddButton("Add files from this phone", onAdd) else SquareButton(VaultIcons.NoteAdd, "Add files from this phone", onClick = onAdd)
                if (onScan != null) GradientPill(VaultIcons.DocumentScanner, "Doc scan", onScan)
            }
        }
        val bar = VaultMotion.bar()
        AnimatedVisibility(
            visible = !selecting && !searching,
            enter = bar.enter,
            exit = bar.exit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { tabs(Modifier) }
        AnimatedVisibility(
            visible = ember && selecting,
            enter = bar.enter,
            exit = bar.exit,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) {
            val chosen = tab.selectedItems
            val allFavourite = chosen.isNotEmpty() && chosen.all { it.favourite }
            val cloudParts = LocalCloudPages.current?.parts
            EmberChosenBar(
                if (library.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) cloudChosenActions(
                    chosen.size,
                    busy = false,
                    onDownload = cloudParts?.let { parts -> { parts.download(chosen); tab.clearSelection() } },
                    onShare = { onShare(chosen) },
                    onDelete = { actions.deleting = chosen to true },
                ) else filesActions(
                    chosen = chosen.size,
                    allFavourite = allFavourite,
                    folderDescription = folderMoveLabel(inFolder = folder != null, chosen.size),
                    onShare = { onShare(chosen) },
                    onFavourite = { tab.setFavourite(chosen.map { it.id }, !allFavourite) },
                    onFolder = { folders.addTo = chosen.map { it.id } },
                    onDelete = { actions.deleting = chosen to true },
                ),
            )
        }
    }

    if (tab.offerOriginals) DeleteOriginalsDialog(onDelete = tab::deleteTheOriginals, onKeep = tab::keepTheOriginals)
}

@Composable
private fun FoldersTip(onClose: () -> Unit, modifier: Modifier) {
    NoticeCard(
        com.cairnlabs.core.files.StarterFolders.TIP_TITLE,
        detail = com.cairnlabs.core.files.StarterFolders.TIP_BODY,
        tone = Tone.INFO,
        icon = VaultIcons.Folder,
        onDismiss = onClose,
        modifier = modifier,
    )
}

/** A starter folder's picture (P23.6; Money & tax and Work & study since P24.2), also on setup's picker. */
internal fun starterIcon(starter: com.cairnlabs.core.files.StarterFolder): androidx.compose.ui.graphics.vector.ImageVector = when (starter) {
    com.cairnlabs.core.files.StarterFolder.IDS -> VaultIcons.IdCard
    com.cairnlabs.core.files.StarterFolder.HEALTH -> VaultIcons.Heart
    com.cairnlabs.core.files.StarterFolder.MONEY -> VaultIcons.Cash
    com.cairnlabs.core.files.StarterFolder.WORK -> VaultIcons.Briefcase
}

/** The row tone that matches [starterTint] (P26.6, M7): yellow ID card, pink heart, green cash, blue briefcase. */
internal fun starterTone(starter: com.cairnlabs.core.files.StarterFolder): Tone = when (starter) {
    com.cairnlabs.core.files.StarterFolder.IDS -> Tone.WARN
    com.cairnlabs.core.files.StarterFolder.HEALTH -> Tone.ERROR
    com.cairnlabs.core.files.StarterFolder.MONEY -> Tone.OK
    com.cairnlabs.core.files.StarterFolder.WORK -> Tone.INFO
}

/** A starter folder's colour, as on its empty page. */
@Composable
internal fun starterTint(starter: com.cairnlabs.core.files.StarterFolder): androidx.compose.ui.graphics.Color {
    val scheme = MaterialTheme.colorScheme
    return when (starter) {
        com.cairnlabs.core.files.StarterFolder.IDS -> scheme.tertiary
        com.cairnlabs.core.files.StarterFolder.HEALTH -> scheme.error
        com.cairnlabs.core.files.StarterFolder.MONEY -> com.cairnlabs.core.ui.theme.LocalVaultAccents.current.ok
        // Ember's second colour is a surface, which would not show as an icon (P36.7).
        com.cairnlabs.core.files.StarterFolder.WORK -> if (emberUi()) scheme.onSurfaceVariant else scheme.secondary
    }
}

/** "Prescriptions" is scanned as "Prescription" (P26.6, M6): the name of one paper. */
internal fun scanNameFor(example: String): String =
    if (example.endsWith("s") && !example.endsWith("ss") && example.length > 3) example.dropLast(1) else example

/** P23.6: a starter folder with nothing in it says what it is for, with four examples. */
@Composable
private fun StarterFolderEmpty(starter: com.cairnlabs.core.files.StarterFolder, onScanNamed: ((String) -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    val tint = starterTint(starter)
    val ember = emberUi()
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (ember) {
            // Ember: the cat on guard over an empty starter folder (P36.5).
            Cat(CatPose.Mood(CatMood.ON_GUARD), Modifier.size(120.dp))
        } else {
            Box(Modifier.size(96.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(30.dp)), contentAlignment = Alignment.Center) {
                Icon(
                    starterIcon(starter),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        Text(
            starter.heading,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() },
        )
        Text(starter.body, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pair in starter.examples.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (example in pair) {
                        Row(
                            Modifier
                                .weight(1f)
                                // Ember: small and tappable, so a pill.
                                .clip(if (ember) CircleShape else MaterialTheme.shapes.medium)
                                .background(scheme.surfaceContainer)
                                // P26.6 (M6): an action chip: it opens Doc scan named for it, saving into this folder.
                                .then(
                                    if (onScanNamed != null) {
                                        Modifier.clickable(role = Role.Button, onClickLabel = "Scan ${scanNameFor(example)}") { onScanNamed(scanNameFor(example)) }
                                    } else {
                                        Modifier
                                    },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(if (onScanNamed != null) VaultIcons.DocumentScanner else VaultIcons.Description, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            Text(example, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        Text(
            STARTER_FOLDER_NOTE,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 22.dp),
        )
    }
}

@Composable
private fun NoFiles() {
    if (emberUi()) {
        // Ember: the empty tab (adapting.md "Empty states"): the documents tint circle and the same words.
        StepColumn {
            Spacer(Modifier.height(48.dp))
            EmberEmptyState(VaultIcons.Description, NO_FILES_TITLE, Modifier.arrive(), body = NO_FILES_BODY, tint = Ember.colors.tints.blue)
        }
        return
    }
    StepColumn {
        Spacer(Modifier.height(24.dp))
        EmptyState(CatPose.Peeking(Glance.LEFT), NO_FILES_TITLE, body = NO_FILES_BODY, bubble = VaultIcons.Description)
    }
}

@Composable
private fun FileChips(chip: FilesChip, favourites: Boolean, onSelect: (FilesChip) -> Unit, onFavourites: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (each in FilesChip.entries) {
            VaultChip(filesChipLabel(each), selected = chip == each, onClick = { onSelect(each) })
        }
        FavouritesChip(favourites, onFavourites)
    }
}

/** A line in the list's place when a folder or a kind has no files, among rows that do. */
@Composable
private fun FilesLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 24.dp),
    )
}

/** The file import's progress, as the photo import shows it, then its summary until dismissed. */
@Composable
private fun FilesImportStatus(tab: FilesTabModel, modifier: Modifier, onGetPro: (() -> Unit)?) {
    val import = tab.import
    if (import.running) {
        val target = if (import.total > 0) import.processed.toFloat() / import.total else 0f
        val progress by animateFloatAsState(target, VaultMotion.progress(), label = "adding")
        NoticeCard(
            addingText(import.total),
            tone = Tone.NEUTRAL,
            icon = VaultIcons.Encrypted,
            modifier = modifier,
            action = {
                Spacer(Modifier.height(6.dp))
                WavyBar(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    VaultTextButton(onClick = import::cancel) { Text("Cancel") }
                }
            },
        )
    } else if (import.finished) {
        // The same tone as the gallery's card: never green when the free limit left something out (P11.3a review I2).
        val tone = importTone(import)
        NoticeCard(
            importSummary(import),
            tone = tone,
            icon = if (tone == Tone.WARN) VaultIcons.Warning else VaultIcons.CheckCircle,
            onDismiss = import::dismiss,
            modifier = modifier,
            action = getProAction(import, onGetPro),
        )
    }
}

/** A kind's icon: a scan, a PDF, or any other file (text uses the other's). */
private fun kindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.SCAN -> VaultIcons.DocumentScanner
    FileKind.PDF -> VaultIcons.PictureAsPdf
    FileKind.TEXT, FileKind.OTHER -> VaultIcons.Description
}

/** A kind's tint: container and content colours. */
@Composable
private fun kindColors(kind: FileKind): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        FileKind.SCAN -> scheme.primaryContainer to scheme.onPrimaryContainer
        FileKind.PDF -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        FileKind.TEXT -> scheme.secondaryContainer to scheme.onSecondaryContainer
        FileKind.OTHER -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
}

/**
 * A file's tile: its kind's icon over [kindTileLabel], tinted by kind; Ember with a tick when [selected]. The
 * letters are part of the picture (the row's line says the kind), so they don't grow with the font size.
 */
@Composable
private fun KindTile(kind: FileKind, name: String, selected: Boolean = false) {
    if (emberUi()) {
        EmberKindCircle(kind, selected)
        return
    }
    val (container, content) = kindColors(kind)
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).background(if (selected) scheme.primary else container, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(VaultIcons.Check, contentDescription = "Selected", tint = scheme.onPrimary)
        } else {
            val letters = with(LocalDensity.current) { 9.dp.toSp() }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(kindIcon(kind), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
                Text(
                    kindTileLabel(kind, name),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = letters, lineHeight = letters, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
                    color = content,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
    }
}

/** Ember: a kind's tint (tokens.md "Category tints"): PDFs coral, scans green, text blue, any other file amber. */
@Composable
private fun emberKindTint(kind: FileKind): EmberTint {
    val tints = Ember.colors.tints
    return when (kind) {
        FileKind.PDF -> tints.coral
        FileKind.SCAN -> tints.green
        FileKind.TEXT -> tints.blue
        FileKind.OTHER -> tints.amber
    }
}

/**
 * Ember: a file's kind as a 40 dp tint circle; chosen, it becomes the inverse circle with a tick (adapting.md
 * "Multi-select"), so selection never rests on colour alone.
 */
@Composable
private fun EmberKindCircle(kind: FileKind, selected: Boolean) {
    if (selected) {
        val c = Ember.colors
        Box(Modifier.size(40.dp).background(c.inverse, CircleShape), contentAlignment = Alignment.Center) {
            Icon(VaultIcons.Check, contentDescription = "Selected", tint = c.onInverse, modifier = Modifier.size(22.dp))
        }
    } else {
        EmberTintCircle(kindIcon(kind), emberKindTint(kind))
    }
}

/**
 * Ember: a file as a grouped row (components.md 7): the kind's circle, the name and its line, then ⋮. A chosen row
 * fills with surface4. The reader grows out of the row (container transform, key `file:<id>`).
 */
@Composable
private fun EmberFileRow(
    row: FileRow,
    pos: GroupPos,
    selected: Boolean,
    selecting: Boolean,
    opening: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    modifier: Modifier,
    inCloud: Boolean,
) {
    val c = Ember.colors
    EmberLibraryCard(pos, modifier.emberOrigin(EmberKeys.file(row.item.id.toHex())), selected = selected || LocalOpenItem.current == row.item.id) {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
                .heightIn(min = 72.dp)
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindTile(row.kind, row.name, selected)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.name,
                        style = Ember.type.listTitle,
                        color = c.textPrimary,
                        maxLines = if (largeText()) 2 else 1,
                        overflow = if (largeText()) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.item.favourite) {
                        Spacer(Modifier.size(6.dp))
                        Icon(VaultIcons.StarFilled, contentDescription = "Favourite", tint = c.textSecondary, modifier = Modifier.size(16.dp))
                    }
                    if (row.item.hasTimer) {
                        Spacer(Modifier.size(6.dp))
                        TimerMark()
                    }
                }
                Text(
                    row.line,
                    style = Ember.type.meta,
                    color = c.textSecondary,
                    maxLines = if (largeText()) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (inCloud) CloudRowMark(Modifier.padding(horizontal = 6.dp))
            when {
                opening -> BusyIndicator(Modifier.padding(horizontal = 8.dp).size(32.dp))
                selecting -> Spacer(Modifier.size(48.dp))
                else -> MoreMenu(entries = menu)
            }
        }
    }
}

@Composable
private fun FileRowCard(
    row: FileRow,
    shape: Shape,
    selected: Boolean,
    selecting: Boolean,
    opening: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    modifier: Modifier = Modifier,
    /** Where the row sits in the list (Ember's grouped rows); unused by the old look. */
    pos: GroupPos = GroupPos.Single,
    /** Only in the backup: its mark, in the new look. */
    inCloud: Boolean = false,
) {
    if (emberUi()) {
        EmberFileRow(row, pos, selected, selecting, opening, onClick, onLongClick, menu, modifier, inCloud)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainer,
        shape = shape,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
                .heightIn(min = 64.dp)
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindTile(row.kind, row.name, selected)
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = if (largeText()) 2 else 1,
                        overflow = if (largeText()) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.item.favourite) {
                        Spacer(Modifier.size(6.dp))
                        Icon(VaultIcons.StarFilled, contentDescription = "Favourite", tint = scheme.primary, modifier = Modifier.size(16.dp))
                    }
                    if (row.item.hasTimer) {
                        Spacer(Modifier.size(6.dp))
                        TimerMark()
                    }
                }
                Text(row.line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = if (largeText()) 3 else 1)
            }
            when {
                opening -> BusyIndicator(Modifier.padding(horizontal = 8.dp).size(32.dp))
                selecting -> Spacer(Modifier.size(48.dp))
                else -> MoreMenu(entries = menu)
            }
        }
    }
}

// ---- Sheets and dialogs --------------------------------------------------------------

/**
 * Asked before a file the vault cannot read opens in another app (spec §6.4).
 * [reason] says why a PDF is not read in the vault. The sheet is a window of
 * this app, so it inherits FLAG_SECURE; the other app's window cannot.
 */
@Composable
internal fun OpenElsewhereSheet(item: ItemV2, reason: String?, onOpen: () -> Unit, onCancel: () -> Unit) {
    VaultSheet(onDismiss = onCancel, title = OPEN_ELSEWHERE.title) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val name = displayName(item.originalName)
                KindTile(fileKindOf(item), name)
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (reason != null) Text(reason, style = MaterialTheme.typography.bodyMedium)
            // The warning: what leaving the vault costs.
            NoticeCard(OPEN_ELSEWHERE.body, tone = Tone.WARN)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryAction(OPEN_ELSEWHERE.confirm, onOpen)
                QuietAction(OPEN_ELSEWHERE.dismiss, onCancel, Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}

/** After adding files (spec §6.3): delete the unencrypted originals from the phone, or keep them. Dismissing keeps them. */
@Composable
internal fun DeleteOriginalsDialog(onDelete: () -> Unit, onKeep: () -> Unit) {
    VaultDialog(
        title = DELETE_ORIGINALS.title,
        onDismiss = onKeep,
        confirm = DialogAction(DELETE_ORIGINALS.confirm, onDelete, DialogStyle.DANGER),
        dismiss = DialogAction(DELETE_ORIGINALS.dismiss, onKeep),
        text = DELETE_ORIGINALS.body,
        icon = VaultIcons.DeleteForever,
        tone = Tone.ERROR,
    )
}

/** A new name for a file, in the index only (the content is not rewritten). The name before the extension is selected. */
@Composable
internal fun RenameFileDialog(item: ItemV2, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val initial = displayName(item.originalName)
    var field by remember(item.id) {
        val stemEnd = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
        mutableStateOf(TextFieldValue(initial, TextRange(0, stemEnd)))
    }
    val focus = remember { FocusRequester() }
    val ok = field.text.isNotBlank()
    fun submit() {
        if (ok) onRename(field.text)
    }
    VaultDialog(
        title = "Rename file",
        onDismiss = onDismiss,
        confirm = DialogAction("Rename", ::submit, DialogStyle.FILLED, enabled = ok),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        NoKeyboardLearning {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it.copy(text = it.text.replace('\n', ' ').take(MAX_NAME_CHARS)) },
                singleLine = true,
                label = { Text("Name") },
                supportingText = { Text("Only in the vault. The file itself is not changed.") },
                shape = MaterialTheme.shapes.small,
                colors = libraryDialogFieldColors(),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

private const val MAX_NAME_CHARS = 255

/** Name, kind, size, pages, added and where it came from, from the index alone. */
@Composable
internal fun FileDetailsSheet(details: List<Pair<String, String>>, onDismiss: () -> Unit, item: ItemV2? = null) {
    VaultSheet(onDismiss = onDismiss, title = "Details") {
        // P18.9: the last row says when a timer deletes it.
        // P36.7 (Ember): one form of date everywhere, by the phone's 12 or 24 hour setting.
        val date = viewerDates()
        val rows = if (emberUi() && item != null) details.map { if (it.first == "Added") it.first to date(item.addedAt) else it } else details
        val facts = fileFacts(rows, item?.let { timerLine(it) })
        ListGroup {
            for (fact in facts) DetailRow(fact)
        }
        // P18.8: a scan's or a file's fingerprint, with Check.
        if (item != null) {
            Spacer(Modifier.height(12.dp))
            FingerprintSection(item)
        }
    }
}

/** The rename, details and delete dialogs, over the list or a reader. [onDelete] deletes for good. */
@Composable
internal fun FileActionDialogs(actions: FileActionsState, tab: FilesTabModel, onDelete: (List<ItemV2>) -> Unit) {
    actions.renaming?.let { item ->
        RenameFileDialog(
            item,
            onRename = { name ->
                actions.renaming = null
                tab.rename(item, name)
            },
            onDismiss = { actions.renaming = null },
        )
    }
    actions.noting?.let { item ->
        ItemNoteDialog(
            initial = item.caption,
            onSave = { text ->
                actions.noting = null
                tab.setNote(item, text)
            },
            onDismiss = { actions.noting = null },
        )
    }
    actions.details?.let { item -> FileDetailsSheet(tab.library.details(item), onDismiss = { actions.details = null }, item = item) }
    actions.deleting?.let { (items, _) ->
        // P26.7 (M1): fewer than five go at once; the Undo bar is the way back.
        if (needsDeleteConfirm(items.size)) {
            DeleteItemsDialog(
                count = items.size,
                onConfirm = {
                    actions.deleting = null
                    onDelete(items)
                },
                onDismiss = { actions.deleting = null },
            )
        } else {
            LaunchedEffect(items) {
                actions.deleting = null
                onDelete(items)
            }
        }
    }
}

// ---- Readers -------------------------------------------------------------------------

/** A reader's top bar: back, the file's name over what it is, Share and ⋮. */
@Composable
private fun ReaderBar(item: ItemV2, subtitle: String, onClose: () -> Unit, onShare: () -> Unit, menu: List<Pair<String, (() -> Unit)?>>) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        VaultIconButton(onClick = onClose) { Icon(VaultIcons.ArrowBack, contentDescription = "Close") }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                displayName(item.originalName),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        VaultIconButton(onClick = onShare) { Icon(VaultIcons.Share, contentDescription = "Share") }
        MoreMenu(entries = menu)
    }
}

/**
 * Ember: a reader's floating chrome (components.md 1): the back circle, the file's name centred over what it is, and
 * a pill holding Share and ⋮. No bar fill. Closing is the same instant close as before.
 */
@Composable
private fun EmberReaderBar(item: ItemV2, subtitle: String, onClose: () -> Unit, onShare: () -> Unit, menu: List<Pair<String, (() -> Unit)?>>) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EmberCircleButton(VaultIcons.ArrowBack, "Close", onClose)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                displayName(item.originalName),
                style = Ember.type.listTitle,
                color = c.textPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Text(withPlace(item.id, subtitle), style = Ember.type.caption, color = c.textSecondary, textAlign = TextAlign.Center, maxLines = 1)
        }
        Row(Modifier.height(48.dp).emberFloating(CircleShape).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            VaultIconButton(onClick = onShare) { Icon(VaultIcons.Share, contentDescription = "Share") }
            MoreMenu(entries = menu)
        }
    }
}

/**
 * The page numbers along the bottom of the PDF reader (P21.7): the page in view is ringed in Ember, and a tap goes
 * to a page. Blank pages with their numbers: no page is drawn for a thumbnail, so nothing more is rendered or held.
 */
@Composable
private fun PageThumbs(pageCount: Int, current: Int, onPick: (Int) -> Unit) {
    val row = rememberLazyListState()
    LaunchedEffect(current) { row.animateScrollToItem((current - 2).coerceAtLeast(0)) }
    val scheme = MaterialTheme.colorScheme
    // Ember: the page in view is ringed in the text colour, as a picked card (components.md 31), not in the accent.
    val ring = if (emberUi()) Ember.colors.textPrimary else scheme.primary
    LazyRow(
        state = row,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(pageCount, key = { it }) { index ->
            val on = index == current
            Box(
                Modifier.width(48.dp).height(62.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(Color.White.copy(alpha = if (on) 1f else 0.5f))
                    .border(if (on) 2.dp else 1.dp, if (on) ring else scheme.outlineVariant, MaterialTheme.shapes.extraSmall)
                    .selectable(selected = on, role = Role.Button) { onPick(index) }
                    .semantics { contentDescription = "Go to page ${index + 1}" },
                contentAlignment = Alignment.Center,
            ) {
                Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = Brand.OnEmber, modifier = Modifier.clearAndSetSemantics { })
            }
        }
    }
}

/**
 * The vault's own PDF reader (P16.5; spec §6.4): pages down the screen,
 * drawn from memory as they come into view (at most three held), pinch to
 * zoom (double-tap to zoom in or back), and "2 / 5". Closing it closes the
 * document.
 */
@Composable
internal fun PdfReaderScreen(
    open: OpenFile.Pdf,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    /** "Pages | Text", only while text reading is on. */
    modeSwitch: (@Composable () -> Unit)? = null,
) {
    if (emberUi()) {
        // Ember: pages read on black in both themes (adapting.md "Media viewer"), with the dark chrome over them.
        DarkChrome { PdfReader(open, onClose, onShare, menu, notice, onDismissNotice, modeSwitch) }
        return
    }
    PdfReader(open, onClose, onShare, menu, notice, onDismissNotice, modeSwitch)
}

/** [PdfReaderScreen]'s body. Nothing in it animates away: a lock or Back removes it in one frame. */
@Composable
private fun PdfReader(
    open: OpenFile.Pdf,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    notice: String?,
    onDismissNotice: () -> Unit,
    modeSwitch: (@Composable () -> Unit)?,
) {
    val pages = open.pages
    val list = rememberLazyListState()
    var scale by remember(open.pages) { mutableFloatStateOf(1f) }
    var panX by remember(open.pages) { mutableFloatStateOf(0f) }
    // The page whose centre is nearest the middle: the pill's number and the ringed thumbnail.
    val current by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index ?: 0
        }
    }
    val scope = rememberCoroutineScope()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (emberUi()) {
                EmberReaderBar(open.item, readerSubtitle(open.item, pages.pageCount), onClose, onShare, menu)
            } else {
                ReaderBar(open.item, readerSubtitle(open.item, pages.pageCount), onClose, onShare, menu)
            }
            modeSwitch?.invoke()
            if (notice != null) NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.surfaceDim),
            ) {
                val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                // Drawn at the screen's width; at twice it once zoomed in, so text stays sharp.
                val renderWidth by remember(width) { derivedStateOf { (width * if (scale >= 1.75f) 2f else 1f).roundToInt() } }
                LaunchedEffect(pages, list) {
                    // Every page on screen, by how near its centre is to the middle, and the next page down.
                    snapshotFlow { pagesInView(list.layoutInfo, pages.pageCount) to renderWidth }
                        .distinctUntilChanged()
                        .collect { (inView, w) -> pages.show(inView, w) }
                }
                // Pinch: two fingers zoom about their centre, and pan. One finger pans sideways when zoomed;
                // the list scrolls up and down itself. Seen before the list (the Initial pass), so a pinch
                // never scrolls it. Double-tap zooms in, or back out.
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(pages) {
                            fun clamp(x: Float) = x.coerceIn(0f, size.width * (scale - 1f))
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val fingers = event.changes.count { it.pressed }
                                    if (fingers >= 2) {
                                        val zoom = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        val centre = event.calculateCentroid(useCurrent = true)
                                        val next = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                                        val f = next / scale
                                        if (abs(f - 1f) > 0.001f) {
                                            val first = list.firstVisibleItemIndex
                                            val offset = list.firstVisibleItemScrollOffset
                                            panX = (panX + centre.x) * f - centre.x
                                            scale = next
                                            list.requestScrollToItem(first, ((offset + centre.y) * f - centre.y).roundToInt().coerceAtLeast(0))
                                        } else {
                                            list.dispatchRawDelta(-pan.y)
                                        }
                                        panX = clamp(panX - pan.x)
                                        event.changes.forEach { it.consume() }
                                    } else if (scale > 1f) {
                                        event.changes.firstOrNull { it.pressed }?.let { panX = clamp(panX - it.positionChange().x) }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                        .pointerInput(pages) {
                            detectTapGestures(
                                onDoubleTap = { at ->
                                    val next = if (scale > 1f) 1f else 2f
                                    val f = next / scale
                                    val first = list.firstVisibleItemIndex
                                    val offset = list.firstVisibleItemScrollOffset
                                    scale = next
                                    panX = ((panX + at.x) * f - at.x).coerceIn(0f, size.width * (next - 1f))
                                    list.requestScrollToItem(first, ((offset + at.y) * f - at.y).roundToInt().coerceAtLeast(0))
                                },
                            )
                        },
                ) {
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                            // Zoom lays the pages out wider and slides them sideways; the list still scrolls down.
                            .layout { measurable, constraints ->
                                val w = (constraints.maxWidth * scale).roundToInt()
                                val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                                layout(constraints.maxWidth, placeable.height) { placeable.place(-panX.roundToInt(), 0) }
                            },
                    ) {
                        items(pages.pageCount, key = { it }) { index ->
                            val aspect = open.aspects.getOrNull(index)?.takeIf { it.isFinite() && it > 0f } ?: A4_ASPECT
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(aspect).background(Color.White)
                                    .semantics { contentDescription = "Page ${index + 1} of ${pages.pageCount}" },
                            ) {
                                pages.rendered[index]?.let { bitmap ->
                                    // Drawn to fit the page, whatever width it came back at.
                                    Image(
                                        bitmap,
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        filterQuality = FilterQuality.Medium,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
                Surface(
                    color = Color.Black.copy(alpha = 0.6f),
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    Text(
                        pageCounter(current + 1, pages.pageCount),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            // A jump, not a scroll, so the pages between are not drawn on the way.
            if (pages.pageCount > 1) PageThumbs(pages.pageCount, current) { index -> scope.launch { list.scrollToItem(index) } }
        }
    }
}

/** The pages on screen, with their centres' distance from the middle, and the page after the last one (not yet visible). */
private fun pagesInView(info: LazyListLayoutInfo, pageCount: Int): List<PageInView> {
    val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
    val seen = info.visibleItemsInfo.map { PageInView(it.index, abs(it.offset + it.size / 2 - middle)) }
    val next = info.visibleItemsInfo.lastOrNull()?.index?.plus(1)?.takeIf { it < pageCount }
    return if (next == null) seen else seen + PageInView(next, Int.MAX_VALUE, visible = false)
}

/** An A4 page's width / height, until a page's own shape is known. */
private const val A4_ASPECT = 0.7071f

/**
 * The vault's own text reader (P16.5; spec §6.4): read-only, scrolling,
 * up to [com.cairnlabs.core.files.TextFileReader.MAX_BYTES]. The text cannot be
 * selected, so nothing from the vault reaches the clipboard.
 */
@Composable
internal fun TextReaderScreen(
    open: OpenFile.Text,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
) {
    if (emberUi()) {
        EmberTextReader(open, onClose, onShare, menu, notice, onDismissNotice)
        return
    }
    val blocks = remember(open.content) { textBlocks(open.content.text) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ReaderBar(open.item, readerSubtitle(open.item), onClose, onShare, menu)
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                if (notice != null) {
                    item(key = "notice") { NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 4.dp)) }
                }
                if (open.content.truncated) {
                    item(key = "truncated") { NoticeCard(TEXT_TRUNCATED, tone = Tone.NEUTRAL, modifier = Modifier.padding(vertical = 4.dp)) }
                }
                items(blocks.size) { index ->
                    Text(blocks[index], style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/**
 * Ember: the text reader on the theme's own canvas (adapting.md "Media viewer", light or dark for text). The text
 * scrolls under the floating chrome and fades out beneath it; as before it cannot be selected, and it leaves in one frame.
 */
@Composable
private fun EmberTextReader(
    open: OpenFile.Text,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    notice: String?,
    onDismissNotice: () -> Unit,
) {
    val c = Ember.colors
    val blocks = remember(open.content) { textBlocks(open.content.text) }
    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = READER_CHROME, bottom = 24.dp), modifier = Modifier.fillMaxSize().emberReadable()) {
                if (notice != null) {
                    item(key = "notice") { NoticeCard(notice, onDismiss = onDismissNotice, modifier = Modifier.padding(vertical = 4.dp)) }
                }
                if (open.content.truncated) {
                    item(key = "truncated") { NoticeCard(TEXT_TRUNCATED, tone = Tone.NEUTRAL, modifier = Modifier.padding(vertical = 4.dp)) }
                }
                items(blocks.size) { index ->
                    Text(blocks[index], style = Ember.type.body, color = c.textPrimary)
                }
            }
            // The edge scrim: text fades under the chrome instead of running into it.
            Box(
                Modifier.fillMaxWidth().height(READER_CHROME).background(
                    Brush.verticalGradient(0f to c.bg, 0.7f to c.bg.copy(alpha = 0.85f), 1f to c.bg.copy(alpha = 0f)),
                ),
            )
            EmberReaderBar(open.item, readerSubtitle(open.item), onClose, onShare, menu)
        }
    }
}

/** Ember: the floating chrome's zone at the top of a reader (64 dp, and 8 dp below it). */
private val READER_CHROME = 72.dp

/** The new look's filter on Files: its own kinds and orders, and the months a file was added in. */
@Composable
private fun filesFilter(library: FilesLibrary, searching: Boolean, selecting: Boolean, header: Boolean): ListFilter? {
    val chosen = chosenFilters(
        library.show.label.takeIf { library.show != FilesShow.ALL }, library.range,
        onShowAll = { library.setShow(FilesShow.ALL) },
        onAnyTime = { library.setLook(library.show, MonthRange(), library.sort) },
    )
    val places = if (library.shelfPage.bar) PlaceChoice(library.cloud.shelf, library.cloud::choose) else null
    return listFilter(chosen, searching, selecting, headers = if (header) 1 else 0, places = places) { close ->
        // Cloud has its own two orders.
        if (library.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) FilterSheet(
            shows = FilesShow.entries, show = library.show, showLabel = { it.label },
            range = library.range, months = { library.monthsHere() },
            orders = com.cairnlabs.core.gallery.CloudSort.entries, order = library.cloud.sort, orderLabel = ::cloudSortLabel,
            count = { show, range, _ -> library.countWith(show, range) },
            onDone = { show, range, order -> close(); library.setLook(show, range, library.sort); library.cloud.choose(order) },
            onDismiss = close,
            list = library.rows,
        ) else FilterSheet(
            shows = FilesShow.entries, show = library.show, showLabel = { it.label },
            range = library.range, months = { library.monthsHere() },
            orders = FilesSort.entries, order = library.sort, orderLabel = { it.short },
            count = { show, range, _ -> library.countWith(show, range) },
            onDone = { show, range, order -> close(); library.setLook(show, range, order) },
            onDismiss = close,
            list = library.rows,
        )
    }
}

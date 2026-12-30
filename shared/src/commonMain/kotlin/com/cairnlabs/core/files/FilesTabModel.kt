package com.cairnlabs.core.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.gallery.ItemNotes
import com.cairnlabs.core.imports.ImportModel
import kotlin.concurrent.Volatile

/** A file open in one of the vault's own readers (P16.5). */
sealed interface OpenFile {
    val item: ItemV2

    /** A PDF drawn from memory; [aspects] is each page's width / height. */
    class Pdf(override val item: ItemV2, val pages: PdfPages<ImageBitmap>, val aspects: FloatArray) : OpenFile

    class Text(override val item: ItemV2, val content: TextContent) : OpenFile
}

/** A file to be offered to another app; [reason] is why a PDF is not read in the vault, null for any other file. */
data class Elsewhere(val item: ItemV2, val reason: PdfOpen?)

/** What went wrong on the Files tab, said once. */
enum class FileProblem { NOT_OPENED, NOT_RENAMED, NOT_CHANGED, FOLDER_NOT_CHANGED }

/**
 * The Files tab (P16.5; spec §6.2–6.4): what a tap opens, the selection, the
 * offer to delete the originals after adding files, and renaming. The list
 * is [library]'s and the adding is [import]'s.
 *
 * A tap on a PDF opens it in memory on [worker] ([openPdf]); a page count of
 * zero, or anything but [PdfOpen.Opened], offers it to another app instead.
 * A text file is read on [worker] ([readText]). Everything else is offered to
 * another app. A lock while opening says nothing (the lock ends the screen).
 *
 * A file that is only in the backup ([isAway]) has its page at once, [away], and opens as any other once it is here ([arrived]).
 *
 * Public calls on the main thread.
 */
class FilesTabModel(
    private val vault: UnlockedVaultV2,
    val library: FilesLibrary,
    val import: ImportModel,
    /** Worker. May throw (the lock, a damaged item). */
    private val openPdf: (ItemV2) -> PdfOpen,
    /** Deletes the originals behind these import handles; the result on the main thread. */
    private val deleteOriginals: (List<Any>, (OriginalsResult) -> Unit) -> Unit,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Worker. May throw. */
    private val readText: (ItemV2) -> TextContent = { TextFileReader.read(vault, it) },
    /** The time a new folder is made at (P20.4). */
    private val now: () -> Long = { 0L },
) {
    /** The file being opened now; null when none is. */
    var opening by mutableStateOf<ItemV2?>(null)
        private set

    /** The file open in a reader. */
    var reader by mutableStateOf<OpenFile?>(null)
        private set

    /** Whether a file is only in the backup, where the app can fetch it. Worker. Null: nothing is looked at, and every file opens as it always did. */
    var isAway: ((ItemV2) -> Boolean)? = null

    /** The file whose page is up while its file is fetched; also while it is then being read. */
    var away by mutableStateOf<ItemV2?>(null)
        private set

    /** The file whose page is up: read, or still on its way. */
    val page: ItemV2? get() = reader?.item ?: away

    /** The file the owner is asked to open in another app. */
    var elsewhere by mutableStateOf<Elsewhere?>(null)
        private set

    var problem by mutableStateOf<FileProblem?>(null)
        private set

    /** What is chosen, always among the rows on screen ([FilesLibrary.choice], P36.7). */
    val selection: Set<ObjectId> get() = library.choice.ids

    val selecting: Boolean get() = library.choice.selecting

    /** The list is choosing: something is chosen, or "Select" was tapped (P36.7). */
    val choosing: Boolean get() = library.choice.choosing

    /** "Select" in the ⋮ menu (P36.7): nothing is chosen yet. */
    fun startChoosing() = library.choice.start()

    /** The selected files, in the list's order. */
    val selectedItems: List<ItemV2> get() = library.rows.map { it.item }.filter { it.id in selection }

    /** The last import's offer to delete its originals was answered (or it has not started). */
    private var originalsAnswered by mutableStateOf(true)

    /** "Delete the originals?" is asked: the import ended having added at least one item. */
    val offerOriginals: Boolean
        get() = !originalsAnswered && !import.running && import.finished && import.added > 0

    /** The originals the provider would not delete, named, until the owner has read them. */
    var notDeleted by mutableStateOf<List<String>?>(null)
        private set

    @Volatile
    private var disposed = false

    /** Raised by [leave]: what was being opened before it is dropped when it arrives. */
    private var openTurn = 0

    /** Re-reads the index: a renamed file shows its new name, a deleted one leaves the selection and the reader. */
    fun refresh() {
        if (vault.isLocked) return
        fileIntoFolder()
        library.refresh()
        val present = vault.items.associateBy { it.id }
        reader?.let { open ->
            val now = present[open.item.id]
            when {
                now == null -> closeReader()
                now != open.item -> reader = open.with(now)
            }
        }
        away?.let { was -> present[was.id].let { if (it == null) closeReader() else away = it } }
    }

    // ---- Opening ---------------------------------------------------------------------

    /** A tap on a row (not while selecting). One file opens at a time. */
    fun open(item: ItemV2) {
        if (opening != null || page != null) return
        val look = isAway ?: return openNow(item)
        openOnWorker(item) { if (look(item)) Away(item) else readNow(item) }
    }

    /** The file of [id] is here now: its page goes on as any other. */
    fun arrived(id: ObjectId) {
        val item = away?.takeIf { it.id == id && opening == null && reader == null } ?: return
        openOnWorker(item) { readNow(item) }
    }

    private class Away(val item: ItemV2)

    private fun openNow(item: ItemV2) {
        if (fileKindOf(item) == FileKind.OTHER) elsewhere = Elsewhere(item, null) else openOnWorker(item) { readNow(item) }
    }

    /** Worker. */
    private fun readNow(item: ItemV2): Any = when (fileKindOf(item)) {
        // A scan is a PDF made by the scanner (P18.6): it opens in the reader, and elsewhere if this phone cannot.
        FileKind.PDF, FileKind.SCAN -> openPdfNow(item)
        FileKind.TEXT -> OpenFile.Text(item, readText(item))
        FileKind.OTHER -> Elsewhere(item, null)
    }

    /** Worker: the document, its page shapes, or why it opens elsewhere. */
    private fun openPdfNow(item: ItemV2): Any {
        val doc = when (val result = openPdf(item)) {
            is PdfOpen.Opened -> result.doc
            else -> return Elsewhere(item, result)
        }
        return try {
            if (doc.pageCount <= 0) {
                doc.close()
                return Elsewhere(item, PdfOpen.CannotRead)
            }
            val aspects = FloatArray(doc.pageCount) { doc.pageAspect(it) }
            OpenFile.Pdf(item, PdfPages(doc.pageCount, doc::render, doc::close, worker, main), aspects)
        } catch (e: Throwable) {
            doc.close()
            throw e
        }
    }

    private fun openOnWorker(item: ItemV2, read: () -> Any) {
        opening = item
        val turn = openTurn
        worker {
            val result = try {
                read()
            } catch (e: Throwable) {
                // Anything, an OutOfMemoryError included, ends the opening: the row stops spinning and says so.
                e
            }
            main { opened(result, turn) }
        }
    }

    private fun opened(result: Any, turn: Int) {
        if (turn == openTurn) opening = null
        if (turn != openTurn || disposed || vault.isLocked) {
            (result as? OpenFile.Pdf)?.pages?.close()
            return
        }
        away = (result as? Away)?.item
        when (result) {
            is Away -> {}
            is OpenFile -> reader = result
            is Elsewhere -> elsewhere = result
            else -> problem = FileProblem.NOT_OPENED
        }
    }

    /** Closes the reader; a PDF's memory goes with it. */
    fun closeReader() {
        (reader as? OpenFile.Pdf)?.pages?.close()
        reader = null
        if (away != null) {
            // It may be being read just now: then it is not wanted any more.
            away = null
            opening = null
            openTurn++
        }
    }

    /**
     * The place a file was opened from is gone (a note closed, P36.18): the reader, the question, the message and
     * anything still being opened go with it, so none of them turns up somewhere else.
     */
    fun leave() {
        openTurn++
        opening = null
        elsewhere = null
        problem = null
        closeReader()
    }

    fun dismissElsewhere() {
        elsewhere = null
    }

    fun dismissProblem() {
        problem = null
    }

    // ---- Selection -------------------------------------------------------------------

    /** Long-press, and taps while selecting. */
    fun toggle(id: ObjectId) = library.choice.toggle(id)

    fun selectAll() = library.choice.all(library.rows.map { it.item.id })

    fun clearSelection() = library.choice.clear()

    // ---- Adding, and the originals ---------------------------------------------------

    /** Adds what the file picker gave. The caller has checked that no other import runs. */
    fun add(picked: List<Any>) {
        if (import.running || picked.isEmpty()) return
        notDeleted = null
        originalsAnswered = false
        // P20.4: what is added while a folder is open goes into it, once the import has ended.
        importInto = library.openFolderId?.let { it to fileIds() }
        import.start(picked)
    }

    // ---- Folders (P20.4) -------------------------------------------------------------

    /** The folder an import started in, and the files there were then. */
    private var importInto: Pair<ObjectId, Set<ObjectId>>? = null

    private fun fileIds(): Set<ObjectId> = vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }.mapTo(HashSet()) { it.id }

    /** Once the import that began in a folder has ended, the files it added go into that folder. */
    private fun fileIntoFolder() {
        val (folder, before) = importInto ?: return
        if (import.running) return
        importInto = null
        val fresh = fileIds() - before
        if (fresh.isNotEmpty()) folderChange { vault.addToAlbum(folder, fresh) }
    }

    /** The list as a scan just saved into [folder] shows in it: that folder open, nothing filtered or selected (P21.34). */
    fun showSaved(folder: ObjectId?) {
        clearSelection()
        library.showAll(folder)
    }

    /** A scan goes into the folder chosen on its Save page ([folder]; null leaves it at the top of the tab). */
    fun scanned(item: ItemV2, folder: ObjectId?) {
        if (folder == null || item.mediaType != ItemV2.MEDIA_FILE) return
        folderChange { vault.addToAlbum(folder, listOf(item.id)) }
    }

    private fun folders() = vault.manifest.albums.filter { it.forFiles }

    /** Makes folder [name] (trimmed) and puts [add] in it; why the name cannot be used, or null once started. */
    fun createFolder(name: String, add: Collection<ObjectId> = emptyList(), onDone: () -> Unit = {}): com.cairnlabs.core.gallery.AlbumNames.Problem? {
        com.cairnlabs.core.gallery.AlbumNames.check(name, folders())?.let { return it }
        val trimmed = name.trim()
        val ids = add.toList()
        folderChange(onDone) {
            val folder = vault.createAlbum(trimmed, now(), forFiles = true)
            if (ids.isNotEmpty()) vault.addToAlbum(folder.id, ids)
        }
        return null
    }

    fun renameFolder(id: ObjectId, name: String, onDone: () -> Unit = {}): com.cairnlabs.core.gallery.AlbumNames.Problem? {
        com.cairnlabs.core.gallery.AlbumNames.check(name, folders(), renaming = id)?.let { return it }
        val trimmed = name.trim()
        folderChange(onDone) { vault.renameAlbum(id, trimmed) }
        return null
    }

    /** Deletes folder [id]; its files stay in the vault, back at the top of the tab. */
    fun deleteFolder(id: ObjectId) {
        folderChange { vault.deleteAlbum(id) }
    }

    /** Puts [ids] (the selection) into folder [folderId]. */
    fun addToFolder(folderId: ObjectId, ids: Collection<ObjectId>) {
        val list = ids.toList()
        if (list.isEmpty()) return
        folderChange { vault.addToAlbum(folderId, list) }
    }

    /** Takes [ids] (the selection) out of the open folder; they stay in the vault. */
    fun removeFromFolder(ids: Collection<ObjectId>) {
        val folder = library.openFolderId ?: return
        val list = ids.toList()
        if (list.isEmpty()) return
        folderChange { vault.removeFromAlbum(folder, list) }
    }

    private fun folderChange(onDone: () -> Unit = {}, work: () -> Unit) {
        worker {
            val ok = !vault.isLocked && runCatching(work).isSuccess
            main {
                if (disposed || vault.isLocked) return@main
                if (!ok) problem = FileProblem.FOLDER_NOT_CHANGED else clearSelection()
                library.refresh()
                if (ok) onDone()
            }
        }
    }

    /** "Delete": only what this import added, through the provider that has it. */
    fun deleteTheOriginals() {
        if (!offerOriginals) return
        originalsAnswered = true
        deleteOriginals(import.addedHandles) { result ->
            if (!disposed) notDeleted = result.notDeleted.takeIf { it.isNotEmpty() }
        }
    }

    fun keepTheOriginals() {
        originalsAnswered = true
    }

    fun dismissNotDeleted() {
        notDeleted = null
    }

    // ---- Renaming --------------------------------------------------------------------

    /** Renames [item] to [name] (trimmed, as a row would show it); a blank name is ignored. */
    fun rename(item: ItemV2, name: String) {
        if (name.isBlank()) return
        val clean = displayName(name)
        worker {
            val ok = runCatching { vault.renameItem(item.id, clean) }.isSuccess
            main {
                if (disposed || vault.isLocked) return@main
                if (!ok) problem = FileProblem.NOT_RENAMED
                refresh()
            }
        }
    }

    // ---- Favourites and notes (P16.3) -------------------------------------------------

    /** Stars or un-stars [ids] (the selection, or the file in the reader) in one commit; a success clears the selection. */
    fun setFavourite(ids: Collection<ObjectId>, favourite: Boolean) {
        val list = ids.toList()
        if (list.isEmpty()) return
        change { vault.setFavourite(list, favourite) }
    }

    /** Sets [item]'s note to [text] as [ItemNotes.clean] makes it; blank removes it. */
    fun setNote(item: ItemV2, text: String) {
        val clean = ItemNotes.clean(text, ItemNotes.limitFor(item.caption))
        change { vault.setCaption(item.id, clean) }
    }

    private fun change(work: () -> Unit) {
        worker {
            val ok = !vault.isLocked && runCatching(work).isSuccess
            main {
                if (disposed || vault.isLocked) return@main
                if (!ok) problem = FileProblem.NOT_CHANGED else clearSelection()
                refresh()
            }
        }
    }

    /** The tab is gone (a lock, or the vault screen closed): an open PDF is closed. */
    fun dispose() {
        disposed = true
        closeReader()
        import.cancel()
    }
}

private fun OpenFile.with(item: ItemV2): OpenFile = when (this) {
    is OpenFile.Pdf -> OpenFile.Pdf(item, pages, aspects)
    is OpenFile.Text -> OpenFile.Text(item, content)
}

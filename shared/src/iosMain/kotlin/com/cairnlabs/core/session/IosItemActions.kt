package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.Timers
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.imports.PickResult
import com.cairnlabs.core.ui.GalleryWords
import com.cairnlabs.core.ui.exportNotice
import com.cairnlabs.core.ui.shareSummaryTitle

/**
 * P33.12: what the Audio and Files tabs offer for an item, as the Photos tab does for a photo: Share, Save to Device,
 * Auto-delete, and Delete with its Undo. Items go in as keys (an id as hex), which only this session's tab knows.
 * Main thread.
 */
class IosItemActions internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    /** What the tab calls item [ItemV2] in the share question and after a share. */
    private val nameOf: (ItemV2) -> String,
    /** "recording" or "file". */
    private val noun: String,
    /** One of the tab's items is open or being worked on: no timer deletes it meanwhile. Read on the worker. */
    inUse: () -> Boolean = { false },
    /** The lists are read again. */
    private val onChanged: () -> Unit,
) {
    private val share = host.newShare(vault)
    private val timers = TimerHand(host.newSwiftTimers(vault), held = { share.running || inUse() }) { if (!closed) onChanged() }
    private var closed = false
    private var deleted by mutableStateOf<List<ObjectId>>(emptyList())

    /** Something that did not work, or what Save to Device did: said once, in an alert; null otherwise. */
    var note by mutableStateOf<String?>(null)
        private set

    fun watched(): Any? {
        share.running
        share.done
        share.total
        share.itemProgress
        share.summary
        timers.watched()
        deleted
        note
        return null
    }

    internal fun say(text: String?) {
        if (text != null) note = text
    }

    fun dismissNote() {
        note = null
        timers.dismissProblem()
    }

    /** [note], or why a timer could not be set. */
    val noteText: String? get() = note ?: timers.problem

    private fun items(keys: List<String>): List<ItemV2> = if (closed) emptyList() else com.cairnlabs.core.find.itemsUnder(vault, keys)

    // ---- Share ----

    /** "Share this recording?", "Share 3 files?" */
    fun shareTitle(count: Int): String = if (count == 1) "Share this $noun?" else "Share $count ${noun}s?"

    /** The question's lines: what goes, and that the other app keeps its own copy. */
    val shareLines: String get() = "Sent exactly as stored, with anything inside it.\n" + GalleryWords.SHARE_KEEPS_COPY

    fun startShare(keys: List<String>): Boolean = items(keys).let { it.isNotEmpty() && share.start(it) }

    val sharing: Boolean get() = share.running
    val shareProgressTitle: String get() = GalleryWords.preparing(share.done, share.total)
    val shareProgress: Double
        get() = if (share.total > 0) ((share.done + share.itemProgress) / share.total).toDouble().coerceIn(0.0, 1.0) else 0.0

    fun stopShare() = share.cancel()

    val shareSummaryTitle: String? get() = share.summary?.let { shareSummaryTitle(it) }

    val shareSummaryText: String
        get() {
            val summary = share.summary ?: return ""
            val lines = ArrayList<String>()
            if (summary.noApp) lines += "No app on this phone takes these files. Nothing was shared."
            for (n in summary.notShared) lines += "“${nameOf(n.item)}”: ${n.reason}."
            return lines.joinToString("\n")
        }

    fun dismissShareSummary() = share.dismissSummary()

    // ---- Save to Device ----

    fun saveToDevice(key: String) {
        val item = items(listOf(key)).firstOrNull() ?: return
        host.exportFile(vault, item) { outcome -> if (!closed) say(exportNotice(outcome)) }
    }

    // ---- Auto-delete ----

    val timerChoices: List<String> get() = Timers.Preset.entries.map { it.label }

    fun timerText(key: String): String? {
        timers.watched()
        val id = items(listOf(key)).firstOrNull()?.id ?: return null
        val at = timers.timerOf(id) ?: return null
        return GalleryWords.timerLine(Timers.describe(at, host.zoneOffset(at)))
    }

    fun hasTimer(key: String): Boolean = timerText(key) != null

    fun timerWarning(key: String): String? = Timers.linkWarning(timers.attachedCount(items(listOf(key))))

    fun setTimer(key: String, index: Int) {
        val preset = Timers.Preset.entries.getOrNull(index) ?: return
        timers.set(items(listOf(key)), preset)
    }

    /** False if that day is not after today. */
    fun setTimerDate(key: String, millis: Long): Boolean = timers.setDay(items(listOf(key)), host.dayOf(millis))

    fun removeTimer(key: String) = timers.keep(items(listOf(key)))

    // ---- Delete and Undo ----

    /** "Move this file to Recently Deleted?", "Move 3 files to Recently Deleted?" */
    fun deleteTitle(count: Int): String =
        if (count == 1) "Move this $noun to Recently Deleted?" else "Move $count ${noun}s to Recently Deleted?"

    fun delete(keys: List<String>) {
        val ids = items(keys).map { it.id }
        if (ids.isEmpty()) return
        host.onWorker({ vault.moveToRecentlyDeleted(ids, host.nowMillis()) }) { result ->
            if (closed || vault.isLocked) return@onWorker
            if (result.isSuccess) deleted = ids else say(GalleryWords.CHANGE_FAILED)
            onChanged()
        }
    }

    /** One moved to Recently Deleted elsewhere (a note's own Delete), for the Undo bar. */
    internal fun offerUndo(id: ObjectId) {
        deleted = listOf(id)
    }

    val undoText: String? get() = if (deleted.isEmpty()) null else GalleryWords.MOVED_TO_DELETED

    fun undo() {
        val ids = deleted
        deleted = emptyList()
        if (ids.isEmpty() || vault.isLocked) return
        host.onWorker({ vault.undoDelete(ids, host.nowMillis()) }) { result ->
            if (closed || vault.isLocked) return@onWorker
            if (result.isFailure) say(GalleryWords.CHANGE_FAILED)
            onChanged()
        }
    }

    fun dismissUndo() {
        deleted = emptyList()
    }

    internal fun close() {
        if (closed) return
        closed = true
        share.dispose()
        timers.close()
        deleted = emptyList()
        note = null
    }
}

/**
 * One import from the Files app on a tab (P33.12): its card, and afterwards **the question about the originals**. They
 * are deleted only by [deleteOriginals], which only the owner's tap on Delete calls; Keep and Don't Ask Again both leave
 * every one of them where it is. Main thread.
 */
class IosFileAdding internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    internal val import: ImportModel,
    /** Apple's picker for it. */
    private val picker: ((PickResult) -> Unit) -> Unit,
    /** Files and sounds from the Files app: their originals can be deleted. Photos from Apple's photo picker never are. */
    private val fromFiles: Boolean,
    private val onEnded: () -> Unit,
) {
    private var closed = false
    private var originals by mutableStateOf<List<Any>>(emptyList())

    /** "2 originals were not deleted: …" after a Delete that could not take them all; null otherwise. */
    var notDeleted by mutableStateOf<String?>(null)
        private set

    init {
        host.importsOpen(import)
    }

    fun watched(): Any? {
        import.running
        import.processed
        import.total
        import.finished
        import.unseen
        originals
        notDeleted
        return null
    }

    val running: Boolean get() = import.running
    val progress: Double get() = if (import.total > 0) import.processed.toDouble() / import.total else 0.0

    val line: String?
        get() = when {
            import.running -> GalleryWords.adding(minOf(import.processed + 1, import.total), import.total)
            import.finished && import.unseen -> com.cairnlabs.core.ui.importSummary(import)
            else -> null
        }

    /** Opens Apple's Files picker; [start] gets what was picked. */
    internal fun pick(start: (List<Any>) -> Unit) {
        if (closed || !host.canAdd()) return
        picker { result ->
            if (result is PickResult.Picked && !closed && !vault.isLocked && host.canAdd()) {
                originals = emptyList()
                notDeleted = null
                start(result.items)
            }
        }
    }

    fun stop() = import.cancel()

    fun dismiss() = import.dismiss()

    /** Swift saw [running] end. */
    fun ended() {
        if (closed || import.running) return
        if (fromFiles && import.finished && !vault.isLocked && host.offersOriginals) originals = import.addedHandles.toList()
        onEnded()
    }

    /** The question is up. */
    val asksAboutOriginals: Boolean get() = originals.isNotEmpty() && !import.running

    fun deleteOriginals() {
        val chosen = originals
        originals = emptyList()
        if (chosen.isEmpty() || closed || vault.isLocked) return
        host.deleteOriginals(chosen) { result ->
            if (!closed && result.notDeleted.isNotEmpty()) notDeleted = com.cairnlabs.core.ui.notDeletedText(result.notDeleted)
        }
    }

    fun keepOriginals() {
        originals = emptyList()
    }

    /** Keeps these, and every later one without asking (the switch in the Vault tab's Storage turns it back on). */
    fun neverAskAboutOriginals() {
        originals = emptyList()
        host.setOffersOriginals(false)
    }

    fun dismissNotDeleted() {
        notDeleted = null
    }

    internal fun close() {
        if (closed) return
        closed = true
        originals = emptyList()
        import.cancel()
        host.importsClosed(import)
    }
}

/** The words of P33.12's screens, Android's in Apple's capitals (D13). */
object TabWords {
    const val AUDIO = "Audio"
    const val FILES = "Files"
    const val NOTES = "Notes"
    const val JOURNAL = "Journal"
    const val RECORD = "Record"
    const val ADD_SOUNDS = "Add Sound Files"
    const val NO_RECORDINGS = "No recordings yet"
    const val NO_RECORDINGS_LINE = "Record straight into the vault. Encrypted as you record; never saved anywhere else."
    const val NOT_PLAYED = "This recording could not be played."
    const val DETAILS = "Details"
    const val RENAME = "Rename"
    const val NOTE = "Note"
    const val NAME_LINE = "Only in the vault. Leave it empty for the automatic name."
    const val NEW_RECORDING = "New Recording"
    const val AUTOMATIC_NAME = "Recording, day and time"
    const val STOP_AND_SAVE = "Stop and Save"
    const val PAUSE = "Pause"
    const val RESUME = "Resume"
    const val PLAY = "Play"
    const val DISCARD_RECORDING = "Discard this recording?"
    const val DISCARD_RECORDING_LINE = "It is deleted, not saved."
    const val KEEP_RECORDING = "Keep Recording"
    const val OPEN_SETTINGS = "Open Settings"
    const val CLOSE = "Close"
    const val DOC_SCAN = "Doc Scan"
    const val ADD_FILES = "Add Files From This Phone"
    const val FOLDERS = "Folders"
    const val NEW_FOLDER = "New Folder"
    const val FOLDER_NAME = "Folder name"
    const val RENAME_FOLDER = "Rename Folder"
    const val DELETE_FOLDER = "Delete Folder"
    const val DELETE_FOLDER_LINE = "Only the folder goes. Its files stay in the vault, back at the top of Files."
    const val MOVE_TO_FOLDER = "Move to Folder"
    const val REMOVE_FROM_FOLDER = "Remove From Folder"
    const val COMBINE = "Combine With Another Scan"
    const val SPLIT = "Move Pages to a New PDF"
    const val SECOND_HALF = "Second Half"
    const val CLEAR = "Clear"
    const val OPEN_ELSEWHERE = "Open in Another App"
    const val OPEN = "Open"
    const val NO_KIND_HERE = "No files of this kind here."
    const val ALL_IN_FOLDERS = "Every file is in a folder"
    const val SORT_NEWEST = "Date Added, Newest First"
    const val SORT_OLDEST = "Date Added, Oldest First"
    const val SORT_NAME = "Name"
    const val SORT_LARGEST = "Largest First"
    const val PAGES = "Pages"
    const val FIND = "Find in PDF"
    const val NOTHING_FOUND = "Nothing found"
    const val DELETE_ORIGINALS = "Delete the originals?"
    const val DELETE_ORIGINALS_LINE = "The originals are still on the phone, unencrypted."
    const val DELETE_ORIGINALS_BUTTON = "Delete Originals"
    const val KEEP_ORIGINALS = "Keep Originals"
    const val NEVER_ASK = "Don’t Ask Again"
    const val NEVER_ASK_LINE = "“Don’t Ask Again” keeps the originals, now and later. You can turn the question back on in Vault, Storage."
    const val NEW_NOTE = "New Note"
    const val NEW_CHECKLIST = "New Checklist"
    const val NO_NOTES = "No notes yet"
    const val NO_NOTES_LINE =
        "Notes and checklists are encrypted on this phone like everything else in the vault, and never leave it."
    const val EMPTY_NOTE = "Empty note"
    const val TITLE = "Title"
    const val TITLE_OPTIONAL = "Title (optional)"
    const val ITEM = "Item"
    const val ADD_ITEM = "Add Item"
    const val REMOVE_ITEM = "Remove Item"
    const val ATTACH = "Attach"
    const val FROM_THE_VAULT = "From the Vault"
    const val NOTHING_TO_ADD = "Nothing to add here."
    const val MOVE_TO_DAY = "Move to Another Day"
    const val TURN_INTO_CHECKLIST = "Turn Into Checklist"
    const val TURN_INTO_NOTE = "Turn Into Note"
    const val SAVE_AND_CLOSE = "Save and Close"
    const val TODAY = "Today"
    const val OPENING = "Opening…"
    const val SAVING = "Saving…"
}

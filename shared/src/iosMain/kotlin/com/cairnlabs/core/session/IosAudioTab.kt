package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.audio.RecorderProblem
import com.cairnlabs.core.audio.RecorderStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.ui.detailFacts
import com.cairnlabs.core.ui.recorderProblemText
import platform.UIKit.UIImage

/** One recording in the Audio list. */
class IosRecordingRow internal constructor(
    val key: String,
    val name: String,
    /** "December 9, 2026, 21:14". */
    val dateText: String,
    /** "1:24", or empty when the length is not known. */
    val lengthText: String,
    val durationMs: Long,
    val favourite: Boolean,
    val hasTimer: Boolean,
    val note: String,
)

/** One month of recordings: "December 2026". */
class IosRecordingMonth internal constructor(val title: String, val rows: List<IosRecordingRow>)

/**
 * The Audio tab on one open vault (P33.12), on Android's `AudioLibrary`: the list, search, favourites, names, notes, and
 * adding sound files. Made by [IosGallery.openAudio]; Swift closes it when the tab goes. Main thread.
 */
class IosAudioTab internal constructor(internal val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var library = host.newAudioLibrary(vault)

    /**
     * Waveform pictures, leased while shown. Recently Deleted's model reads and changes nothing until asked; a grid model
     * would take over the Photos tab's news of an automatic backup.
     */
    private val pictures = host.newSwiftDeleted(vault)
    private var closed = false

    /** A lock lets go of every name inside it; the page goes later. */
    private val unlisten: () -> Unit = host.addLockListener { atLock() }

    val actions = IosItemActions(host, vault, nameOf = { library.label(it) }, noun = "recording", onChanged = ::refresh)
    val adding = IosFileAdding(host, vault, host.newAudioImport(vault, onAdded = ::refresh), host::pickAudioFiles, fromFiles = true, onEnded = ::refresh)

    fun watched(): Any? {
        library.groups
        library.count
        library.favouritesOnly
        sortIndex
        withNoteOnly
        selection
        library.renameFailed
        library.changeFailed
        actions.watched()
        adding.watched()
        host.firstActionNow
        return null
    }

    fun refresh() {
        if (!closed) library.refresh()
    }

    /** Build 15 (Owner's menu): 0 newest first, 1 oldest first, 2 longest first, 3 name, A to Z. */
    var sortIndex by mutableIntStateOf(0)
        private set

    /** Only recordings that carry a note (the menu's Show). */
    var withNoteOnly by mutableStateOf(false)
        private set

    fun setSort(index: Int) {
        sortIndex = index.coerceIn(0, 3)
    }

    fun setWithNoteOnly(on: Boolean) {
        withNoteOnly = on
    }

    private var madeFor: Any? = null
    private var madeSort = -1
    private var madeNote = false
    private var made: List<IosRecordingMonth> = emptyList()

    /** By month for the two date orders; one list for the longest first and by name. */
    val months: List<IosRecordingMonth>
        get() {
            val groups = library.groups
            if (groups !== madeFor || sortIndex != madeSort || withNoteOnly != madeNote) {
                val all = groups.flatMap { it.items }.filter { !withNoteOnly || it.caption.isNotBlank() }
                made = when (sortIndex) {
                    2 -> if (all.isEmpty()) emptyList() else listOf(IosRecordingMonth("Longest first", all.sortedByDescending { it.durationMs }.map(::row)))
                    3 -> if (all.isEmpty()) emptyList() else listOf(IosRecordingMonth("Name, A to Z", all.sortedBy { library.label(it).lowercase() }.map(::row)))
                    else -> (if (sortIndex == 1) all.reversed() else all)
                        .groupBy { JournalDays.monthOf(JournalDays.dayOf(it.createdAt, host.zoneOffset(it.createdAt))) }
                        .map { (month, items) -> IosRecordingMonth(month.label, items.map(::row)) }
                }
                madeFor = groups
                madeSort = sortIndex
                madeNote = withNoteOnly
            }
            return made
        }

    /** Recently Deleted, from this tab's menu; null once locked. Swift closes it, then calls [refresh]. */
    fun openDeleted(): IosDeleted? = if (closed || vault.isLocked) null else IosDeleted(host, vault, host.newSwiftDeleted(vault))

    // ---- Build 16 (Owner): Select, as in Photos, and the count beside Recently Deleted ----

    /** The keys selected while selecting; empty otherwise. */
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    fun toggle(key: String) {
        selection = if (key in selection) selection - key else selection + key
    }

    fun isSelected(key: String): Boolean = key in selection

    val selectedCount: Int get() = selection.size

    val selectedKeys: List<String> get() = selection.toList()

    fun clearSelection() {
        selection = emptySet()
    }

    /** How many items wait in Recently Deleted, for the menu's "Recently Deleted (N)". */
    val deletedCount: Int get() = if (closed || vault.isLocked) 0 else vault.recentlyDeleted.size

    /** Every recording shown now, in the list's order. */
    fun selectAll() {
        selection = months.flatMap { month -> month.rows.map { it.key } }.toSet()
    }

    /** Every selected recording is a favourite: the bar's button takes the hearts off. */
    val selectionAllFavourite: Boolean get() = selection.isNotEmpty() && selection.all { item(it)?.favourite == true }

    fun setFavourite(keys: List<String>, on: Boolean) {
        for (key in keys) item(key)?.takeIf { it.favourite != on }?.let { library.setFavourite(it, on) }
    }

    private fun row(item: ItemV2) = IosRecordingRow(
        key = item.id.toHex(),
        name = library.label(item),
        dateText = library.recordedAt(item),
        lengthText = if (item.durationMs > 0) AudioDays.duration(item.durationMs) else "",
        durationMs = item.durationMs,
        favourite = item.favourite,
        hasTimer = item.hasTimer,
        note = item.caption,
    )

    /** How many recordings there are, before the search. */
    val count: Int get() = library.count
    val favouritesOnly: Boolean get() = library.favouritesOnly

    fun setFavouritesOnly(on: Boolean) = library.setFavouritesOnly(on)

    fun setSearch(text: String) = library.setSearch(ItemSearch.terms(text))

    private fun item(key: String): ItemV2? = if (closed || vault.isLocked) null else vault.items.firstOrNull { it.id.toHex() == key }

    /**
     * Show Text (2026-12-25): what speech to text saved for the recording, to read and copy; null once it is gone or
     * locked. Swift closes it.
     */
    fun openTranscript(key: String): IosShownText? {
        val item = item(key) ?: return null
        return IosShownText(host, vault, item, recording = true, name = library.label(item))
    }

    /** For [openSearch]; null once locked. */
    internal fun openSearch(): IosSearch? = if (closed || vault.isLocked) null else IosSearch(host, vault)

    /** The words beside the player of recording [key]; null once it is gone or locked. Swift closes it. */
    fun openTranscriptPage(key: String): IosTranscriptPage? = item(key)?.let { IosTranscriptPage(host, vault, it, library.label(it)) }

    /** Speech to text is in this build: recordings offer Show Text. */
    val showsText: Boolean get() = host.speechAvailable

    /** A recording's row as it is now, for its player; null once it is gone. */
    fun recording(key: String): IosRecordingRow? = item(key)?.let(::row)

    fun waveform(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(pictures, item(key)?.id, onReady)

    fun setFavourite(key: String, on: Boolean) {
        item(key)?.let { library.setFavourite(it, on) }
    }

    fun rename(key: String, name: String) {
        item(key)?.let { library.rename(it, name) }
    }

    /** The name the owner gave it, for the rename field; empty for the automatic one. */
    fun givenName(key: String): String = item(key)?.originalName.orEmpty()

    /** The recording's Details are up: what is typed there is saved as the sheet closes, or first of all at a lock. Null: it is gone. */
    fun openDetails(key: String): TypedDetails? = item(key)?.let { recording ->
        host.openDetails.openNote(vault, recording.id, changed = ::refresh) { text -> item(key)?.let { library.setNote(it, text) } }
    }

    fun facts(key: String): List<IosFact> {
        val item = item(key) ?: return emptyList()
        return detailFacts(item).filter { it.label != "Note" && it.label != "Name" }.map { IosFact(it.label, it.value) }
    }

    val problem: String?
        get() = when {
            library.changeFailed -> "This recording could not be changed. Try again."
            library.renameFailed -> "The recording could not be renamed. Try again."
            else -> null
        }

    fun dismissProblem() {
        library.dismissChangeFailed()
        library.dismissRenameFailed()
    }

    fun addSounds() = adding.pick { adding.import.start(it) }

    /** The sound of recording [key] for the player, from memory; null if it is gone. Swift closes it. */
    fun sound(key: String): IosSound? = item(key)?.let { host.newSwiftSound(vault, it) }

    /** A new recorder; null once locked. Swift starts it and closes it. */
    fun openRecorder(): IosRecorder? = if (closed || vault.isLocked) null else IosRecorder(host, vault, ::refresh)

    /** The shortcut or "Start here" asked for a new recording: true once. */
    fun takeRecordRequest(): Boolean {
        if (host.firstActionNow != com.cairnlabs.core.ui.FirstAction.RECORD) return false
        host.firstActionTaken()
        return true
    }

    /** The list keeps what it last read, so it makes way for a new one: on a locked vault that is empty. */
    private fun atLock() {
        close()
        madeFor = null
        made = emptyList()
        selection = emptySet()
        pictures.locked()
        library.dispose()
        library = host.newAudioLibrary(vault)
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        adding.close()
        actions.close()
        pictures.dispose()
    }
}

/**
 * The recorder (P33.12), on the shared `AudioRecorderModel`: the sound is encrypted as it comes and never a file. Closing
 * the screen while it records saves it; only [discard] throws it away, after the question. Main thread.
 */
class IosRecorder internal constructor(host: IosAppHost, vault: UnlockedVaultV2, onSaved: () -> Unit) {
    private val area = vault.area
    private val lastWord = RecorderLastWord { host.nav.sayLate(area, it) }
    private val model: com.cairnlabs.core.audio.AudioRecorderModel = host.newAudioRecorder(
        vault,
        onSaved = {
            saved()
            onSaved()
        },
        onLost = { host.nav.sayLate(area, recorderProblemText(RecorderProblem.LOCKED)) },
    )
    private var closed = false

    /** The microphone stops inside the lock, and the name and the note typed for the recording go. */
    private val unlisten: () -> Unit = host.addLockListener {
        close()
        model.changeName("")
        model.changeNote("")
    }

    private fun saved() = lastWord.saved(model.problem)

    fun watched(): Any? {
        model.status
        model.elapsedMs
        model.recentLevels
        model.problem
        model.savedCount
        model.name
        model.note
        model.favourite
        return null
    }

    fun start() {
        if (!closed) model.start()
    }

    /** 0 not recording, 1 recording, 2 paused, 3 saving. */
    val status: Int get() = model.status.ordinal
    val statusText: String? get() = com.cairnlabs.core.ui.recorderStatusLine(model.status)
    val active: Boolean get() = model.active
    val timeText: String get() = AudioDays.duration(model.elapsedMs)
    val levels: List<Float> get() = model.recentLevels

    /** Goes up when one is saved: the screen closes. */
    val savedCount: Int get() = model.savedCount
    val name: String get() = model.name
    val note: String get() = model.note
    val favourite: Boolean get() = model.favourite

    fun changeName(text: String) {
        if (!closed) model.changeName(text)
    }

    fun changeNote(text: String) {
        if (!closed) model.changeNote(text)
    }

    fun changeFavourite(on: Boolean) = model.changeFavourite(on)

    fun pause() = if (model.status == RecorderStatus.PAUSED) model.resume() else model.pause()

    fun stop() = model.stop()

    fun discard() = model.discard()

    val problem: String? get() = model.problem?.let(::recorderProblemText)

    /** The microphone is off for Cairn: "Open Settings" helps. */
    val needsPermission: Boolean get() = model.problem == RecorderProblem.NO_PERMISSION

    /** The screen is gone: a recording still going is saved. */
    fun close() {
        if (closed) return
        closed = true
        unlisten()
        lastWord.closed(model.problem)
        model.release()
    }
}

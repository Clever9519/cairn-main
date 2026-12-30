package com.cairnlabs.core.imports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.limits.LimitKind

/** How one picked item went. */
enum class ImportItemResult {
    ADDED,

    /** Its first bytes are not a photo or video the app knows (spec §7.4's list). */
    NOT_MEDIA,

    /** It could not be read or stored; the rest carry on. */
    FAILED,

    /**
     * Its location could not be removed (P6.2b decision 3): the file would not
     * parse, its metadata was too large, or it changed while being read. It is
     * not added.
     */
    LOCATION_NOT_REMOVED,

    /** P35.30: what was handed over is not the file that was picked ([isNotThePicked]). It is not added. */
    ANOTHER_FILE,

    /** Not added: the free limit of its kind is reached (Phase 11 §4.2). The original is untouched. */
    OVER_PHOTO_LIMIT,
    OVER_VIDEO_LIMIT,
    OVER_FILE_LIMIT,
}

/** What the photo picker gave back (P6.2). */
sealed interface PickResult {
    /** Opaque handles (on Android, content URIs) for [ImportModel.start]. */
    class Picked(val items: List<Any>) : PickResult

    data object Cancelled : PickResult

    /** The vault locked while the picker was open (rule 5's 60 s ran out): pick again after unlocking. */
    data object Locked : PickResult
}

/**
 * Importing picked photos and videos into the vault (P6.2), one at a time on
 * [worker], with progress for the screen. Public calls on the main thread.
 *
 * - **The idle lock pauses** while it runs ([holdIdle], decision 4); leaving
 *   the app still locks the vault at once (rule 5), and the import then stops
 *   at its next item, keeping what was already added.
 * - **Cancel** stops after the item in progress.
 * - **One bad item does not stop the rest**; the summary counts them.
 */
class ImportModel(
    private val vault: UnlockedVaultV2,
    /** Worker thread. Throws only if the vault locked. */
    private val importOne: (UnlockedVaultV2, Any) -> ImportItemResult,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Pauses the idle lock; returns the function that resumes it. */
    private val holdIdle: () -> (() -> Unit),
    /** Main thread: an item was added, so the gallery should refresh. */
    private val onAdded: () -> Unit,
    /** The items came from another app's share, so the summary says where the originals stay. */
    val fromOtherApp: Boolean = false,
    /** The items are sound files from the system's file picker (the Audio tab), so their originals are not "in your gallery". */
    val soundFiles: Boolean = false,
) {
    var running by mutableStateOf(false)
        private set
    var total by mutableIntStateOf(0)
        private set
    var processed by mutableIntStateOf(0)
        private set
    var added by mutableIntStateOf(0)
        private set
    var notMedia by mutableIntStateOf(0)
        private set
    var failed by mutableIntStateOf(0)
        private set
    var locationNotRemoved by mutableIntStateOf(0)
        private set
    var anotherFile by mutableIntStateOf(0)
        private set

    /** Items left out at each free limit, with the others of the batch carrying on. */
    var overLimit by mutableStateOf<Map<LimitKind, Int>>(emptyMap())
        private set

    /** The handles whose result was [ImportItemResult.ADDED], in order (P16.5: the originals that may be deleted). */
    var addedHandles by mutableStateOf<List<Any>>(emptyList())
        private set

    /** The vault locked part-way; what was added stays. */
    var stoppedByLock by mutableStateOf(false)
        private set
    var cancelled by mutableStateOf(false)
        private set

    /** A summary is waiting to be read. */
    var finished by mutableStateOf(false)
        private set

    /** P21.14 F9: this run's card has not been brought into view yet. */
    var unseen by mutableStateOf(false)
        private set

    @kotlin.concurrent.Volatile
    private var cancelRequested = false

    fun start(picked: List<Any>) {
        if (running || picked.isEmpty()) return
        running = true
        unseen = true
        finished = false
        total = picked.size
        processed = 0
        added = 0
        notMedia = 0
        failed = 0
        locationNotRemoved = 0
        anotherFile = 0
        overLimit = emptyMap()
        addedHandles = emptyList()
        stoppedByLock = false
        cancelled = false
        cancelRequested = false
        val release = holdIdle()
        worker {
            var locked = false
            for (item in picked) {
                if (cancelRequested) break
                if (vault.isLocked) {
                    locked = true
                    break
                }
                val result = try {
                    importOne(vault, item)
                } catch (e: Exception) {
                    if (vault.isLocked) {
                        locked = true
                        break
                    }
                    ImportItemResult.FAILED
                }
                main {
                    processed++
                    when (result) {
                        ImportItemResult.ADDED -> {
                            added++
                            addedHandles = addedHandles + item
                            onAdded()
                        }
                        ImportItemResult.NOT_MEDIA -> notMedia++
                        ImportItemResult.FAILED -> failed++
                        ImportItemResult.LOCATION_NOT_REMOVED -> locationNotRemoved++
                        ImportItemResult.ANOTHER_FILE -> anotherFile++
                        ImportItemResult.OVER_PHOTO_LIMIT -> leftOut(LimitKind.PHOTOS)
                        ImportItemResult.OVER_VIDEO_LIMIT -> leftOut(LimitKind.VIDEOS)
                        ImportItemResult.OVER_FILE_LIMIT -> leftOut(LimitKind.FILES)
                    }
                }
            }
            val wasCancelled = cancelRequested
            main {
                running = false
                stoppedByLock = locked
                cancelled = wasCancelled
                finished = true
                release()
            }
        }
    }

    private fun leftOut(kind: LimitKind) {
        overLimit = overLimit + (kind to (overLimit[kind] ?: 0) + 1)
    }

    /** Stops after the item in progress. */
    fun cancel() {
        if (running) cancelRequested = true
    }

    /** The screen has scrolled to this run's card. */
    fun seen() {
        unseen = false
    }

    /** The summary has been read. */
    fun dismiss() {
        finished = false
        unseen = false
    }
}

/**
 * Which import a screen shows and whether another may start (P16.5): one at
 * a time across all of them. The imports are the photo picker's, the one for
 * items another app shared in, and the Files tab's.
 */
object ImportActivity {
    /** The first of [imports] that is running, else the last with a summary waiting, else null. */
    fun shown(vararg imports: ImportModel): ImportModel? =
        imports.firstOrNull { it.running } ?: imports.lastOrNull { it.finished }

    /** False while any of [imports] is running. */
    fun canStart(vararg imports: ImportModel): Boolean = imports.none { it.running }
}

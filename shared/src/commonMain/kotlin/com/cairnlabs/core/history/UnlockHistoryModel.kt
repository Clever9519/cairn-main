package com.cairnlabs.core.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailSource

/** The words of Settings, Protection, "Unlock history" (P17.5, plan E4): the same in every area (THREAT_MODEL T5). */
object HistoryText {
    const val ROW_TITLE = "Unlock history"
    const val SWITCH_TITLE = "Record unlocks and wrong guesses"
    const val SWITCH_DETAIL =
        "Notes each wrong pattern or PIN and each unlock, with the date and time, and keeps the latest ${HistoryCodec.MAX_EVENTS}. " +
            "It is shown only here, after you unlock."

    /** What the page says it does not do. */
    val LIMITS get() = listOf(
        "A wrong guess is noted while the vault is locked and added here at your next unlock.",
        "${com.cairnlabs.core.unlock.BiometricWords.now.capital} misses are not noted: ${com.cairnlabs.core.unlock.BiometricWords.now.system} handles those.",
        "Clearing the history leaves no mark.",
        "Anyone with a copy of the app's files can see that this switch is on, though not what it has noted.",
    )
    const val EMPTY_ON = "Nothing noted yet."
    const val EMPTY_OFF = "Nothing is noted while this is off."
    const val OFF_BUT_KEPT = "This is off, so nothing new is noted. The entries below stay until you clear them."
    const val CLEAR = "Clear history"
    const val CLEAR_TITLE = "Clear the history?"
    const val CLEAR_BODY = "This deletes every entry for good. It can't be undone."
    const val CLEARED = "History cleared."
    const val COULD_NOT_CLEAR = "The history could not be cleared."

    /** A photo the front camera took at this try (P17.4): it is in Photos too. */
    const val PHOTO_TAKEN = "Photo taken at this try"

    /** The Settings row's detail line. */
    fun rowDetail(on: Boolean): String =
        if (on) "On. Wrong guesses and unlocks are noted here." else "Off. Wrong guesses and unlocks are not noted."

    fun kindLabel(kind: HistoryKind): String = when (kind) {
        HistoryKind.WRONG_GUESS -> "Wrong pattern or PIN"
        HistoryKind.UNLOCK -> "Unlocked"
    }

    /** "3 entries", "1 entry". */
    fun count(n: Int): String = if (n == 1) "1 entry" else "$n entries"
}

/**
 * The history page's list (P17.5): this area's history item read on [worker], newest first, and "Clear history".
 * Public calls on the main thread; results come back through [main]. A history that cannot be read lists as empty.
 */
class UnlockHistoryModel(
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** The thumbnails of intruder photos (P17.4), from the open vault. Null where there is none (tests): rows then show no picture. */
    private val thumbnails: ThumbnailSource<ImageBitmap>? = null,
) {
    /** Null until read. */
    var events by mutableStateOf<List<HistoryEvent>?>(null)
        private set

    /** The intruder photo each wrong guess that took one links to (P17.4), as the page is read; a guess with none is not in it. */
    var photos by mutableStateOf<Map<HistoryEvent, ItemV2>>(emptyMap())
        private set

    var clearing by mutableStateOf(false)
        private set

    /** One line on screen: [HistoryText.CLEARED] or why the history could not be cleared. */
    var message by mutableStateOf<String?>(null)
        private set

    @kotlin.concurrent.Volatile
    private var disposed = false

    fun load() {
        worker {
            val read = if (vault.isLocked) null else runCatching { UnlockHistory.read(vault) }.getOrDefault(emptyList())
            val linked = if (read == null) emptyMap() else runCatching { UnlockHistory.linkedPhotos(vault, read) }.getOrDefault(emptyMap())
            main {
                if (read != null && !disposed) {
                    photos = linked
                    events = read
                }
            }
        }
    }

    /**
     * A leased thumbnail of intruder photo [id] for a row on screen (P17.4), as the gallery's tiles do: the lease is
     * given to [onReady] on the main thread (null if there is none), and the returned function cancels a load not yet
     * delivered. A lock wipes the thumbnails at once.
     */
    fun requestThumbnail(id: ObjectId, onReady: (ThumbnailLease<ImageBitmap>?) -> Unit): () -> Unit {
        val cancelled = CancelFlag()
        val source = thumbnails ?: run {
            main { onReady(null) }
            return {}
        }
        worker {
            if (cancelled.set || vault.isLocked) return@worker
            val lease = runCatching { source.lease(id) }.getOrNull()
            main { if (cancelled.set || disposed) lease?.close() else onReady(lease) }
        }
        return { cancelled.set = true }
    }

    fun clear() {
        if (clearing) return
        clearing = true
        message = null
        worker {
            val ok = !vault.isLocked && runCatching { UnlockHistory.clear(vault); true }.getOrDefault(false)
            main {
                clearing = false
                if (disposed) return@main
                if (ok) {
                    events = emptyList()
                    photos = emptyMap()
                    message = HistoryText.CLEARED
                } else {
                    message = HistoryText.COULD_NOT_CLEAR
                }
            }
        }
    }

    fun dismissMessage() {
        message = null
    }

    fun dispose() {
        disposed = true
        thumbnails?.close()
    }
}

/** Written on the main thread, read on the worker (P17.4 review M6). */
private class CancelFlag {
    @kotlin.concurrent.Volatile
    var set = false
}

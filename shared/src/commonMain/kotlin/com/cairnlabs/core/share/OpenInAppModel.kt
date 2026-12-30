package com.cairnlabs.core.share

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.holdViewCopies
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.files.outgoingMime
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.VaultFileSystem

/**
 * Opens one file from the vault in another app (P16.5), the single-file,
 * `ACTION_VIEW` sibling of [ShareModel]. The screen has already asked ("Open
 * in another app?"). The file is decrypted, as it is stored, into one temp
 * copy at `share/<random>/<its safe name>`, and [ShareLauncher.view] hands
 * that app a read-only grant to it under rule 5's open-in-app grace (60 s).
 *
 * The copy and its folder are deleted, and every grant revoked, when that app
 * is done (as the launcher's [LaunchWatch] decides: back in the vault after
 * leaving it, a new open, or the 60 s run out), when no app takes it
 * ([noApp]), and on a lock ([onLocked]; the app's lock listener and
 * `Housekeeping` also sweep `share/`, and a sweep at launch covers a process
 * death). Opening another file while one is open replaces it.
 *
 * Public calls on the main thread; the copy on [worker], results on [main].
 */
class OpenInAppModel(
    private val vault: UnlockedVaultV2,
    /** Rooted at `filesDir`. */
    private val files: VaultFileSystem,
    private val launcher: ShareLauncher,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Holds the idle lock while the copy is made; returns the release. */
    private val holdIdle: () -> (() -> Unit),
    private val newFolderName: () -> String = { ObjectId.random().toHex() },
) {
    /** The copy is being made. */
    var running by mutableStateOf(false)
        private set

    /** 0..1 of the copy, for a large file. */
    var progress by mutableStateOf(0f)
        private set

    /** The other app has the file now. */
    var viewing by mutableStateOf(false)
        private set

    /** No app on the phone opens this kind of file; nothing was left behind. */
    var noApp by mutableStateOf(false)
        private set

    /**
     * Why nothing opened (a fixed reason, never text from the file): the copy
     * could not be made, [STILL_OPEN], or [NOT_OPENED]; null otherwise.
     */
    var failure by mutableStateOf<String?>(null)
        private set

    /** The folder the other app may read now, deleted when it is done. Main thread. */
    private var openFolder: String? = null

    @kotlin.concurrent.Volatile
    private var disposed = false

    /** Copies [chosen] into `share/` and opens it in the app the owner chooses. One copy at a time. */
    fun open(chosen: ItemV2) {
        if (running) return
        val item = vault.asHeld(chosen)
        running = true
        noApp = false
        failure = null
        progress = 0f
        val release = holdIdle()
        // §26.14: as in [ShareModel].
        val letGo = vault.holdViewCopies(listOf(chosen.id))
        worker {
            val folder = "${VaultPaths.SHARE}/${newFolderName()}"
            val file = SharedFile("$folder/${copyNameFor(item)}", outgoingMime(item.mimeType))
            val reason = try {
                files.createDirectories(folder)
                copyAsStored(vault, files, item, file.path, stop = { disposed }) { percent -> main { progress = percent / 100f } }
            } catch (e: Exception) {
                if (vault.isLocked) COPY_LOCKED else "it could not be copied"
            }
            val locked = vault.isLocked || disposed
            if (reason != null || locked) runCatching { files.deleteRecursively(folder) }
            main {
                release()
                running = false
                // Asked again here: the vault may have locked, or the screen gone, since the copy was made.
                val lockedNow = vault.isLocked || disposed
                if (reason != null || locked || lockedNow) letGo?.let { worker(it) }
                when {
                    locked || reason == COPY_LOCKED -> {} // the lock ends the screen; nothing to say
                    lockedNow -> worker { runCatching { files.deleteRecursively(folder) } } // never launched after a lock
                    reason != null -> failure = reason
                    else -> view(folder, file, letGo)
                }
            }
        }
    }

    private fun view(folder: String, file: SharedFile, letGo: (() -> Unit)?) {
        // A file still open is ended by the launcher here, through its own callback.
        val started = runCatching { launcher.view(file) { letGo?.let { worker(it) }; done(folder) } }.getOrDefault(ViewStart.FAILED)
        if (started == ViewStart.OPENED) {
            openFolder = folder
            viewing = true
            return
        }
        // Nothing has this copy. A grant given out for what is still open stays.
        if (started != ViewStart.BUSY) launcher.revokeAll()
        worker { letGo?.invoke(); runCatching { files.deleteRecursively(folder) } }
        when (started) {
            ViewStart.NO_APP -> noApp = true
            ViewStart.BUSY -> failure = STILL_OPEN
            else -> failure = NOT_OPENED
        }
    }

    /** That app is done with [folder]: no grant is left and nothing is on disk. */
    private fun done(folder: String) {
        if (openFolder != folder) return // a lock already took it away
        openFolder = null
        viewing = false
        launcher.revokeAll()
        worker { runCatching { files.deleteRecursively(folder) } }
    }

    /** The vault locked: the other app may no longer read the copy, and it is deleted. Main thread. */
    fun onLocked() {
        openFolder?.let { done(it) }
    }

    /** Clears [noApp] and [failure] once the screen has said them. */
    fun dismiss() {
        noApp = false
        failure = null
    }

    /** The screen is gone (the vault may still be open). A copy in progress stops; one already open stays until that app returns. */
    fun dispose() {
        disposed = true
    }

    companion object {
        /** [failure] when the share sheet, or another app with a file, is still open: "Another app is still open". */
        const val STILL_OPEN = "another app is still open"

        /** [failure] when the chooser could not be started for a reason other than no app. */
        const val NOT_OPENED = "it could not be opened"
    }
}

package com.cairnlabs.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.notes.NoteEditorModel

/**
 * The Lock button in the list beside an open note, in a wide window (P36.14; Owner, 2026-12-23). A tap covers everything
 * in the next frame ([up]: the app then draws [LockCover] and nothing else), the note is saved on the vault's worker, and
 * the vault locks when that has ended, or after [CAP_MS], whatever the save did. With nothing to save it is today's lock.
 *
 * It adds no way to stay open: every other lock (leaving the app, idle, a shake, lockdown) runs as ever while the cover is
 * up, and [locked], called by every lock, ends it. Main thread.
 */
@Stable
internal class LockBeside(
    private val lock: () -> Unit,
    /** Runs a block on the main thread after that many milliseconds. */
    private val after: (Long, () -> Unit) -> Unit,
) {
    private var note by mutableStateOf<NoteEditorModel?>(null)

    /** The cover is up and the vault is about to lock. */
    val up: Boolean get() = note != null

    fun tap(open: NoteEditorModel?) {
        if (up) return
        if (open == null || !open.unsaved) {
            lock()
            return
        }
        note = open
        // Only for this note's lock: a save that ends late must not lock a vault that was opened again since.
        val now = { if (note === open) lock() }
        after(CAP_MS, now)
        open.saveForLock(now)
    }

    /** Inside every lock: the cover's work is done, and the note's text goes with the vault. */
    fun locked() {
        val open = note ?: return
        note = null
        open.clear()
    }

    companion object {
        /** The longest the vault stays open behind the cover. */
        const val CAP_MS = 1_000L
    }
}

/** The app's [LockBeside]; null where there is none (tests, previews). */
internal val LocalLockBeside = staticCompositionLocalOf<LockBeside?> { null }

/**
 * What is on screen from the tap to the lock: the lock screen's plain ground, in place of everything else, so no page,
 * dialog, menu or keyboard is left to read or tap. Back does nothing.
 */
@Composable
internal fun LockCover(host: AppHost) {
    DisposableEffect(host) {
        host.setBackHandler { }
        onDispose { host.setBackHandler(null) }
    }
    Box(Modifier.fillMaxSize())
}

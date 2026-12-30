package com.cairnlabs.core.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.holdViewCopies
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink

/** How exporting one file ended (P16.5). */
enum class ExportOutcome {
    /** Every byte was written where the owner chose. */
    SAVED,

    /** The owner cancelled the picker, or stopped the export. */
    CANCELLED,

    /** The destination could not be opened or written, or the file could not be read. */
    FAILED,

    /** The vault locked first; the export stopped there. */
    LOCKED,
}

/**
 * Exporting one file (P16.5): its content, exactly as stored, streamed from the
 * vault chunk by chunk into the document the owner chose in the system "save
 * as" picker. No copy is made on the phone; nothing decrypted touches the
 * app's own storage.
 *
 * The picker and what happens to an unfinished document are the host's
 * (`AppHost.exportFile`): it opens the picker under rule 5's file-picker grace
 * and deletes the document after any outcome but [ExportOutcome.SAVED]. This
 * holds the order, the progress and the outcome.
 *
 * Main thread, except what runs through [worker].
 */
class FileExportModel(
    private val vault: UnlockedVaultV2,
    /**
     * Opens the chosen destination for [ItemV2]; null when there is none
     * (the picker was cancelled). Worker. A sink that is also [AutoCloseable]
     * is closed when the export ends, whatever the outcome; its close must
     * flush what was written.
     */
    private val open: (ItemV2) -> ByteSink?,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Pauses the idle lock while it writes; returns its release. */
    private val holdIdle: () -> (() -> Unit) = { {} },
) {
    var running by mutableStateOf(false)
        private set

    /** 0..1 of the file written. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** How the last export ended; null before the first and while one runs. */
    var outcome by mutableStateOf<ExportOutcome?>(null)
        private set

    @kotlin.concurrent.Volatile
    private var cancelled = false

    /** Writes [item] to the destination [open] gives; [onDone] runs on the main thread with how it ended. */
    fun export(item: ItemV2, onDone: (ExportOutcome) -> Unit = {}) {
        if (running) return
        if (vault.isLocked) {
            outcome = ExportOutcome.LOCKED
            onDone(ExportOutcome.LOCKED)
            return
        }
        running = true
        cancelled = false
        outcome = null
        progress = 0f
        val release = holdIdle()
        // §26.14: what is only looked at stays until it is written, also when its page closes meanwhile.
        val letGo = vault.holdViewCopies(listOf(item.id))
        worker {
            val result = write(item)
            letGo?.invoke()
            main {
                release()
                running = false
                if (result == ExportOutcome.SAVED) progress = 1f
                outcome = result
                onDone(result)
            }
        }
    }

    /** Stop: the export ends at its next chunk, as [ExportOutcome.CANCELLED]. */
    fun cancel() {
        if (running) cancelled = true
    }

    /** Worker. */
    private fun write(item: ItemV2): ExportOutcome {
        val sink = try {
            open(item) ?: return ExportOutcome.CANCELLED
        } catch (e: Exception) {
            return if (vault.isLocked) ExportOutcome.LOCKED else ExportOutcome.FAILED
        }
        return try {
            vault.openItem(item.id).use { opened ->
                val size = item.plaintextSize.coerceAtLeast(1)
                var written = 0L
                var shown = -1
                opened.reader.readAll { bytes, offset, length ->
                    if (cancelled || vault.isLocked) throw Stopped()
                    sink.write(bytes, offset, length)
                    written += length
                    // Told to the screen once per whole percent, not once per 64 KiB.
                    val percent = (written * 100 / size).toInt().coerceIn(0, 99)
                    if (percent != shown) {
                        shown = percent
                        main { if (running) progress = percent / 100f }
                    }
                }
            }
            (sink as? AutoCloseable)?.close()
            ExportOutcome.SAVED
        } catch (e: Exception) {
            runCatching { (sink as? AutoCloseable)?.close() }
            when {
                vault.isLocked -> ExportOutcome.LOCKED
                cancelled -> ExportOutcome.CANCELLED
                else -> ExportOutcome.FAILED
            }
        }
    }

    private class Stopped : Exception()
}

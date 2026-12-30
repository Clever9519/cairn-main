package com.cairnlabs.core.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.verifyBackup
import com.cairnlabs.core.io.FileSource

/** How "Check a Backup" ended. */
enum class CheckResult {
    /** A whole, unchanged backup. */
    WHOLE,

    /** Not a backup, or one that is cut short or changed. */
    NOT_WHOLE,

    /** The file could not be read to its end. */
    NOT_READ,
}

/**
 * "Check a Backup" (P33.14a): the owner picks a `.vault` file and the app reads it through ([verifyBackup]). It needs no
 * key and opens nothing, so it can prove that the file is whole, not which 12 words open it. Nothing is written.
 *
 * Main thread, except what runs through [worker], a queue of its own: a large file must not keep the vault waiting.
 */
class BackupCheckModel(
    /** Opens the file picker; null when the owner cancelled or the vault locked. */
    private val pick: (onPicked: (PickedBackup?) -> Unit) -> Unit,
    /** Lets go of what [pick] gave, on the worker. */
    private val release: (PickedBackup) -> Unit,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** The vault locked: the check ends and says nothing. */
    private val isLocked: () -> Boolean,
    private val holdIdle: () -> (() -> Unit) = { {} },
) {
    var running by mutableStateOf(false)
        private set

    /** 0..1 while [running]. A v1 backup is read a second time from the start. */
    var progress by mutableFloatStateOf(0f)
        private set

    var result by mutableStateOf<CheckResult?>(null)
        private set

    private var picking = false

    @kotlin.concurrent.Volatile
    private var stopRequested = false

    fun start() {
        if (running || picking) return
        result = null
        stopRequested = false
        picking = true
        pick { picked ->
            picking = false
            if (picked != null) check(picked)
        }
    }

    fun stop() {
        if (running) stopRequested = true
    }

    fun dismiss() {
        result = null
    }

    private fun check(picked: PickedBackup) {
        running = true
        progress = 0f
        val resumeIdle = holdIdle()
        worker {
            val outcome = try {
                (picked.openRandomAccess() ?: throw CheckStopped()).use { if (verifyBackup(watched(it))) CheckResult.WHOLE else CheckResult.NOT_WHOLE }
            } catch (e: Exception) {
                CheckResult.NOT_READ // no exception text: it could name the file
            }
            runCatching { release(picked) }
            val silent = stopRequested || isLocked()
            main {
                resumeIdle()
                running = false
                result = if (silent) null else outcome
            }
        }
    }

    private fun watched(file: FileSource) = object : FileSource {
        private var lastPercent = -1
        override val size: Long get() = file.size

        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            if (stopRequested || isLocked()) throw CheckStopped()
            file.readFully(position, into, offset, length)
            val percent = if (size > 0) ((position + length) * 100 / size).toInt() else 100
            if (percent != lastPercent) {
                lastPercent = percent
                main { if (running) progress = percent / 100f }
            }
        }

        override fun close() {}
    }

    private class CheckStopped : Exception("stopped")
}

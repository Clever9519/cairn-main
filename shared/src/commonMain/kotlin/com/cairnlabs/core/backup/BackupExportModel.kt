package com.cairnlabs.core.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.engine.verifyBackup
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.FileSource

/** Where an export is. */
enum class ExportStep {
    /** Nothing running; [BackupExportModel.result] holds the last run's outcome, if any. */
    IDLE,

    /** The system file picker is open. */
    CHOOSING,

    /** The backup is being written; [BackupExportModel.progress] moves. */
    WRITING,

    /** The written file is being read back and checked. */
    CHECKING,
}

/** How an export ended. */
enum class ExportResult {
    /** Written, read back, and its hash matched. */
    SAVED_AND_CHECKED,

    /** Written, but it could not be read back: the provider does not allow it, or the vault locked first. */
    SAVED_NOT_CHECKED,

    /** Stopped by the owner (Stop or Back). */
    STOPPED,

    /** Stopped because the vault locked while it was being written. */
    LOCKED,

    /** Writing failed: storage, the provider, or a vault file that is missing or changed. */
    FAILED,

    /** It was written but did not read back as a whole backup. It is not one. */
    NOT_VERIFIED,
}

/**
 * Backup export (P10.1; docs/OVERNIGHT_PLAN.md decisions 3 and 4; Android dropped its page in P21.31, the iPhone uses it from P33.14a), as a state
 * machine the JVM tests drive. The engine does the work
 * ([UnlockedVaultV2.exportBackup], [verifyBackup]); this owns the order, the
 * stopping and what is said.
 *
 * - **The picker** opens under rule 5's file-picker grace, which the host
 *   takes and releases; it covers the picker only, not the export.
 * - **Writing** runs on [worker] with the idle lock held and the screen kept
 *   on. The engine needs no key to copy encrypted containers, so it would
 *   carry on after a lock; every write therefore checks first and stops.
 * - **A stopped or failed export** tries to delete the unfinished document
 *   and records whether that worked ([partialDeleted]).
 * - **The check** reads the file back. A provider that cannot be read back
 *   gives [ExportResult.SAVED_NOT_CHECKED]. A lock during the check stops it
 *   with the same result, so the lock's temp-file sweeps are not held up.
 * - **When the vault locked meanwhile** the screen is gone, so the outcome
 *   is also handed to [onLockedOutcome], which shows it after the next unlock.
 *
 * Main thread, except what runs through [worker].
 */
class BackupExportModel(
    private val vault: UnlockedVaultV2,
    /** Opens the picker with a suggested name; null when the owner cancelled or the vault locked. */
    private val chooseDocument: (suggestedName: String, onResult: (BackupDocument?) -> Unit) -> Unit,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** `backup-YYYY-MM-DD.vault` for today, on the phone's own calendar. */
    private val suggestedName: () -> String,
    /** Milliseconds since the epoch, recorded in the backup's header. */
    private val now: () -> Long,
    /** Pauses the idle lock; returns its release. */
    private val holdIdle: () -> (() -> Unit) = { {} },
    private val keepScreenOn: (Boolean) -> Unit = {},
    /** Told the outcome when the vault had locked by the time it was known. */
    private val onLockedOutcome: (String) -> Unit = {},
) {
    var step by mutableStateOf(ExportStep.IDLE)
        private set

    /** 0..1 while [ExportStep.WRITING]. */
    var progress by mutableFloatStateOf(0f)
        private set

    var result by mutableStateOf<ExportResult?>(null)
        private set

    /**
     * After a result that leaves no backup: true if the unfinished document
     * was deleted, false if it could not be and the owner must delete it,
     * null when there was nothing to delete.
     */
    var partialDeleted by mutableStateOf<Boolean?>(null)
        private set

    /** The saved backup's size in bytes, after a result that kept it. */
    var savedBytes by mutableStateOf(0L)
        private set

    /** The document's name as the provider shows it, for the result text. */
    var documentName by mutableStateOf("")
        private set

    val running: Boolean get() = step != ExportStep.IDLE

    @kotlin.concurrent.Volatile
    private var stopRequested = false

    /** Opens the picker, then writes and checks the backup. */
    fun start() {
        if (running) return
        result = null
        partialDeleted = null
        progress = 0f
        stopRequested = false
        step = ExportStep.CHOOSING
        chooseDocument(suggestedName()) { document ->
            if (document == null) {
                step = ExportStep.IDLE
            } else {
                write(document)
            }
        }
    }

    /** Stop or Back while it runs: the export ends at its next write and its file is deleted. */
    fun stop() {
        if (step == ExportStep.WRITING || step == ExportStep.CHECKING) stopRequested = true
    }

    /** Clears the last result from the page. */
    fun dismiss() {
        if (!running) {
            result = null
            partialDeleted = null
        }
    }

    private fun write(document: BackupDocument) {
        step = ExportStep.WRITING
        val resumeIdle = holdIdle()
        keepScreenOn(true)
        // One reading of the clock: it is both the date inside the backup and the date recorded (P10.4).
        val createdAt = now()
        // Read on the main thread, before the worker starts: the bulk of a backup is its item containers.
        val expected = runCatching {
            vault.manifest.items.sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) + ContainerV2.containerSize(ItemKind.THUMBNAIL, 0) }
        }.getOrDefault(0L).coerceAtLeast(1L)
        worker {
            var written = 0L
            var outcome: ExportResult
            var deleted: Boolean? = null
            try {
                document.openForWriting().use { out ->
                    var lastPercent = -1
                    val guarded = ByteSink { bytes, offset, length ->
                        if (stopRequested || vault.isLocked) throw ExportStopped()
                        out.write(bytes, offset, length)
                        written += length
                        val percent = (written * 100 / expected).coerceAtMost(99).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            main { if (step == ExportStep.WRITING) progress = percent / 100f }
                        }
                    }
                    vault.exportBackup(guarded, createdAt)
                    out.sync()
                }
                main { if (step == ExportStep.WRITING) { progress = 1f; step = ExportStep.CHECKING } }
                outcome = check(document)
            } catch (e: Exception) {
                outcome = when {
                    vault.isLocked -> ExportResult.LOCKED
                    stopRequested -> ExportResult.STOPPED
                    else -> ExportResult.FAILED
                }
            }
            val kept = outcome == ExportResult.SAVED_AND_CHECKED || outcome == ExportResult.SAVED_NOT_CHECKED
            // P10.4 decision 3: a saved backup, checked or not, counts. A vault that locked meanwhile records nothing.
            if (kept && !vault.isLocked) runCatching { vault.setLastBackupAt(createdAt) }
            if (!kept) {
                deleted = runCatching { document.delete() }.getOrDefault(false)
            }
            // Read last: a phone may give the file its name only once it is whole, or another one than was asked for.
            val name = runCatching { document.name }.getOrDefault("")
            val locked = vault.isLocked
            main {
                keepScreenOn(false)
                resumeIdle()
                documentName = name
                savedBytes = written
                partialDeleted = deleted
                result = outcome
                step = ExportStep.IDLE
                if (locked) onLockedOutcome(exportResultText(outcome, deleted, name))
            }
        }
    }

    /** Reads the document back. Worker thread. */
    private fun check(document: BackupDocument): ExportResult {
        val source = runCatching { document.openForReading() }.getOrNull() ?: return ExportResult.SAVED_NOT_CHECKED
        return try {
            source.use { file ->
                val stoppable = object : FileSource {
                    override val size: Long get() = file.size
                    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                        if (stopRequested || vault.isLocked) throw ExportStopped()
                        file.readFully(position, into, offset, length)
                    }

                    override fun close() {}
                }
                if (verifyBackup(stoppable)) ExportResult.SAVED_AND_CHECKED else ExportResult.NOT_VERIFIED
            }
        } catch (e: ExportStopped) {
            // The file is whole as far as writing went; only the check was cut short.
            ExportResult.SAVED_NOT_CHECKED
        } catch (e: Exception) {
            // It opened but would not read through: the provider's limit, not proof of a bad file.
            ExportResult.SAVED_NOT_CHECKED
        }
    }

    private class ExportStopped : Exception("stopped")
}

/**
 * What to say about a finished export. [partialDeleted] as in
 * [BackupExportModel.partialDeleted]; [name] is the document's name, used
 * when the owner has to find and delete it.
 */
fun exportResultText(result: ExportResult, partialDeleted: Boolean?, name: String): String {
    val file = if (name.isBlank()) "the unfinished file" else "\"$name\""
    val leftover = when (partialDeleted) {
        true -> " The unfinished file was deleted."
        false -> " The unfinished file could not be deleted: delete $file yourself. It is not a backup and cannot be restored from."
        null -> ""
    }
    return when (result) {
        ExportResult.SAVED_AND_CHECKED -> "Backup saved and checked."
        ExportResult.SAVED_NOT_CHECKED ->
            "Backup saved, but not checked: it could not be read back from where it was saved, or the vault locked first."
        ExportResult.STOPPED -> "The backup was stopped.$leftover"
        ExportResult.LOCKED -> "The backup was stopped because the vault locked.$leftover"
        ExportResult.FAILED -> "The backup could not be written.$leftover"
        ExportResult.NOT_VERIFIED ->
            "The backup was written but did not read back correctly, so it is not a backup you can rely on." +
                when (partialDeleted) {
                    true -> " The file was deleted. Try again, or save it somewhere else."
                    false -> " It could not be deleted: delete $file yourself, and try again."
                    null -> ""
                }
    }
}

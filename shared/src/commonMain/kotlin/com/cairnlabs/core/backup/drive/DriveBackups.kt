package com.cairnlabs.core.backup.drive

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.format.v2.BackupSetV1

/**
 * The backups this app keeps on one Google account (P21.32), for the "Backups on Google Drive" page: listed and
 * deleted one by one. They live in the app's hidden appDataFolder, so Drive itself never shows them.
 */
interface DriveBackupsAccess {
    /** Every set folder on the account, newest first. Only Drive's metadata is read. @throws DestinationException */
    fun list(): List<DriveSetSummary>

    /** Deletes every folder named [hex] (Drive allows two of one name). Done also when there is none. @throws DestinationException */
    fun delete(hex: String)
}

/**
 * [DriveBackupsAccess] through [client], and so through the Drive gate (rule 3). Unlike the restore's list, a set
 * folder with neither `keys` nor `head` (a first upload cut off, a delete half done) is listed too, with [DriveSetSummary.lastUploadAt]
 * 0, so it can be cleared.
 */
class ClientDriveBackups(private val client: DriveClient) : DriveBackupsAccess {

    override fun list(): List<DriveSetSummary> {
        val summaries = mutableListOf<DriveSetSummary>()
        for (folder in client.listSetFolders()) {
            if (!SET_NAME.matches(folder.name)) continue
            val files = client.list(folder.id)
            summaries += DriveSetSummary(folder.name, folder.id, lastUploadOf(files), files.sumOf { it.size })
        }
        // Two folders of one name are one backup: the newest stands for it, their sizes add up.
        return summaries.groupBy { it.hex }.values
            .map { same -> same.maxWith(compareBy<DriveSetSummary>({ it.lastUploadAt }, { it.folderId })).copy(bytes = same.sumOf { it.bytes }) }
            .sortedWith(compareByDescending<DriveSetSummary> { it.lastUploadAt }.thenBy { it.hex })
    }

    override fun delete(hex: String) {
        require(SET_NAME.matches(hex)) { "not a set name" }
        for (id in client.findFolders(hex)) client.delete(id)
    }

    private companion object {
        val SET_NAME = Regex("^[0-9a-f]{32}$")
    }
}

/** What one backup on the list is to this vault. */
enum class DriveBackupKind {
    /** The backup this vault (or the area that owns the set) uploads to. Never deleted from the page. */
    THIS_VAULT,

    /** The one restored from (P10.9), kept until removed. */
    BEFORE_RESTORE,

    /** Being deleted by turning Drive backup off. Never deleted from the page either: it is already going. */
    BEING_DELETED,

    /** Anything else: another vault's, an erased one's, a test's, or another phone's. */
    OTHER,
}

class DriveBackupRow(val summary: DriveSetSummary, val kind: DriveBackupKind) {
    val canDelete: Boolean get() = kind == DriveBackupKind.BEFORE_RESTORE || kind == DriveBackupKind.OTHER
}

/**
 * The sets this vault must never delete from the page: the one it backs up into, one being deleted by turning Drive off, and
 * [held], those with items that are not on this phone (§8.4).
 */
data class OwnDriveSets(val current: String?, val beingDeleted: String?, val held: Set<String> = emptySet()) {
    val all: Set<String> get() = setOfNotNull(current, beingDeleted) + held
}

/** Why the list could not be read, or a delete did not finish. */
enum class DriveBackupsProblem { UNREACHABLE, SIGNED_OUT, FAILED }

/**
 * The "Backups on Google Drive" page (P21.32). Every call is on the main thread; [access] is used only on [worker].
 *
 * **Never deletes this vault's own backup.** [ownSets] is read on the worker right before every delete, so a set
 * this vault started meanwhile is protected too; [delete] and [deleteAllOthers] skip anything in it.
 *
 * @param beforeRestoreHex the set from before a restore, if any.
 * @param onDeleted on the worker, after [hex] was deleted: the automatic backup forgets it as the old backup.
 * @param deleteAsk the pattern or PIN, after the page's own questions and just before a delete (Owner 2026-12-27); off, nothing is asked.
 */
class DriveBackupsModel(
    private val access: DriveBackupsAccess,
    private val ownSets: () -> OwnDriveSets,
    private val beforeRestoreHex: () -> String?,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val onDeleted: (hex: String) -> Unit = {},
    val deleteAsk: com.cairnlabs.core.unlock.SecretGate = com.cairnlabs.core.unlock.SecretGate(on = false) { null },
) {
    var rows by mutableStateOf<List<DriveBackupRow>>(emptyList())
        private set

    /** True until the first list arrives, and while a list or a delete runs. */
    var busy by mutableStateOf(false)
        private set

    /** True once a list has come back at least once. */
    var loaded by mutableStateOf(false)
        private set

    var problem by mutableStateOf<DriveBackupsProblem?>(null)
        private set

    @kotlin.concurrent.Volatile
    private var disposed = false

    /** Reads the list. Ignored while busy. */
    fun load() {
        if (busy || disposed) return
        busy = true
        problem = null
        worker {
            val outcome = runCatching { readRows() }
            main { finish(outcome) }
        }
    }

    /** Deletes [hex], then reads the list again. Refused for this vault's backup, and while busy. The page asks first. */
    fun delete(hex: String) = deleteMany(listOf(hex))

    /** Deletes every backup that may be deleted, then reads the list again. The page asks first. */
    fun deleteAllOthers() = deleteMany(rows.filter { it.canDelete }.map { it.summary.hex })

    private fun deleteMany(hexes: List<String>) {
        if (!mayDelete(hexes)) return
        if (!deleteAsk.isOn) return deleteNow(hexes)
        busy = true
        problem = null
        // Not for a delete that would end in nothing: what is looked at right before it is looked at here too.
        worker {
            val outcome = runCatching { hexes.any { it !in protected() } }
            main {
                if (disposed) return@main
                busy = false
                when {
                    outcome.getOrDefault(false) -> if (!deleteAsk.before { deleteNow(hexes) }) problem = DriveBackupsProblem.FAILED
                    outcome.isFailure -> problem = DriveBackupsProblem.FAILED
                    else -> load()
                }
            }
        }
    }

    private fun mayDelete(hexes: List<String>): Boolean =
        !busy && !disposed && hexes.any { hex -> rows.any { it.summary.hex == hex && it.canDelete } }

    /** Worker. With no set known here, nothing is deleted at all: the current one could not be told from the others. */
    private fun protected(): Set<String> {
        val own = ownSets()
        if (own.current == null) throw IllegalStateException("this vault's set is not known")
        return own.all
    }

    private fun deleteNow(hexes: List<String>) {
        if (!mayDelete(hexes)) return
        busy = true
        problem = null
        worker {
            val outcome = runCatching {
                // Read here, right before deleting: never this vault's own set, whatever the list showed.
                val keep = protected()
                for (hex in hexes) {
                    if (hex in keep) continue
                    access.delete(hex)
                    runCatching { onDeleted(hex) }
                }
                readRows()
            }
            main { finish(outcome) }
        }
    }

    /** The page is gone: a late answer is dropped. */
    fun dispose() {
        disposed = true
        deleteAsk.cancel()
    }

    /** Worker. */
    private fun readRows(): List<DriveBackupRow> {
        val list = access.list()
        val own = ownSets()
        val old = beforeRestoreHex()
        return list.map { s ->
            val kind = when (s.hex) {
                own.current -> DriveBackupKind.THIS_VAULT
                own.beingDeleted -> DriveBackupKind.BEING_DELETED
                else -> if (s.hex == old) DriveBackupKind.BEFORE_RESTORE else DriveBackupKind.OTHER
            }
            DriveBackupRow(s, kind)
        }
    }

    private fun finish(outcome: Result<List<DriveBackupRow>>) {
        if (disposed) return
        busy = false
        outcome.onSuccess {
            rows = it
            loaded = true
        }.onFailure { e ->
            problem = when ((e as? DestinationException)?.problem) {
                Problem.UNREACHABLE -> DriveBackupsProblem.UNREACHABLE
                Problem.SIGNED_OUT -> DriveBackupsProblem.SIGNED_OUT
                else -> DriveBackupsProblem.FAILED
            }
        }
    }
}

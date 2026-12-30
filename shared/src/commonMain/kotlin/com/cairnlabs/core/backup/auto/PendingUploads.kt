package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.notAmong
import com.cairnlabs.core.engine.v2.notOnDrive
import com.cairnlabs.core.engine.v2.picturesHere
import com.cairnlabs.core.format.ObjectId

/** Where a backup that is on goes. With both on, [DRIVE]. */
enum class BackedUpTo { DRIVE, FOLDER }

/**
 * Cloud storage step 1c: the photos and videos of the open vault that are still to be backed up, for the symbol in the grid. With
 * Drive and a folder both on, one is backed up once it is in both.
 *
 * - **Only for the area that owns the backup.** In any other, a decoy too, [items] is always empty and nothing of the owner's
 *   backup is read.
 * - **Drive** as the Backup page counts it ([notOnDrive]).
 * - **Folder:** what its last finished list names. While the phone's own sealed list is still that one, it says so; once a newer
 *   one was sealed, the folder's own is read, once for each finished run. If neither can be read, everything counts as not backed up.
 * - Memory only, and [locked] empties it. The work is done on [worker], once for each change; [look] compares a few numbers.
 */
class PendingUploads(
    private val vault: UnlockedVaultV2,
    private val sets: BackupSets,
    private val store: AutoBackupStateStore,
    private val platform: AutoBackupPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
) {
    /** Compared on the worker, never by the screen: it can hold thousands. */
    var items by mutableStateOf<Set<ObjectId>>(emptySet(), referentialEqualityPolicy())
        private set

    /** Where the open vault's backup is, once [items] is known: null in any other area, with no backup on, and until the first look has answered. */
    var where by mutableStateOf<BackedUpTo?>(null)
        private set

    /** What the answer depends on, in numbers that grow or change with it. No id and no part of the index. */
    private data class Seen(val index: Long, val named: Int, val state: Long, val sealed: Long, val outbox: Long, val folder: Int)

    // Main thread only.
    private var seen: Seen? = null
    private var looking = false

    // Worker thread, but for [locked].
    @kotlin.concurrent.Volatile
    private var sealedList: Pair<List<Long>, BackupSets.SealedList?>? = null

    @kotlin.concurrent.Volatile
    private var inFolder: InFolder? = null

    /** The folder as it was when its own list was last asked for. */
    @kotlin.concurrent.Volatile
    private var asked: Asked? = null

    /** Grows with every answer about the folder. */
    @kotlin.concurrent.Volatile
    private var answers = 0

    /** One finished run to one folder, and the files its list names; null: it could not be read. */
    private class InFolder(val run: FinishedRun, val files: Set<ObjectId>?)
    private data class FinishedRun(val folder: String, val generation: Long, val at: Long)
    private data class Asked(val run: FinishedRun, val setId: ObjectId, val lastAttemptAt: Long)

    /** Main thread, about once a second while the grid is on screen: finds [items] again if anything changed. */
    fun look() {
        if (looking || vault.isLocked) return
        val now = Seen(vault.manifest.generation, vault.driveNamed.size, AutoBackupStateStore.changes, sets.sealedGeneration(vault), BackupSetStore.outboxChanges, answers)
        if (now == seen) return
        seen = now
        looking = true
        val shown = items
        worker {
            val found = runCatching { find() }
            val changed = found.getOrNull()?.first?.takeIf { it != shown }
            if (vault.isLocked) forget()
            main {
                looking = false
                if (vault.isLocked) return@main
                if (changed != null) items = changed
                found.onSuccess { where = it.second }
                // What shows stays, and the next look tries again.
                if (found.isFailure) seen = null
            }
        }
    }

    /** Inside the lock itself, on the main thread. */
    fun locked() {
        items = emptySet()
        where = null
        seen = null
        forget()
    }

    private fun forget() {
        sealedList = null
        inFolder = null
        asked = null
    }

    private fun find(): Pair<Set<ObjectId>, BackedUpTo?> {
        // [BackupSets.owns] is SetStatus.OWNED, from memory: another area's backup is not even looked at.
        if (!sets.owns(vault) || closedTo(vault, SetStatus.OWNED)) return emptySet<ObjectId>() to null
        val state = store.read()
        val drive = state.drive?.takeIf { !it.deleting }
        val folder = state.folder
        if (drive == null && folder == null) return emptySet<ObjectId>() to null
        val waiting = HashSet<ObjectId>()
        if (drive != null) {
            waiting += vault.notOnDrive(drive.itemsThere, drive.originalsThere) {
                // Once a sync has written there, or photos go as smaller copies, no job sends the phone's own list. An index without
                // its set then was lost, and waits for a sync to learn what is there.
                if (vault.indexWasLost || drive.synced || (drive.bySyncOnly && !drive.originalsThere)) null else sealed()?.files
            }
        }
        if (folder != null) waiting += notInFolder(folder)
        return vault.picturesHere(waiting) to if (drive != null) BackedUpTo.DRIVE else BackedUpTo.FOLDER
    }

    private fun sealed(): BackupSets.SealedList? {
        val key = listOf(sets.sealedGeneration(vault), BackupSetStore.outboxChanges)
        sealedList?.takeIf { it.first == key }?.let { return it.second }
        return sets.sealedList(vault).also { sealedList = key to it }
    }

    private fun notInFolder(folder: FolderDestinationState): Set<ObjectId> {
        val sealed = sealed()
        // No run has finished, or a repair waits for a sync: nothing counts.
        if (sealed == null || folder.lastSuccessAt == 0L) return vault.notAmong(emptySet())
        val run = FinishedRun(folder.treeUri, folder.headGenerationThere, folder.lastSuccessAt)
        val known = inFolder?.takeIf { it.run == run && it.files != null }
            ?: if (sealed.generation == run.generation && folder.lastAttemptAt == folder.lastSuccessAt) InFolder(run, sealed.files.toHashSet()).also { inFolder = it } else null
        if (known != null) return vault.notAmong(known.files.orEmpty())
        val ask = Asked(run, sealed.setId, folder.lastAttemptAt)
        if (asked != ask) {
            asked = ask
            platform.filesInFolder(vault, sealed.setId) { files ->
                worker {
                    if (asked == ask && !vault.isLocked) {
                        inFolder = InFolder(run, files)
                        answers++
                    }
                    if (vault.isLocked) forget()
                }
            }
        }
        // It cannot tell: all of them.
        if (inFolder?.run == run) return vault.notAmong(emptySet())
        // Until it answers, a moment after an unlock, what is surely not there: what the newer list lacks too, and what came since that run.
        return vault.notAmong(sealed.files.toHashSet()) + vault.manifest.items.filter { it.addedAt > run.at }.map { it.id }
    }

    companion object {
        /** How often the grid looks, in ms. */
        const val LOOK_EVERY_MS = 1_000L
    }
}

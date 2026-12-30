package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.backup.drive.DriveStorage
import com.cairnlabs.core.backup.drive.DriveStorageAccess
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync

/**
 * Step 7a: the numbers for a storage bar on the Backup page: how full the owner's Google storage is, and how much of it this vault's backup uses.
 * [com.cairnlabs.core.ui.GoogleStorage] shows it and calls [load].
 *
 * - **Two steps.** Google's own numbers come with one request and show at once; the backup's part follows, since a large backup takes many requests to count.
 * - **Only for the area whose backup this phone's is, and only while Drive backup is on** (rule 3). Any other, a decoy above all, gets nothing, and nothing is asked.
 * - Memory only, and [locked] empties it. It only reads, so it takes neither the phone's turn at Drive nor the sync's.
 *
 * Public calls on the main thread. [account]: the one that the Backup page shows Drive backup on for, "" when the owner has to choose it again; null when it shows none.
 */
class StorageBar(
    private val vault: UnlockedVaultV2,
    private val sets: BackupSets,
    private val store: AutoBackupStateStore,
    private val platform: AutoBackupPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val account: () -> String?,
) {
    private class Known(val account: String, val storage: DriveStorage)

    private var known by mutableStateOf<Known?>(null)

    /** The last numbers, also after an ask that failed ([DriveStorage.askedAt] says how old they are). Null: none yet, or not for this account or this area. */
    val storage: DriveStorage? get() = known?.takeIf { !vault.isLocked && it.account == account() }?.storage

    /** Google is being asked, or the backup counted. */
    var asking by mutableStateOf(false)
        private set

    /** Why the last [load] did not get to its end; null when it did, or is on its way. */
    var problem by mutableStateOf<DriveBackupsProblem?>(null)
        private set

    /** With [DriveBackupsProblem.UNREACHABLE]: whether the phone had a connection then, so that it was Google that did not answer. */
    var connected by mutableStateOf(true)
        private set

    /** What was counted, and how the backup stood then. One [load] at a time has it. */
    private class Counted(val account: String, val setHex: String, val items: Int, val lastSuccessAt: Long, val at: Long, val bytes: Long)

    @kotlin.concurrent.Volatile
    private var counted: Counted? = null

    /** Grows with every [load] and every lock: what an older one still says is dropped. */
    @kotlin.concurrent.Volatile
    private var round = 0

    /** When the page opens, and for "Try again". Ignored while [asking]. */
    fun load() {
        if (asking || vault.isLocked) return
        val on = account()
        problem = null
        if (on.isNullOrEmpty()) {
            // Null: Drive backup is off, or not this area's to know of. Empty: only the owner's sign-in helps.
            if (on != null) problem = DriveBackupsProblem.SIGNED_OUT
            return
        }
        asking = true
        val mine = ++round
        worker {
            try {
                val setHex = setOf(on)
                if (setHex == null) end(mine, on, null) else platform.askDriveStorage(on, goOn = { mine == round && isOn(on) }) { access ->
                    end(mine, on, if (access == null) null else ask(access, on, setHex, mine))
                }
            } catch (e: Exception) {
                end(mine, on, DriveBackupsProblem.FAILED)
            }
        }
    }

    /** Inside the lock itself, on the main thread. */
    fun locked() {
        round++
        known = null
        counted = null
        asking = false
        problem = null
    }

    private fun isOn(account: String): Boolean = !vault.isLocked && store.read().drive?.let { !it.deleting && it.account == account } == true

    /** The set of this vault on Drive, as the sync has it ([DeviceSync]); null where there is nothing for this area to see. */
    private fun setOf(account: String): String? {
        val status = sets.standing(vault)
        if (closedTo(vault, status) || !isOn(account)) return null
        return vault.activeSync?.setId?.toHex() ?: if (status == SetStatus.OWNED) sets.setIdHex() else null
    }

    /** On the thread of [AutoBackupPlatform.askDriveStorage]. Never throws; what stopped it, or null. */
    private fun ask(access: DriveStorageAccess, account: String, setHex: String, mine: Int): DriveBackupsProblem? = try {
        val drive = store.read().drive
        val at = platform.now()
        val before = counted?.takeIf { it.account == account && it.setHex == setHex }
        val google = access.quota()
        show(mine, account, DriveStorage(google, before?.bytes, at))
        val stands = before != null && before.items == drive?.itemsThere && before.lastSuccessAt == drive.lastSuccessAt && at - before.at in 0 until COUNT_AGAIN_MS
        if (!stands) {
            val bytes = access.bytesOf(setHex)
            show(mine, account, DriveStorage(google, bytes, at), Counted(account, setHex, drive?.itemsThere ?: 0, drive?.lastSuccessAt ?: 0L, at, bytes))
        }
        null
    } catch (e: Exception) {
        // Turned off or locked meanwhile: the gate refused, and that is no problem. No exception text (rule 2).
        if (mine != round || !isOn(account)) null else when ((e as? DestinationException)?.problem) {
            Problem.UNREACHABLE -> DriveBackupsProblem.UNREACHABLE
            Problem.SIGNED_OUT -> DriveBackupsProblem.SIGNED_OUT
            else -> DriveBackupsProblem.FAILED
        }
    }

    private fun show(mine: Int, account: String, storage: DriveStorage, count: Counted? = null) = main {
        if (mine != round || vault.isLocked) return@main
        known = Known(account, storage)
        if (count != null) counted = count
    }

    private fun end(mine: Int, on: String, why: DriveBackupsProblem?) {
        val had = why != DriveBackupsProblem.UNREACHABLE || runCatching { platform.conditions().connected }.getOrDefault(true)
        main {
            if (mine != round) return@main
            asking = false
            connected = had
            if (account() == on) problem = why
        }
    }

    companion object {
        /** A count holds this long while the backup stands as it did; other phones' files show after it. */
        const val COUNT_AGAIN_MS = 10 * 60_000L
    }
}

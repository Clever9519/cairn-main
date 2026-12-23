@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.io.VaultFileSystem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * How often the automatic backup runs. [NEVER] keeps the destination set up but does not run by itself.
 * [AFTER_CHANGES] (P29.2) runs soon after a lock that sealed new or changed items, with a daily run
 * that tries again whatever failed. `days` is the stored value (-1 for After changes); [MONTHLY] is no
 * longer offered but still read.
 */
enum class BackupInterval(val days: Int) {
    DAILY(1), WEEKLY(7), MONTHLY(30), NEVER(0), AFTER_CHANGES(-1);

    /** The days between scheduled runs, or null when nothing runs on a schedule ([NEVER]). After changes keeps a daily one. */
    val scheduledDays: Int?
        get() = when (this) {
            NEVER -> null
            AFTER_CHANGES -> 1
            else -> days
        }
}

/**
 * Where the automatic backup stands with the folder the user chose (P10.7).
 * Holds no key and no secret: the folder's address and a name to show, how far
 * the copy there has got, and when it last worked or failed.
 *
 * @property treeUri the folder as the system's folder picker gave it.
 * @property label the folder's name to show, as the picker reported it.
 * @property headGenerationThere the head generation last put in the folder, 0 if none.
 * @property itemsThere how many items the copy there held after the last success.
 * @property lastSuccessAt milliseconds since the epoch, 0 if never.
 * @property lastAttemptAt milliseconds since the epoch, 0 if never.
 * @property lastProblem why the last attempt failed, null if it did not.
 * @property problemSince when the problem that is still going on was first recorded, 0 if none (P10.9 decision 7).
 */
data class FolderDestinationState(
    val treeUri: String,
    val label: String,
    val headGenerationThere: Long = 0,
    val itemsThere: Int = 0,
    val lastSuccessAt: Long = 0,
    val lastAttemptAt: Long = 0,
    val lastProblem: Problem? = null,
    val problemSince: Long = 0,
)

/** The two places the automatic backup can copy to (P10.8). */
enum class DestinationKind { FOLDER, DRIVE }

/**
 * An upload to Drive that a stopped job left half done (P10.8 decision 7).
 *
 * @property name the Drive file name being uploaded.
 * @property sessionUri Drive's resumable-session address. It is not a key, but it is never logged.
 * @property total the size of the file being uploaded, in bytes.
 */
data class PendingUpload(val name: String, val sessionUri: String, val total: Long)

/**
 * Where the automatic backup stands with Google Drive (P10.8). Holds no key and
 * no token: the access token lives in memory for one run and never gets here
 * (rule 2).
 *
 * @property account the Google account's email, in the clear, in app-private storage. Empty (P35.16): the owner has to
 *   choose it again, and until then nothing is asked of Google ([AutoBackupStateStore.keepJoinedDrive]).
 * @property itemsThere how many items the copy there held after the last success.
 * @property lastSuccessAt milliseconds since the epoch, 0 if never.
 * @property lastAttemptAt milliseconds since the epoch, 0 if never.
 * @property lastProblem why the last attempt failed, null if it did not.
 * @property pending the upload a stopped job left to go on with, null if none.
 * @property deleting true while the app is deleting the copy on Drive before it lets go of the destination.
 * @property deletingSetHex the set id in hex, naming the folder to delete while [deleting].
 * @property problemSince when the problem that is still going on was first recorded, 0 if none (P10.9 decision 7).
 * @property revokeAfterDelete with [deleting]: no other phone used the set, so Google access is given back once the
 *   copy is gone (P35.13). False when others use it or it is not known: Google's grant is shared by every phone.
 */
data class DriveDestinationState(
    val account: String,
    val itemsThere: Int = 0,
    val lastSuccessAt: Long = 0,
    val lastAttemptAt: Long = 0,
    val lastProblem: Problem? = null,
    val pending: PendingUpload? = null,
    val deleting: Boolean = false,
    val deletingSetHex: String = "",
    val problemSince: Long = 0,
    val revokeAfterDelete: Boolean = false,
)

/**
 * The Drive backup set from before a restore from Drive (P10.9 decision 9).
 * After a restore the new vault uploads everything again into a new set, so
 * the old one can be removed once the new copy is there.
 *
 * @property account the Google account the old set is on, in the clear, as [DriveDestinationState.account].
 * @property setHex the old set's folder name on Drive, its set id in lower-case hex.
 * @property removing true once the owner asked to remove it; the next Drive run deletes it.
 */
data class OldDriveSet(val account: String, val setHex: String, val removing: Boolean = false)

/**
 * The automatic backup's settings and progress: the [folder] and the [drive]
 * destination, either of which may be on.
 *
 * @property driveOnMobileData true if the Drive job may run on mobile data, not only on Wi-Fi.
 * @property oldDriveSet the Drive set from before a restore, null if none or once it is removed.
 * @property sharesSet this phone joined a Drive set, or its bundle was started under the id of one it had already synced
 *   with (P35.16): other phones may use the same id, so no folder backup is made here, and the keyless Drive run
 *   only adds pieces: the open vault's sync alone makes them a backup. Goes with the file.
 */
data class AutoBackupState(
    val interval: BackupInterval = BackupInterval.DAILY,
    val folder: FolderDestinationState? = null,
    val drive: DriveDestinationState? = null,
    val driveOnMobileData: Boolean = false,
    val oldDriveSet: OldDriveSet? = null,
    val sharesSet: Boolean = false,
) {
    /** The latest success across destinations, 0 if none. */
    val lastSuccessAt: Long get() = maxOf(folder?.lastSuccessAt ?: 0L, drive?.lastSuccessAt ?: 0L)

    /** True while either destination is set up. */
    val anyOn: Boolean get() = folder != null || drive != null

    /**
     * P35.16: whether the bundle is of a set other phones use too ([startsShared]: it starts under such an id now) with no
     * folder backup beside it, so it may name Drive's reduced copies. A folder always gets the originals.
     */
    fun bundleIsForDriveAlone(startsShared: Boolean): Boolean = folder == null && (startsShared || sharesSet)
}

/**
 * Keeps [AutoBackupState] in `noBackupFilesDir/backupset/state` (P10.7). It
 * lives beside the sealed bundle, so [BackupSetStore.forget] (and so
 * `BackupSets.forget()`) deletes it too: a duress unlock or an auto-wipe
 * leaves no sign that a folder was chosen (plan decision 8).
 *
 * Written as every other app-state file is: a temp file, fsync, rename, fsync
 * of the directory. A missing or damaged file reads as the default, which
 * means "daily, no folder". A leftover `state.tmp` is ignored by [read] and
 * replaced by the next [write].
 *
 * Threads: the worker and the UI each make their own store, so the lock is
 * process-wide. [read], [write], [update] and [delete] each hold it, and
 * [update] holds it across its read and its write, so no change is lost; an
 * [update] that changes nothing writes nothing.
 */
class AutoBackupStateStore(private val noBackup: VaultFileSystem) {

    /** The state, or the default if there is no file or it is damaged. */
    fun read(): AutoBackupState = lock.exclusive { readHoldingLock() }

    /** What [readIfIntact] found. */
    sealed interface Intact {
        /** There is no state file. */
        data object Missing : Intact

        /** A file is there but cannot be read or decoded. */
        data object Damaged : Intact

        data class Present(val state: AutoBackupState) : Intact
    }

    /**
     * Like [read], but tells a missing file from one that is there and cannot
     * be read, so the launch sweep does not give back a real folder's
     * permission because of a damaged file.
     */
    fun readIfIntact(): Intact = lock.exclusive {
        val exists = try {
            noBackup.exists(PATH)
        } catch (e: Exception) {
            return@exclusive Intact.Damaged
        }
        if (!exists) return@exclusive Intact.Missing
        try {
            Intact.Present(decode(noBackup.readBytes(PATH)))
        } catch (e: Exception) {
            Intact.Damaged
        }
    }

    /** Replaces the state with [state], durably. */
    fun write(state: AutoBackupState): Unit = lock.exclusive { writeHoldingLock(state) }

    /**
     * Replaces the state with [change] of the current one, as one step under
     * the process-wide lock, and returns it. [change] runs while the lock is
     * held, so it must be quick and must not call this store.
     */
    fun update(change: (AutoBackupState) -> AutoBackupState): AutoBackupState = lock.exclusive {
        val current = readHoldingLock()
        val next = change(current)
        // A change that keeps the state writes nothing, so it cannot bring back a state file that was deleted.
        if (next != current) writeHoldingLock(next)
        next
    }

    /**
     * P35.16: another area had set its own backup up on a phone whose vault syncs with the Drive set [liveSetHex]; that
     * area's folder goes and the vault's Drive backup stays on. Nothing here says whose account the state names now, so
     * it is cleared: "Sign in to Google again." asks for it, and nothing goes to an account this vault's owner did not
     * choose. Only a delete of that very set is the vault's own for sure and stays as it is. False if Drive is off.
     */
    fun keepJoinedDrive(liveSetHex: String): Boolean = update { s ->
        val d = s.drive ?: return@update s
        val own = d.deleting && d.deletingSetHex == liveSetHex
        // Since 1, not now: the card about a stopped backup shows at once, not after three days.
        s.copy(
            folder = null,
            drive = if (own) d else DriveDestinationState(account = "", lastProblem = Problem.SIGNED_OUT, problemSince = 1),
            oldDriveSet = null,
            sharesSet = true,
        )
    }.drive != null

    /** Deletes the state file. Does nothing if there is none. */
    fun delete(): Unit = lock.exclusive {
        noBackup.delete(PATH)
        noBackup.delete(TMP)
        if (noBackup.isDirectory(BackupSetStore.DIR)) noBackup.syncDirectory(BackupSetStore.DIR)
    }

    private fun readHoldingLock(): AutoBackupState {
        val bytes = runCatching { if (noBackup.exists(PATH)) noBackup.readBytes(PATH) else null }.getOrNull()
            ?: return AutoBackupState()
        return try {
            decode(bytes)
        } catch (e: Exception) {
            AutoBackupState() // A damaged file is not an error: it means nothing is set up.
        }
    }

    private fun writeHoldingLock(state: AutoBackupState) {
        val bytes = encode(state)
        if (!noBackup.isDirectory(BackupSetStore.DIR)) {
            noBackup.createDirectories(BackupSetStore.DIR)
            noBackup.syncDirectory(ROOT)
        }
        noBackup.writeDurably(TMP, bytes)
        noBackup.rename(TMP, PATH)
        noBackup.syncDirectory(BackupSetStore.DIR)
    }

    /** The wire format. Field numbers are permanent; fields 1 and 2 are as P10.7 wrote them, 3 and 4 as P10.8 did, 5 as P10.9 did. */
    @Serializable
    private class WireState(
        /** The interval's `days`: 1, 7, 30, 0, or -1 (After changes, P29.2; an older app reads it as Daily). */
        @ProtoNumber(1) val intervalDays: Int = BackupInterval.DAILY.days,
        @ProtoNumber(2) val folder: WireFolder? = null,
        @ProtoNumber(3) val drive: WireDrive? = null,
        @ProtoNumber(4) val driveOnMobileData: Boolean = false,
        @ProtoNumber(5) val oldDriveSet: WireOldSet? = null,
        /** P35.16. */
        @ProtoNumber(6) val sharesSet: Boolean = false,
    )

    @Serializable
    private class WireOldSet(
        @ProtoNumber(1) val account: String = "",
        @ProtoNumber(2) val setHex: String = "",
        @ProtoNumber(3) val removing: Boolean = false,
    )

    /** No field here may ever hold an access token (rule 2). */
    @Serializable
    private class WireDrive(
        @ProtoNumber(1) val account: String = "",
        @ProtoNumber(2) val itemsThere: Int = 0,
        @ProtoNumber(3) val lastSuccessAt: Long = 0,
        @ProtoNumber(4) val lastAttemptAt: Long = 0,
        /** [Problem]'s ordinal + 1; 0 means none. */
        @ProtoNumber(5) val lastProblem: Int = 0,
        /** Empty means no pending upload. */
        @ProtoNumber(6) val pendingName: String = "",
        @ProtoNumber(7) val pendingSessionUri: String = "",
        @ProtoNumber(8) val pendingTotal: Long = 0,
        @ProtoNumber(9) val deleting: Boolean = false,
        @ProtoNumber(10) val deletingSetHex: String = "",
        @ProtoNumber(11) val problemSince: Long = 0,
        @ProtoNumber(12) val revokeAfterDelete: Boolean = false,
    )

    @Serializable
    private class WireFolder(
        @ProtoNumber(1) val treeUri: String = "",
        @ProtoNumber(2) val label: String = "",
        @ProtoNumber(3) val headGenerationThere: Long = 0,
        @ProtoNumber(4) val itemsThere: Int = 0,
        @ProtoNumber(5) val lastSuccessAt: Long = 0,
        @ProtoNumber(6) val lastAttemptAt: Long = 0,
        /** [Problem]'s ordinal + 1; 0 means none. */
        @ProtoNumber(7) val lastProblem: Int = 0,
        @ProtoNumber(8) val problemSince: Long = 0,
    )

    private fun encode(state: AutoBackupState): ByteArray = protoBuf.encodeToByteArray(
        WireState.serializer(),
        WireState(
            intervalDays = state.interval.days,
            folder = state.folder?.let {
                WireFolder(
                    treeUri = it.treeUri,
                    label = it.label,
                    headGenerationThere = it.headGenerationThere,
                    itemsThere = it.itemsThere,
                    lastSuccessAt = it.lastSuccessAt,
                    lastAttemptAt = it.lastAttemptAt,
                    lastProblem = it.lastProblem?.let { p -> p.ordinal + 1 } ?: 0,
                    problemSince = it.problemSince,
                )
            },
            drive = state.drive?.let {
                WireDrive(
                    account = it.account,
                    itemsThere = it.itemsThere,
                    lastSuccessAt = it.lastSuccessAt,
                    lastAttemptAt = it.lastAttemptAt,
                    lastProblem = it.lastProblem?.let { p -> p.ordinal + 1 } ?: 0,
                    pendingName = it.pending?.name ?: "",
                    pendingSessionUri = it.pending?.sessionUri ?: "",
                    pendingTotal = it.pending?.total ?: 0,
                    deleting = it.deleting,
                    deletingSetHex = it.deletingSetHex,
                    problemSince = it.problemSince,
                    revokeAfterDelete = it.revokeAfterDelete,
                )
            },
            driveOnMobileData = state.driveOnMobileData,
            oldDriveSet = state.oldDriveSet?.let { WireOldSet(it.account, it.setHex, it.removing) },
            sharesSet = state.sharesSet,
        ),
    )

    private fun decode(bytes: ByteArray): AutoBackupState {
        val w = protoBuf.decodeFromByteArray(WireState.serializer(), bytes)
        return AutoBackupState(
            interval = BackupInterval.entries.firstOrNull { it.days == w.intervalDays } ?: BackupInterval.DAILY,
            folder = w.folder?.let {
                FolderDestinationState(
                    treeUri = it.treeUri,
                    label = it.label,
                    headGenerationThere = it.headGenerationThere,
                    itemsThere = it.itemsThere,
                    lastSuccessAt = it.lastSuccessAt,
                    lastAttemptAt = it.lastAttemptAt,
                    lastProblem = Problem.entries.getOrNull(it.lastProblem - 1),
                    problemSince = it.problemSince,
                )
            },
            drive = w.drive?.let {
                DriveDestinationState(
                    account = it.account,
                    itemsThere = it.itemsThere,
                    lastSuccessAt = it.lastSuccessAt,
                    lastAttemptAt = it.lastAttemptAt,
                    lastProblem = Problem.entries.getOrNull(it.lastProblem - 1),
                    pending = if (it.pendingName.isEmpty()) null else PendingUpload(it.pendingName, it.pendingSessionUri, it.pendingTotal),
                    deleting = it.deleting,
                    deletingSetHex = it.deletingSetHex,
                    problemSince = it.problemSince,
                    revokeAfterDelete = it.revokeAfterDelete,
                )
            },
            driveOnMobileData = w.driveOnMobileData,
            oldDriveSet = w.oldDriveSet?.let { OldDriveSet(it.account, it.setHex, it.removing) },
            sharesSet = w.sharesSet,
        )
    }

    private companion object {
        const val PATH = "${BackupSetStore.DIR}/state"
        const val TMP = "${BackupSetStore.DIR}/state.tmp"
        const val ROOT = ""

        /** One lock for the process: the worker and the UI make separate stores. */
        val lock = UseGuard()

        /** A field at its default is left out and reads back as that default; ProtoBuf cannot write a null. */
        val protoBuf = ProtoBuf { encodeDefaults = false }
    }
}

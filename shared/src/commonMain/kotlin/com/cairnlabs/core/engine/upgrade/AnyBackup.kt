package com.cairnlabs.core.engine.upgrade

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.engine.IncompleteBackupException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.restoreFromBackup
import com.cairnlabs.core.format.BackupFormat
import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.format.DamagedBackupException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.RandomAccessSource

/** What a restore made (P14.7): always a v2 vault, from either kind of backup. */
class RestoreResultV2 internal constructor(
    val vault: UnlockedVaultV2,
    /** Items left out because they were missing or would not open, with the user's consent. */
    val skippedItems: List<ObjectId>,
    /** Items restored with a placeholder because their thumbnail was missing or would not open. */
    val itemsWithoutThumbnail: List<ObjectId>,
    /** Timers already past that the restore moved a day ahead, on disk with the vault (P12.3c case 1.6). */
    val postponedTimers: Int = 0,
    /** P12.3b K8: when the backup was made (its `created_at`), for the last page; 0 when not known (a v1 backup). */
    val backupCreatedAt: Long = 0,
    /** A Drive restore could not read all that another phone has on the set, so it removed no phone from it ([com.cairnlabs.core.engine.v2.JoinedSet.allRead]). */
    val notAllRead: Boolean = false,
) {
    /** "Use only this phone", and Drive could not be told so: the other phone is still in the backup ([com.cairnlabs.core.engine.v2.JoinedSet.notRemoved]). */
    var otherPhoneStays: Boolean = false
        internal set
}

/**
 * A backup of either format (P14.7): v1 (spec v1 §10) or v2 (§15). Both start
 * "VBK"; byte 4, the oldest reader that can open it, tells them apart.
 */
object AnyBackup {

    /**
     * Checks [source] starts as a backup the app can read, without a phrase.
     *
     * @throws DamagedBackupException if it is not a backup.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     */
    fun checkHeader(source: RandomAccessSource) {
        when (minReader(source)) {
            BackupFormat.MIN_READER_VERSION -> BackupReader.readHeader(source)
            V2.BACKUP_MIN_READER_VERSION -> {}
            else -> throw UnsupportedFormatVersionException(minReader(source), V2.BACKUP_MIN_READER_VERSION)
        }
    }

    /**
     * True only when [phrase] is **certainly** not [source]'s (P21.30): the same opening the restore runs first
     * ([restore]: v2 `OpenedBackupV2.open`, v1 `BackupReader.open` with the Argon2id floor) refused the phrase at the
     * backup's slot. The opened backup is closed at once; nothing is written. Anything else the opening throws (not a
     * backup, a damaged header or slot, a newer format) is thrown; the caller then goes on to the restore, which
     * decides as before.
     */
    fun phraseIsWrong(source: RandomAccessSource, phrase: RecoveryPhrase): Boolean {
        checkHeader(source)
        try {
            if (minReader(source) == V2.BACKUP_MIN_READER_VERSION) {
                com.cairnlabs.core.format.v2.OpenedBackupV2.open(source, phrase).close()
            } else {
                BackupReader.open(source, phrase, enforceArgon2idFloor = true).close()
            }
        } catch (_: com.cairnlabs.core.format.WrongRecoveryPhraseException) {
            return true
        }
        return false
    }

    private fun minReader(source: RandomAccessSource): Int {
        if (source.size < BackupFormat.HEADER_BYTES) throw DamagedBackupException(DamagedBackupException.Reason.TRUNCATED)
        val h = ByteArray(5)
        source.readFully(0, h, 0, h.size)
        if (!h.copyOf(3).contentEquals(BackupFormat.MAGIC)) throw DamagedBackupException(DamagedBackupException.Reason.BAD_MAGIC)
        return h[4].toInt() and 0xFF
    }

    /**
     * Restores [source] into a new v2 vault, whichever format it is. A v1
     * backup that is not whole is refused with [IncompleteBackupException]
     * unless [allowPartial]; then whatever will not open is left out (items
     * found damaged mid-way are left out and the restore runs again). A v2
     * backup is restored whole or not at all.
     */
    fun restore(
        store: VaultStoreV2,
        source: RandomAccessSource,
        phrase: RecoveryPhrase,
        newSecret: ByteArray,
        hardwareSecret: HardwareSecret,
        parameters: Argon2idParameters,
        allowPartial: Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
        /** P12.3c case 1.6: the time a v2 backup's passed timers are measured at; null moves none (v1 has no timers). */
        postponeTimersAt: Long? = null,
    ): RestoreResultV2 {
        checkHeader(source)
        if (minReader(source) == V2.BACKUP_MIN_READER_VERSION) {
            var moved = 0
            var made = 0L
            val vault = store.restoreFromBackup(
                source, phrase, newSecret, hardwareSecret, parameters, onProgress,
                postponeTimersAt = postponeTimersAt, onTimersPostponed = { moved = it }, onBackupDate = { made = it },
            )
            return RestoreResultV2(vault, emptyList(), emptyList(), postponedTimers = moved, backupCreatedAt = made)
        }
        val leaveOut = mutableSetOf<ObjectId>()
        while (true) {
            try {
                return store.restoreFromV1Backup(source, phrase, newSecret, hardwareSecret, parameters, allowPartial, leaveOut, onProgress, enforceArgon2idFloor = true)
            } catch (e: IncompleteBackupException) {
                if (!allowPartial || e.damagedItems.isEmpty() || !leaveOut.addAll(e.damagedItems)) throw e
            }
        }
    }
}

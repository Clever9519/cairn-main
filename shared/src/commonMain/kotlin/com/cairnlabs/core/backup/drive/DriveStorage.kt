package com.cairnlabs.core.backup.drive

/**
 * Google's own numbers for one account, in bytes. They are for all of it: Drive, Gmail and Google Photos together.
 *
 * @property limit null when the account has no limit.
 */
data class DriveQuota(val limit: Long?, val used: Long)

/**
 * Step 7a: what a storage bar shows, in bytes. **[byBackup], [byOthers] and [free] together are the whole bar,** also where Google's number lags behind what was just
 * uploaded, or where the account holds more than its limit.
 *
 * @property google what Google said last.
 * @property byBackup what the files of this vault's backup take, those of every phone in it; null while they are still being counted.
 * @property askedAt when Google said it (ms).
 */
data class DriveStorage(val google: DriveQuota, val byBackup: Long?, val askedAt: Long) {
    /** All that is used. Google can take a while to count a new file, so it is never less than the backup alone. */
    val used: Long get() = maxOf(google.used, byBackup ?: 0L)

    /** Gmail, Google Photos, other files and other backups; null as [byBackup] is. */
    val byOthers: Long? get() = byBackup?.let { used - it }

    /** Null when there is no limit: no "free" to show, and never full. */
    val free: Long? get() = google.limit?.let { (it - used).coerceAtLeast(0L) }

    val full: Boolean get() = free == 0L
}

/** Where the numbers of [DriveStorage] come from. On a thread of its own: a large backup takes many requests to count. Both throw [com.cairnlabs.core.backup.set.DestinationException]. */
interface DriveStorageAccess {
    fun quota(): DriveQuota

    /** What the set [setHex] takes on Drive, 0 when nothing of it is there yet. */
    fun bytesOf(setHex: String): Long
}

/** [DriveStorageAccess] through [client], and so through the Drive gate (rule 3). Only Drive's own numbers are read; nothing is downloaded or changed. */
class ClientDriveStorage(private val client: DriveClient) : DriveStorageAccess {
    override fun quota(): DriveQuota = client.quota()

    // Drive allows two folders of one name: both take room.
    override fun bytesOf(setHex: String): Long = client.listSetFolders().filter { it.name == setHex }.sumOf { client.bytesIn(it.id) }
}

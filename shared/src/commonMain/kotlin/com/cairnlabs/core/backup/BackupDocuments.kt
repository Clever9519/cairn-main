package com.cairnlabs.core.backup

import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource

/** A backup being written: bytes in order, then [sync] before [close]. */
interface BackupSink : ByteSink, AutoCloseable {
    /** Flushes everything written so far to where the document lives. */
    fun sync()
}

/**
 * A document the owner chose in the system file picker to save a backup into
 * (P10.1). Android: `AndroidBackupDocument`, a `content://` URI from
 * `ACTION_CREATE_DOCUMENT`. Every call is on the worker thread.
 */
interface BackupDocument {
    /** Its name as the provider shows it, for messages; may be blank. */
    val name: String

    /** Opens it for writing from the start, replacing what it held. */
    fun openForWriting(): BackupSink

    /**
     * Opens what was written, for the read-back check. Null when the provider
     * cannot give it back with random access (some cloud providers stream
     * through a pipe): the backup is then "saved, not checked".
     */
    fun openForReading(): FileSource?

    /** Tries to delete the document. True only if the provider says it is gone. */
    fun delete(): Boolean
}

/** A sequential read of a picked file, for copying it onto the phone. */
interface BackupStream : ByteSource, AutoCloseable

/**
 * A file the owner picked to restore from (P10.2). Android:
 * `AndroidPickedBackup`. Every call is on the worker thread.
 */
interface PickedBackup {
    /** Its length in bytes when the provider says, otherwise -1. */
    val size: Long

    /** Random access to it, or null when the provider streams it through a pipe. */
    fun openRandomAccess(): FileSource?

    /** The file from its start, for copying. */
    fun openStream(): BackupStream
}

/**
 * The default name of a new backup (docs/OVERNIGHT_PLAN.md decision 3):
 * `backup-YYYY-MM-DD.vault`. No app name in it; the owner can change it in
 * the picker.
 */
fun backupFileName(year: Int, month: Int, day: Int): String =
    "backup-${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}.vault"

/**
 * A folder the owner picked to restore a backup set from (P10.7h, plan
 * decision 7): the set's own folder, or the newest set folder inside it.
 * Android: `SafPickedSet`. Read only; nothing in the folder is written.
 */
interface PickedSet {
    /** The set to read, or null when the folder holds no backup set. Worker thread. */
    fun openSource(): com.cairnlabs.core.backup.set.BackupSetSource?

    /** True when several set folders were inside the picked folder and the newest was chosen. */
    val newestOfSeveral: Boolean
}

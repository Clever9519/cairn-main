package com.cairnlabs.core.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.cairnlabs.core.io.ChannelSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.StreamSink
import java.io.InputStream

/**
 * Opens [uri] for random-access reads, or returns null when what the provider
 * hands over is not a regular file (a pipe or a socket, as some cloud
 * providers give): asked of the system with `fstat`, not guessed.
 *
 * Only through `AutoCloseInputStream`, which keeps the descriptor alive and
 * closes it (Known issues, P4.3: a bare `FileInputStream(pfd.fileDescriptor)`
 * lets the garbage collector close the file mid-read).
 */
internal fun openRandomAccess(resolver: ContentResolver, uri: Uri): FileSource? {
    val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
    return randomAccessOrNull(pfd)
}

/** [pfd] as a [FileSource] if it is a regular file with something in it; otherwise closes it and returns null. */
internal fun randomAccessOrNull(pfd: ParcelFileDescriptor): FileSource? {
    val regular = runCatching { OsConstants.S_ISREG(Os.fstat(pfd.fileDescriptor).st_mode) }.getOrDefault(false)
    if (!regular) {
        runCatching { pfd.close() }
        return null
    }
    val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
    return try {
        ChannelSource(stream.channel)
    } catch (e: Exception) {
        runCatching { stream.close() }
        null
    }
}

private fun displayName(resolver: ContentResolver, uri: Uri): String = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    }
}.getOrNull().orEmpty()

/**
 * [BackupDocument] on Android (P10.1): the `content://` URI the system file
 * picker returned for `ACTION_CREATE_DOCUMENT`. The grant on it lasts while
 * the Activity that received it lives, which covers the export.
 */
class AndroidBackupDocument(context: Context, private val uri: Uri) : BackupDocument {

    private val resolver = context.applicationContext.contentResolver

    override val name: String get() = displayName(resolver, uri)

    override fun openForWriting(): BackupSink {
        // "wt" truncates; a provider that knows only "w" still writes a new, empty document from its start.
        val pfd = runCatching { resolver.openFileDescriptor(uri, "wt") }.getOrNull()
            ?: resolver.openFileDescriptor(uri, "w")
            ?: throw java.io.IOException("the document could not be opened for writing")
        val sink = StreamSink(ParcelFileDescriptor.AutoCloseOutputStream(pfd))
        return object : BackupSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, length)
            override fun sync() = sink.sync()
            override fun close() = sink.close()
        }
    }

    override fun openForReading(): FileSource? = openRandomAccess(resolver, uri)

    override fun delete(): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
}

/** [PickedBackup] on Android (P10.2): the URI the system file picker returned for `ACTION_OPEN_DOCUMENT`. */
class AndroidPickedBackup(context: Context, private val uri: Uri) : PickedBackup {

    private val resolver = context.applicationContext.contentResolver

    override val size: Long
        get() = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull() ?: -1L

    override fun openRandomAccess(): FileSource? = openRandomAccess(resolver, uri)

    override fun openStream(): BackupStream {
        val stream: InputStream = resolver.openInputStream(uri) ?: throw java.io.IOException("the file could not be opened")
        return object : BackupStream {
            override fun read(into: ByteArray): Int = stream.read(into)
            override fun close() = stream.close()
        }
    }
}

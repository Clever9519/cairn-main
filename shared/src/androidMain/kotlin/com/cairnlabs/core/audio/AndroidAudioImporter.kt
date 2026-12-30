package com.cairnlabs.core.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.audioMimeFor
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.io.ByteSource

/**
 * Adds one sound file the system file picker returned, as a recording in the Audio tab
 * (FEEDBACK 2026-11-17; spec v2 §6.3 media type 3). Worker thread.
 *
 * It keeps the file's own name ([displayName]), its last-modified time as its date (now if there is
 * none) and its length, which the phone reads ([MediaMetadataRetriever]; 0 if it cannot). There is no
 * waveform picture: the player shows even bars. The content streams into [UnlockedVaultV2.addItem], which
 * encrypts it chunk by chunk, so it is never held whole in memory and nothing but the encrypted item
 * touches the disk. Anything the phone does not call sound is [ImportItemResult.FAILED], and the
 * original is never touched.
 */
class AndroidAudioImporter(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    fun importOne(vault: UnlockedVaultV2, handle: Any): ImportItemResult {
        val uri = handle as Uri
        val name = queryString(uri, OpenableColumns.DISPLAY_NAME)
        val declared = runCatching { resolver.getType(uri) }.getOrNull()
        val mime = audioMimeFor(declared, name) ?: return ImportItemResult.FAILED
        val added = now()
        val createdAt = queryLong(uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.takeIf { it > 0 } ?: added
        val duration = durationMs(uri)
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return ImportItemResult.FAILED
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
            vault.addItem(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_AUDIO,
                    mimeType = mime,
                    createdAt = createdAt,
                    addedAt = added,
                    durationMs = duration,
                    originalName = displayName(name),
                    source = ItemV2.SOURCE_IMPORT,
                ),
                ByteSource { into -> stream.read(into) },
                null,
            )
        }
        return ImportItemResult.ADDED
    }

    /** The length in milliseconds, or 0 when the phone cannot tell. */
    private fun durationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryString(uri: Uri, column: String): String? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getString(i) else null
        }
    }.getOrNull()

    private fun queryLong(uri: Uri, column: String): Long? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getLong(i) else null
        }
    }.getOrNull()
}

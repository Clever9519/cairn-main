package com.cairnlabs.core.files

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/**
 * Deletes the originals of files just added, when the owner asks (P16.5, spec
 * §6.3). Worker thread.
 *
 * Only where the provider says it can ([DocumentsContract.Document.FLAG_SUPPORTS_DELETE]);
 * [DocumentsContract.deleteDocument] then does it. Anything else, or a delete
 * that fails, is named in [OriginalsResult.notDeleted] so the owner can delete
 * it in their file app: nothing fails silently.
 */
class AndroidOriginals(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun delete(uris: List<Uri>): OriginalsResult {
        var deleted = 0
        val notDeleted = mutableListOf<String>()
        for (uri in uris) {
            val name = queryString(uri, OpenableColumns.DISPLAY_NAME)
            val flags = queryInt(uri, DocumentsContract.Document.COLUMN_FLAGS) ?: 0
            val ok = (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0 &&
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
            if (ok) deleted++ else notDeleted += displayName(name)
        }
        return OriginalsResult(deleted, notDeleted)
    }

    private fun queryString(uri: Uri, column: String): String? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getString(i) else null
        }
    }.getOrNull()

    private fun queryInt(uri: Uri, column: String): Int? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getInt(i) else null
        }
    }.getOrNull()
}

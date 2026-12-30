package com.cairnlabs.core.files

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * P16.5, the device-test APK only: a documents provider that hands out the
 * files [AndroidFileImporterDeviceTest] registers, as the system file picker
 * hands out real ones (content URIs with a name, a type, a last-modified time
 * and flags, any of which may be missing). It has no roots, so it never shows
 * in the picker. Declared in `src/androidDeviceTest/AndroidManifest.xml`.
 */
class TestDocumentsProvider : DocumentsProvider() {

    class Doc(
        val file: File,
        val name: String?,
        val mimeType: String?,
        val lastModified: Long?,
        val flags: Int = 0,
    )

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID))

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val doc = docs[documentId] ?: throw FileNotFoundException(documentId)
        val columns = projection ?: DEFAULT_COLUMNS
        return MatrixCursor(columns).apply {
            val row = newRow()
            for (column in columns) {
                row.add(
                    column,
                    when (column) {
                        Document.COLUMN_DOCUMENT_ID -> documentId
                        Document.COLUMN_DISPLAY_NAME -> doc.name
                        Document.COLUMN_MIME_TYPE -> doc.mimeType
                        Document.COLUMN_LAST_MODIFIED -> doc.lastModified
                        Document.COLUMN_FLAGS -> doc.flags
                        Document.COLUMN_SIZE -> doc.file.length()
                        else -> null
                    },
                )
            }
        }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: DEFAULT_COLUMNS)

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val doc = docs[documentId] ?: throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(doc.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun deleteDocument(documentId: String) {
        val doc = docs.remove(documentId) ?: throw FileNotFoundException(documentId)
        doc.file.delete()
    }

    companion object {
        val docs = ConcurrentHashMap<String, Doc>()

        private val DEFAULT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )
    }
}

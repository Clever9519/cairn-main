package com.cairnlabs.core.backup.auto

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.cairnlabs.core.backup.PickedSet
import com.cairnlabs.core.backup.openRandomAccess
import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.backup.set.PIECE_NAME
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import java.io.FileNotFoundException
import java.io.IOException

/** One child of a document in a tree, with the time it was last changed (0 when the provider does not say). */
private class Entry(val docId: String, val name: String, val isDir: Boolean, val modified: Long)

private fun entries(resolver: ContentResolver, treeUri: Uri, parentDocId: String): List<Entry> {
    val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val cursor = resolver.query(
        uri,
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        ),
        null,
        null,
        null,
    ) ?: throw FileNotFoundException("the folder could not be listed")
    cursor.use {
        val out = ArrayList<Entry>(it.count)
        while (it.moveToNext()) {
            if (it.isNull(0) || it.isNull(1)) continue
            val modified = if (it.isNull(3)) 0L else it.getLong(3)
            out += Entry(it.getString(0), it.getString(1), it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, modified)
        }
        return out
    }
}

/**
 * A backup set's folder inside a picked tree, read only (P10.7h): lists and
 * opens documents and never creates, renames or deletes any. [setDocId] is the
 * set folder's document id (the tree root itself when the picked folder is the
 * set). Calls are made one at a time on the worker thread.
 */
class SafSetSource(
    context: Context,
    private val treeUri: Uri,
    private val setDocId: String,
    private val setName: String,
) : BackupSetSource {

    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override val setId: ByteArray? = if (SetFolderChooser.isSetFolderName(setName)) {
        ByteArray(16) { setName.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    } else {
        null
    }

    /** Document ids by name: listed once, because a restore opens every piece and the folder is not changed meanwhile. */
    private val files: Map<String, String> by lazy {
        entries(resolver, treeUri, setDocId).filter { !it.isDir }.associate { it.name to it.docId }
    }

    private fun open(name: String): FileSource? {
        val docId = files[name] ?: return null
        return openRandomAccess(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
            ?: throw IOException("the file cannot be read")
    }

    /** §24.6: `head.new` if it exists and its trailer verifies, then `head`. */
    override fun heads(): List<RandomAccessSource> {
        val out = mutableListOf<FileSource>()
        try {
            open(BackupSetV1.HEAD_NEW)?.let { source ->
                val verified = try {
                    BackupSetV1.verify(source)
                } catch (e: Throwable) {
                    source.close()
                    throw e
                }
                if (verified) out += source else source.close()
            }
            open(BackupSetV1.HEAD)?.let { out += it }
            return out
        } catch (e: Throwable) {
            for (s in out) {
                try {
                    s.close()
                } catch (c: Throwable) {
                    e.addSuppressed(c)
                }
            }
            throw e
        }
    }

    override fun openPiece(name: String): FileSource? {
        require(PIECE_NAME.matches(name)) { "not a piece name" }
        return open(name)
    }
}

/**
 * The folder the owner picked to restore from, as [PickedSet] (plan decision
 * 7): the set folder itself, or the newest set folder inside it. Built by
 * [from] on the worker thread; the grant is the Activity's one-off one, nothing
 * is persisted.
 */
class SafPickedSet private constructor(
    private val context: Context,
    private val treeUri: Uri,
    private val chosenDocId: String?,
    private val chosenName: String?,
    override val newestOfSeveral: Boolean,
) : PickedSet {

    override fun openSource(): BackupSetSource? {
        if (chosenDocId == null || chosenName == null) return null
        return SafSetSource(context, treeUri, chosenDocId, chosenName)
    }

    companion object {
        /** Gathers the facts [SetFolderChooser] needs through the document provider. A failure is a folder with no backup. */
        fun from(context: Context, treeUri: Uri): PickedSet {
            val resolver = context.applicationContext.contentResolver
            return try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootName = resolver.query(
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId),
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }.orEmpty()
                val inside = entries(resolver, treeUri, rootId)
                val rootHeads = inside.filter { !it.isDir && (it.name == BackupSetV1.HEAD || it.name == BackupSetV1.HEAD_NEW) }
                val rootHoldsHead = rootHeads.isNotEmpty()
                val byName = HashMap<String, Entry>()
                val children = ArrayList<ChildFolder>()
                // P21.31: a set folder may hold a newer set inside it (automatic backup pointed at an old set's folder after
                // a restore), so set folders one level further in count too. Set names are random 128-bit ids: unique.
                fun scan(folder: Entry, depth: Int) {
                    val contents = entries(resolver, treeUri, folder.docId)
                    val heads = contents.filter { !it.isDir && (it.name == BackupSetV1.HEAD || it.name == BackupSetV1.HEAD_NEW) }
                    byName[folder.name] = folder
                    children += ChildFolder(folder.name, heads.isNotEmpty(), heads.maxOfOrNull { it.modified } ?: 0L)
                    if (depth > 0) {
                        for (inner in contents) if (inner.isDir && SetFolderChooser.isSetFolderName(inner.name)) scan(inner, depth - 1)
                    }
                }
                for (child in inside) {
                    if (!child.isDir || !SetFolderChooser.isSetFolderName(child.name)) continue
                    scan(child, depth = 1)
                }
                val choice = SetFolderChooser.choose(rootName, rootHoldsHead, children, rootHeads.maxOfOrNull { it.modified } ?: 0L)
                when {
                    choice == null -> SafPickedSet(context, treeUri, null, null, false)
                    choice.name == null -> SafPickedSet(context, treeUri, rootId, rootName, false)
                    else -> SafPickedSet(context, treeUri, byName.getValue(choice.name).docId, choice.name, choice.newestOfSeveral)
                }
            } catch (e: Exception) {
                SafPickedSet(context, treeUri, null, null, false)
            }
        }
    }
}

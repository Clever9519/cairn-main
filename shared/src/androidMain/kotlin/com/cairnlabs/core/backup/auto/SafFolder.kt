package com.cairnlabs.core.backup.auto

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.cairnlabs.core.backup.openRandomAccess
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.FolderHeadSwap
import com.cairnlabs.core.backup.set.FolderOps
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetFiles
import com.cairnlabs.core.backup.set.isSetFile
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

private const val PART = ".part"
private const val MIME_FILE = "application/octet-stream"

/** Runs [block]; only a [DestinationException] leaves. Messages carry no URI or name. */
private inline fun <T> guard(block: () -> T): T = try {
    block()
} catch (e: DestinationException) {
    throw e
} catch (e: Exception) {
    throw DestinationException(problemOf(e), e)
}

/** One child of a document in a tree: its id, display name and whether it is a folder. */
private class Child(val docId: String, val name: String, val isDir: Boolean)

private fun children(resolver: ContentResolver, treeUri: Uri, parentDocId: String): List<Child> {
    val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val cursor = resolver.query(
        uri,
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        ),
        null,
        null,
        null,
    ) ?: throw FileNotFoundException("the folder could not be listed")
    cursor.use {
        val out = ArrayList<Child>(it.count)
        while (it.moveToNext()) {
            if (it.isNull(0) || it.isNull(1)) continue
            out += Child(it.getString(0), it.getString(1), it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
        }
        return out
    }
}

private fun docUri(treeUri: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

private fun rootDocId(treeUri: Uri): String = DocumentsContract.getTreeDocumentId(treeUri)

/** The display name of [uri], or null if the provider cannot say. */
private fun nameOf(resolver: ContentResolver, uri: Uri): String? =
    resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
    }

/**
 * A backup set's folder, `<set_id hex>/` (§24.2), inside the folder the user
 * chose (a storage access framework tree, P10.7). Only ciphertext goes in.
 *
 * Pieces are written as `<name>.part`, synced, and renamed into place, so a
 * name that [list] shows is whole; [list] deletes any `.part` it finds. Only a
 * [DestinationException] leaves the public methods. Calls never overlap (the
 * [BackupDestination] contract), so the set folder's document id is cached.
 */
class SafFolderDestination(context: Context, private val treeUri: Uri, setId: ByteArray) : BackupDestination, FolderOps {

    private val resolver: ContentResolver = context.applicationContext.contentResolver
    private val setName = BackupSetV1.folderName(setId)
    private var setDocId: String? = null

    /** The set folder's document id; finds it, or creates it. */
    private fun setDir(): String {
        setDocId?.let { return it }
        val root = rootDocId(treeUri)
        val existing = children(resolver, treeUri, root).firstOrNull { it.isDir && it.name == setName }
        val id = existing?.docId ?: run {
            val created = DocumentsContract.createDocument(
                resolver,
                docUri(treeUri, root),
                DocumentsContract.Document.MIME_TYPE_DIR,
                setName,
            ) ?: throw FileNotFoundException("the folder could not be made")
            DocumentsContract.getDocumentId(created)
        }
        setDocId = id
        return id
    }

    private fun childrenOfSet(): List<Child> = children(resolver, treeUri, setDir())

    private fun find(name: String): Child? = childrenOfSet().firstOrNull { !it.isDir && it.name == name }

    private fun deleteDoc(docId: String) {
        DocumentsContract.deleteDocument(resolver, docUri(treeUri, docId))
    }

    override fun list(): Set<String> = guard {
        val names = HashSet<String>()
        for (child in childrenOfSet()) {
            if (child.name.endsWith(PART)) {
                if (!child.isDir) deleteDoc(child.docId)
            } else {
                names += child.name
            }
        }
        names
    }

    override fun put(name: String, piece: RandomAccessSource) = writeSynced(name, piece)

    override fun putHead(head: RandomAccessSource) = guard { FolderHeadSwap.replace(this, head) }

    override fun holdsHead(head: ByteArray): Boolean = guard { FolderHeadSwap.holds(this, head) }

    override fun delete(name: String) = guard {
        find(name)?.let { deleteDoc(it.docId) }
        Unit
    }

    override fun exists(name: String): Boolean = guard { find(name) != null }

    override fun open(name: String): FileSource = guard {
        val child = find(name) ?: throw IOException("the file is missing")
        openRandomAccess(resolver, docUri(treeUri, child.docId)) ?: throw IOException("the file cannot be read")
    }

    /**
     * Listed once, and the set's folder is not made just to ask. Only this set's own files are ever opened, by the id that the
     * listing of that very folder gave, so nothing outside the folder the owner chose can be reached (P10.7).
     */
    override fun readBack(): SetFiles? = guard {
        val set = setDocId ?: children(resolver, treeUri, rootDocId(treeUri)).firstOrNull { it.isDir && it.name == setName }?.docId ?: return null
        val files = children(resolver, treeUri, set).filter { !it.isDir && isSetFile(it.name) }.associate { it.name to it.docId }
        object : SetFiles {
            override val names: Set<String> get() = files.keys

            override fun open(name: String): FileSource? = guard {
                files[name]?.let { openRandomAccess(resolver, docUri(treeUri, it)) ?: throw IOException("the file cannot be read") }
            }
        }
    }

    /**
     * Writes `<name>.part`, syncs it, deletes any `name`, then renames the part
     * to `name`. A failure leaves the old `name` (or none) and at most a
     * `.part`, which [list] removes.
     */
    override fun writeSynced(name: String, source: RandomAccessSource) = guard {
        val dir = setDir()
        val partName = name + PART
        children(resolver, treeUri, dir).filter { it.name == partName && !it.isDir }.forEach { deleteDoc(it.docId) }
        val created = DocumentsContract.createDocument(resolver, docUri(treeUri, dir), MIME_FILE, partName)
            ?: throw FileNotFoundException("the file could not be made")
        try {
            // A provider that already holds that name makes " (1)"; never keep it.
            if (nameOf(resolver, created) != partName) throw DestinationException(Problem.FAILED)
            val pfd = resolver.openFileDescriptor(created, "w") ?: throw IOException("the file could not be opened")
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                copyTo(out, source)
                out.flush()
                out.fd.sync()
            }
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
        find(name)?.let { deleteDoc(it.docId) }
        renameInto(created, name)
    }

    private fun renameInto(from: Uri, to: String) {
        val renamed = DocumentsContract.renameDocument(resolver, from, to)
            ?: throw IOException("the file could not be renamed")
        if (nameOf(resolver, renamed) != to) {
            runCatching { DocumentsContract.deleteDocument(resolver, renamed) }
            throw DestinationException(Problem.FAILED)
        }
    }

    override fun rename(from: String, to: String) = guard {
        val child = find(from) ?: throw IOException("the file is missing")
        renameInto(docUri(treeUri, child.docId), to)
    }

    private fun copyTo(out: FileOutputStream, source: RandomAccessSource) {
        val buffer = ByteArray(64 * 1024)
        var position = 0L
        val size = source.size
        while (position < size) {
            val n = minOf(buffer.size.toLong(), size - position).toInt()
            source.readFully(position, buffer, 0, n)
            out.write(buffer, 0, n)
            position += n
        }
    }
}

private const val PROBE = ".probe"
private const val PROBE_RENAMED = ".probe2"

/**
 * Whether the folder [treeUri] lets the app create, write, rename and delete
 * files and make a folder (plan decision 5). Leaves nothing behind, and
 * removes what an earlier probe that crashed left. False on any failure.
 */
fun probeFolder(context: Context, treeUri: Uri): Boolean {
    val resolver = context.applicationContext.contentResolver
    return try {
        val root = rootDocId(treeUri)
        val rootUri = docUri(treeUri, root)
        for (child in children(resolver, treeUri, root)) {
            if (child.name == PROBE || child.name == PROBE_RENAMED) {
                runCatching { DocumentsContract.deleteDocument(resolver, docUri(treeUri, child.docId)) }
            }
        }
        val file = DocumentsContract.createDocument(resolver, rootUri, MIME_FILE, PROBE) ?: return false
        var current = file
        try {
            if (nameOf(resolver, file) != PROBE) return false
            val pfd = resolver.openFileDescriptor(file, "w") ?: return false
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use {
                it.write(0)
                it.flush()
                it.fd.sync()
            }
            current = DocumentsContract.renameDocument(resolver, file, PROBE_RENAMED) ?: return false
            if (nameOf(resolver, current) != PROBE_RENAMED) return false
        } finally {
            runCatching { DocumentsContract.deleteDocument(resolver, current) }
        }
        val dir = DocumentsContract.createDocument(resolver, rootUri, DocumentsContract.Document.MIME_TYPE_DIR, PROBE)
            ?: return false
        runCatching { DocumentsContract.deleteDocument(resolver, dir) }
        children(resolver, treeUri, root).none { it.name == PROBE || it.name == PROBE_RENAMED }
    } catch (e: Exception) {
        false
    }
}

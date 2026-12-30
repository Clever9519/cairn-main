package com.cairnlabs.core.imports

import android.content.ContentResolver
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.LocationNotRemovedException
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.LocationRemover
import com.cairnlabs.core.media.MadeThumbnail
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A content URI the photo picker, the system file picker or another app's share handed over, read for
 * [ItemPipeline] (P17.3a; the reads [AndroidMediaImporter] and `AndroidFileImporter` made before). Worker thread.
 *
 * The content streams through `AutoCloseInputStream` (P4.3's known issue: a bare `FileInputStream` can be closed
 * under it by the garbage collector). Nothing touches the disk.
 */
internal class AndroidImportSource(private val resolver: ContentResolver, private val uri: Uri) : ImportSource {

    override fun displayName(): String? = queryString(OpenableColumns.DISPLAY_NAME)

    override fun declaredType(): String? = runCatching { resolver.getType(uri) }.getOrNull()

    override fun lastModified(): Long? = queryLong(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

    override fun head(count: Int): ByteArray? =
        resolver.openInputStream(uri)?.use { stream ->
            val head = ByteArray(count)
            var n = 0
            while (n < head.size) {
                val r = stream.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
            head.copyOf(n).also { VaultCrypto.wipe(head) }
        }

    override fun thumbnail(video: Boolean): MadeThumbnail? =
        if (video) AndroidThumbnails.videoFromUri(resolver, uri) else AndroidThumbnails.imageFromUri(resolver, uri)

    /** Only a regular file can be read at any position; the photo picker hands those over. Anything else cannot be checked. */
    override fun planLocation(mimeType: String): LocationPlan? {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
            if (pfd.statSize < 0) throw LocationNotRemovedException("not a regular file")
            LocationRemover.plan(mimeType, ChannelSource(stream.channel))
        }
    }

    /**
     * The page count, read by [PdfRenderer], which needs a descriptor it can seek (`statSize >= 0`). A pipe, a
     * broken or password-protected PDF, or anything else that fails gives 0: the file is still added.
     */
    override fun pdfPages(): Int {
        val pfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return 0
        return try {
            if (pfd.statSize < 0) 0 else PdfRenderer(pfd).use { it.pageCount }
        } catch (e: Exception) {
            0
        } finally {
            runCatching { pfd.close() }
        }
    }

    /** The descriptor's size; null for a pipe or anything that cannot say (P17.3 fix round, the locked save's space check). */
    override fun size(): Long? = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { pfd -> pfd.statSize.takeIf { it >= 0 } }
    }.getOrNull()

    override fun pickedSize(): Long? = if (isPhonesOwnPick(uri.authority, uri.pathSegments)) queryLong(OpenableColumns.SIZE) else null

    override fun stream(use: (ByteSource) -> Unit): Boolean {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return false
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream -> use(ByteSource { into -> stream.read(into) }) }
        return true
    }

    private fun queryString(column: String): String? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getString(i) else null
        }
    }.getOrNull()

    private fun queryLong(column: String): Long? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            val i = c.getColumnIndex(column)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getLong(i) else null
        }
    }.getOrNull()

    private class ChannelSource(private val channel: FileChannel) : RandomAccessSource {
        override val size: Long = channel.size()

        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            val buffer = ByteBuffer.wrap(into, offset, length)
            var at = position
            while (buffer.hasRemaining()) {
                val n = channel.read(buffer, at)
                if (n < 0) throw LocationNotRemovedException("the file is shorter than it said")
                at += n
            }
        }
    }
}

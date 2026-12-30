package com.cairnlabs.core.files

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.cairnlabs.core.engine.v2.OpenedItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.v2.ItemV2
import java.io.FileDescriptor
import java.io.IOException
import kotlin.math.roundToInt

/**
 * A PDF item open for the in-vault reader (P16.5), drawn by Android's
 * [PdfRenderer] from **anonymous memory, never a file**: the item is
 * decrypted into a memfd, which has no name in any folder, and the renderer
 * reads a duplicate of its descriptor.
 *
 * The item stays open for the document's lifetime, so **the vault's lock
 * closes the document too**: the item's close listener closes the renderer,
 * overwrites the memfd with zeros, cuts it to nothing and closes it, as
 * [com.cairnlabs.core.media.DecryptingReader] wipes its chunk (P6.4). After that every call
 * throws [IllegalStateException].
 *
 * PdfRenderer allows one open page at a time, so calls are serialised on one
 * lock; [render] runs on a worker thread.
 */
@RequiresApi(30)
class AndroidPdfDocument private constructor(
    private val item: OpenedItemV2,
    private val memory: FileDescriptor,
    private val length: Long,
    private val renderer: PdfRenderer,
) : PdfDocumentModel {

    private val lock = Any()
    private var closed = false

    override val pageCount: Int = renderer.pageCount

    /** Each page's width / height once known; NaN until then. */
    private val aspects = FloatArray(pageCount) { Float.NaN }

    init {
        // Runs at once if the vault locked while the item was being read.
        item.addCloseListener(::release)
    }

    override fun pageAspect(index: Int): Float = synchronized(lock) {
        check(!closed) { "closed" }
        require(index in 0 until pageCount) { "no page $index" }
        aspects[index].takeUnless { it.isNaN() } ?: renderer.openPage(index).use { aspectOf(index, it) }
    }

    override fun render(index: Int, widthPx: Int): ImageBitmap = synchronized(lock) {
        check(!closed) { "closed" }
        require(index in 0 until pageCount) { "no page $index" }
        require(widthPx > 0) { "width $widthPx" }
        renderer.openPage(index).use { page ->
            val (width, height) = fit(widthPx, aspectOf(index, page))
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            // PdfRenderer draws onto what is there; a page has no background of its own.
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap.asImageBitmap()
        }
    }

    private fun aspectOf(index: Int, page: PdfRenderer.Page): Float =
        (page.width.coerceAtLeast(1).toFloat() / page.height.coerceAtLeast(1)).also { aspects[index] = it }

    /** Idempotent and never throws. Closes the item too, which wipes its content key. */
    override fun close() {
        release()
        runCatching { item.close() }
    }

    /** The renderer and the memory, once; by [close] or by the vault's lock. */
    private fun release() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { renderer.close() } // closes its duplicate descriptor
            wipeAndClose(memory, length)
        }
    }

    companion object {
        /** The largest PDF read into memory: 100 MiB. */
        const val MAX_PDF_BYTES: Long = 100L * 1024 * 1024

        /** A rendered page's most pixels (64 MB as ARGB_8888) and greatest height. */
        const val MAX_RENDER_PIXELS: Long = 16_000_000
        const val MAX_RENDER_HEIGHT: Int = 8_192

        private const val ZERO_CHUNK = 64 * 1024

        /**
         * [widthPx] wide and as tall as [aspect] (width / height) gives, unless
         * that is over [MAX_RENDER_HEIGHT] or [MAX_RENDER_PIXELS]; then narrower,
         * keeping the aspect, so an extreme page shape (a long receipt) fits.
         */
        private fun fit(widthPx: Int, aspect: Float): Pair<Int, Int> {
            fun heightFor(width: Int) = (width / aspect).roundToInt().coerceAtLeast(1)
            var width = minOf(
                widthPx.toDouble(),
                MAX_RENDER_HEIGHT * aspect.toDouble(),
                kotlin.math.sqrt(MAX_RENDER_PIXELS * aspect.toDouble()),
            ).toInt().coerceAtLeast(1)
            // Rounding the height can tip it just over; step down until it fits.
            while (width > 1 && (heightFor(width) > MAX_RENDER_HEIGHT || width.toLong() * heightFor(width) > MAX_RENDER_PIXELS)) width--
            return width to heightFor(width).coerceAtMost(MAX_RENDER_HEIGHT)
        }

        /**
         * Worker thread. [PdfOpen.Unsupported] below Android 11 (no memfd),
         * without touching the item; [PdfOpen.TooLarge] above [MAX_PDF_BYTES],
         * without decrypting; [PdfOpen.CannotRead] for a damaged or
         * password-protected PDF, with everything closed and the memory wiped.
         * A vault error, the lock included, is thrown.
         */
        fun open(vault: UnlockedVaultV2, item: ItemV2): PdfOpen {
            if (Build.VERSION.SDK_INT < 30) return PdfOpen.Unsupported
            if (item.plaintextSize > MAX_PDF_BYTES) return PdfOpen.TooLarge
            return openInMemory(vault, item)
        }

        @RequiresApi(30)
        private fun openInMemory(vault: UnlockedVaultV2, item: ItemV2): PdfOpen {
            val opened = vault.openItem(item.id)
            var memory: FileDescriptor? = null
            var written = 0L
            var renderer: PdfRenderer? = null
            try {
                val fd = Os.memfd_create("v", OsConstants.MFD_CLOEXEC)
                memory = fd
                opened.reader.readAll { bytes, offset, count ->
                    writeFully(fd, bytes, offset, count)
                    written += count
                }
                val copy = ParcelFileDescriptor.dup(fd)
                renderer = try {
                    PdfRenderer(copy) // owns copy from here on, and closes it
                } catch (e: Throwable) {
                    runCatching { copy.close() } // a renderer that failed to open does not
                    throw e
                }
                return PdfOpen.Opened(AndroidPdfDocument(opened, fd, written, renderer))
            } catch (e: Throwable) {
                renderer?.let { runCatching { it.close() } }
                memory?.let { wipeAndClose(it, written) }
                runCatching { opened.close() }
                // A lock mid-read wipes the key under readAll, which then fails with
                // an IllegalStateException (or the closed file with an IOException).
                if (vault.isLocked) throw VaultLockedException()
                return when (e) {
                    is SecurityException, is IOException, is ErrnoException -> PdfOpen.CannotRead
                    else -> throw e
                }
            }
        }

        internal fun writeFully(fd: FileDescriptor, bytes: ByteArray, offset: Int, count: Int) {
            var at = offset
            val end = offset + count
            while (at < end) at += Os.write(fd, bytes, at, end - at)
        }

        /**
         * Best effort, never throws: zeros over the first [length] bytes, then
         * the memfd cut to nothing and closed.
         */
        internal fun wipeAndClose(fd: FileDescriptor, length: Long) {
            runCatching {
                val zeros = ByteArray(ZERO_CHUNK)
                var at = 0L
                while (at < length) {
                    val n = Os.pwrite(fd, zeros, 0, minOf(ZERO_CHUNK.toLong(), length - at).toInt(), at)
                    if (n <= 0) break
                    at += n
                }
            }
            runCatching { Os.ftruncate(fd, 0) }
            runCatching { Os.close(fd) }
        }
    }
}

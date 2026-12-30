package app.fl

import android.app.Service
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import com.cairnlabs.core.sandbox.SandboxProtocol
import com.cairnlabs.core.viewer.AndroidPhotos
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Sandboxed decoding (private gallery, built on Owner's go-ahead of 2026-12-23, awaiting his review): pictures are
 * decoded here, in an isolated process with no permissions, no files and no network, so a picture made to crash or take
 * over a native decoder reaches neither the vault's keys nor its files. A crash here ends only this process.
 *
 * What comes in is a picture's encoded bytes through a pipe, or a PDF as anonymous memory (PDF text, 2026-12-25); what
 * goes out is pixels through another pipe. Nothing is
 * written to a file. Every array is zeroed after use, and [SandboxProtocol.END] ends the process at once, so a lock leaves
 * nothing of a picture behind in it. Neutral name, as the app's other components (P15.4).
 */
class ImageWork : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            SandboxProtocol.DECODE -> {
                decode(data, reply)
                true
            }
            SandboxProtocol.PDF_PAGE -> {
                pdfPage(data, reply)
                true
            }
            SandboxProtocol.PDF_DONE -> {
                pdfDone()
                true
            }
            SandboxProtocol.END -> {
                Process.killProcess(Process.myPid())
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** Leaving the last client ends the process: nothing of a picture stays in memory. */
    override fun onUnbind(intent: Intent?): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    private fun decode(data: Parcel, reply: Parcel?) {
        val input: ParcelFileDescriptor? = data.readFileDescriptor()
        val length = data.readInt()
        val longEdge = data.readInt()
        val output: ParcelFileDescriptor? = data.readFileDescriptor()
        if (input == null || output == null || length <= 0 || length > SandboxProtocol.MAX_BYTES || longEdge <= 0) {
            input?.close(); output?.close()
            reply?.writeInt(0); reply?.writeInt(0)
            return
        }
        val bytes = ByteArray(length)
        try {
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(input)).use { it.readFully(bytes) }
            val bitmap = AndroidPhotos.decodeBytes(bytes, longEdge)
            bytes.fill(0)
            if (bitmap == null) {
                output.close()
                reply?.writeInt(0); reply?.writeInt(0)
                return
            }
            val w = bitmap.width
            val h = bitmap.height
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            if (bitmap.isMutable) bitmap.eraseColor(0)
            bitmap.recycle()
            reply?.writeInt(w); reply?.writeInt(h)
            send(px, output)
        } catch (e: Exception) {
            bytes.fill(0)
            runCatching { output.close() }
            reply?.writeInt(0); reply?.writeInt(0)
        } catch (e: OutOfMemoryError) {
            bytes.fill(0)
            runCatching { output.close() }
            reply?.writeInt(0); reply?.writeInt(0)
        }
    }

    /** [px] through [output] on a thread of its own: the client reads only after the call returns, and a pipe holds little. */
    private fun send(px: IntArray, output: ParcelFileDescriptor) {
        Thread {
            val buf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.BIG_ENDIAN)
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                    var i = 0
                    while (i < px.size) {
                        buf.clear()
                        while (i < px.size && buf.remaining() >= 4) buf.putInt(px[i++])
                        out.write(buf.array(), 0, buf.position())
                    }
                }
            } catch (_: Exception) {
            } finally {
                px.fill(0)
                buf.array().fill(0)
            }
        }.start()
    }

    /** The PDF last opened here, kept for its next page; the memory's device and inode say which PDF it is. */
    private val pdfLock = Any()
    private var openPdf: PdfRenderer? = null
    private var openPdfKey: Pair<Long, Long>? = null

    /** [SandboxProtocol.PDF_DONE]: the app is done with the PDF, so it is closed here too. */
    private fun pdfDone() = synchronized(pdfLock) {
        runCatching { openPdf?.close() }
        openPdf = null
        openPdfKey = null
    }

    /**
     * The renderer for the PDF in [memory]: the one kept open when it is the same memory (so a PDF is parsed once, not
     * once a page), else a new one, which closes the one before. Takes [memory] either way. Under [pdfLock].
     */
    private fun rendererFor(memory: ParcelFileDescriptor): PdfRenderer {
        val key = runCatching { Os.fstat(memory.fileDescriptor).let { it.st_dev to it.st_ino } }.getOrNull()
        val kept = openPdf
        if (kept != null && key != null && key == openPdfKey) {
            runCatching { memory.close() }
            return kept
        }
        pdfDone()
        val made = try {
            PdfRenderer(memory) // owns memory from here on, and closes it
        } catch (e: Throwable) {
            runCatching { memory.close() } // a renderer that failed to open does not
            throw e
        }
        if (key != null) {
            openPdf = made
            openPdfKey = key
        }
        return made
    }

    /**
     * A PDF page drawn here ([SandboxProtocol.PDF_PAGE], PDF text): the PDF comes as anonymous memory, open for reading
     * only, read by Android's [PdfRenderer] in this process, so a PDF made to attack the renderer reaches only this
     * process. Replies the page count, width and height (0 and 0 for none), then sends the pixels.
     */
    private fun pdfPage(data: Parcel, reply: Parcel?) {
        val memory: ParcelFileDescriptor? = data.readFileDescriptor()
        val page = data.readInt()
        val longEdge = data.readInt()
        val output: ParcelFileDescriptor? = data.readFileDescriptor()
        fun none(count: Int) {
            runCatching { output?.close() }
            reply?.writeInt(count); reply?.writeInt(0); reply?.writeInt(0)
        }
        if (memory == null || output == null || longEdge <= 0) {
            runCatching { memory?.close() }
            return none(0)
        }
        var renderer: PdfRenderer? = null
        var px: IntArray? = null
        var failed = false
        synchronized(pdfLock) { try {
            renderer = rendererFor(memory)
            val count = renderer.pageCount
            if (page !in 0 until count) return none(count)
            renderer.openPage(page).use { p ->
                val pw = p.width.coerceAtLeast(1)
                val ph = p.height.coerceAtLeast(1)
                var scale = longEdge.toDouble() / maxOf(pw, ph)
                if (pw * scale * ph * scale > SandboxProtocol.MAX_PIXELS) scale = sqrt(SandboxProtocol.MAX_PIXELS.toDouble() / (pw.toDouble() * ph))
                val w = (pw * scale).toInt().coerceIn(1, 8192)
                val h = (ph * scale).toInt().coerceIn(1, 8192)
                if (w.toLong() * h > SandboxProtocol.MAX_PIXELS) return none(count)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                // PdfRenderer draws onto what is there; a page has no background of its own.
                bitmap.eraseColor(Color.WHITE)
                p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val pixels = IntArray(w * h).also { px = it }
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                bitmap.eraseColor(0)
                bitmap.recycle()
                reply?.writeInt(count); reply?.writeInt(w); reply?.writeInt(h)
                send(pixels, output)
                px = null
            }
        } catch (e: Exception) {
            failed = true
            px?.fill(0)
            none(0)
        } catch (e: OutOfMemoryError) {
            failed = true
            px?.fill(0)
            none(0)
        } finally {
            // A renderer not kept (no key), or one that failed, is closed now.
            if (failed || renderer !== openPdf) {
                if (renderer === openPdf) pdfDone() else runCatching { renderer?.close() }
            }
        } }
    }
}

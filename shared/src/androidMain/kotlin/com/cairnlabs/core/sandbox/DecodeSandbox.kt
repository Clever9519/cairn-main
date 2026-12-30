package com.cairnlabs.core.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.SmartFile
import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The calls between the app and its isolated decoding process (`app.fl.ImageWork`). */
object SandboxProtocol {
    const val DECODE = 1
    const val END = 2

    /**
     * A PDF page drawn (PDF text, Owner 2026-12-25): in, the PDF as anonymous memory (a memfd, never a file), the page
     * (from 0; -1 for its page count only), the longest side, and a pipe; back, the page count, width and height, then the
     * pixels through the pipe as for [DECODE].
     */
    const val PDF_PAGE = 3

    /** One-way: the app is done with the PDF it last sent, so the sandbox closes it too (it keeps it open between pages). */
    const val PDF_DONE = 4

    /** The largest encoded picture sent: as the viewer's limit. */
    const val MAX_BYTES = 128 shl 20

    /** The most pixels taken back: 4096 x 4096. */
    const val MAX_PIXELS = 4096 * 4096
}

/**
 * Sandboxed decoding (private gallery, built on Owner's go-ahead of 2026-12-23, awaiting his review). Decodes a vault
 * photo in an isolated process ([SandboxProtocol]), so a hostile picture can crash or take over only that process.
 *
 * - **Plaintext:** the photo's bytes go from the vault's reader straight into a pipe, and the pixels come back through
 *   another; no file, and the only copies here are arrays the caller wipes.
 * - **A crash** there is a null here (the item is skipped), never a crash of the app; the next call starts the process again.
 * - **A hang** there ends the process after [TIMEOUT_MS] ([Deadline]), so one picture never stops all reading (review 9.3).
 * - **The lock:** [end] ends the process at once (its memory goes with it) and lets the binding go.
 * - **Used by** text search's indexing, which decodes pictures by itself after every unlock, and draws the PDF pages that
 *   have no text layer ([pdfPage]). Worker threads only.
 */
class DecodeSandbox(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()

    /**
     * One picture or PDF page at a time, whoever asks: a process that ends takes every call with it, and a PDF would be
     * blamed for a photo. Waited for by the workers alone, never by [end].
     */
    private val turn = Any()
    private var binder: IBinder? = null
    private var connection: ServiceConnection? = null

    /** Moved on by every [end], so a binding that was still being made when a lock came is let go at once. */
    @Volatile
    private var generation = 0

    /** [file]'s pixels, upright and fitted to [longEdge], or null if it could not be decoded there. */
    fun pixels(file: SmartFile, longEdge: Int): ScanArgb? =
        pixels(file.size, longEdge) { sink -> file.open().use { opened -> opened.reader.readAll(sink) } }

    /** The pixels of a picture already in memory (an item's preview). [encoded] stays the caller's to wipe. */
    fun pixels(encoded: ByteArray, longEdge: Int): ScanArgb? =
        pixels(encoded.size.toLong(), longEdge) { sink -> sink.write(encoded, 0, encoded.size) }

    /** [size] is exactly what [send] gives: the other side reads that many bytes before it decodes. */
    private fun pixels(size: Long, longEdge: Int, send: (ByteSink) -> Unit): ScanArgb? = inTurn { decode(size, longEdge, send) }

    /** [ask] when it is its turn; null when a lock came while it waited, so the process is not started again for it. */
    private fun <T : Any> inTurn(ask: () -> T?): T? {
        val started = generation
        return synchronized(turn) { if (generation == started) ask() else null }
    }

    private fun decode(size: Long, longEdge: Int, send: (ByteSink) -> Unit): ScanArgb? {
        if (size <= 0 || size > SandboxProtocol.MAX_BYTES) return null
        val service = bound() ?: return null
        val input = ParcelFileDescriptor.createPipe()
        val output = ParcelFileDescriptor.createPipe()
        // The photo goes into the pipe on a thread of its own, while the other side reads it.
        val writer = Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(input[1]).use { out ->
                    send(ByteSink { b, off, len -> out.write(b, off, len) })
                }
            } catch (_: Exception) {
            }
        }
        writer.start()
        val reply = Parcel.obtain()
        val deadline = Deadline(service)
        try {
            val answered = call(service, SandboxProtocol.DECODE, reply) { data ->
                data.writeFileDescriptor(input[0].fileDescriptor)
                data.writeInt(size.toInt())
                data.writeInt(longEdge)
                data.writeFileDescriptor(output[1].fileDescriptor)
                input[0].close()
                output[1].close()
            }
            if (!answered) return null
            val w = reply.readInt()
            val h = reply.readInt()
            return readPixels(output[0], w, h)
        } catch (_: android.os.DeadObjectException) {
            // The picture ended the process, or took too long and was ended: that is what the sandbox is for.
            forget()
            return null
        } catch (_: Exception) {
            return null
        } finally {
            deadline.close()
            reply.recycle()
            runCatching { input[0].close() }
            runCatching { output[0].close() }
            runCatching { output[1].close() }
            writer.join(2_000)
        }
    }

    /**
     * What [pdfPage] gave: the PDF's page count, and the page's pixels unless only the count was asked or it failed.
     * [pdfFault]: the PDF itself made it fail, by taking longer than [TIMEOUT_MS] or by ending the process.
     */
    class PdfPage(val pageCount: Int, val pixels: ScanArgb?, val pdfFault: Boolean = false)

    /**
     * Page [page] of the PDF in [memory] (an fd the caller owns and wipes, open for reading only), drawn on white in the
     * sandbox and fitted to [longEdge]; [page] -1 asks only the page count. Null when the sandbox could not be reached. A
     * call that takes longer than [TIMEOUT_MS] ends the sandbox process, so it returns with [PdfPage.pdfFault].
     */
    fun pdfPage(memory: java.io.FileDescriptor, page: Int, longEdge: Int): PdfPage? = inTurn { drawPage(memory, page, longEdge) }

    private fun drawPage(memory: java.io.FileDescriptor, page: Int, longEdge: Int): PdfPage? {
        val service = bound() ?: return null
        val output = ParcelFileDescriptor.createPipe()
        val reply = Parcel.obtain()
        val deadline = Deadline(service)
        try {
            val answered = call(service, SandboxProtocol.PDF_PAGE, reply) { data ->
                data.writeFileDescriptor(memory)
                data.writeInt(page)
                data.writeInt(longEdge)
                data.writeFileDescriptor(output[1].fileDescriptor)
                output[1].close()
            }
            if (!answered) return null
            val count = reply.readInt()
            val w = reply.readInt()
            val h = reply.readInt()
            if (page < 0 || w <= 0 || h <= 0) return PdfPage(count.coerceAtLeast(0), null)
            val pixels = readPixels(output[0], w, h)
            if (pixels == null && deadline.passed) return PdfPage(0, null, pdfFault = true)
            return PdfPage(count.coerceAtLeast(0), pixels)
        } catch (_: android.os.DeadObjectException) {
            // The PDF ended the process, or took too long and was ended: either way it was this PDF.
            forget()
            return PdfPage(0, null, pdfFault = true)
        } catch (_: Exception) {
            return if (deadline.passed) PdfPage(0, null, pdfFault = true) else null
        } finally {
            deadline.close()
            reply.recycle()
            runCatching { output[0].close() }
            runCatching { output[1].close() }
        }
    }

    /** After the last [pdfPage] of a PDF: the sandbox lets go of it. Never binds; any thread. */
    fun pdfDone() {
        val b = synchronized(lock) { binder } ?: return
        runCatching {
            val p = Parcel.obtain()
            try { b.transact(SandboxProtocol.PDF_DONE, p, null, IBinder.FLAG_ONEWAY) } finally { p.recycle() }
        }
    }

    /**
     * One call to [service], its data written by [fill]. The data goes back before this returns, not after the pixels are
     * read: it holds its own copy of each pipe's end, and while a writing end is open here, reading a pipe whose other
     * process has ended would wait for ever.
     */
    private fun call(service: IBinder, code: Int, reply: Parcel, fill: (Parcel) -> Unit): Boolean {
        val data = Parcel.obtain()
        return try {
            fill(data)
            service.transact(code, data, reply, 0)
        } finally {
            data.recycle()
        }
    }

    /**
     * Ends the decoding process if the call, or sending its pixels back, takes longer than [TIMEOUT_MS]: whatever waits
     * for it then returns. Runs from when it is made until [close].
     */
    private inner class Deadline(service: IBinder) : AutoCloseable {
        private val finished = CountDownLatch(1)

        /** The time ran out, so the process was ended for being too slow. */
        @Volatile
        var passed = false
            private set

        init {
            val watchdog = Thread {
                try {
                    if (!finished.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        passed = true
                        stopProcess(service)
                    }
                } catch (_: InterruptedException) {
                }
            }
            watchdog.isDaemon = true
            watchdog.start()
        }

        override fun close() = finished.countDown()
    }

    /** Ends the decoding process behind [service] at once (a one-way call it answers on another thread), and lets it go. */
    private fun stopProcess(service: IBinder) {
        runCatching {
            val p = Parcel.obtain()
            try { service.transact(SandboxProtocol.END, p, null, IBinder.FLAG_ONEWAY) } finally { p.recycle() }
        }
        forget()
    }

    /** [w] x [h] pixels from [input], big-endian ARGB as the service writes them; null when they do not all come. */
    private fun readPixels(input: ParcelFileDescriptor, w: Int, h: Int): ScanArgb? {
        if (w <= 0 || h <= 0 || w.toLong() * h > SandboxProtocol.MAX_PIXELS) return null
        val px = IntArray(w * h)
        val chunk = ByteArray(64 * 1024)
        try {
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(input)).use { din ->
                var i = 0
                while (i < px.size) {
                    val n = minOf(chunk.size / 4, px.size - i) * 4
                    din.readFully(chunk, 0, n)
                    var k = 0
                    while (k < n) {
                        px[i++] = ((chunk[k].toInt() and 0xFF) shl 24) or ((chunk[k + 1].toInt() and 0xFF) shl 16) or
                            ((chunk[k + 2].toInt() and 0xFF) shl 8) or (chunk[k + 3].toInt() and 0xFF)
                        k += 4
                    }
                }
            }
        } catch (e: Exception) {
            px.fill(0)
            return null
        } finally {
            chunk.fill(0)
        }
        return ScanArgb(px, w, h)
    }

    /** At the lock: ends the decoding process, so nothing of a picture stays in its memory. Any thread. */
    fun end() {
        val (b, c) = synchronized(lock) { generation++; (binder to connection).also { binder = null; connection = null } }
        if (b != null) runCatching {
            val p = Parcel.obtain()
            try { b.transact(SandboxProtocol.END, p, null, IBinder.FLAG_ONEWAY) } finally { p.recycle() }
        }
        if (c != null) runCatching { appContext.unbindService(c) }
    }

    private fun forget() {
        val c = synchronized(lock) { connection.also { binder = null; connection = null } }
        if (c != null) runCatching { appContext.unbindService(c) }
    }

    /** The bound service, binding first if needed; waits up to five seconds. Worker thread. */
    private fun bound(): IBinder? {
        synchronized(lock) { binder?.takeIf { it.isBinderAlive }?.let { return it } }
        forget()
        val started = generation
        val ready = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                synchronized(lock) { binder = service }
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(lock) { binder = null }
            }
        }
        val intent = Intent().setComponent(ComponentName(appContext, SERVICE))
        val ok = runCatching { appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!ok) return null
        synchronized(lock) { connection = conn }
        ready.await(5, TimeUnit.SECONDS)
        if (generation != started) {
            // A lock came while it bound: nothing may run there now.
            runCatching { appContext.unbindService(conn) }
            synchronized(lock) { if (connection === conn) { connection = null; binder = null } }
            return null
        }
        return synchronized(lock) { binder }
    }

    companion object {
        /** In the app module, under a neutral name like the app's other components. */
        const val SERVICE = "app.fl.ImageWork"

        /** The longest one picture or PDF page may take to decode and send: a normal one takes well under a second. */
        const val TIMEOUT_MS = 20_000L
    }
}

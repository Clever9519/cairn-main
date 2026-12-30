package com.cairnlabs.core.smart.text

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.cairnlabs.core.files.AndroidPdfDocument
import com.cairnlabs.core.sandbox.DecodeSandbox
import com.cairnlabs.core.scan.ScanArgb
import java.io.FileDescriptor

/**
 * A PDF's pages drawn for text reading (PDF text, Owner 2026-12-25), in the decoding sandbox, never in the app's own
 * process: the PDF is copied into anonymous memory (a memfd, as the PDF reader does, no name in any folder) and each page
 * is drawn there by the isolated process. The sandbox gets the memory for reading only: a second descriptor opened
 * read-only, or, where the phone does not allow that, the memory sealed against writing and growing. [close] overwrites
 * the memory with zeros (sealed memory cannot be: its pages are handed back by cutting it to nothing), cuts it to nothing
 * and closes it. Android 11 and later (memfd); earlier phones read PDFs' text layers only.
 *
 * A drawing that took too long, or ended the sandbox, counts in [badPages]; text reading stops drawing that PDF after
 * [PdfLines.MAX_BAD_PAGES] of them.
 */
@RequiresApi(30)
class AndroidPdfPictures private constructor(
    private val sandbox: DecodeSandbox,
    private val memory: FileDescriptor,
    /** What the sandbox gets: open for reading only, or [memory] itself once sealed. */
    private val shared: FileDescriptor,
    private val length: Long,
) : PdfPictures {
    private var closed = false

    override var badPages = 0
        private set

    override val pageCount: Int by lazy { if (closed) 0 else call(-1, 1)?.pageCount ?: 0 }

    override fun page(index: Int, longSide: Int): ScanArgb? =
        if (closed || index < 0) null else call(index, longSide)?.pixels

    private fun call(index: Int, longSide: Int): DecodeSandbox.PdfPage? {
        val got = sandbox.pdfPage(shared, index, longSide)
        if (got?.pdfFault == true) badPages++
        return got
    }

    override fun close() {
        if (closed) return
        closed = true
        sandbox.pdfDone()
        if (shared !== memory) runCatching { Os.close(shared) }
        AndroidPdfDocument.wipeAndClose(memory, length)
    }

    companion object {
        /** memfd_create's MFD_ALLOW_SEALING, and fcntl's sealing call and seals (Linux; not in OsConstants). */
        private const val MFD_ALLOW_SEALING = 0x0002
        private const val F_ADD_SEALS = 1033
        private const val F_SEAL_SEAL = 0x0001
        private const val F_SEAL_GROW = 0x0004
        private const val F_SEAL_WRITE = 0x0008

        /** [pdf] copied into anonymous memory for [sandbox]; null below Android 11 or when the memory cannot be made. */
        fun open(sandbox: DecodeSandbox, pdf: ByteArray): PdfPictures? {
            if (Build.VERSION.SDK_INT < 30) return null
            return create(sandbox, pdf)
        }

        @RequiresApi(30)
        private fun create(sandbox: DecodeSandbox, pdf: ByteArray): PdfPictures? {
            var fd: FileDescriptor? = null
            return try {
                val made = runCatching { Os.memfd_create("v", OsConstants.MFD_CLOEXEC or MFD_ALLOW_SEALING) }
                    .getOrElse { Os.memfd_create("v", OsConstants.MFD_CLOEXEC) }
                fd = made
                AndroidPdfDocument.writeFully(made, pdf, 0, pdf.size)
                val shared = readOnly(made) ?: sealed(made) ?: throw IllegalStateException("no read-only memory")
                AndroidPdfPictures(sandbox, made, shared, pdf.size.toLong())
            } catch (e: Exception) {
                fd?.let { AndroidPdfDocument.wipeAndClose(it, pdf.size.toLong()) }
                null
            }
        }

        /** A second descriptor of [memory], opened for reading only through /proc; null where the phone refuses it. */
        private fun readOnly(memory: FileDescriptor): FileDescriptor? {
            var ro: FileDescriptor? = null
            return try {
                val number = ParcelFileDescriptor.dup(memory).use { dup ->
                    val opened = Os.open("/proc/self/fd/${dup.fd}", OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
                    ro = opened
                    opened
                }
                if ((Os.fcntlInt(number, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE) != OsConstants.O_RDONLY) {
                    throw IllegalStateException("not read-only")
                }
                number
            } catch (e: Exception) {
                ro?.let { runCatching { Os.close(it) } }
                null
            }
        }

        /** [memory] itself, sealed so that nothing can write to it or grow it (it can still be cut, for the wipe); null if not. */
        private fun sealed(memory: FileDescriptor): FileDescriptor? = try {
            Os.fcntlInt(memory, F_ADD_SEALS, F_SEAL_WRITE or F_SEAL_GROW or F_SEAL_SEAL)
            memory
        } catch (e: Exception) {
            null
        }
    }
}

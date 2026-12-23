package com.cairnlabs.core.files

import androidx.compose.ui.graphics.ImageBitmap

/**
 * An open PDF for the in-vault reader (P16.5), held in memory only. Every
 * call may run on a worker thread; calls are serialised inside. The screen
 * keeps at most 3 rendered pages and drops the rest.
 *
 * Closing it, or the vault locking, releases everything; every call after
 * that throws [IllegalStateException]. [close] itself never throws.
 */
interface PdfDocumentModel : AutoCloseable {
    val pageCount: Int

    /** Page [index]'s width divided by its height. */
    fun pageAspect(index: Int): Float

    /**
     * Page [index] drawn on white, [widthPx] wide and as tall as its aspect
     * gives. render may return a narrower bitmap than asked for an extreme
     * page shape, so a very tall page stays within a pixel budget.
     */
    fun render(index: Int, widthPx: Int): ImageBitmap
}

/** What opening a PDF item gave. */
sealed interface PdfOpen {
    class Opened(val doc: PdfDocumentModel) : PdfOpen

    /** Larger than the reader holds in memory. */
    data object TooLarge : PdfOpen

    /** This phone cannot read a PDF from memory. */
    data object Unsupported : PdfOpen

    /** Damaged, or protected by a password. */
    data object CannotRead : PdfOpen
}

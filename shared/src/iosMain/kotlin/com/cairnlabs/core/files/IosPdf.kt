package com.cairnlabs.core.files

import androidx.compose.ui.graphics.ImageBitmap
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.IosHeldData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.PDFKit.PDFDocument
import platform.PDFKit.kPDFDisplayBoxCropBox
import kotlin.concurrent.AtomicReference

/**
 * P33.12: a PDF item open for Apple's own viewer (PDFKit), from memory ([IosHeldData]), as `AndroidPdfDocument` is for
 * Android's. SwiftUI draws [document]; [render] is only Android's way and is not used here. The vault's lock lets go of
 * the document and its memory.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPdf private constructor(private val held: IosHeldData, made: PDFDocument) : PdfDocumentModel {
    private val shown = AtomicReference<PDFDocument?>(made)

    /** The document for the viewer; null once closed or locked. */
    val document: PDFDocument? get() = shown.value

    override val pageCount: Int = made.pageCount.toInt()

    init {
        held.onGone { shown.value = null }
    }

    override fun pageAspect(index: Int): Float {
        val page = checkNotNull(shown.value) { "closed" }.pageAtIndex(index.toULong()) ?: return 1f
        return page.boundsForBox(kPDFDisplayBoxCropBox).useContents {
            if (size.width > 0 && size.height > 0) (size.width / size.height).toFloat() else 1f
        }
    }

    override fun render(index: Int, widthPx: Int): ImageBitmap = throw UnsupportedOperationException("PDFKit draws the pages")

    override fun close() {
        shown.value = null
        held.close()
    }

    companion object {
        /** The largest PDF read into memory, as on Android. */
        const val MAX_BYTES = 100L shl 20

        /** Worker thread. A damaged, empty or password-protected PDF is [PdfOpen.CannotRead]. The lock is thrown. */
        fun open(vault: UnlockedVaultV2, item: ItemV2): PdfOpen {
            if (item.plaintextSize > MAX_BYTES) return PdfOpen.TooLarge
            val held = IosHeldData.of(vault, item) ?: return PdfOpen.CannotRead
            val data = held.data
            // Apple's initialiser gives nothing for bytes that are no PDF.
            val document = data?.let { runCatching { PDFDocument(data = it) }.getOrNull() }
            if (document == null || document.isLocked() || document.pageCount.toInt() == 0) {
                held.close()
                if (vault.isLocked) throw VaultLockedException()
                return PdfOpen.CannotRead
            }
            return PdfOpen.Opened(IosPdf(held, document))
        }
    }
}

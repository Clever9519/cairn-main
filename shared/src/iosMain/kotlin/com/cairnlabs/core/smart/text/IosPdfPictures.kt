package com.cairnlabs.core.smart.text

import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.smart.IosPixels
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGAffineTransformMake
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextClipToRect
import platform.CoreGraphics.CGContextConcatCTM
import platform.CoreGraphics.CGContextDrawPDFPage
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGDataProviderCreateWithData
import platform.CoreGraphics.CGDataProviderRef
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGPDFDocumentCreateWithProvider
import platform.CoreGraphics.CGPDFDocumentGetNumberOfPages
import platform.CoreGraphics.CGPDFDocumentGetPage
import platform.CoreGraphics.CGPDFDocumentIsUnlocked
import platform.CoreGraphics.CGPDFDocumentRef
import platform.CoreGraphics.CGPDFDocumentRelease
import platform.CoreGraphics.CGPDFPageGetBoxRect
import platform.CoreGraphics.CGPDFPageGetRotationAngle
import platform.CoreGraphics.CGRectIntersection
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreGraphics.kCGPDFCropBox
import platform.CoreGraphics.kCGPDFMediaBox
import platform.Foundation.NSQualityOfServiceUtility
import platform.Foundation.NSThread
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcmp
import platform.posix.memcpy
import platform.posix.memset
import kotlin.time.TimeSource

/**
 * A PDF's pages drawn for text reading on iPhone, as Android's `AndroidPdfPictures`: from memory only, never a file (iPhone
 * rule 6). iOS gives an app no decoding process of its own, so Core Graphics draws in the app, and a page cannot be stopped
 * half way. Each drawing therefore has a thread of its own ([OwnThreadPdf]): reading waits for it 20 s at most, and stops
 * waiting at once at a lock, a pause or a stop. A PDF that took too long is not tried again.
 *
 * **What stays in memory then, plainly.** Normally the PDF's copy is zeroed at [close] and a page's picture once it is
 * read, a lock included. But if the vault locks, or the 20 s end, while Core Graphics is still inside a page, then until
 * it leaves that page these stay, decrypted, in the app's memory, also while the app is locked and in the background:
 * - the whole PDF ([PdfLines.MAX_PDF_BYTES], 32 MB, at most),
 * - the page being drawn (15 MB at most), as far as it is drawn,
 * - what Core Graphics itself keeps of it (its fonts and pictures), which we can never reach.
 * Its thread zeroes the first two as soon as it is out of the page, usually within a second. A page made never to end keeps
 * them until iOS ends the app. No key is among them, no name, nothing of another item. At most [OwnThreadPdf.MAX_LEFT]
 * PDFs can be in this state. Android has no such rest: there the drawing process is ended. Whether this is good enough is
 * Owner's to decide before text reading is switched on.
 */
internal object IosPdfPictures {
    private val left = LeftDraws()

    /**
     * [pdf] for reading; it stays the caller's to wipe. Null when it is no PDF, or asks for a password. [unlocked] is asked
     * while a drawing is waited for, beside what the reader itself asks: false ends the waiting.
     */
    fun open(pdf: ByteArray, unlocked: () -> Boolean): PdfPictures? =
        if (pdf.isEmpty()) null else OwnThreadPdf.open(pdf, { CgPaper.of(pdf) }, left, Threads, unlocked)

    /**
     * [done] once no drawing is left behind, at once when there is none; on any thread, and never if one never ends. For the
     * lock: the app asks iOS for time until then, so that a page about to end is wiped before the app is suspended.
     */
    fun whenNoneIsLeft(done: () -> Unit) = left.whenNone(done)

    private object Threads : DrawThreads {
        /** Room for PDFs with forms inside forms: a thread's usual half a megabyte is little. */
        private const val STACK_BYTES = 4 shl 20
        private val from = TimeSource.Monotonic.markNow()

        override fun start(block: () -> Unit) {
            NSThread { autoreleasepool { block() } }.apply {
                stackSize = STACK_BYTES.convert()
                qualityOfService = NSQualityOfServiceUtility
                start()
            }
        }

        override fun now(): Long = from.elapsedNow().inWholeMilliseconds
        override fun nap(ms: Long) = NSThread.sleepForTimeInterval(ms / 1000.0)
    }
}

/** A PDF in memory of our own, and Core Graphics' document over it. */
@OptIn(ExperimentalForeignApi::class)
private class CgPaper(private val memory: CPointer<ByteVar>, private val size: Int) : PdfPaper {
    private var provider: CGDataProviderRef? = null
    private var document: CGPDFDocumentRef? = null

    override fun open(): Int {
        // From here the memory is the provider's, which is held until [release]: Core Graphics may keep it a while longer.
        val held = CGDataProviderCreateWithData(null, memory, size.convert(), wipeAndFree) ?: return 0
        provider = held
        val made = CGPDFDocumentCreateWithProvider(held) ?: return 0
        document = made
        return if (CGPDFDocumentIsUnlocked(made)) CGPDFDocumentGetNumberOfPages(made).toInt().coerceAtLeast(0) else 0
    }

    override fun draw(index: Int, longSide: Int): ScanArgb? {
        // Core Graphics counts pages from 1. The page belongs to the document.
        val page = CGPDFDocumentGetPage(document ?: return null, (index + 1).convert()) ?: return null
        val media = CGPDFPageGetBoxRect(page, kCGPDFMediaBox)
        val crop = CGRectIntersection(CGPDFPageGetBoxRect(page, kCGPDFCropBox), media)
        val turn = CGPDFPageGetRotationAngle(page)
        fun of(box: kotlinx.cinterop.CValue<platform.CoreGraphics.CGRect>) =
            box.useContents { PdfPagePlace.of(origin.x, origin.y, size.width, size.height, turn, longSide) }
        val inCrop = of(crop)
        val place = inCrop ?: of(media) ?: return null
        val rowBytes = place.width * 4
        val rgba = ByteArray(rowBytes * place.height)
        val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return null
        try {
            return rgba.usePinned { pin ->
                val info = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
                val context = CGBitmapContextCreate(pin.addressOf(0), place.width.convert(), place.height.convert(), 8u, rowBytes.convert(), space, info)
                    ?: return@usePinned null
                try {
                    // A page has no background of its own.
                    CGContextSetRGBFillColor(context, 1.0, 1.0, 1.0, 1.0)
                    CGContextFillRect(context, CGRectMake(0.0, 0.0, place.width.toDouble(), place.height.toDouble()))
                    CGContextConcatCTM(context, CGAffineTransformMake(place.a, place.b, place.c, place.d, place.tx, place.ty))
                    CGContextClipToRect(context, if (inCrop != null) crop else media)
                    CGContextDrawPDFPage(context, page)
                } finally {
                    CGContextRelease(context)
                }
                IosPixels.fromPremultipliedRgba(rgba, place.width, place.height, rowBytes)
            }
        } finally {
            rgba.fill(0)
            CGColorSpaceRelease(space)
        }
    }

    override fun same(pdf: ByteArray): Boolean =
        pdf.size == size && pdf.usePinned { memcmp(it.addressOf(0), memory, size.convert()) == 0 }

    override fun release() {
        document?.let { CGPDFDocumentRelease(it) }
        document = null
        val held = provider
        provider = null
        if (held != null) {
            CGDataProviderRelease(held)
        } else {
            memset(memory, 0, size.convert())
            free(memory)
        }
    }

    companion object {
        /** Zeroes and frees the PDF's copy once Core Graphics has let go of it. */
        private val wipeAndFree = staticCFunction { _: COpaquePointer?, data: COpaquePointer?, size: ULong ->
            if (data != null) memset(data, 0, size.convert())
            free(data)
        }

        fun of(pdf: ByteArray): CgPaper? {
            val memory = malloc(pdf.size.convert())?.reinterpret<ByteVar>() ?: return null
            pdf.usePinned { memcpy(memory, it.addressOf(0), pdf.size.convert()) }
            return CgPaper(memory, pdf.size)
        }
    }
}

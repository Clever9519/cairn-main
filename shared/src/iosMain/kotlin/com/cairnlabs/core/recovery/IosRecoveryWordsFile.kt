package com.cairnlabs.core.recovery

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingWithoutOverwriting
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileWriteFileExistsError
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableData
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.resetBytesInRange
import platform.Foundation.writeToURL
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIGraphicsBeginPDFContextToData
import platform.UIKit.UIGraphicsBeginPDFPage
import platform.UIKit.UIGraphicsEndPDFContext
import platform.UIKit.drawAtPoint

/**
 * The recovery words page as a PDF, written straight from memory into the folder the owner picked (rule 2's exception;
 * approved by Owner 2026-12-22, choice 3). Never a temp file: the page is drawn into memory, written once, and the
 * memory is zeroed. An older file is never replaced: the new one gets the next free name. The page is Android's
 * ([RecoveryWordsPage]). Any thread but the main one, which a cloud folder could keep waiting.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosRecoveryWordsFile {

    private const val WIDTH = 595.0 // A4 at 72 points an inch
    private const val HEIGHT = 842.0
    private const val MARGIN = 56.0
    private const val MOST_NAMES = 99

    /** True once the page is in [folder]; false leaves nothing of it there. */
    fun write(folder: NSURL, words: List<String>, year: Int, month: Int, day: Int): Boolean = autoreleasepool {
        val page = NSMutableData()
        try {
            UIGraphicsBeginPDFContextToData(page, CGRectMake(0.0, 0.0, WIDTH, HEIGHT), null)
            UIGraphicsBeginPDFPage()
            draw(words, year, month, day)
            UIGraphicsEndPDFContext()
            page.length.toInt() > 0 && writeInto(folder, page)
        } finally {
            page.resetBytesInRange(NSMakeRange(0.convert(), page.length))
        }
    }

    private fun writeInto(folder: NSURL, page: NSData): Boolean {
        val files = NSFileManager.defaultManager
        for (n in 1..MOST_NAMES) {
            val target = folder.URLByAppendingPathComponent(RecoveryWordsPage.fileName(n)) ?: return false
            if (target.path?.let { files.fileExistsAtPath(it) } != false) continue
            var written = false
            var taken = false
            NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(target, options = 0.convert(), error = null) { url ->
                val path = url?.path
                if (url != null && path != null) {
                    // Looked at again: a cloud folder may have brought an older file in while this waited for its turn.
                    if (files.fileExistsAtPath(path)) {
                        taken = true
                    } else {
                        val code = memScoped {
                            val error = alloc<ObjCObjectVar<NSError?>>()
                            written = page.writeToURL(url, NSDataWritingWithoutOverwriting, error.ptr)
                            error.value?.code
                        }
                        // An older file is never deleted: only what this very write left half done.
                        if (!written && code == NSFileWriteFileExistsError) taken = true
                        else if (!written) files.removeItemAtURL(url, null)
                    }
                }
            }
            if (!taken) return written
        }
        return false
    }

    private fun draw(words: List<String>, year: Int, month: Int, day: Int) {
        val title = attributes(UIFont.boldSystemFontOfSize(26.0))
        val body = attributes(UIFont.systemFontOfSize(12.0))
        val number = attributes(UIFont.systemFontOfSize(15.0), UIColor.darkGrayColor)
        val word = attributes(UIFont.monospacedSystemFontOfSize(22.0, 0.0))
        var y = MARGIN
        text(RecoveryWordsPage.TITLE, MARGIN, y, title)
        y += 38.0
        text(RecoveryWordsPage.madeOn(year, month, day), MARGIN, y, body)
        // Two columns of six, read down the first, then the second, as on screen.
        val top = y + 40.0
        for (i in words.indices) {
            val x = if (i < 6) MARGIN else WIDTH / 2 + 10.0
            val rowY = top + (i % 6) * 44.0
            text(RecoveryWordsPage.number(i), x, rowY + 5.0, number)
            text(words[i], x + 34.0, rowY, word)
        }
        y = top + 6 * 44.0 + 20.0
        for (line in RecoveryWordsPage.NOTES) {
            text(line, MARGIN, y, body)
            y += 20.0
        }
    }

    private fun attributes(font: UIFont, color: UIColor = UIColor.blackColor): Map<Any?, *> =
        mapOf<Any?, Any?>(NSFontAttributeName to font, NSForegroundColorAttributeName to color)

    @Suppress("CAST_NEVER_SUCCEEDS")
    private fun text(line: String, x: Double, y: Double, attributes: Map<Any?, *>) =
        (line as NSString).drawAtPoint(CGPointMake(x, y), withAttributes = attributes)
}

/** Year, month (from 1) and day of now, by the phone's calendar. */
internal fun today(): Triple<Int, Int, Int> {
    val parts = platform.Foundation.NSCalendar.currentCalendar.components(
        platform.Foundation.NSCalendarUnitYear or platform.Foundation.NSCalendarUnitMonth or platform.Foundation.NSCalendarUnitDay,
        fromDate = NSDate(),
    )
    return Triple(parts.year.toInt(), parts.month.toInt(), parts.day.toInt())
}

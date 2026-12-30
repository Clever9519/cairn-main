package com.cairnlabs.core.files

import androidx.compose.runtime.mutableStateMapOf
import kotlin.concurrent.Volatile
import kotlin.math.abs

/**
 * A page the reader can see now, or the next one to have ready: its
 * [index], how far its centre is from the middle of the screen (px), and
 * whether any of it is on screen.
 */
data class PageInView(val index: Int, val centreDistance: Int, val visible: Boolean = true)

/**
 * The pages the PDF reader has drawn (P16.5). Pages are drawn on [worker] as
 * they come into view, one request at a time, nearest the middle of the
 * screen first. Every visible page is drawn: at most the larger of [keep]
 * and one more than the visible pages are held, chosen by how near each
 * page's centre is to the middle, so the least visible page is the one
 * dropped when anything is. A page scrolled away is dropped, and one
 * scrolled away before its turn is never drawn. [B] is the picture type (an
 * `ImageBitmap` in the app).
 *
 * Public calls on the main thread; [render] on [worker], results on [main].
 */
class PdfPages<B : Any>(
    val pageCount: Int,
    /** Draws page `index` `widthPx` wide; it may come back narrower (the document's pixel budget). Worker. */
    private val render: (index: Int, widthPx: Int) -> B,
    /** Closes the document. Never throws. */
    private val closeDocument: () -> Unit,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val keep: Int = 3,
) {
    /** The pages drawn and still wanted, by index. */
    val rendered = mutableStateMapOf<Int, B>()

    /** The width each page in [rendered] was asked at. */
    private val askedAt = HashMap<Int, Int>()

    /** Pages that failed to draw, and the width they failed at: not asked again at it. */
    private val failedAt = HashMap<Int, Int>()

    /** Pages with a request on [worker] now. */
    private val pending = HashSet<Int>()

    private var widthPx = 0

    /** What the screen wants now, read by [worker] before each drawing. */
    @Volatile
    private var wanted: Set<Int> = emptySet()

    @Volatile
    private var closed = false

    /** The screen shows [pages] (visible ones, and the next to have ready), [widthPx] wide. */
    fun show(pages: List<PageInView>, widthPx: Int) {
        if (closed || widthPx <= 0) return
        val cap = maxOf(keep, pages.count { it.visible } + 1)
        val want = pages.filter { it.index in 0 until pageCount }
            .sortedBy { abs(it.centreDistance.toLong()) }
            .map { it.index }
            .distinct()
            .take(cap)
        wanted = want.toSet()
        this.widthPx = widthPx
        for (index in rendered.keys.toList()) {
            if (index !in want) {
                rendered.remove(index)
                askedAt.remove(index)
            }
        }
        for (index in want) requestIfNeeded(index)
    }

    private fun requestIfNeeded(index: Int) {
        if (askedAt[index] == widthPx || failedAt[index] == widthPx || index in pending) return
        val width = widthPx
        pending += index
        worker {
            val skipped = closed || index !in wanted
            // A failure (a damaged page, or the lock closed the document) leaves the page blank.
            val picture = if (skipped) null else runCatching { render(index, width) }.getOrNull()
            main { arrived(index, width, picture, skipped) }
        }
    }

    private fun arrived(index: Int, width: Int, picture: B?, skipped: Boolean) {
        pending.remove(index)
        if (closed || index !in wanted) return
        // Scrolled away and back before its turn: asked again.
        if (skipped) return requestIfNeeded(index)
        if (picture == null) {
            failedAt[index] = width
            return
        }
        // A narrower drawing stays on screen until the one asked for now is ready.
        if (width == widthPx || rendered[index] == null) {
            rendered[index] = picture
            askedAt[index] = width
        }
        if (width != widthPx) requestIfNeeded(index)
    }

    /** The reader closed: every picture is dropped and the document closed. */
    fun close() {
        if (closed) return
        closed = true
        wanted = emptySet()
        rendered.clear()
        askedAt.clear()
        closeDocument()
    }
}

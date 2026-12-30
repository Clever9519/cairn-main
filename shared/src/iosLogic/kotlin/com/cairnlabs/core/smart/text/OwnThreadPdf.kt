package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.scan.ScanArgb
import kotlin.concurrent.Volatile

/** One PDF held in memory of its own, for drawing. [open] and [draw] may take for ever; they run on the drawing thread. */
internal interface PdfPaper {
    /** Reads the PDF and counts its pages; 0 when it is none, or asks for a password. */
    fun open(): Int

    /** Page [index] (from 0) on white, its longest side [longSide]; null when it cannot be drawn. */
    fun draw(index: Int, longSide: Int): ScanArgb?

    /** Whether it holds the very bytes of [pdf]. Never after [release]. */
    fun same(pdf: ByteArray): Boolean

    /** Wipes and frees all it holds. Once, and never while [open] or [draw] runs. */
    fun release()
}

/** Where drawings run and time passes: threads and the clock of the phone, or a test's. */
internal interface DrawThreads {
    /** Runs [block] on a new thread of its own. */
    fun start(block: () -> Unit)

    /** Milliseconds from any fixed moment. */
    fun now(): Long

    /** The calling thread waits [ms]. */
    fun nap(ms: Long)
}

/**
 * The drawings nobody waits for any more, in the whole app: each still holds its PDF until its thread ends, which nothing
 * can make it do. Any thread.
 */
internal class LeftDraws {
    private val guard = UseGuard()
    private val papers = ArrayList<PdfPaper>()
    private val waiting = ArrayList<() -> Unit>()

    val count: Int get() = guard.exclusive { papers.size }

    fun add(paper: PdfPaper) = guard.exclusive { papers.add(paper) }

    fun has(paper: PdfPaper): Boolean = guard.exclusive { papers.any { it === paper } }

    /** The one that still holds the very bytes of [pdf]. */
    fun find(pdf: ByteArray): PdfPaper? = guard.exclusive { papers.firstOrNull { it.same(pdf) } }

    /** It was not left after all: its reader has it back. */
    fun takeBack(paper: PdfPaper) = done(paper) {}

    /** Its thread has ended: all it held is wiped. */
    fun ended(paper: PdfPaper) = done(paper) { paper.release() }

    private fun done(paper: PdfPaper, last: () -> Unit) {
        val told = guard.exclusive {
            papers.removeAll { it === paper }
            last()
            if (papers.isEmpty()) waiting.toList().also { waiting.clear() } else emptyList()
        }
        told.forEach { it() }
    }

    /** [then] at once when none is left, else as soon as the last one has ended, on its thread; never when one never ends. */
    fun whenNone(then: () -> Unit) {
        val now = guard.exclusive { papers.isEmpty().also { if (!it) waiting.add(then) } }
        if (now) then()
    }
}

/** One piece of work between its thread and the one that waits: exactly one of the two clears up. */
private class OneDraw<T : Any> {
    private val guard = UseGuard()
    private var result: T? = null
    private var left = false

    @Volatile
    var over = false
        private set

    /** On its thread, at the end. True: nobody waits, so [value] and the paper are its own to wipe. */
    fun end(value: T?): Boolean = guard.exclusive {
        if (!left) result = value
        over = true
        left
    }

    /** The waiting side goes. False: the work ended just before, and its result is to be taken. */
    fun leave(): Boolean = guard.exclusive {
        if (!over) left = true
        left
    }

    fun take(): T? = guard.exclusive { result.also { result = null } }
}

/**
 * A PDF's pages for text reading where the drawing cannot be stopped (iPhone: Core Graphics draws in the app itself). Each
 * drawing has a thread of its own, and the reader waits for it at most [LIMIT_MS], and no longer once it is told to stop or
 * the vault locks. So a page that takes minutes, or never ends, holds up nothing else.
 *
 * A drawing left behind owns the PDF from then on: when it ends it wipes the page it drew and the PDF ([LeftDraws]). No
 * more of that PDF is drawn. Left because it took too long, it counts as a bad PDF ([badPages]) and is saved as read, as
 * one that ends Android's sandbox is; left because of a stop, it is tried again at the next reading. If its old drawing
 * still runs then ([LeftDraws.find]), that one is given [LIMIT_MS] to end, no second one starts, and after that the PDF
 * is bad. With [MAX_LEFT] drawings left behind no PDF is drawn, so that they cannot pile up.
 */
internal class OwnThreadPdf private constructor(
    private var paper: PdfPaper?,
    private val left: LeftDraws,
    private val threads: DrawThreads,
    private val unlocked: () -> Boolean,
) : PdfPictures {
    override var badPages = 0
        private set

    /** 1 while it is not known: a page is there to be read, only not now. */
    override var pageCount = 1
        private set

    override fun page(index: Int, longSide: Int): ScanArgb? = page(index, longSide) { true }

    fun page(index: Int, longSide: Int, keepGoing: () -> Boolean): ScanArgb? {
        val paper = paper ?: return null
        if (index < 0 || index >= pageCount) return null
        return onItsOwn(paper, keepGoing, ScanArgb::wipe) { paper.draw(index, longSide) }
    }

    /** [work] on a thread of its own; null when it failed or was left behind (then [paper] is gone from here). */
    private fun <T : Any> onItsOwn(paper: PdfPaper, keepGoing: () -> Boolean, wipe: (T) -> Unit, work: () -> T?): T? {
        val draw = OneDraw<T>()
        threads.start {
            val got = runCatching(work).getOrNull()
            if (draw.end(got)) {
                got?.let(wipe)
                left.ended(paper)
            }
        }
        val from = threads.now()
        var nap = 1L
        while (!draw.over) {
            val slow = threads.now() - from >= LIMIT_MS
            if (slow || !goesOn(keepGoing)) {
                // Known as left before it is: its thread may end at this very moment.
                left.add(paper)
                if (draw.leave()) {
                    this.paper = null
                    if (slow) bad()
                    return null
                }
                left.takeBack(paper)
                break
            }
            threads.nap(nap)
            nap = (nap * 2).coerceAtMost(MAX_NAP_MS)
        }
        return draw.take()
    }

    private fun goesOn(keepGoing: () -> Boolean) = runCatching { keepGoing() && unlocked() }.getOrDefault(false)

    private fun bad() {
        badPages = PdfLines.MAX_BAD_PAGES
        pageCount = 0
    }

    override fun close() {
        val last = paper ?: return
        paper = null
        last.release()
    }

    companion object {
        /** As long as Android's sandbox may take for one page (`DecodeSandbox.TIMEOUT_MS`). */
        const val LIMIT_MS = 20_000L
        const val MAX_NAP_MS = 50L

        /** The most drawings left behind at once. */
        const val MAX_LEFT = 2

        /** [pdf] for reading, from [make]'s own copy of it; null when it is no PDF, asks for a password, or no copy can be made. */
        fun open(pdf: ByteArray, make: () -> PdfPaper?, left: LeftDraws, threads: DrawThreads, unlocked: () -> Boolean): PdfPictures? {
            val old = left.find(pdf)
            if (old != null) {
                val stillHeld = OwnThreadPdf(null, left, threads, unlocked)
                val from = threads.now()
                while (left.has(old)) {
                    if (!stillHeld.goesOn { true }) return stillHeld
                    if (threads.now() - from >= LIMIT_MS) return stillHeld.also { it.bad() }
                    threads.nap(MAX_NAP_MS)
                }
            }
            if (left.count >= MAX_LEFT) return OwnThreadPdf(null, left, threads, unlocked)
            val paper = make() ?: return null
            val made = OwnThreadPdf(paper, left, threads, unlocked)
            val pages = try {
                made.onItsOwn(paper, { true }, { _: Int -> }) { paper.open() }
            } catch (e: Throwable) {
                made.close() // no thread could be started
                throw e
            }
            if (made.paper == null) return made
            if (pages == null || pages <= 0) {
                made.close()
                return null
            }
            made.pageCount = pages
            return made
        }
    }
}

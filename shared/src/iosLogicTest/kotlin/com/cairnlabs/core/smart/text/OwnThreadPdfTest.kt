package com.cairnlabs.core.smart.text

import com.cairnlabs.core.scan.ScanArgb
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A PDF page that takes minutes or never ends holds up nothing, and what its thread held is wiped when it ends (2026-12-29). */
class OwnThreadPdfTest {
    /** Time passes only in [nap]; a thread's work runs at once, or when [hang] says so, only at [finish]. */
    private class Threads : DrawThreads {
        var time = 0L
        var hang = false
        val kept = ArrayList<() -> Unit>()
        var started = 0

        /** Runs at the next nap: the other side of a race. */
        var atNap: (() -> Unit)? = null
        override fun start(block: () -> Unit) {
            started++
            if (hang) kept += block else block()
        }
        override fun now() = time
        override fun nap(ms: Long) {
            time += ms
            atNap?.also { atNap = null }?.invoke()
        }
        fun finish() = kept.toList().also { kept.clear() }.forEach { it() }
    }

    private class Paper(private val pdf: ByteArray, private val pages: Int = 3) : PdfPaper {
        val drawn = ArrayList<ScanArgb>()
        var releases = 0
        override fun open() = pages.also { check(releases == 0) }
        override fun draw(index: Int, longSide: Int): ScanArgb? {
            check(releases == 0) { "drawn from after it was freed" }
            return ScanArgb(IntArray(4) { index + 1 }, 2, 2).also { drawn += it }
        }
        override fun same(pdf: ByteArray): Boolean {
            check(releases == 0) { "looked at after it was freed" }
            return this.pdf.contentEquals(pdf)
        }
        override fun release() {
            releases++
        }
    }

    private val threads = Threads()
    private val left = LeftDraws()
    private var unlocked = true
    private val pdf = ByteArray(8) { it.toByte() }
    private val paper = Paper(pdf)

    private fun open(paper: PdfPaper? = this.paper, pdf: ByteArray = this.pdf) = OwnThreadPdf.open(pdf, { paper }, left, threads) { unlocked }

    @Test
    fun pagesAreDrawnAndThePdfIsWipedOnceAtClose() {
        val pictures = assertNotNull(open())
        assertEquals(3, pictures.pageCount)
        assertContentEquals(IntArray(4) { 2 }, assertNotNull(pictures.page(1, 100)).px)
        assertNull(pictures.page(3, 100))
        assertNull(pictures.page(-1, 100))
        assertEquals(0, pictures.badPages)
        assertEquals(2, threads.started, "opened, then its one page, each on a thread of its own; none for a page it has not")
        pictures.close()
        pictures.close()
        assertEquals(1, paper.releases)
        assertNull(pictures.page(0, 100))
    }

    @Test
    fun aPageThatNeverEndsIsLeftAfterTheLimitAndThePdfIsBad() {
        val pictures = assertNotNull(open())
        threads.hang = true
        assertNull(pictures.page(0, 100))
        assertTrue(threads.time in OwnThreadPdf.LIMIT_MS..OwnThreadPdf.LIMIT_MS + OwnThreadPdf.MAX_NAP_MS, "${threads.time}")
        assertEquals(PdfLines.MAX_BAD_PAGES, pictures.badPages, "text reading draws no more of it and saves it as read")
        assertNull(pictures.page(1, 100), "nothing more of it is drawn")
        pictures.close()
        assertEquals(0, paper.releases, "its thread still draws from it")
        assertEquals(1, left.count)
        threads.finish()
        assertEquals(1, paper.releases, "freed by the thread")
        assertTrue(paper.drawn.single().px.all { it == 0 }, "the page nobody took is wiped")
        assertEquals(0, left.count)
    }

    @Test
    fun aStopOrALockEndsTheWaitingAtOnceAndThePdfIsNotBad() {
        for (lock in listOf(false, true)) {
            threads.hang = false
            unlocked = true
            val paper = Paper(pdf)
            val pictures = assertNotNull(open(paper)) as OwnThreadPdf
            threads.hang = true
            val from = threads.time
            var going = true
            threads.atNap = { if (lock) unlocked = false else going = false }
            assertNull(pictures.page(0, 100) { going })
            assertTrue(threads.time - from <= OwnThreadPdf.MAX_NAP_MS, "it waited ${threads.time - from} ms")
            assertEquals(0, pictures.badPages, "it is tried again")
            pictures.close()
            threads.finish()
            assertEquals(1, paper.releases)
            assertTrue(paper.drawn.single().px.all { it == 0 })
        }
    }

    @Test
    fun aPageThatEndsAsItsReaderLeavesIsTakenNotLost() {
        val pictures = assertNotNull(open()) as OwnThreadPdf
        threads.hang = true
        // It ends while the reader is being told to stop: after "is it over", before "I am leaving".
        val got = pictures.page(2, 100) { threads.finish(); false }
        assertSame(paper.drawn.single(), got)
        assertContentEquals(IntArray(4) { 3 }, assertNotNull(got).px)
        assertEquals(0, left.count)
        assertEquals(0, paper.releases, "the reader still has it")
        threads.hang = false
        assertNotNull(pictures.page(0, 100))
        pictures.close()
        assertEquals(1, paper.releases)
    }

    @Test
    fun openingCanHangToo() {
        threads.hang = true
        val pictures = assertNotNull(open())
        assertEquals(PdfLines.MAX_BAD_PAGES to 0, pictures.badPages to pictures.pageCount)
        assertNull(pictures.page(0, 100))
        pictures.close()
        assertEquals(0, paper.releases)
        threads.finish()
        assertEquals(1, paper.releases)
        // Stopped by a lock: not bad, and there is a page to come back for.
        unlocked = false
        val stopped = assertNotNull(open(Paper(pdf)))
        assertEquals(0 to 1, stopped.badPages to stopped.pageCount)
    }

    @Test
    fun thePdfWhoseOldDrawingStillRunsGetsNoSecondOneAndIsBadAfterTheLimit() {
        val first = assertNotNull(open()) as OwnThreadPdf
        threads.hang = true
        assertNull(first.page(0, 100) { false })
        first.close()
        val started = threads.started
        val again = Paper(pdf)
        val second = assertNotNull(open(again))
        assertEquals(PdfLines.MAX_BAD_PAGES, second.badPages)
        assertEquals(started, threads.started)
        assertEquals(0, again.releases, "no copy was made")
        // A lock while it waits: not bad yet.
        unlocked = false
        assertEquals(0, assertNotNull(open(again)).badPages)
        unlocked = true
        // It ends meanwhile: drawn as any other.
        threads.atNap = { threads.finish(); threads.hang = false }
        val third = assertNotNull(open(again))
        assertEquals(3, third.pageCount)
        assertNotNull(third.page(0, 100))
        third.close()
        assertEquals(1, again.releases)
    }

    @Test
    fun leftDrawingsDoNotPileUp() {
        for (i in 0 until OwnThreadPdf.MAX_LEFT) {
            threads.hang = false
            val pictures = assertNotNull(open(Paper(byteArrayOf(i.toByte())), byteArrayOf(i.toByte()))) as OwnThreadPdf
            threads.hang = true
            assertNull(pictures.page(0, 100) { false })
        }
        threads.hang = false
        val other = assertNotNull(open())
        assertEquals(1, other.pageCount, "a page to come back for")
        assertNull(other.page(0, 100))
        assertEquals(0, other.badPages, "not this PDF's fault")
        assertEquals(0, paper.releases)
        threads.finish()
        assertNotNull(assertNotNull(open()).page(0, 100))
    }

    @Test
    fun whoWaitsForTheLeftOnesIsToldWhenTheLastHasEnded() {
        var told = 0
        left.whenNone { told++ }
        assertEquals(1, told)
        val pictures = assertNotNull(open()) as OwnThreadPdf
        threads.hang = true
        pictures.page(0, 100) { false }
        left.whenNone { told++ }
        assertEquals(1, told)
        threads.finish()
        assertEquals(2, told)
        assertEquals(1, paper.releases, "wiped before it is told")
    }

    @Test
    fun whatIsNoPdfGivesNothing() {
        val none = Paper(pdf, pages = 0)
        assertNull(open(none))
        assertEquals(1, none.releases)
        assertNull(open(null))
        assertFalse(left.has(none))
    }

    @Test
    fun aDrawingThatFailsIsNoBadPage() {
        val failing = object : PdfPaper by paper {
            override fun draw(index: Int, longSide: Int): ScanArgb? = error("no")
        }
        val pictures = assertNotNull(open(failing))
        assertNull(pictures.page(0, 100))
        assertEquals(0, pictures.badPages)
        assertEquals(3, pictures.pageCount)
    }
}

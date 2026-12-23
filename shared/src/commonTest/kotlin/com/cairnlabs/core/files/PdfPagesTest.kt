package com.cairnlabs.core.files

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P16.5: the PDF reader draws every page in view, nearest the middle first, and drops the least visible first. */
class PdfPagesTest {

    private val queued = ArrayList<() -> Unit>()
    private val drawn = ArrayList<Pair<Int, Int>>()
    private var closed = false
    private var failing = emptySet<Int>()

    private fun pages(count: Int = 10) = PdfPages(
        pageCount = count,
        render = { index, width ->
            if (index in failing) throw IllegalStateException("closed")
            drawn += index to width
            "page $index at $width"
        },
        closeDocument = { closed = true },
        worker = { queued += it },
        main = { it() },
    )

    /** [indexes] all on screen, the first nearest the middle. */
    private fun inView(vararg indexes: Int) = indexes.mapIndexed { i, index -> PageInView(index, centreDistance = i * 100) }

    private fun runQueued() {
        while (queued.isNotEmpty()) queued.removeAt(0)()
    }

    @Test
    fun drawsTheVisiblePagesAtTheWidthAsked() {
        val pages = pages()
        pages.show(inView(0, 1), 1080)
        runQueued()
        assertEquals(mapOf(0 to "page 0 at 1080", 1 to "page 1 at 1080"), pages.rendered.toMap())
    }

    /** Landscape pages: five fit on the screen, and none of them is left blank. */
    @Test
    fun everyVisiblePageIsDrawnEvenFive() {
        val pages = pages()
        pages.show(inView(2, 1, 3, 0, 4), 100)
        runQueued()
        assertEquals(setOf(0, 1, 2, 3, 4), pages.rendered.keys.toSet())
        assertEquals(listOf(2, 1, 3, 0, 4), drawn.map { it.first }, "nearest the middle first")
    }

    /** One page on screen allows three: it, and the two nearest of the rest; the farthest is dropped. */
    @Test
    fun whenTheCapBitesTheFarthestFromTheMiddleIsDropped() {
        val pages = pages()
        pages.show(
            listOf(
                PageInView(4, centreDistance = 900, visible = false),
                PageInView(3, centreDistance = 0),
                PageInView(2, centreDistance = -700, visible = false),
                PageInView(5, centreDistance = Int.MAX_VALUE, visible = false),
            ),
            100,
        )
        runQueued()
        assertEquals(setOf(3, 2, 4), pages.rendered.keys.toSet())
        assertEquals(listOf(3, 2, 4), drawn.map { it.first })
    }

    @Test
    fun theNextPageIsReadyBeforeItScrollsIn() {
        val pages = pages()
        pages.show(inView(0, 1, 2, 3) + PageInView(4, Int.MAX_VALUE, visible = false), 100)
        runQueued()
        assertEquals(setOf(0, 1, 2, 3, 4), pages.rendered.keys.toSet(), "four visible keep five")
    }

    @Test
    fun pagesScrolledAwayAreDropped() {
        val pages = pages()
        pages.show(inView(0, 1, 2), 100)
        runQueued()
        pages.show(inView(5, 6), 100)
        runQueued()
        assertEquals(setOf(5, 6), pages.rendered.keys.toSet())
    }

    @Test
    fun aPageScrolledAwayBeforeItIsDrawnIsNotDrawn() {
        val pages = pages()
        pages.show(inView(0), 100)
        pages.show(inView(7), 100)
        runQueued()
        assertEquals(listOf(7 to 100), drawn)
        assertEquals(setOf(7), pages.rendered.keys.toSet())
    }

    @Test
    fun aPageIsDrawnOnceUntilItIsAskedWider() {
        val pages = pages()
        pages.show(inView(0), 100)
        runQueued()
        pages.show(inView(0), 100)
        runQueued()
        assertEquals(1, drawn.size)
        pages.show(inView(0), 200)
        // The narrower drawing stays on screen until the wider one is ready.
        assertEquals("page 0 at 100", pages.rendered[0])
        runQueued()
        assertEquals("page 0 at 200", pages.rendered[0])
    }

    @Test
    fun aPageThatFailsToDrawIsLeftBlank() {
        failing = setOf(1)
        val pages = pages()
        pages.show(inView(0, 1), 100)
        runQueued()
        assertEquals(setOf(0), pages.rendered.keys.toSet())
    }

    @Test
    fun closeDropsEverythingAndWhatArrivesLater() {
        val pages = pages()
        pages.show(inView(0), 100)
        runQueued()
        pages.show(inView(1), 100)
        pages.close()
        runQueued()
        assertTrue(closed)
        assertTrue(pages.rendered.isEmpty())
        assertEquals(listOf(0 to 100), drawn, "nothing is drawn after close")
    }
}

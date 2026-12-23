package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P18.6: the pages of one scan, what wipes them, and how many fit. */
class ScanSessionTest {

    private fun session() = ScanSession()

    @Test
    fun aNewPageStartsAsTakenWholeAndOriginal() {
        val s = session()
        val page = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        assertEquals(ScanQuad.full(1000, 1400), page.quad)
        assertEquals(CleanUp.ORIGINAL, page.cleanUp, "P32.1: a page starts as taken")
        assertEquals(listOf(page.id), s.pages.map { it.id })
    }

    @Test
    fun pagesKeepTheirOrderAndCanBeMovedAndRemoved() {
        val s = session()
        val images = List(4) { FakeScanImage() }
        val ids = images.map { assertNotNull(s.add(it)).id }
        s.move(0, 2)
        assertEquals(listOf(ids[1], ids[2], ids[0], ids[3]), s.pages.map { it.id })
        s.move(3, 3) // nothing
        s.move(-1, 2) // nothing
        s.move(1, 9) // nothing
        assertEquals(listOf(ids[1], ids[2], ids[0], ids[3]), s.pages.map { it.id })
        s.remove(ids[2])
        assertEquals(listOf(ids[1], ids[0], ids[3]), s.pages.map { it.id })
        assertTrue(images[2].wiped, "a removed page is wiped")
        assertFalse(images[0].wiped)
        s.remove(12345) // unknown: nothing
        assertEquals(3, s.pages.size)
    }

    @Test
    fun theCornersAndTheCleanUpAreSetPerPage() {
        val s = session()
        val a = assertNotNull(s.add(FakeScanImage(1000, 1000)))
        val b = assertNotNull(s.add(FakeScanImage(1000, 1000)))
        assertTrue(s.setCleanUp(a.id, CleanUp.BLACK_WHITE))
        s.dragCorner(a.id, 0, 200f, 150f)
        assertEquals(CleanUp.BLACK_WHITE, a.cleanUp)
        assertEquals(CleanUp.ORIGINAL, b.cleanUp)
        assertEquals(ScanPoint(200f, 150f), a.quad.topLeft)
        assertEquals(ScanQuad.full(1000, 1000), b.quad)
        // A shape that is not usable is refused whole.
        val tiny = ScanQuad(ScanPoint(1f, 1f), ScanPoint(2f, 1f), ScanPoint(2f, 2f), ScanPoint(1f, 2f))
        assertFalse(s.setQuad(a.id, tiny))
        assertEquals(ScanPoint(200f, 150f), a.quad.topLeft)
        assertTrue(s.setQuad(a.id, ScanQuad.inset(1000, 1000, 0.1f)))
        assertEquals(ScanPoint(100f, 100f), a.quad.topLeft)
        assertFalse(s.setQuad(999, tiny))
    }

    @Test
    fun rotateTurnsOnlyThatPagesCorners() {
        val s = session()
        val a = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        val b = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        s.rotate(a.id)
        assertEquals(ScanQuad.full(1000, 1400).rotated(), a.quad)
        assertEquals(ScanQuad.full(1000, 1400), b.quad)
        repeat(3) { s.rotate(a.id) }
        assertEquals(ScanQuad.full(1000, 1400), a.quad)
    }

    @Test
    fun aReplacedPageKeepsItsPlaceAndLookAndTheOldOneIsWiped() {
        val s = session()
        val first = FakeScanImage()
        val second = FakeScanImage()
        val pa = assertNotNull(s.add(first))
        s.add(second)
        s.setCleanUp(pa.id, CleanUp.CLEAN)
        s.rotate(pa.id)
        val next = FakeScanImage(800, 600)
        val page = assertNotNull(s.replace(pa.id, next))
        assertEquals(listOf(page.id, s.pages[1].id), s.pages.map { it.id })
        assertEquals(CleanUp.CLEAN, page.cleanUp)
        assertEquals(ScanQuad.full(800, 600), page.quad)
        assertEquals(0, page.turns)
        assertTrue(first.wiped)
        assertFalse(second.wiped)
        // Nowhere to put it: wiped at once.
        val late = FakeScanImage()
        val lateThumb = FakeScanImage(10, 10)
        assertNull(s.replace(pa.id, late, lateThumb))
        assertTrue(late.wiped && lateThumb.wiped)
        s.end()
        val after = FakeScanImage()
        assertNull(s.replace(page.id, after))
        assertTrue(after.wiped)
    }

    @Test
    fun aCoverBelongsToItsPageAndGoesWithIt() {
        val s = session()
        val page = assertNotNull(s.add(FakeScanImage()))
        val one = FakeScanImage(10, 14)
        val two = FakeScanImage(10, 14)
        s.setCover(page.id, one, page.key)
        assertSame(one, page.cover)
        assertEquals(page.key, page.coverKey)
        s.setCover(page.id, two, page.key)
        assertTrue(one.wiped)
        s.remove(page.id)
        assertTrue(two.wiped)
        assertNull(page.cover)
        val orphan = FakeScanImage(10, 14)
        s.setCover(page.id, orphan, page.key)
        assertTrue(orphan.wiped, "a cover for a page that has gone is wiped")
    }

    @Test
    fun theTurnsAreCountedAndResetKeepsThem() {
        val s = session()
        val page = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        repeat(5) { s.rotate(page.id) }
        assertEquals(1, page.turns)
        s.dragCorner(page.id, 2, 700f, 900f)
        s.wholeQuad(page.id)
        assertEquals(ScanQuad.full(1000, 1400).rotated(), page.quad)
        assertEquals(1, page.turns)
    }

    // ---- how many fit ----

    @Test
    fun aScanHoldsThirtyPagesInColourAndWipesTheOneThatDoesNotFit() {
        val s = session()
        repeat(ScanSession.MAX_PAGES) { assertNotNull(s.add(FakeScanImage()), "page ${it + 1}") }
        assertEquals(30, s.pages.size)
        assertTrue(s.pages.all { it.cleanUp == CleanUp.ORIGINAL })
        assertTrue(s.isFull)
        val extra = FakeScanImage()
        val extraThumb = FakeScanImage()
        assertNull(s.add(extra, thumbnail = extraThumb))
        assertTrue(extra.wiped, "a page with no room is wiped at once")
        assertTrue(extraThumb.wiped, "and so is its thumbnail")
        assertEquals(30, s.pages.size)
    }

    @Test
    fun aLookNeverChangesTheRoom() {
        val s = session()
        val pages = List(29) { assertNotNull(s.add(FakeScanImage())) }
        assertTrue(s.canAdd())
        assertTrue(s.setCleanUp(pages[0].id, CleanUp.BLACK_WHITE))
        assertTrue(s.setCleanUp(pages[1].id, CleanUp.GREY))
        assertTrue(s.canAdd(), "B&W makes no room and colour takes none")
        assertTrue(s.setCleanUp(pages.last().id, CleanUp.BLACK_WHITE))
        val next = assertNotNull(s.add(FakeScanImage()))
        assertEquals(CleanUp.BLACK_WHITE, next.cleanUp, "a new page starts as the last one is")
        assertTrue(s.isFull)
    }

    @Test
    fun aFullScanOfBlackAndWhiteCanStillTurnToColour() {
        val s = session()
        val first = assertNotNull(s.add(FakeScanImage()))
        assertTrue(s.setCleanUp(first.id, CleanUp.BLACK_WHITE))
        repeat(29) { assertNotNull(s.add(FakeScanImage()), "page ${it + 2}") }
        assertTrue(s.isFull)
        assertTrue(s.setCleanUp(s.pages[5].id, CleanUp.GREY), "P32.2: any look fits")
        assertEquals(CleanUp.GREY, s.pages[5].cleanUp)
        assertFalse(s.setCleanUp(999, CleanUp.GREY), "no such page")
    }

    @Test
    fun pendingDecodesCountAgainstTheRoom() {
        val s = session()
        repeat(28) { s.add(FakeScanImage()) }
        assertTrue(s.canAdd())
        assertTrue(s.canAdd(pending = 1)) // 28 + 1 + 1 = 30
        assertFalse(s.canAdd(pending = 2))
    }

    // ---- wiping ----

    @Test
    fun endWipesEveryPictureAndItsThumbnailAndForgetsThePages() {
        val s = session()
        val images = List(5) { FakeScanImage() }
        val thumbs = List(5) { FakeScanImage(10, 10) }
        images.forEachIndexed { i, image -> s.add(image, thumbnail = thumbs[i]) }
        s.end()
        assertTrue(images.all { it.wipes == 1 }, "every bitmap wiped exactly once")
        assertTrue(thumbs.all { it.wipes == 1 }, "and every thumbnail")
        assertTrue(s.pages.isEmpty())
        assertTrue(s.ended)
        s.end() // idempotent
        assertTrue(images.all { it.wipes == 1 })
    }

    @Test
    fun aRemovedPageWipesItsThumbnailToo() {
        val s = session()
        val image = FakeScanImage()
        val thumb = FakeScanImage(10, 10)
        val page = assertNotNull(s.add(image, thumbnail = thumb))
        s.remove(page.id)
        assertTrue(image.wiped)
        assertTrue(thumb.wiped)
    }

    @Test
    fun aPageHandedInAfterTheEndIsWipedAtOnce() {
        val s = session()
        s.end()
        val late = FakeScanImage()
        assertNull(s.add(late))
        assertTrue(late.wiped)
        assertTrue(s.pages.isEmpty())
    }

    @Test
    fun aRemovedPageIsNotWipedAgainByTheEnd() {
        val s = session()
        val a = FakeScanImage()
        val b = FakeScanImage()
        val pa = assertNotNull(s.add(a))
        s.add(b)
        s.remove(pa.id)
        s.end()
        assertEquals(1, a.wipes)
        assertEquals(1, b.wipes)
        assertSame(null, s.page(pa.id))
    }

    @Test
    fun aLookCanGoToEveryPageAtOnce() {
        val s = session()
        val a = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        val b = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        assertTrue(s.setCleanUp(a.id, CleanUp.GREY))
        assertTrue(s.setCleanUpForAll(CleanUp.BLACK_WHITE))
        assertEquals(listOf(CleanUp.BLACK_WHITE, CleanUp.BLACK_WHITE), listOf(a.cleanUp, b.cleanUp))
        assertFalse(ScanSession().setCleanUpForAll(CleanUp.GREY), "no pages")
    }

    @Test
    fun thirtyBlackAndWhitePagesCanAllTurnToColour() {
        val s = session()
        repeat(ScanSession.MAX_PAGES) { assertTrue(s.setCleanUp(assertNotNull(s.add(FakeScanImage(10, 10))).id, CleanUp.BLACK_WHITE)) }
        assertTrue(s.setCleanUpForAll(CleanUp.CLEAN), "P32.2: any look fits for all")
        assertTrue(s.pages.all { it.cleanUp == CleanUp.CLEAN })
    }

    @Test
    fun anEdgeDragCountsFromWhereItBeganAndAnImpossibleShiftLeavesTheCorners() {
        val s = session()
        val page = assertNotNull(s.add(FakeScanImage(1000, 1400)))
        val start = ScanQuad.inset(1000, 1400)
        page.quad = start
        s.dragEdge(page.id, 0, start, 0f, 100f)
        assertEquals(start.topLeft.y + 100f, page.quad.topLeft.y)
        // The same drag, further on: measured from the start, not added again.
        s.dragEdge(page.id, 0, start, 0f, 200f)
        assertEquals(start.topLeft.y + 200f, page.quad.topLeft.y)
        // Across the opposite edge: nothing is made, the corners stay where the last good shift put them.
        val good = page.quad
        s.dragEdge(page.id, 0, start, 0f, 5000f)
        assertEquals(good, page.quad)
        // Back to where it began.
        s.dragEdge(page.id, 0, start, 0f, 0f)
        assertEquals(start, page.quad)
    }
}

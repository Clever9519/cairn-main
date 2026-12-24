package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * P36.9: the one-window scan editor's rules: one page or all of them, one Undo, where a deleted page waits and when it
 * is wiped, the pages without edges, and the small pictures drawn one at a time.
 */
class ScanEditorTest {

    private lateinit var disk: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeScanPlatform()
    private val ioQueue = ArrayDeque<() -> Unit>()
    private val scanQueue = ArrayDeque<() -> Unit>()
    private val now = 1_795_267_500_000L

    /** The most jobs that ever waited for the scanner's thread at once. */
    private var mostQueued = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        disk = MemoryFileSystem()
        vault = AppVaults.create(disk)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun queue(task: () -> Unit) {
        scanQueue.addLast(task)
        mostQueued = maxOf(mostQueued, scanQueue.size)
    }

    private fun empty(oneWindow: Boolean = true, gallery: ScanGallery? = null) = ScanModel(
        vault, platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { now },
        scanWorker = ::queue,
        gallery = gallery,
    ).also { it.oneWindow = oneWindow }

    private fun locked() = ScanModel(
        store = InboxScanStore(InboxWriterV2(disk)),
        platform = platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { now },
        scanWorker = ::queue,
    ).also { it.oneWindow = true }

    private fun runWork() {
        while (scanQueue.isNotEmpty() || ioQueue.isNotEmpty()) {
            while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
            while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
        }
    }

    private fun ScanModel.shoot() {
        addJpeg(ByteArray(16) { 7 }) {}
        runWork()
    }

    /** A scan of [edges].size pages, each with edges found or not, straight into the session; the editor open. */
    private fun ScanModel.fill(vararg edges: Boolean): ScanModel {
        for (found in edges) assertNotNull(session.add(FakeScanImage(), thumbnail = FakeScanImage(9, 9), found = if (found) sheet else null))
        review()
        requestCovers()
        runWork()
        return this
    }

    private fun editor(vararg edges: Boolean) = empty().fill(*edges)

    private val sheet = ScanQuad(ScanPoint(100f, 100f), ScanPoint(900f, 120f), ScanPoint(880f, 1300f), ScanPoint(90f, 1290f))
    private val box = PageMark.Hide(MarkBox(0.1f, 0.2f, 0.5f, 0.3f))

    private data class Look(val quad: ScanQuad, val look: CleanUp, val picked: Boolean, val marks: List<PageMark>, val turns: Int, val missing: Boolean)

    private fun ScanPage.state() = Look(quad, cleanUp, picked, marks, turns, edgesMissing)
    private fun ScanModel.states() = session.pages.map { it.id to it.state() }
    private fun ScanModel.ids() = session.pages.map { it.id }
    private fun ScanPage.pictures() = listOfNotNull(image, thumbnail, cover).map { it as FakeScanImage }

    // ---- One page or all of them ----

    @Test
    fun lookTurnAutoAndWholeGoToTheOpenPageOrToEveryPage() {
        val m = editor(true, true, false)
        m.openPage(m.ids()[0])
        m.setCleanUp(CleanUp.GREY)
        assertEquals(listOf(CleanUp.GREY, CleanUp.ORIGINAL, CleanUp.ORIGINAL), m.session.pages.map { it.cleanUp })
        m.chooseAll(true)
        assertTrue(m.allPages)
        m.setCleanUp(CleanUp.CLEAN)
        assertTrue(m.session.pages.all { it.cleanUp == CleanUp.CLEAN })
        assertEquals("Clean on all 3 pages", m.undo?.text)
        m.rotate()
        assertEquals(listOf(1, 1, 1), m.session.pages.map { it.turns })
        assertEquals("Turned all 3 pages", m.undo?.text)
        m.resetCorners()
        assertTrue(m.session.pages.all { it.quad == ScanQuad.full(1000, 1400).rotated() && !it.edgesMissing })
        assertEquals("Whole photo on all 3 pages", m.undo?.text)
        assertTrue(m.canAutoCorners)
        assertTrue(m.autoCorners())
        assertEquals("Edges found on 2 of 3 pages", m.undo?.text)
        assertEquals(sheet.rotated(), m.session.pages[0].quad, "the turn is kept")
        assertEquals(ScanQuad.full(1000, 1400).rotated(), m.session.pages[2].quad, "nothing found: left as it was")
        m.chooseAll(false)
        assertFalse(m.allPages)
    }

    @Test
    fun allPagesNeedsTwoAndTheOnePageToolsLeaveOrRefuseIt() {
        val one = editor(true)
        one.chooseAll(true)
        assertFalse(one.allPages, "one page is not all pages")

        val m = editor(true, true)
        m.chooseAll(true)
        assertFalse(m.canDeletePage)
        m.deletePage()
        assertEquals(2, m.session.pages.size)
        m.retake()
        assertEquals(ScanStep.EDIT, m.step)
        m.markup()
        assertEquals(ScanStep.EDIT, m.step)
        m.startDrag()
        assertFalse(m.allPages, "corners are moved on one page")
        m.dragCorner(0, 50f, 60f)
        m.endDrag()
        assertEquals(sheet, m.session.pages[1].quad)
        m.markup()
        m.chooseAll(true)
        assertEquals(ScanStep.EDIT, m.step, "All leaves Mark up")
        m.openPage(m.ids()[1])
        assertFalse(m.allPages)
        assertEquals(m.ids()[1], m.selectedId)
    }

    // ---- Undo ----

    @Test
    fun undoPutsEveryPageBackExactlyAsItWasAfterEachChangeToAll() {
        val m = editor(true, false, true)
        val signature = assertNotNull(Signature.fromDrawing(listOf(floatArrayOf(0f, 0f, 40f, 10f, 80f, 0f)), 3f))
        m.useSignature(signature)
        m.openPage(m.ids()[0])
        m.setMarks(listOf(box, PageMark.Sign(signature, MarkBox(0.5f, 0.6f, 0.8f, 0.7f))))
        m.dragCorner(0, 140f, 150f)
        m.openPage(m.ids()[2])
        m.dragCorner(0, 140f, 150f) // Auto has something to move: page 1 has marks and page 2 no edges
        m.rotate()
        m.setCleanUp(CleanUp.VIVID)
        val was = m.states()
        m.chooseAll(true)
        for (change in listOf<() -> Unit>({ m.setCleanUp(CleanUp.BLACK_WHITE) }, { m.rotate() }, { m.resetCorners() }, { m.autoCorners() })) {
            change()
            assertTrue(was != m.states())
            assertTrue(assertNotNull(m.undo).all)
            assertTrue(m.undoLast())
            assertEquals(was, m.states())
            assertNull(m.undo)
            assertFalse(m.undoLast(), "one Undo, not a second")
            assertTrue(m.allPages, "All stays selected")
        }
        runWork()
        assertTrue(m.session.pages.all { it.coverKey == it.key }, "the small pictures follow")
    }

    @Test
    fun undoOfOnePagePutsItBackAndOpensIt() {
        val m = editor(true, true)
        val (a, b) = m.ids()
        m.openPage(a)
        val was = m.states()
        m.rotate()
        assertEquals("Page 1 turned", m.undo?.text)
        m.openPage(b)
        assertTrue(m.undoLast())
        assertEquals(was, m.states())
        assertEquals(a, m.selectedId)
    }

    /** P36.16: the Undo button has no time of its own: looking around the editor leaves the last change to be taken back. */
    @Test
    fun theUndoLastsWhileTheEditorIsOnlyLookedAround() {
        val m = editor(true, true)
        val (first, second) = m.ids()
        m.openPage(first)
        m.deletePage()
        val offered = assertNotNull(m.undo)
        m.openPage(second)
        m.showView(ScanView.CORNERS)
        m.showView(ScanView.RESULT)
        m.markup()
        m.back()
        runWork()
        assertSame(offered, m.undo)
        assertTrue(m.session.hasWaiting)
        assertTrue(m.undoLast())
        assertEquals(listOf(first, second), m.ids())
    }

    /** P36.16: the small looks stay while only the tool changes, and never once the page is no longer as they show it. */
    @Test
    fun theLooksStayOnlyWhileTheyAreThePageAsItIs() {
        val m = editor(true, true)
        val (first, second) = m.ids()
        m.openPage(first)
        m.requestLooks()
        runWork()
        m.showView(ScanView.CORNERS)
        m.showView(ScanView.RESULT)
        assertTrue(m.looks.isNotEmpty())
        assertTrue(m.looksStillRight(assertNotNull(m.selected)))
        m.markup()
        m.setMarks(listOf(box))
        m.back()
        assertFalse(m.looksStillRight(assertNotNull(m.selected)))
        m.openPage(second)
        assertTrue(m.looks.isEmpty())
        assertFalse(m.looksStillRight(assertNotNull(m.selected)))
    }

    @Test
    fun theLooksStayThroughATurnWithTheirBlackOuts() {
        val m = editor(true)
        m.openPage(m.ids()[0])
        m.markup()
        m.setMarks(listOf(box))
        m.back()
        m.requestLooks()
        runWork()
        repeat(4) {
            m.rotate()
            assertTrue(m.looksStillRight(assertNotNull(m.selected)), "turn ${it + 1}")
        }
    }

    /** P36.16 review: a black-out that Undo brings back is never missing from the picture shown. */
    @Test
    fun aPictureWithoutARestoredBlackOutIsNotShown() {
        val m = editor(true)
        m.openPage(m.ids()[0])
        m.markup()
        m.setMarks(listOf(box))
        m.back()
        m.markup()
        m.setMarks(emptyList())
        m.back()
        m.requestPreview()
        runWork()
        val page = assertNotNull(m.selected)
        assertTrue(m.previewHasMarksOf(page))
        assertTrue(m.undoLast())
        assertEquals(listOf<PageMark>(box), page.marks)
        assertFalse(m.previewHasMarksOf(page))
        m.requestPreview()
        runWork()
        assertTrue(m.previewHasMarksOf(page))
        m.rotate()
        assertTrue(m.previewHasMarksOf(page), "a turn keeps it")
    }

    /** P33.24 (iPhone): the old picture is wiped once the new one has faded in, or at once when the pictures go. */
    @Test
    fun theOldPictureIsWipedAfterItsFadeOrWithTheRest() {
        val m = editor(true)
        val fades = ArrayDeque<() -> Unit>()
        m.wipeAfterFade = { fades.addLast(it) }
        m.openPage(m.ids()[0])
        fun drawn(): FakeScanImage {
            m.requestPreview()
            runWork()
            return m.preview as FakeScanImage
        }
        val first = drawn()
        val second = drawn()
        assertFalse(first.wiped, "still fading")
        fades.removeFirst()()
        assertTrue(first.wiped)
        assertFalse(second.wiped)
        val third = drawn()
        val fourth = drawn()
        assertFalse(second.wiped || third.wiped, "each has its own fade")
        m.end()
        assertTrue(second.wiped && third.wiped && fourth.wiped)
        while (fades.isNotEmpty()) fades.removeFirst()()
    }

    /** P36.16: a turn shows the old picture turned until the new one is there, so it must know what that was drawn from. */
    @Test
    fun thePictureSaysWhatTurnsItWasDrawnWith() {
        val m = editor(true)
        m.openPage(m.ids()[0])
        m.requestPreview()
        runWork()
        assertEquals(0, m.previewTurns)
        val quad = assertNotNull(m.previewQuad)
        m.rotate()
        assertEquals(0, m.previewTurns, "still the old picture")
        assertEquals(quad.rotated(), m.session.pages[0].quad)
        m.requestPreview()
        runWork()
        assertEquals(1, m.previewTurns)
        assertEquals(1, m.session.pages[0].coverTurns)
    }

    @Test
    fun aNewerChangeReplacesTheOlderUndo() {
        val m = editor(true, true)
        m.openPage(m.ids()[0])
        m.setCleanUp(CleanUp.GREY)
        val first = assertNotNull(m.undo)
        m.rotate()
        val second = assertNotNull(m.undo)
        assertTrue(second.token > first.token)
        assertEquals(ScanChange.TURN, second.change)
        m.undoLast()
        assertEquals(CleanUp.GREY, m.session.pages[0].cleanUp, "only the last change is taken back")
        assertEquals(0, m.session.pages[0].turns)
    }

    @Test
    fun aChangeThatChangesNothingOffersNoUndoAndKeepsTheOneThereWas() {
        val m = editor(true, true)
        m.openPage(m.ids()[0])
        m.deletePage()
        val offered = m.undo
        m.setCleanUp(CleanUp.ORIGINAL)
        m.autoCorners()
        m.move(0, 0)
        m.startDrag()
        m.endDrag()
        assertSame(offered, m.undo)
        assertTrue(m.session.hasWaiting)
    }

    /** A finger may stay on a corner while another opens a page, turns this one or taps Undo: it moves nothing more. */
    @Test
    fun anotherPageATurnOrAnUndoEndsTheDrag() {
        val m = editor(true, true)
        val (one, two) = m.ids()
        for (ends in listOf<() -> Unit>({ m.openPage(two) }, { m.rotate() }, { m.undoLast() }, { m.chooseAll(true) }, { m.setCleanUp(CleanUp.GREY) })) {
            m.openPage(one)
            assertFalse(m.dragging)
            m.startDrag()
            assertTrue(m.dragging)
            m.dragCorner(0, 140f, 150f)
            assertTrue(m.dragging)
            ends()
            assertFalse(m.dragging)
        }
    }

    @Test
    fun aWholeDragIsOneChange() {
        val m = editor(true, true)
        m.openPage(m.ids()[0])
        val was = m.states()
        m.startDrag()
        for (x in 101..140) m.dragCorner(0, x.toFloat(), 130f)
        m.dragEdge(1, m.session.pages[0].quad, -20f, 0f)
        assertNull(m.undo, "nothing is offered while the finger is down")
        m.endUndo() // an older Undo's time running out does not break the drag
        m.dragCorner(0, 141f, 131f)
        m.endDrag()
        assertEquals("Edges moved on page 1", m.undo?.text)
        m.undoLast()
        assertEquals(was, m.states())

        m.markup()
        m.startDrag()
        m.setMarks(listOf(box))
        m.setMarks(listOf(box.withBox(box.box.moved(0.1f, 0.1f))))
        m.endDrag()
        assertEquals(ScanChange.MARKS, m.undo?.change)
        m.undoLast()
        assertEquals(was, m.states())
        assertEquals(ScanStep.MARKUP, m.step, "undoing a mark stays in Mark up")
    }

    @Test
    fun undoOfAMoveBringsTheOrderBack() {
        val m = editor(true, true, true)
        val order = m.ids()
        m.move(0, 2)
        assertEquals(listOf(order[1], order[2], order[0]), m.ids())
        assertEquals("Moved to page 3", m.undo?.text)
        m.undoLast()
        assertEquals(order, m.ids())
    }

    @Test
    fun cornersThatMoveUnderTheOpenPagesMarksAskForALookATurnDoesNot() {
        val m = editor(true, true, true)
        m.openPage(m.ids()[1])
        m.setMarks(listOf(box))
        m.rotate()
        assertEquals(0, m.undo?.marksToCheck, "marks turn with their page")
        assertNull(m.undo?.checkText)
        m.resetCorners()
        assertEquals(ScanQuad.full(1000, 1400).rotated(), m.session.pages[1].quad, "one page changes as before")
        assertEquals("Check the marks on this page", m.undo?.checkText)
        assertNull(m.leftAlone)
        m.autoCorners()
        assertEquals(1, m.undo?.marksToCheck)
        m.dragCorner(0, 120f, 1280f)
        assertEquals(1, m.undo?.marksToCheck)
    }

    @Test
    fun edgesForAllLeaveEveryPageWithMarksExactlyAsItIs() {
        val m = editor(true, true, false, true)
        val ids = m.ids()
        m.openPage(ids[1])
        m.dragCorner(0, 150f, 160f)
        m.setMarks(listOf(box))
        m.openPage(ids[2])
        m.setMarks(listOf(box.turnedCw()))
        val was = m.states()
        m.chooseAll(true)
        m.resetCorners()
        assertEquals(was[1], m.states()[1])
        assertEquals(was[2], m.states()[2], "its \"no edges\" mark too")
        assertTrue(listOf(0, 3).all { m.session.pages[it].quad == ScanQuad.full(1000, 1400) })
        assertEquals("Whole photo on 2 of 4 pages", m.undo?.text)
        assertEquals(0, m.undo?.marksToCheck)
        assertNull(m.undo?.checkText)
        assertEquals("2 pages with marks were left as they are", m.leftAlone?.text)
        assertTrue(m.autoCorners())
        assertEquals(was, m.states(), "Auto brings the others back and touches neither")
        assertEquals("Edges found on 2 of 4 pages", m.undo?.text)
        assertEquals(2, m.leftAlone?.pages)
        m.undoLast()
        assertNull(m.leftAlone)
        assertEquals(was[1], m.states()[1])

        m.setCleanUp(CleanUp.GREY)
        m.rotate()
        assertNull(m.leftAlone, "a look and a turn go to every page")
        assertTrue(m.session.pages.all { it.cleanUp == CleanUp.GREY && it.turns == 1 })
    }

    @Test
    fun whenEveryPageHasMarksEdgesForAllChangeNothingAndSayWhy() {
        val m = editor(true, true)
        for (id in m.ids()) {
            m.openPage(id)
            m.setMarks(listOf(box))
            m.dragCorner(0, 150f, 160f)
        }
        m.endUndo()
        val was = m.states()
        m.chooseAll(true)
        m.resetCorners()
        val first = assertNotNull(m.leftAlone)
        assertEquals(2, first.pages)
        assertNull(m.undo)
        assertTrue(m.autoCorners(), "edges were found: the marks are why nothing moved")
        assertTrue(assertNotNull(m.leftAlone).token > first.token, "said again for a second tap")
        assertNull(m.undo)
        assertNull(m.redraw)
        assertEquals(was, m.states())
        m.openPage(m.ids()[0])
        assertNull(m.leftAlone)
        assertEquals("1 page with marks was left as it is", ScanLeftAlone(1, 1).text)
    }

    /**
     * The saved page's own pixels, by the steps the phone takes (warp by the page's corners, trim, border, look, then
     * the marks): red print on a tilted sheet, a black box just over it, and every turn, on one page and on all.
     */
    @Test
    fun aTurnCarriesTheBlackBoxSoItStillCoversTheSameSpotInTheSavedPage() {
        val w = 300
        val h = 420
        val tilted = ScanQuad(ScanPoint(30f, 24f), ScanPoint(270f, 40f), ScanPoint(262f, 396f), ScanPoint(22f, 384f))
        val red = 0xFFFF0000.toInt()
        val white = 0xFFFFFFFF.toInt()
        fun saved(photo: ScanArgb, spec: ScanPageSpec, marks: List<PageMark> = spec.marks): ScanArgb {
            val q = spec.quad.scaled(1f / w, 1f / h)
            return ScanRender.render(photo, q, spec.cleanUp, longSide = 400, clean = !spec.flat).also { PageMarks.draw(it, marks) }
        }
        fun isRed(c: Int) = (c shr 16 and 0xFF) > 150 && (c and 0xFF) < 120
        val photo = ScanArgb(IntArray(w * h) { white }, w, h)
        // Off the middle both ways, so a box left behind by any turn would miss it.
        for (y in 90 until 120) for (x in 60 until 130) photo.px[y * w + x] = red

        val m = empty()
        repeat(2) { m.session.add(FakeScanImage(w, h), quad = tilted) }
        m.review()
        // The box goes just round the print, where it lies on the unturned page.
        val plain = saved(photo, ScanPageSpec(FakeScanImage(w, h), tilted, CleanUp.ORIGINAL))
        val at = plain.px.indices.filter { isRed(plain.px[it]) }
        assertTrue(at.size > 1000)
        val xs = at.map { it % plain.width }
        val ys = at.map { it / plain.width }
        val hide = PageMark.Hide(
            MarkBox(
                (xs.min() - 3f) / plain.width, (ys.min() - 3f) / plain.height,
                (xs.max() + 4f) / plain.width, (ys.max() + 4f) / plain.height,
            ),
        )
        for (id in m.ids()) {
            m.openPage(id)
            m.setMarks(listOf(hide))
        }

        fun check(why: String) {
            m.toSave()
            m.save()
            assertTrue(scanQueue.isNotEmpty())
            platform.pdfOk = false // the save stops after its specs are taken, so the pages stay for the next turn
            runWork()
            assertEquals(2, platform.lastSpecs.size)
            for ((i, spec) in platform.lastSpecs.withIndex()) {
                val out = saved(photo, spec)
                val bare = saved(photo, spec, emptyList())
                assertTrue(bare.px.count(::isRed) > 1000, "$why: the print is there under the box")
                assertEquals(0, out.px.count(::isRed), "$why, page ${i + 1}: nothing shows")
                val turned = m.session.pages[i].turns % 2 == 1
                assertEquals(turned, out.width > out.height, why)
                // And it covers no more than its own box, so it is not hidden by luck.
                assertTrue(out.px.count { it == 0xFF000000.toInt() } < at.size * 1.6, why)
            }
            m.dismissError()
            assertTrue(m.back())
        }
        check("unturned")
        for (turn in 1..4) {
            m.openPage(m.ids()[0])
            m.rotate()
            check("one page turned $turn")
        }
        m.chooseAll(true)
        for (turn in 1..4) {
            m.rotate()
            check("all turned $turn")
        }
        m.rotate()
        m.undoLast()
        check("a turn undone")
    }

    // ---- Delete ----

    @Test
    fun undoAfterDeletePutsThePageBackInItsPlaceWithEverythingOnIt() {
        val m = editor(true, true, true)
        val order = m.ids()
        m.openPage(order[1])
        m.setMarks(listOf(box))
        m.rotate()
        m.setCleanUp(CleanUp.GREY)
        runWork()
        val was = m.states()
        val page = m.session.pages[1]
        m.deletePage()
        assertEquals(listOf(order[0], order[2]), m.ids())
        assertEquals(order[2], m.selectedId, "the page after it opens")
        assertEquals("Page deleted", m.undo?.text)
        assertEquals(2, m.undo?.page)
        assertTrue(page.pictures().none { it.wiped })
        assertTrue(m.undoLast())
        assertEquals(was, m.states())
        assertSame(page, m.session.pages[1])
        assertEquals(order[1], m.selectedId)
        assertFalse(m.session.hasWaiting)
        assertTrue(page.pictures().none { it.wiped })
    }

    @Test
    fun aDeletedPageIsWipedAtEveryEndOfItsUndo() {
        val gallery = object : ScanGallery {
            override fun pick(max: Int, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) = Unit
            override fun read(handle: Any): ByteArray = ByteArray(4)
        }
        val ends = mapOf<String, (ScanModel) -> Unit>(
            "its time is up" to { it.endUndo() },
            "a newer change" to { it.rotate() },
            "a newer change to all" to { it.chooseAll(true); it.setCleanUp(CleanUp.GREY) },
            "a move" to { it.move(0, 1) },
            "another delete" to { it.deletePage() },
            "a mark" to { it.setMarks(listOf(box)) },
            "a drag" to { it.startDrag(); it.dragCorner(0, 150f, 150f); it.endDrag() },
            "a shot" to { it.addJpeg(ByteArray(4)) {} },
            "picked photos" to { it.addPicked(listOf("a")) },
            "the camera" to { it.back() },
            "a retake" to { it.retake() },
            "the Save page" to { it.toSave() },
            "a save" to { it.toSave(); it.save(); runWork() },
            "thrown away, or a lock" to { it.end() },
        )
        for ((why, end) in ends) {
            val m = empty(gallery = gallery).fill(true, true, true)
            val page = m.session.pages[0]
            m.openPage(page.id)
            m.setMarks(listOf(box))
            runWork()
            val pictures = page.pictures()
            assertEquals(3, pictures.size)
            m.deletePage()
            assertTrue(pictures.none { it.wiped }, why)
            end(m)
            assertTrue(pictures.all { it.wiped }, "wiped by: $why")
            assertTrue(page.marks.isEmpty(), why)
            m.end()
            runWork()
        }
    }

    @Test
    fun deletingTheLastPageGoesToTheCameraWhereItCanStillBeUndone() {
        val m = editor(true)
        val page = m.session.pages[0]
        m.deletePage()
        assertEquals(ScanStep.CAMERA, m.step)
        assertEquals(0, m.pageCount)
        assertTrue(m.undoLast())
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(page.id, m.selectedId)

        m.docScanOpen(true)
        m.deletePage()
        m.docScanOpen(false)
        assertNull(m.undo, "Doc scan left: nowhere to undo it")
        assertTrue(page.pictures().all { it.wiped })
    }

    @Test
    fun aDeletedPageNeverTakesAScanOverItsLimit() {
        val m = editor(*BooleanArray(ScanSession.MAX_PAGES) { true })
        // A retake still being read when its page is deleted becomes a page of its own.
        val page = m.selected!!
        m.retake()
        m.addJpeg(ByteArray(16)) {}
        m.review()
        m.openPage(page.id)
        m.deletePage()
        assertTrue(m.session.hasWaiting)
        runWork()
        assertEquals(ScanSession.MAX_PAGES, m.session.pages.size)
        assertNull(m.undo)
        assertFalse(m.undoLast())
        assertTrue(page.pictures().all { it.wiped })
        assertEquals(ScanSession.MAX_PAGES, m.session.pages.size)
    }

    // ---- Pages without edges ----

    @Test
    fun theFirstPageWithoutEdgesOpensFirstAndTheMarkGoesOnceTheyAreSet() {
        val m = editor(true, false, false)
        val (a, b, c) = m.ids()
        assertEquals(listOf(false, true, true), m.session.pages.map { it.edgesMissing })
        assertEquals(b, m.selectedId)
        assertEquals(ScanView.CORNERS, m.view)
        assertFalse(m.autoCorners(), "there are none to go to")
        assertTrue(m.session.page(b)!!.edgesMissing)
        m.rotate()
        m.setCleanUp(CleanUp.GREY)
        assertTrue(m.session.page(b)!!.edgesMissing, "a turn or a look sets no edges")
        m.startDrag()
        val at = m.selected!!.quad.corner(0)
        m.dragCorner(0, at.x, at.y)
        m.endDrag()
        assertTrue(m.session.page(b)!!.edgesMissing, "a touch that moved nothing")
        m.dragCorner(0, 100f, 1300f) // turned once: corner 0 is the photo's lower left
        assertFalse(m.session.page(b)!!.edgesMissing, "set by hand")
        m.undoLast()
        assertTrue(m.session.page(b)!!.edgesMissing, "and back with the Undo")
        m.openPage(c)
        m.resetCorners()
        assertFalse(m.session.page(c)!!.edgesMissing, "the whole photo, accepted")
        m.openPage(b)
        assertEquals(ScanView.CORNERS, m.view)
        m.openPage(a)
        assertEquals(ScanView.RESULT, m.view, "from a page without edges, the next opens on its look")
    }

    @Test
    fun aRetakeAnswersForItsOwnEdges() {
        val m = editor(true, true)
        val old = m.session.pages[0]
        m.openPage(old.id)
        m.retake()
        m.shoot() // no copy to look for edges on: none found
        assertEquals(ScanStep.EDIT, m.step)
        assertTrue(old.pictures().all { it.wiped })
        assertTrue(m.selected!!.edgesMissing)
        assertEquals(ScanView.CORNERS, m.view)
        assertNull(m.undo)
    }

    @Test
    fun anIdCardSheetNeedsNoEdges() {
        val m = empty()
        m.startCard()
        m.shoot()
        m.shoot()
        val card = m.session.pages.single()
        assertTrue(card.flat)
        assertFalse(card.edgesMissing)
        m.review()
        assertEquals(ScanView.RESULT, m.view)
    }

    // ---- The small pictures after a change to every page ----

    @Test
    fun aChangeToAllDrawsOnePictureAtATimeAndCountsThem() {
        val m = editor(*BooleanArray(30) { true })
        m.chooseAll(true)
        platform.rendered.clear()
        mostQueued = 0
        m.setCleanUp(CleanUp.CLEAN)
        assertTrue(m.session.pages.all { it.cleanUp == CleanUp.CLEAN }, "every page is changed at once")
        assertEquals(ScanProgress(0, 30), m.redraw)
        repeat(10) { scanQueue.removeFirst()() }
        assertEquals(ScanProgress(10, 30), m.redraw)
        assertEquals(10, m.session.pages.count { it.coverKey == it.key })
        m.setCleanUp(CleanUp.GREY) // changed again half way: the looks never seen are not drawn
        runWork()
        assertNull(m.redraw)
        assertEquals(1, mostQueued, "one picture in work, whatever the number of pages")
        assertEquals(10 + 1 + 30, platform.rendered.size, "ten, the one in work, and each page once more")
        assertEquals(30, platform.rendered.count { !it.wiped }, "every picture replaced is wiped")
    }

    @Test
    fun undoHalfWayThroughStillPutsEveryPageBack() {
        val m = editor(true, true, true, true)
        val was = m.states()
        m.chooseAll(true)
        m.rotate()
        scanQueue.removeFirst()()
        m.undoLast()
        assertEquals(was, m.states())
        runWork()
        assertNull(m.redraw)
        assertTrue(m.session.pages.all { it.coverKey == it.key }, "a picture on its way for the change undone does not land")
    }

    @Test
    fun leavingHalfWaySavesEveryPageAsChanged() {
        val m = editor(true, true, true)
        m.chooseAll(true)
        m.setCleanUp(CleanUp.BLACK_WHITE)
        scanQueue.removeFirst()()
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step)
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        assertEquals(List(3) { CleanUp.BLACK_WHITE }, platform.lastSpecs.map { it.cleanUp })
        assertNull(m.redraw)
        assertTrue(platform.rendered.all { it.wiped })
    }

    @Test
    fun aPictureThatCannotBeDrawnDoesNotHoldTheCountOrComeRoundForEver() {
        var tries = 0
        val failing = object : ScanPlatform by platform {
            override fun render(image: ScanImage, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): ScanImage? {
                tries++
                return null
            }
        }
        val m = ScanModel(vault, failing, worker = { it() }, main = { it() }, now = { now }, scanWorker = ::queue).also { it.oneWindow = true }
        m.fill(true, true)
        tries = 0
        m.chooseAll(true)
        m.rotate()
        runWork()
        assertEquals(2, tries)
        assertNull(m.redraw)
    }

    // ---- Lock ----

    @Test
    fun aLockInTheMiddleOfAChangeToAllLeavesNothing() {
        val files = disk.list("vault/files")
        val m = editor(true, true, true)
        val pictures = m.session.pages.flatMap { it.pictures() }
        m.chooseAll(true)
        m.setCleanUp(CleanUp.CLEAN)
        scanQueue.removeFirst()()
        val drawn = platform.rendered.size
        vault.close() // the lock; the next picture is already on its way
        runWork()
        assertEquals(drawn, platform.rendered.size, "nothing more is drawn once locked")
        m.end() // the screens go with the lock
        runWork()
        assertTrue(pictures.all { it.wiped })
        assertTrue(platform.rendered.all { it.wiped })
        assertTrue(m.session.pages.isEmpty())
        assertNull(m.redraw)
        assertNull(m.undo)
        assertFalse(m.undoLast())
        assertFalse(m.allPages)
        assertEquals(files, disk.list("vault/files"))
    }

    @Test
    fun aLockWhileADeletedPageWaitsWipesItAndLeavesNoFile() {
        val before = disk.list("vault/files") to disk.list("vault/tmp")
        val m = editor(true, true)
        val page = m.session.pages[0]
        m.openPage(page.id)
        m.rotate() // its small picture is being drawn as it is deleted
        val pictures = page.pictures()
        m.deletePage()
        vault.close()
        m.end()
        runWork()
        assertTrue(pictures.all { it.wiped })
        assertTrue(platform.rendered.all { it.wiped })
        assertFalse(m.session.hasWaiting)
        assertFalse(m.undoLast(), "nothing comes back after a lock")
        assertTrue(m.session.pages.isEmpty())
        assertEquals(before, disk.list("vault/files") to disk.list("vault/tmp"))
    }

    // ---- The steps ----

    @Test
    fun nextFromTheOpenMarkUpToolSavesEveryBoxOnEveryPage() {
        val second = PageMark.Hide(MarkBox(0.2f, 0.6f, 0.9f, 0.7f))
        val third = PageMark.Hide(MarkBox(0.3f, 0.8f, 0.4f, 0.9f))
        val m = editor(true, true)
        val (a, b) = m.ids()
        m.openPage(a)
        m.markup()
        m.requestPreview(withMarks = false)
        m.startDrag()
        m.setMarks(listOf(box))
        m.endDrag()
        m.openPage(b)
        m.markup()
        m.requestPreview(withMarks = false)
        m.setMarks(listOf(second))
        m.setMarks(listOf(second, third))
        assertEquals(ScanStep.MARKUP, m.step, "the tool is still open")
        m.toSave()
        m.save()
        runWork()
        assertEquals(listOf(listOf<PageMark>(box), listOf<PageMark>(second, third)), platform.lastSpecs.map { it.marks })
    }

    @Test
    fun theOneWindowGoesCameraEditorSaveAndBackAgain() {
        val m = editor(true, true)
        assertEquals(ScanStep.EDIT, m.step)
        m.openPage(m.ids()[1])
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(m.ids()[1], m.selectedId, "the page left open")
        m.markup()
        m.setMarks(listOf(box))
        m.requestPreview(withMarks = false)
        runWork()
        assertTrue(platform.renderedMarks.last().isEmpty())
        assertEquals(listOf<PageMark>(box), m.selected!!.marks, "the picture has none, the page keeps them")
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step, "Next works in Mark up")
        m.save()
        runWork()
        assertEquals(listOf<PageMark>(box), platform.lastSpecs[1].marks)
        m.scanAnother()
        m.shoot()
        m.review()
        assertEquals(ScanStep.EDIT, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.CAMERA, m.step)
    }

    @Test
    fun aVaultPhotosScanAsksBeforeItClosesOnlyOnceSomethingWasChanged() {
        val item = vault.addItem(
            com.cairnlabs.core.engine.v2.NewItemV2(com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = now, addedAt = now, width = 4, height = 3),
            com.cairnlabs.core.camera.arraySource(ByteArray(8)), null,
        )
        fun open(oneWindow: Boolean = true) = empty(oneWindow).also {
            it.addPhoto(item)
            assertFalse(it.wouldLoseChanges, "still opening")
            runWork()
        }
        val changes = mapOf<String, (ScanModel) -> Unit>(
            "a look" to { it.setCleanUp(CleanUp.GREY) },
            "a turn" to { it.rotate() },
            "edges accepted" to { it.resetCorners() },
            "a corner" to { it.dragCorner(0, 90f, 90f) },
            "a mark" to { it.setMarks(listOf(box)) },
            "a name" to { it.toSave(); it.rename("Bill"); it.back() },
            "the quality" to { it.toSave(); it.chooseQuality(ScanQuality.HIGH); it.back() },
            "the format" to { it.toSave(); it.chooseFormat(ScanFormat.PHOTOS); it.back() },
            "a watermark" to { it.toSave(); it.chooseWatermark("Copy"); it.back() },
        )
        for ((why, change) in changes) {
            val m = open()
            m.toSave()
            m.chooseQuality(m.quality)
            m.back()
            assertFalse(m.wouldLoseChanges, "nothing changed: closes as today")
            change(m)
            assertTrue(m.wouldLoseChanges, why)
            assertFalse(m.back(), "Back leaves: the screen asks first")
            m.end()
            assertFalse(m.wouldLoseChanges)
        }
        val undone = open()
        undone.rotate()
        undone.undoLast()
        assertFalse(undone.wouldLoseChanges, "a change undone loses nothing")
        undone.rotate()
        undone.toSave()
        undone.save()
        runWork()
        assertEquals(ScanStep.SAVED, undone.step)
        assertFalse(undone.wouldLoseChanges)

        val old = open(oneWindow = false)
        old.rotate()
        assertFalse(old.wouldLoseChanges, "the old look closes as today")
        val camera = editor(true)
        camera.rotate()
        assertFalse(camera.wouldLoseChanges, "with a camera, the pages held are asked about already")
    }

    @Test
    fun theOldLookKeepsNothingForAnUndo() {
        val m = empty(oneWindow = false)
        repeat(3) { m.shoot() }
        m.review()
        assertEquals(ScanStep.PAGES, m.step)
        m.edit(m.ids()[0])
        assertEquals(ScanView.CORNERS, m.view)
        m.chooseAll(true)
        assertFalse(m.allPages)
        m.setCleanUp(CleanUp.GREY)
        m.rotate()
        m.setMarks(listOf(box))
        m.dragCorner(0, 50f, 50f)
        m.setCleanUpForAll()
        m.toSave()
        assertEquals(ScanStep.EDIT, m.step, "Next is on the Pages page")
        assertNull(m.undo)
        assertNull(m.redraw)
        assertTrue(scanQueue.isEmpty(), "small pictures only when the Pages page asks")
        m.deletePage()
        assertEquals(3, m.session.pages.size)
        val page = m.selected!!
        m.remove(page.id)
        assertTrue(page.pictures().all { it.wiped }, "wiped at once")
        assertFalse(m.session.hasWaiting)
        assertEquals(ScanStep.PAGES, m.step)
        m.move(0, 1)
        assertFalse(m.undoLast())
    }

    @Test
    fun theLockedScannerEditsWithoutTouchingTheVaultsFiles() {
        vault.close()
        fun files() = listOf("vault", "vault/files", "vault/inbox", "vault/tmp").map { disk.list(it) }
        val before = files()
        val m = locked().fill(true, false, true)
        m.chooseAll(true)
        m.setCleanUp(CleanUp.CLEAN)
        m.rotate()
        m.undoLast()
        m.openPage(m.ids()[0])
        val pictures = m.selected!!.pictures()
        m.deletePage()
        m.undoLast()
        m.deletePage()
        runWork()
        m.toSave()
        assertTrue(m.folders.isEmpty(), "nothing of the vault is read")
        assertEquals(before, files(), "and nothing is written before Save")
        assertTrue(pictures.all { it.wiped })
        m.end()
        runWork()
        assertEquals(before, files())
        assertTrue(platform.rendered.all { it.wiped })
    }
}

package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.CARD_SHEET_LINE
import com.cairnlabs.core.ui.EDGES_HINT
import com.cairnlabs.core.ui.EDGES_HINT_NONE
import com.cairnlabs.core.ui.IphoneScanEditor
import com.cairnlabs.core.ui.ONE_PAGE_FIRST
import com.cairnlabs.core.ui.ScanToolKind
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.22 B: what the iPhone's one-window scan editor offers and says; the changes themselves are [ScanEditorTest]'s. */
class IphoneScanEditorTest {

    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeScanPlatform()
    private val work = ArrayDeque<() -> Unit>()
    private val editor = IphoneScanEditor
    private val sheet = ScanQuad(ScanPoint(100f, 100f), ScanPoint(900f, 120f), ScanPoint(880f, 1300f), ScanPoint(90f, 1290f))
    private val box = PageMark.Hide(MarkBox(0.1f, 0.2f, 0.5f, 0.3f))

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun runWork() {
        while (work.isNotEmpty()) work.removeFirst()()
    }

    private fun empty() = ScanModel(
        vault, platform, worker = { work.addLast(it) }, main = { it() }, now = { 1_795_267_500_000L }, scanWorker = { work.addLast(it) },
    ).also { it.oneWindow = true }

    private fun open(vararg edges: Boolean) = empty().also { m ->
        for (found in edges) assertNotNull(m.session.add(FakeScanImage(), thumbnail = FakeScanImage(9, 9), found = if (found) sheet else null))
        m.review()
        m.requestCovers()
        runWork()
    }

    private fun ScanModel.shoot() {
        addJpeg(ByteArray(16) { 7 }) {}
        runWork()
    }

    private fun ScanModel.enabled() = editor.tools(this).filter { it.enabled }.map { it.kind }
    private fun ScanModel.chosen() = editor.tools(this).single { it.chosen }.kind

    @Test
    fun titleAndAll() {
        val m = open(true, true, true, true)
        assertEquals("Page 1 of 4", editor.title(m))
        assertTrue(editor.allOffered(m))
        m.chooseAll(true)
        assertEquals("All 4 Pages", editor.title(m))
        val one = open(true)
        assertEquals("1 Page", editor.title(one))
        assertFalse(editor.allOffered(one))
        assertEquals("Page 2, marked, no page found", editor.pageLabel(2, marked = true, noEdges = true))
    }

    @Test
    fun theSwitchAndTheMoreMenuSay() {
        assertEquals("Apply to All Pages", editor.APPLY_ALL)
        assertEquals(listOf("Add Pages", "Retake Page", "Delete Page"), listOf(editor.ADD_PAGES, editor.RETAKE_PAGE, editor.DELETE_PAGE))
        assertEquals(listOf("Previous Page", "Next Page"), listOf(editor.PREVIOUS_PAGE, editor.NEXT_PAGE))
    }

    @Test
    fun nextWaitsOnlyForAPageAndForOneOnItsWay() {
        val m = empty()
        assertFalse(editor.canGoOn(m), "no page")
        m.shoot()
        m.review()
        assertTrue(editor.canGoOn(m))
        m.backToCamera()
        m.addJpeg(ByteArray(16)) {}
        m.review()
        assertFalse(editor.canGoOn(m), "one is still arriving")
        m.toSave()
        assertEquals(ScanStep.EDIT, m.step)
        runWork()
        m.chooseAll(true)
        m.rotate()
        assertNotNull(m.redraw)
        assertTrue(editor.canGoOn(m), "pages being drawn again do not hold it")
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.EDIT, m.step, "Save goes back to the window")
        assertTrue(m.back())
        assertEquals(ScanStep.CAMERA, m.step)
    }

    @Test
    fun onAllTheOnePageToolsAreGreyAndSayWhy() {
        val m = open(true, true)
        assertEquals(ScanToolKind.entries.toList(), m.enabled())
        m.chooseAll(true)
        assertEquals(listOf(ScanToolKind.EDGES, ScanToolKind.LOOK, ScanToolKind.TURN), m.enabled())
        for (kind in listOf(ScanToolKind.MARK_UP, ScanToolKind.RETAKE, ScanToolKind.DELETE)) assertEquals(ONE_PAGE_FIRST, editor.tap(m, kind))
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(2, m.pageCount)
        // The More menu's second line.
        assertEquals(List(3) { ONE_PAGE_FIRST }, editor.tools(m).filterNot { it.enabled }.map { it.refusal })
        assertNull(editor.tap(m, ScanToolKind.TURN))
        assertTrue(m.session.pages.all { it.turns == 1 })
        assertNull(editor.tap(m, ScanToolKind.EDGES))
        assertEquals(ScanToolKind.EDGES, m.chosen())
        assertEquals("Auto and Whole change all 2 pages.", run { m.endUndo(); editor.hint(m) })
    }

    @Test
    fun aCardSheetHasNoEdges() {
        val m = empty()
        m.startCard()
        m.shoot()
        m.shoot()
        m.review()
        assertFalse(ScanToolKind.EDGES in m.enabled())
        assertEquals(CARD_SHEET_LINE, editor.tap(m, ScanToolKind.EDGES))
        assertEquals(ScanToolKind.LOOK, m.chosen())
        assertEquals(CARD_SHEET_LINE, editor.hint(m))
    }

    @Test
    fun aVaultPhotosScanHasNoCameraTools() {
        val item = vault.addItem(
            com.cairnlabs.core.engine.v2.NewItemV2(com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1, width = 4, height = 3),
            com.cairnlabs.core.camera.arraySource(ByteArray(8)), null,
        )
        val m = empty()
        m.addPhoto(item)
        assertTrue(m.enabled().isEmpty(), "still opening")
        assertNull(editor.tap(m, ScanToolKind.TURN))
        assertFalse(editor.canGoOn(m))
        runWork()
        assertEquals(listOf(ScanToolKind.EDGES, ScanToolKind.LOOK, ScanToolKind.TURN, ScanToolKind.MARK_UP), editor.tools(m).map { it.kind })
        assertFalse(editor.canAdd(m))
        assertFalse(m.back(), "nothing behind it")
    }

    @Test
    fun lookAndEdgesAreOneAnswerForAllOnlyWhenThePagesAgree() {
        val m = open(true, true)
        m.setCleanUp(CleanUp.GREY)
        assertEquals(CleanUp.GREY.ordinal, editor.lookIndex(m))
        m.chooseAll(true)
        assertEquals(-1, editor.lookIndex(m))
        m.setCleanUp(CleanUp.CLEAN)
        assertEquals(CleanUp.CLEAN.ordinal, editor.lookIndex(m))
        assertTrue(editor.onAuto(m))
        m.rotate()
        assertTrue(editor.onAuto(m), "a turn keeps it")
        m.resetCorners()
        assertTrue(editor.onWhole(m) && !editor.onAuto(m))
        m.openPage(m.session.pages[1].id)
        assertTrue(m.autoCorners())
        assertTrue(editor.onAuto(m))
        m.chooseAll(true)
        assertFalse(editor.onAuto(m) || editor.onWhole(m))
    }

    @Test
    fun theLinesSayWhatWasDoneWhatToLookOutForAndHowFarItIs() {
        val m = open(false, true)
        assertEquals(ScanView.CORNERS, m.view)
        assertEquals(EDGES_HINT_NONE, editor.hint(m))
        assertTrue(editor.hintWarns(m))
        m.setCleanUp(CleanUp.GREY)
        assertEquals(EDGES_HINT_NONE, editor.hint(m), "a warning stays")
        m.resetCorners()
        assertNull(editor.hint(m), "what was done takes its place")
        m.endUndo()
        assertEquals(EDGES_HINT, editor.hint(m))
        assertFalse(editor.hintWarns(m))
        m.setMarks(listOf(box))
        runWork()
        m.chooseAll(true)
        m.resetCorners()
        assertEquals(listOf("1 page with marks was left as it is"), editor.warnings(m))
        assertEquals(listOf<PageMark>(box), m.session.pages[0].marks)
        runWork()
        m.rotate()
        assertEquals("Updating pages · 0 of 2", editor.progress(m))
        work.removeFirst()()
        assertEquals("Updating pages · 1 of 2", editor.progress(m))
        runWork()
        assertNull(editor.progress(m))
    }

    @Test
    fun undoTakesBackOneChangeAndSaysWhich() {
        val m = open(true, true)
        assertFalse(editor.canUndo(m))
        assertNull(editor.undo(m))
        val ids = m.session.pages.map { it.id }
        m.move(0, 1)
        assertTrue(editor.canUndo(m))
        assertEquals("Undone: Moved to page 2", editor.undo(m))
        assertEquals(ids, m.session.pages.map { it.id })
        assertFalse(editor.canUndo(m))
        m.showView(ScanView.CORNERS)
        val before = m.selected!!.quad
        m.startDrag()
        m.dragCorner(0, 120f, 120f)
        m.dragCorner(0, 140f, 140f)
        assertEquals("Undone: Edges moved on page 1", editor.undo(m), "a drag still going on is the last change")
        assertEquals(before, m.selected!!.quad)
    }

    @Test
    fun theOnlyPageDeletedIsOfferedBackInTheCameraAndIsWipedByALock() {
        val m = open(true)
        assertNull(editor.cameraUndo(m))
        assertNull(editor.tap(m, ScanToolKind.DELETE))
        assertEquals(ScanStep.CAMERA, m.step)
        assertFalse(editor.canUndo(m), "the window is not up")
        assertEquals("Page deleted", editor.cameraUndo(m))
        assertEquals("Undone: Page deleted", editor.undo(m))
        assertEquals(ScanStep.EDIT, m.step)
        assertNull(editor.cameraUndo(m))
        val page = m.selected!!
        editor.tap(m, ScanToolKind.DELETE)
        assertTrue(m.session.hasWaiting)
        m.end()
        assertFalse(m.session.hasWaiting)
        assertNull(editor.cameraUndo(m))
        assertTrue((page.image as FakeScanImage).wiped)
    }

    @Test
    fun retakeGoesToTheCameraAndBackToThePage() {
        val m = open(true, true)
        val second = m.session.pages[1].id
        m.openPage(second)
        assertNull(editor.tap(m, ScanToolKind.RETAKE))
        assertEquals(ScanStep.CAMERA, m.step)
        m.cancelRetake()
        assertEquals("Page 2 of 2", editor.title(m))
        editor.tap(m, ScanToolKind.RETAKE)
        m.shoot()
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals("Page 2 of 2", editor.title(m))
    }

    @Test
    fun markUpDrawsThePageWithoutMarksAndTheWindowNeverDoes() {
        val m = open(true)
        m.showView(ScanView.RESULT)
        m.setMarks(listOf(box))
        m.requestPreview()
        runWork()
        assertTrue(editor.previewFits(m))
        assertNull(editor.tap(m, ScanToolKind.MARK_UP))
        assertEquals(ScanStep.MARKUP, m.step)
        assertFalse(editor.previewFits(m), "drawn again for Mark Up")
        m.requestPreview(withMarks = false)
        runWork()
        assertTrue(editor.previewFits(m))
        assertEquals(listOf<PageMark>(box), m.session.pages[0].marks, "the page keeps them")
        assertTrue(m.back())
        assertEquals(ScanStep.EDIT, m.step)
        assertFalse(editor.previewFits(m))
        assertFalse(editor.previewWaits(m), "its small picture, marks included, stands in")
        // An Undo that brings a box back: the picture drawn without it is not shown.
        m.setMarks(emptyList())
        m.requestPreview()
        runWork()
        assertTrue(editor.previewFits(m))
        editor.undo(m)
        assertEquals(listOf<PageMark>(box), m.session.pages[0].marks)
        assertFalse(editor.previewFits(m))
    }
}

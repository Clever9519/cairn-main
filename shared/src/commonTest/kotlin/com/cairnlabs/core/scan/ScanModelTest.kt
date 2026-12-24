package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.AlbumNames
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A file system that throws on any write of content outside the vault's own `tmp/` (P18.6: "no plaintext file
 * anywhere"). The engine writes every container into `tmp/` and renames it into place, so what is allowed is
 * exactly what it does for any encrypted item; a scanner that wrote a page or a PDF anywhere else would fail here.
 */
private class TmpOnlyWrites(private val inner: VaultFileSystem) : VaultFileSystem by inner {
    var armed = false
    val written = mutableListOf<String>()

    private fun guard(path: String) {
        if (!armed) return
        written += path
        if (!path.startsWith("vault/tmp/")) throw AssertionError("a write outside tmp/: $path")
    }

    override fun openWrite(path: String): FileSink = guard(path).let { inner.openWrite(path) }
    override fun writeDurably(path: String, bytes: ByteArray) = guard(path).let { inner.writeDurably(path, bytes) }
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = guard(path).let { inner.overwriteDurably(path, position, bytes) }
    override fun rename(from: String, to: String) = guard(from).let { inner.rename(from, to) }
}

/** P18.6: the scanner's state, its save, its stops, and that nothing plaintext reaches a file. */
class ScanModelTest {

    private lateinit var disk: MemoryFileSystem
    private lateinit var fs: TmpOnlyWrites
    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeScanPlatform()
    private val saved = mutableListOf<ItemV2>()

    /** The vault's thread and the scanner's own, as two queues the test steps through. */
    private val ioQueue = ArrayDeque<() -> Unit>()
    private val scanQueue = ArrayDeque<() -> Unit>()
    private var idleHeld = 0
    private var idleReleased = 0
    private var now = 1_795_267_500_000L // 21 Nov 2026, 13:25 UTC

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        disk = MemoryFileSystem()
        fs = TmpOnlyWrites(disk)
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun model(
        offsetMs: Int = 0,
        estimate: (List<CleanUp>, ScanQuality) -> Long = ScanEstimate::bytes,
        saver: (UnlockedVaultV2, WipingByteSink, Int, String, Long) -> ItemV2 = ScanSaver::save,
    ) = ScanModel(
        vault, platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { now },
        zoneOffsetMs = { offsetMs },
        onSaved = { saved += it },
        scanWorker = { scanQueue.addLast(it) },
        holdIdle = {
            idleHeld++
            ({ idleReleased++ })
        },
        estimate = estimate,
        saver = saver,
    )

    private fun runScan() {
        while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
    }

    private fun runIo() {
        while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
    }

    private fun runWork() {
        while (scanQueue.isNotEmpty() || ioQueue.isNotEmpty()) {
            runScan()
            runIo()
        }
    }

    private fun ScanModel.shoot(size: Int = 16): Boolean {
        var result: Boolean? = null
        addJpeg(ByteArray(size) { 7 }) { result = it }
        runWork()
        return result!!
    }

    private fun photoItem(): ItemV2 =
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = now, addedAt = now, width = 4, height = 3), com.cairnlabs.core.camera.arraySource(ByteArray(8)), null)

    // ---- adding pages ----

    @Test
    fun aShotBecomesAPageWithAThumbnailAndItsJpegIsWiped() {
        val m = model()
        assertTrue(m.shoot())
        assertEquals(1, m.session.pages.size)
        assertEquals(1, m.pageCount)
        assertEquals(m.session.pages.first().id, m.selectedId, "the first page is the one open")
        assertNotNull(m.session.pages.first().thumbnail, "the strip has its own small picture")
        assertContentEquals(ByteArray(16), platform.jpegsSeen.single(), "the JPEG is zeroed once decoded")
    }

    @Test
    fun aThumbnailThatCannotBeMadeDoesNotCostThePage() {
        platform.thumbnailsFail = true
        val m = model()
        assertTrue(m.shoot())
        assertNull(m.session.pages.single().thumbnail)
    }

    @Test
    fun decodingAndThumbnailsRunOnTheScannersThreadNotTheVaultsAndAPhotoOnTheVaults() {
        val m = model()
        m.addJpeg(ByteArray(8) { 1 }) {}
        assertEquals(1, scanQueue.size)
        assertTrue(ioQueue.isEmpty(), "a shot never touches the vault's thread")
        runScan()
        m.addPhoto(photoItem())
        assertEquals(1, ioQueue.size, "opening a photo of the vault is the vault's own job")
        assertEquals(1, scanQueue.size, "P34.3: only the corner model's load is the scanner's, until the photo is open")
        runWork()
    }

    @Test
    fun aShotThatCannotBeReadIsCountedAndLeavesNoPage() {
        val m = model()
        var added: Boolean? = null
        m.addJpeg(ByteArray(0)) { added = it }
        runWork()
        assertEquals(false, added)
        assertEquals(1, m.failed)
        assertTrue(m.session.pages.isEmpty())
        assertEquals(0, m.pageCount)
    }

    @Test
    fun pagesBeingDecodedCountTowardsTheLimitAndAFullScanRefusesAndWipesTheShot() {
        val m = model()
        repeat(ScanSession.MAX_PAGES) { m.addJpeg(ByteArray(4)) {} }
        assertTrue(m.isFull, "thirty decodes in flight fill it")
        var refused: Boolean? = null
        val late = ByteArray(4) { 9 }
        m.addJpeg(late) { refused = it }
        assertEquals(false, refused)
        assertContentEquals(ByteArray(4), late, "a refused JPEG is wiped too")
        runWork()
        assertEquals(30, m.session.pages.size)
    }

    @Test
    fun thirtyColourPagesFitAndTheThirtyFirstIsRefused() {
        val m = model()
        repeat(30) { assertTrue(m.shoot(), "page ${it + 1}") }
        assertTrue(m.isFull)
        assertFalse(m.shoot(), "the thirty-first is refused")
        assertEquals(1, m.failed)
        // Black and white makes no room (P32.2).
        m.select(m.session.pages.last().id)
        m.setCleanUp(CleanUp.BLACK_WHITE)
        assertTrue(m.isFull)
    }

    @Test
    fun aFullScanOfBlackAndWhiteTakesColourWithNoLine() {
        val m = model()
        m.shoot()
        m.setCleanUp(CleanUp.BLACK_WHITE)
        repeat(29) { assertTrue(m.shoot()) }
        assertEquals(30, m.session.pages.size)
        m.select(m.session.pages[3].id)
        m.setCleanUp(CleanUp.GREY)
        assertEquals(CleanUp.GREY, m.selected!!.cleanUp)
        assertNull(m.notice)
        m.setCleanUpForAll()
        assertTrue(m.session.pages.all { it.cleanUp == CleanUp.GREY }, "Use for all pages fits too")
        assertNull(m.notice)
    }

    @Test
    fun endingBeforeADecodeFinishesWipesWhatArrives() {
        val m = model()
        m.addJpeg(ByteArray(8) { 1 }) {}
        m.end()
        runWork()
        assertTrue(m.session.pages.isEmpty())
        assertEquals(0, m.failed)
        assertTrue(platform.decoded.all { it.wiped })
    }

    @Test
    fun aPictureAndThumbnailThatArriveAfterTheEndAreWiped() {
        val deliver = ArrayDeque<() -> Unit>()
        val late = ScanModel(vault, platform, worker = { it() }, main = { deliver.addLast(it) }, now = { now })
        late.addJpeg(ByteArray(8) { 1 }) {}
        late.end()
        deliver.forEach { it() }
        assertTrue(late.session.pages.isEmpty())
        assertEquals(1, platform.decoded.size)
        assertTrue(platform.decoded.all { it.wiped }, "the picture that arrived late is wiped")
        assertTrue(platform.thumbnails.all { it.wiped }, "and its thumbnail")
    }

    @Test
    fun makeAScanOfAPhotoOpensOnePage() {
        val m = model()
        val item = photoItem()
        m.addPhoto(item)
        runWork()
        assertEquals(1, platform.photosDecoded)
        assertEquals(1, m.session.pages.size)
        assertTrue(m.reviewing, "the editor opens when the page is there")
    }

    // ---- the editor ----

    @Test
    fun theEditorChangesOnlyTheSelectedPage() {
        val m = model()
        m.shoot()
        m.shoot()
        val (a, b) = m.session.pages
        m.select(b.id)
        m.setCleanUp(CleanUp.GREY)
        m.dragCorner(2, 800f, 1000f)
        assertEquals(CleanUp.GREY, b.cleanUp)
        assertEquals(CleanUp.ORIGINAL, a.cleanUp)
        assertEquals(ScanPoint(800f, 1000f), b.quad.bottomRight)
        m.resetCorners()
        assertEquals(ScanQuad.full(1000, 1400), b.quad)
        m.rotate()
        assertEquals(ScanQuad.full(1000, 1400).rotated(), b.quad)
        assertEquals(ScanQuad.full(1000, 1400), a.quad)
        m.remove(b.id)
        assertEquals(a.id, m.selectedId, "removing the open page opens a neighbour")
        m.remove(a.id)
        assertNull(m.selectedId)
        assertFalse(m.reviewing)
        assertTrue(platform.thumbnails.all { it.wiped }, "removed pages take their thumbnails")
    }

    @Test
    fun reviewOpensTheFirstPageAndBackReturnsToTheCamera() {
        val m = model()
        m.review()
        assertFalse(m.reviewing, "nothing to review yet")
        m.shoot()
        m.shoot()
        m.review()
        assertTrue(m.reviewing)
        assertEquals(m.session.pages.first().id, m.selectedId)
        m.backToCamera()
        assertFalse(m.reviewing)
    }

    @Test
    fun theResultViewRendersTheSelectedPageSmallAndOlderAnswersAreWiped() {
        val m = model()
        m.shoot()
        m.showView(ScanView.RESULT)
        m.requestPreview()
        platform.whileRendering = {
            platform.whileRendering = {}
            m.requestPreview() // the second request replaces the first, which is being drawn
        }
        runWork()
        assertEquals(2, platform.rendered.size)
        assertTrue(platform.rendered[0].wiped, "the stale answer is wiped, not shown")
        assertEquals(m.preview, platform.rendered[1])
        m.showView(ScanView.CORNERS)
        assertNull(m.preview)
        assertTrue(platform.rendered[1].wiped)
    }

    /** P33.23 (Owner, build 19: a look took 1 to 2 s): a quick second choice does not wait behind the first. */
    @Test
    fun aPreviewAskedForAgainBeforeItsTurnIsNotDrawn() {
        val m = model()
        m.shoot()
        m.showView(ScanView.RESULT)
        repeat(3) { m.requestPreview() }
        runWork()
        assertEquals(1, platform.rendered.size)
        assertEquals(m.preview, platform.rendered.single())
        assertFalse(m.previewing)
    }

    @Test
    fun endWipesEveryPageItsThumbnailAndThePreview() {
        val m = model()
        m.shoot()
        m.shoot()
        m.shoot()
        m.showView(ScanView.RESULT)
        m.requestPreview()
        runWork()
        m.end()
        assertTrue(platform.decoded.all { it.wipes == 1 }, "every page bitmap wiped exactly once")
        assertEquals(3, platform.thumbnails.size)
        assertTrue(platform.thumbnails.all { it.wipes == 1 })
        assertTrue(platform.rendered.all { it.wiped })
        assertNull(m.preview)
        assertTrue(m.session.pages.isEmpty())
        assertTrue(m.session.ended)
        assertFalse(m.shoot())
    }

    // ---- the board's steps (P21.34) ----

    private fun model(shots: Int): ScanModel = model().also { m -> repeat(shots) { m.shoot() } }

    @Test
    fun theStepsGoCameraPagesEditSaveAndBackAgain() {
        val m = model(2)
        assertEquals(ScanStep.CAMERA, m.step)
        assertFalse(m.reviewing)
        assertFalse(m.back(), "Back in the camera leaves it (the camera asks about the pages)")
        m.review()
        assertEquals(ScanStep.PAGES, m.step)
        m.edit(m.session.pages.last().id)
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(m.session.pages.last().id, m.selectedId)
        assertEquals(ScanView.CORNERS, m.view, "a page opens on its corners")
        assertTrue(m.back())
        assertEquals(ScanStep.PAGES, m.step)
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.PAGES, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.CAMERA, m.step, "Back on the pages returns to the camera, the pages kept")
        assertEquals(2, m.session.pages.size)
    }

    @Test
    fun aSaveShowsSealingThenSavedAndBackIsHeldOnlyWhileSealing() {
        val m = model(2)
        m.review()
        m.toSave()
        m.save()
        assertEquals(ScanStep.SEALING, m.step)
        assertTrue(m.back(), "Back does nothing while it seals")
        assertEquals(ScanStep.SEALING, m.step)
        m.backToCamera()
        m.showPages()
        assertEquals(ScanStep.SEALING, m.step)
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        val done = assertNotNull(m.saved)
        assertEquals(2, done.pages)
        assertEquals(saved.single(), done.item)
        assertNull(done.folderName)
        assertFalse(m.back(), "Back on Saved leaves the scanner")
        m.showPages()
        m.save()
        assertEquals(ScanStep.SAVED, m.step, "nothing goes back from Saved, and nothing is saved twice")
        runWork()
        assertEquals(1, saved.size)
        assertTrue(m.session.pages.isEmpty(), "the pages are wiped once sealed")
        m.end()
        assertNull(m.saved)
    }

    @Test
    fun scanAnotherStartsAnEmptyScanThatSavesAgain() {
        val m = model(1)
        m.review()
        m.toSave()
        m.rename("Receipts")
        m.chooseQuality(ScanQuality.HIGH)
        m.save()
        runWork()
        val first = m.session
        m.scanAnother()
        assertEquals(ScanStep.CAMERA, m.step)
        assertTrue(first.ended)
        assertFalse(m.session.ended)
        assertEquals(0, m.pageCount)
        assertNull(m.saved)
        assertEquals("", m.name, "the next scan is named afresh")
        assertEquals(ScanQuality.HIGH, m.quality, "the quality chosen stays")
        assertTrue(m.shoot())
        m.review()
        m.toSave()
        m.save()
        runWork()
        assertEquals(2, saved.size)
        assertTrue(platform.decoded.all { it.wipes == 1 })
    }

    // ---- retake ----

    @Test
    fun retakeReplacesThatPageWithTheNextShotAndReturnsToItsEditor() {
        val m = model(3)
        m.review()
        val old = m.session.pages[1]
        m.edit(old.id)
        m.setCleanUp(CleanUp.GREY)
        m.rotate()
        m.retake()
        assertEquals(ScanStep.CAMERA, m.step)
        assertEquals(2, m.retakingNumber)
        assertEquals(3, m.session.pages.size, "the old page stays until the new shot is in")
        val oldImage = old.image as FakeScanImage
        assertFalse(oldImage.wiped)
        assertTrue(m.shoot())
        assertEquals(3, m.session.pages.size, "the shot replaces the page, it adds none")
        val fresh = m.session.pages[1]
        assertTrue(fresh.id != old.id)
        assertEquals(CleanUp.GREY, fresh.cleanUp, "the look is kept")
        assertEquals(0, fresh.turns)
        assertEquals(ScanQuad.full(1000, 1400), fresh.quad)
        assertTrue(oldImage.wiped)
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(fresh.id, m.selectedId)
        assertNull(m.retakingId)
        m.backToCamera()
        assertTrue(m.shoot())
        assertEquals(4, m.session.pages.size, "the shot after the retake adds a page again")
    }

    @Test
    fun backOrDoneDuringARetakeKeepsThePageAsItWas() {
        val m = model(2)
        m.review()
        val page = m.session.pages.first()
        m.edit(page.id)
        m.retake()
        assertTrue(m.back(), "Back in the camera gives the retake up")
        assertEquals(ScanStep.EDIT, m.step)
        assertEquals(page.id, m.selectedId)
        assertNull(m.retakingId)
        m.retake()
        m.review()
        assertNull(m.retakingId)
        assertEquals(ScanStep.PAGES, m.step)
        assertEquals(page.id, m.session.pages.first().id)
        assertFalse((page.image as FakeScanImage).wiped)
    }

    @Test
    fun aFullScanCanStillRetakeAPageAndAnUnreadableRetakeIsStillTheRetake() {
        val m = model(ScanSession.MAX_PAGES)
        assertTrue(m.isFull)
        m.review()
        m.edit(m.session.pages[4].id)
        m.retake()
        assertFalse(m.isFull, "a retake adds nothing, so it fits")
        var added: Boolean? = null
        m.addJpeg(ByteArray(0)) { added = it }
        runWork()
        assertEquals(false, added)
        assertEquals(1, m.failed)
        assertEquals(5, m.retakingNumber)
        assertTrue(m.shoot())
        assertEquals(ScanSession.MAX_PAGES, m.session.pages.size)
        assertTrue(m.isFull)
    }

    @Test
    fun aRetakeThatArrivesAfterTheScanEndedIsWiped() {
        val m = model(1)
        m.review()
        m.edit(m.session.pages.single().id)
        m.retake()
        m.addJpeg(ByteArray(8) { 1 }) {}
        m.end()
        runWork()
        assertTrue(platform.decoded.all { it.wiped })
        assertTrue(m.session.pages.isEmpty())
    }

    // ---- delete, move, corners ----

    @Test
    fun deletingFromTheEditorGoesToThePagesAndTheLastOneToTheCamera() {
        val m = model(2)
        m.review()
        m.edit(m.session.pages.first().id)
        m.remove(m.selectedId!!)
        assertEquals(ScanStep.PAGES, m.step)
        m.edit(m.session.pages.single().id)
        m.remove(m.selectedId!!)
        assertEquals(ScanStep.CAMERA, m.step)
        assertTrue(platform.decoded.all { it.wiped })
    }

    @Test
    fun aDraggedPageTakesItsNewPlaceInThePdf() {
        val m = model(3)
        val images = m.session.pages.map { it.image }
        m.review()
        m.move(2, 0)
        m.save()
        runWork()
        assertEquals(listOf(images[2], images[0], images[1]), platform.lastSpecs.map { it.image })
    }

    @Test
    fun thePagerMovesToTheNeighbourAndStopsAtTheEnds() {
        val m = model(2)
        m.review()
        m.edit(m.session.pages.first().id)
        m.selectNeighbour(-1)
        assertEquals(m.session.pages.first().id, m.selectedId)
        m.selectNeighbour(1)
        assertEquals(m.session.pages.last().id, m.selectedId)
        m.selectNeighbour(1)
        assertEquals(m.session.pages.last().id, m.selectedId)
        assertEquals(ScanStep.EDIT, m.step)
    }

    @Test
    fun resetKeepsTheTurnsMade() {
        val m = model(1)
        val page = m.session.pages.single()
        m.rotate()
        m.dragCorner(0, 100f, 100f)
        m.resetCorners()
        assertEquals(ScanQuad.full(1000, 1400).rotated(), page.quad)
        assertEquals(1, page.turns)
    }

    // ---- small pictures ----

    @Test
    fun coversAreDrawnOncePerChangeAndWipedWithTheirPage() {
        val m = model(2)
        m.requestCovers()
        m.requestCovers()
        runWork()
        assertEquals(2, platform.rendered.size, "one per page, not asked twice")
        val first = m.session.pages.first()
        val old = assertNotNull(first.cover) as FakeScanImage
        m.requestCovers()
        runWork()
        assertEquals(2, platform.rendered.size, "nothing changed")
        m.select(first.id)
        m.setCleanUp(CleanUp.GREY)
        m.requestCovers()
        runWork()
        assertEquals(3, platform.rendered.size)
        assertTrue(old.wiped)
        m.end()
        assertTrue(platform.rendered.all { it.wiped })
    }

    @Test
    fun aCoverThatArrivesAfterTheEndIsWiped() {
        val m = model(1)
        m.requestCovers()
        m.end()
        runWork()
        assertTrue(platform.rendered.all { it.wiped })
    }

    @Test
    fun theFourLooksAreDrawnForTheOpenPageAndWipedWhenItIsLeft() {
        val m = model(2)
        m.review()
        m.edit(m.session.pages.first().id)
        m.showView(ScanView.RESULT)
        m.requestLooks()
        runWork()
        assertEquals(CleanUp.entries.toList(), m.looks.keys.toList())
        val first = platform.rendered.toList()
        m.selectNeighbour(1)
        assertTrue(m.looks.isEmpty())
        assertTrue(first.all { it.wiped })
        m.requestLooks()
        m.showPages() // left before they arrived
        runWork()
        assertTrue(m.looks.isEmpty())
        assertTrue(platform.rendered.all { it.wiped })
    }

    // ---- name, folder, quality ----

    @Test
    fun theSavePageStartsWithTodaysNameAndKeepsWhatWasTyped() {
        val m = model(1)
        m.review()
        m.toSave()
        assertEquals("Scan 21 Nov 2026", m.name)
        m.rename("Tax / 2026: bills")
        m.back()
        m.toSave()
        assertEquals("Tax / 2026: bills", m.name)
        m.save()
        runWork()
        assertEquals("Tax 2026 bills.pdf", saved.single().originalName)
    }

    @Test
    fun aTypedNameIsCleanedBlankFallsBackAndPdfIsNotDoubled() {
        fun name(typed: String) = ScanSaver.fileName(typed, now, 0)
        assertEquals("Lease.pdf", name("  Lease  "))
        assertEquals("Lease.pdf", name("Lease.PDF"))
        assertEquals("a b c.pdf", name("a\\b|c"))
        assertEquals("hidden.pdf", name("..hidden"))
        assertEquals("Scan 21 Nov 2026.pdf", name("   "))
        assertEquals("Scan 21 Nov 2026.pdf", name("///"))
        assertEquals("Scan 21 Nov 2026.pdf", name(".pdf"))
    }

    @Test
    fun theNameIsCutAtItsLimitWithoutHalvingACharacter() {
        val m = model(1)
        m.rename("a\nb")
        assertEquals("a b", m.name)
        m.rename("x".repeat(ScanSaver.MAX_NAME_CHARS - 1) + "\uD83D\uDE00")
        assertEquals("x".repeat(ScanSaver.MAX_NAME_CHARS - 1), m.name)
    }

    @Test
    fun aNotesScanHasNoFolderAndIsNamedByTheDayAndTime() {
        val folder = vault.createAlbum("Tax 2026", now, forFiles = true)
        val m = model()
        m.setDestination(folder.id, forNote = true)
        m.shoot()
        m.review()
        m.toSave()
        assertNull(m.destination)
        m.rename("ignored")
        m.save()
        runWork()
        assertEquals("Scan 21 Nov 2026 13.25.pdf", saved.single().originalName)
        assertNull(m.saved!!.folderName)
    }

    @Test
    fun theSavePageOffersTheFilesFoldersWithTheOpenOnePickedAndSaysWhereItWent() {
        val tax = vault.createAlbum("Tax 2026", now, forFiles = true)
        vault.createAlbum("Holiday", now + 1) // an album of photos is not offered
        val medical = vault.createAlbum("Medical", now + 2, forFiles = true)
        val m = model()
        m.setDestination(tax.id, forNote = false)
        m.shoot()
        m.review()
        m.toSave()
        assertEquals(listOf("Medical", "Tax 2026"), m.folders.map { it.name }, "newest first, as on Files")
        assertEquals(tax.id, m.folderId)
        m.chooseFolder(medical.id)
        assertEquals(medical.id, m.destination)
        m.save()
        runWork()
        assertEquals("Medical", m.saved!!.folderName)
        assertEquals(medical.id, m.destination, "the caller files it there")
    }

    @Test
    fun aFolderDeletedSinceIsNotOffered() {
        val gone = vault.createAlbum("Old", now, forFiles = true)
        val m = model()
        m.setDestination(gone.id, forNote = false)
        m.shoot()
        vault.deleteAlbum(gone.id)
        m.review()
        m.toSave()
        assertNull(m.folderId)
        m.chooseFolder(gone.id)
        assertNull(m.folderId)
    }

    @Test
    fun newFolderMakesItAndPicksItAndRefusesABadName() {
        vault.createAlbum("Medical", now, forFiles = true)
        val m = model(1)
        m.review()
        m.toSave()
        assertEquals(AlbumNames.Problem.TAKEN, m.createFolder(" medical "))
        assertEquals(AlbumNames.Problem.EMPTY, m.createFolder(" "))
        assertNull(m.createFolder(" Tax 2026 "))
        runWork()
        val made = m.folders.first { it.name == "Tax 2026" }
        assertEquals(made.id, m.folderId)
        assertTrue(vault.manifest.albums.single { it.id == made.id }.forFiles)
        assertFalse(m.folderFailed)
    }

    @Test
    fun qualityIsTheSideThePagesAreDrawnAtAndCountsInTheSize() {
        val m = model(2)
        m.review()
        m.toSave()
        assertEquals(ScanQuality.STANDARD, m.quality)
        val standard = m.estimatedBytes
        m.chooseQuality(ScanQuality.HIGH)
        assertEquals(2 * standard, m.estimatedBytes)
        m.save()
        runWork()
        assertEquals(ScanMath.HIGH_SIDE, platform.lastLongSide)
        m.scanAnother()
        m.shoot()
        m.chooseQuality(ScanQuality.STANDARD)
        m.save()
        runWork()
        assertEquals(ScanMath.MAX_SIDE, platform.lastLongSide)
    }

    @Test
    fun nextWaitsForAShotStillBeingRead() {
        val m = model(1)
        m.addJpeg(ByteArray(8) { 1 }) {}
        m.review()
        assertTrue(m.arriving)
        m.toSave()
        assertEquals(ScanStep.PAGES, m.step, "the page on its way would be left out of the PDF")
        runWork()
        assertFalse(m.arriving)
        m.toSave()
        assertEquals(ScanStep.SAVE, m.step)
    }

    @Test
    fun aPhotosScanHasNoCameraToGoBackTo() {
        val m = model()
        m.addPhoto(photoItem())
        assertEquals(ScanStep.EDIT, m.step)
        assertFalse(m.hasCamera)
        runWork()
        m.retake()
        m.backToCamera()
        assertEquals(ScanStep.EDIT, m.step)
        assertTrue(m.back())
        assertEquals(ScanStep.PAGES, m.step)
        assertFalse(m.back(), "from the pages of a photo's scan, Back closes it")
        m.toSave()
        m.save()
        runWork()
        m.scanAnother()
        assertEquals(ScanStep.SAVED, m.step, "there is no camera to scan another with")
    }

    @Test
    fun aHighScanTooLargeSaysStandardWouldHelp() {
        val m = model(estimate = { _, _ -> 91L shl 20 })
        m.shoot()
        m.chooseQuality(ScanQuality.HIGH)
        m.save()
        assertEquals(ScanEstimate.tooLargeText(ScanQuality.HIGH), m.error)
        assertTrue("Standard" in m.error!!)
    }

    // ---- saving ----

    @Test
    fun savingMakesOnePdfFileWithSourceFiveAndThePageCount() {
        val m = model()
        repeat(3) { m.shoot() }
        m.setCleanUp(CleanUp.BLACK_WHITE)
        m.save()
        assertTrue(m.saving)
        runWork()
        val item = saved.single()
        assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
        assertEquals("application/pdf", item.mimeType)
        assertEquals(ItemV2.SOURCE_SCANNER, item.source)
        assertEquals(5L, item.source)
        assertEquals(3L, item.pageCount)
        assertEquals("Scan 21 Nov 2026.pdf", item.originalName)
        assertContentEquals(FakeScanPlatform.expectedPdf(3), AppVaults.readAll(vault, item))
        assertEquals(3, platform.lastSpecs.size)
        assertEquals(CleanUp.BLACK_WHITE, platform.lastSpecs.first().cleanUp)
        assertEquals(listOf(item.id), vault.items.filter { it.mediaType == ItemV2.MEDIA_FILE }.map { it.id })
    }

    @Test
    fun theVaultsThreadIsUsedOnlyForTheFinalAddItem() {
        val m = model()
        m.shoot()
        m.save()
        assertEquals(1, scanQueue.size, "the PDF is built on the scanner's thread")
        assertTrue(ioQueue.isEmpty())
        runScan()
        assertEquals(1, ioQueue.size, "only the encrypting is the vault thread's, a short job")
        assertTrue(saved.isEmpty())
        runIo()
        assertEquals(1, saved.size)
    }

    @Test
    fun afterASaveEveryPageAndThumbnailIsWipedTheScanIsOverAndTheIdleLockIsReleased() {
        val m = model()
        repeat(2) { m.shoot() }
        m.save()
        assertEquals(1, idleHeld, "the idle lock is held off while the save runs")
        assertEquals(0, idleReleased)
        runWork()
        assertFalse(m.saving)
        assertTrue(m.session.ended)
        assertTrue(platform.decoded.all { it.wipes == 1 })
        assertTrue(platform.thumbnails.all { it.wipes == 1 })
        assertEquals(1, saved.size)
        assertEquals(1, idleReleased)
    }

    @Test
    fun theBufferIsWipedChunkByChunkAfterAddItem() {
        var held: List<ByteArray> = emptyList()
        val m = model(saver = { v, sink, pages, name, at ->
            held = sink.chunks.toList()
            assertTrue(held.any { chunk -> chunk.any { it != 0.toByte() } }, "the PDF is in the buffer while it is encrypted")
            ScanSaver.save(v, sink, pages, name, at)
        })
        m.shoot()
        m.save()
        runWork()
        assertEquals(1, saved.size)
        assertTrue(held.isNotEmpty())
        assertTrue(held.all { chunk -> chunk.all { it == 0.toByte() } }, "every chunk is zeroed once the item is stored")
    }

    @Test
    fun theNameFollowsThePhonesTimeZone() {
        val m = model(offsetMs = 11 * 3_600_000)
        m.shoot()
        m.save()
        runWork()
        assertEquals("Scan 22 Nov 2026.pdf", saved.single().originalName)
    }

    @Test
    fun aPdfThatCannotBeMadeKeepsThePagesAndSaysSo() {
        val m = model()
        m.shoot()
        platform.pdfOk = false
        m.save()
        runWork()
        assertTrue(saved.isEmpty())
        assertEquals("The scan could not be saved. Try again.", m.error)
        assertFalse(m.saving)
        assertFalse(platform.decoded.single().wiped, "the pages stay for another try")
        assertTrue(vault.items.none { it.mediaType == ItemV2.MEDIA_FILE })
        assertEquals(1, idleReleased, "the idle lock counts again")
        platform.pdfOk = true
        m.dismissError()
        m.save()
        runWork()
        assertEquals(1, saved.size)
    }

    @Test
    fun savingNeedsAPageAndOneSaveAtATime() {
        val m = model()
        m.save()
        assertFalse(m.saving, "nothing to save")
        m.shoot()
        m.save()
        m.save() // the second is ignored
        assertEquals(1, idleHeld)
        runWork()
        assertEquals(1, saved.size)
    }

    @Test
    fun backAndCloseAreIgnoredWhileTheSaveRuns() {
        val m = model()
        m.shoot()
        m.shoot()
        assertTrue(m.canLeave)
        m.save()
        assertFalse(m.canLeave, "the editor's Back does nothing while the PDF is made")
        // The editor's other controls are held too: nothing changes under the save.
        val first = m.session.pages.first()
        m.select(m.session.pages.last().id)
        m.setCleanUp(CleanUp.BLACK_WHITE)
        m.remove(first.id)
        m.rotate()
        m.backToCamera()
        assertEquals(2, m.session.pages.size)
        assertEquals(first.id, m.selectedId)
        runWork()
        assertTrue(m.canLeave || m.session.ended)
    }

    // ---- stopping ----

    @Test
    fun aLockMidSaveStopsTheRenderingAndNeverReachesAddItem() {
        var addItemCalls = 0
        val m = model(saver = { v, sink, pages, name, at ->
            addItemCalls++
            ScanSaver.save(v, sink, pages, name, at)
        })
        repeat(3) { m.shoot() }
        platform.afterPage = { written -> if (written == 1) vault.lock() }
        m.save()
        runWork()
        assertEquals(0, addItemCalls, "addItem is never reached after a lock")
        assertEquals(1, platform.pagesWritten, "no page is rendered after the lock")
        assertTrue(saved.isEmpty())
        assertFalse(m.saving)
        assertNull(m.error, "a lock is not an error to show")
        assertEquals(1, idleReleased)
        m.end()
        assertTrue(platform.decoded.all { it.wiped })
    }

    @Test
    fun theVaultsThreadIsFreeTheWholeWhileThePdfIsBeingBuilt() {
        val m = model()
        repeat(3) { m.shoot() }
        var ioDuringBuild = -1
        platform.afterPage = { ioDuringBuild = ioQueue.size }
        m.save()
        runScan()
        // Nothing was posted to the vault's thread during the build; only the final job is queued afterwards.
        assertEquals(0, ioDuringBuild)
        assertEquals(1, ioQueue.size)
        runIo()
    }

    @Test
    fun endingTheScanMidBuildStopsItAndNeverReachesAddItemOrOnSaved() {
        var addItemCalls = 0
        val m = model(saver = { v, sink, pages, name, at ->
            addItemCalls++
            ScanSaver.save(v, sink, pages, name, at)
        })
        repeat(3) { m.shoot() }
        platform.afterPage = { written -> if (written == 1) m.end() }
        m.save()
        runWork()
        assertEquals(0, addItemCalls)
        assertEquals(1, platform.pagesWritten)
        assertTrue(saved.isEmpty())
        assertTrue(vault.items.none { it.mediaType == ItemV2.MEDIA_FILE })
        assertTrue(platform.decoded.all { it.wiped })
    }

    @Test
    fun aScanEndedBetweenTheBuildAndAddItemIsNotEncrypted() {
        var addItemCalls = 0
        val m = model(saver = { v, sink, pages, name, at ->
            addItemCalls++
            ScanSaver.save(v, sink, pages, name, at)
        })
        m.shoot()
        m.save()
        runScan() // the PDF is built; the vault's job is queued
        assertEquals(1, ioQueue.size)
        m.end() // the owner left (no lock)
        runIo()
        assertEquals(0, addItemCalls, "the check just before addItem sees the scan has ended")
        assertTrue(saved.isEmpty())
        assertTrue(vault.items.none { it.mediaType == ItemV2.MEDIA_FILE })
        assertFalse(m.saving)
    }

    @Test
    fun aScanEndedJustAfterAddItemStillDoesNotMoveTheOwner() {
        lateinit var m: ScanModel
        m = model(saver = { v, sink, pages, name, at ->
            val item = ScanSaver.save(v, sink, pages, name, at)
            m.end() // the owner left while it was being stored
            item
        })
        m.shoot()
        m.save()
        runWork()
        assertEquals(1, vault.items.count { it.mediaType == ItemV2.MEDIA_FILE }, "the file is in the vault")
        assertTrue(saved.isEmpty(), "but no screen is told to move")
    }

    @Test
    fun aLockWhileSavingLosesTheScanAndKeepsNothing() {
        val m = model()
        m.shoot()
        m.save()
        vault.lock()
        runWork()
        assertTrue(saved.isEmpty())
        assertFalse(m.saving)
        m.end()
        assertTrue(platform.decoded.all { it.wiped })
    }

    // ---- size ----

    @Test
    fun aScanTooLargeToSaveIsRefusedBeforeAnyWorkIsDone() {
        val m = model(estimate = { _, _ -> 91L shl 20 })
        m.shoot()
        m.save()
        assertEquals("This scan is too large to save in one file. Remove some pages or use Black and white.", m.error)
        assertFalse(m.saving)
        assertEquals(0, idleHeld)
        runWork()
        assertEquals(0, platform.pagesWritten)
        assertTrue(saved.isEmpty())
        assertFalse(platform.decoded.single().wiped, "the pages stay")
    }

    @Test
    fun aLargeScanAsksFirstAndSavesOnYes() {
        val m = model(estimate = { _, _ -> 70L shl 20 })
        m.shoot()
        m.save()
        assertEquals(70L, m.largeWarning)
        assertFalse(m.saving)
        runWork()
        assertTrue(saved.isEmpty(), "nothing is made before the yes")
        m.confirmLarge()
        assertNull(m.largeWarning)
        assertTrue(m.saving)
        runWork()
        assertEquals(1, saved.size)
    }

    @Test
    fun noToALargeScanLeavesItAsItWas() {
        val m = model(estimate = { _, _ -> 65L shl 20 })
        m.shoot()
        m.save()
        m.dismissLargeWarning()
        assertNull(m.largeWarning)
        assertFalse(m.saving)
        assertFalse(m.session.ended)
    }

    @Test
    fun aSmallScanSavesWithNoQuestion() {
        val m = model()
        repeat(2) { m.shoot() }
        m.save()
        assertNull(m.largeWarning)
        assertTrue(m.saving)
        runWork()
        assertEquals(1, saved.size)
    }

    // ---- the buffer ----

    @Test
    fun theBufferGrowsInFixedChunksAndReadsBackWhole() {
        val sink = WipingByteSink()
        val data = ByteArray(WipingByteSink.CHUNK * 2 + 12_345) { (it % 251).toByte() }
        // Uneven writes, across chunk boundaries.
        var at = 0
        var step = 7
        while (at < data.size) {
            val n = minOf(step, data.size - at)
            sink.write(data, at, n)
            at += n
            step = step * 3 + 1
            if (step > 900_000) step = 13
        }
        assertEquals(data.size.toLong(), sink.size)
        assertEquals(3, sink.chunks.size)
        assertTrue(sink.chunks.all { it.size == WipingByteSink.CHUNK }, "every chunk the same fixed size: no doubling")
        val out = ByteArray(data.size)
        val source = sink.source()
        var read = 0
        val scratch = ByteArray(70_000)
        while (true) {
            val n = source.read(scratch)
            if (n < 0) break
            scratch.copyInto(out, read, 0, n)
            read += n
        }
        assertEquals(data.size, read)
        assertContentEquals(data, out)
        val held = sink.chunks.toList()
        sink.wipe()
        assertEquals(0, sink.size)
        assertTrue(held.all { chunk -> chunk.all { it == 0.toByte() } })
    }

    @Test
    fun anEmptyBufferHasNothingToRead() {
        val sink = WipingByteSink()
        assertEquals(-1, sink.source().read(ByteArray(8)))
        sink.wipe()
    }

    // ---- no plaintext file ----

    @Test
    fun noPlaintextIsWrittenOutsideTmpAndNeverToAnyFile() {
        val m = model()
        repeat(2) { m.shoot() }
        m.showView(ScanView.RESULT)
        m.requestPreview()
        runWork()
        fs.armed = true
        m.save()
        runWork()
        fs.armed = false
        val item = assertNotNull(saved.singleOrNull(), "the scan was saved")
        assertTrue(fs.written.isNotEmpty())
        assertTrue(fs.written.all { it.startsWith("vault/tmp/") }, "${fs.written}")
        val marker = FakeScanPlatform.PDF_MARKER.encodeToByteArray()
        for (path in disk.allFiles()) assertFalse(contains(disk.readBytes(path), marker), "plaintext found in $path")
        assertContentEquals(FakeScanPlatform.expectedPdf(2), AppVaults.readAll(vault, item))
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    // ---- Save as photos (P23.2) ----

    private fun ScanModel.toPhotosSave(pages: Int) {
        repeat(pages) { shoot() }
        review()
        toSave()
        chooseFormat(ScanFormat.PHOTOS)
    }

    private fun photos() = vault.items.filter { it.mediaType == ItemV2.MEDIA_PHOTO }

    @Test
    fun savedAsPhotosEachPageIsAScannerPhotoNamedAndDatedInPageOrder() {
        val m = model()
        m.toPhotosSave(3)
        m.chooseQuality(ScanQuality.HIGH)
        m.save()
        assertEquals(ScanStep.SEALING, m.step)
        runWork()

        assertEquals(ScanStep.SAVED, m.step)
        val items = photos().sortedByDescending { it.createdAt }
        assertEquals(
            listOf(1, 2, 3).map { "Scan 21 Nov 2026 13.25 ($it of 3).jpg" },
            items.map { it.originalName },
            "page 1 is the newest, so it comes first",
        )
        assertTrue(items.all { it.source == ItemV2.SOURCE_SCANNER && it.mimeType == "image/jpeg" && it.pageCount == 0L })
        assertEquals(1240L to 1754L, items[0].width to items[0].height)
        assertEquals(ScanQuality.HIGH.longSide, platform.lastLongSide)
        assertEquals("${FakeScanPlatform.PDF_MARKER} page 1", AppVaults.readAll(vault, items[0]).decodeToString())
        assertTrue(platform.photos.all { photo -> photo.jpeg.all { it == 0.toByte() } }, "every JPEG is wiped")
        assertEquals(0, m.pageCount)
        val done = m.saved!!
        assertTrue(done.photos)
        assertEquals(3, done.pages)
        assertEquals(items.sumOf { it.plaintextSize }, done.bytes)
        assertEquals(1, saved.size)
        assertEquals(1 to 1, idleHeld to idleReleased)
    }

    @Test
    fun onePageHasNoCountInItsName() {
        val m = model()
        m.toPhotosSave(1)
        m.save()
        runWork()
        assertEquals("Scan 21 Nov 2026 13.25.jpg", photos().single().originalName)
    }

    @Test
    fun photosNeverGoIntoAFolderAndANotesScanStaysAPdf() {
        val folder = vault.createAlbum("Bills", now, forFiles = true)
        val m = model()
        m.setDestination(folder.id, forNote = false)
        assertEquals(folder.id, m.destination)
        m.chooseFormat(ScanFormat.PHOTOS)
        assertNull(m.destination)

        val note = model()
        note.setDestination(null, forNote = true)
        note.chooseFormat(ScanFormat.PHOTOS)
        assertEquals(ScanFormat.PDF, note.format)
    }

    @Test
    fun aPhotoThatCannotBeMadeLeavesThePagesAndSaysSo() {
        val m = model()
        m.toPhotosSave(2)
        platform.photoFails = true
        m.save()
        runWork()
        assertEquals(ScanStep.SAVE, m.step)
        assertEquals(2, m.pageCount)
        assertNotNull(m.error)
        assertNull(m.partial)
        assertTrue(photos().isEmpty())
        assertEquals(1 to 1, idleHeld to idleReleased)
    }

    @Test
    fun aFailureAfterSomePagesKeepsThoseAndOnlyTheRestStayInTheScan() {
        val m = model()
        m.toPhotosSave(3)
        platform.afterPhoto = { if (it == 1) platform.photoFails = true }
        m.save()
        runWork()
        assertEquals(1, photos().size)
        assertEquals(2, m.pageCount)
        assertEquals(PartialScan(saved = 1, left = 2, limit = false), m.partial)
        assertEquals("1 of 3 pages saved to Photos. The rest couldn't be saved. They are still here.", m.partial!!.text)

        // Saved again: only what was left, never the first page twice.
        platform.photoFails = false
        m.save()
        runWork()
        assertEquals(3, photos().size)
        assertEquals(ScanStep.SAVED, m.step)
        assertNull(m.partial)
    }

    @Test
    fun aScanEndedWhilePhotosAreSavedStopsAtThatPage() {
        val m = model()
        m.toPhotosSave(3)
        platform.afterPhoto = { if (it == 2) m.end() }
        m.save()
        runWork()
        assertEquals(1, photos().size, "the page stored before it ended stays; no more are")
        assertTrue(saved.isEmpty())
        assertTrue(platform.photos.all { photo -> photo.jpeg.all { it == 0.toByte() } })
    }

    @Test
    fun aVaultLockedBeforeAPhotoIsStoredStoresNothing() {
        val m = model()
        m.toPhotosSave(2)
        m.save()
        runScan()
        vault.close()
        runWork()
        assertTrue(platform.photos.all { photo -> photo.jpeg.all { it == 0.toByte() } })
    }
}

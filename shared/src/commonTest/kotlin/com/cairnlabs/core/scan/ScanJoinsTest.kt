package com.cairnlabs.core.scan

import com.cairnlabs.core.camera.ScanFrame
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P34.3, the joins: Sealed Scan's engine inside Cairn's scanner. Pages arrive on found edges with Smart's look
 * (Owner's Q1), the corner model is loaded only while it is wanted and closed when the scan ends, frames give the live
 * outline and Auto scan fires once, the ID card becomes one page, marks and the watermark reach the PDF, Small reaches
 * the platform, and a B&W photo is a PNG.
 */
class ScanJoinsTest {

    /** Where the scan goes, faked: what was stored and as which MIME. */
    private class FakeStore : ScanStore {
        val photos = mutableListOf<Pair<String, String>>()
        var pdfs = 0
        override val closed: Boolean get() = false
        override fun fileFolders(): List<Album> = emptyList()
        override fun createFolder(name: String, at: Long): Album = throw UnsupportedOperationException()
        override fun decodePhoto(platform: ScanPlatform, item: ItemV2): ScanImage? = null
        override fun savePdf(pdf: WipingByteSink, pages: Int, name: String, at: Long): ScanStored {
            pdfs++
            return ScanStored(null, name, pdf.size)
        }
        override fun savePhoto(photo: ScanPhoto, name: String, takenAt: Long): ScanStored {
            photos += name to photo.mimeType
            return ScanStored(null, name, photo.jpeg.size.toLong())
        }
    }

    private val platform = FakeScanPlatform()
    private val store = FakeStore()
    private val scanQueue = ArrayDeque<() -> Unit>()
    private val ioQueue = ArrayDeque<() -> Unit>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun model(gallery: ScanGallery? = null) = ScanModel(
        store = store,
        platform = platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { 1_795_267_500_000L },
        scanWorker = { scanQueue.addLast(it) },
        gallery = gallery,
    )

    /** A picker that is never answered: only its "+" is needed here. */
    private object NoPhotos : ScanGallery {
        override fun pick(max: Int, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {}
        override fun read(handle: Any): ByteArray? = null
    }

    private fun runWork() {
        while (scanQueue.isNotEmpty() || ioQueue.isNotEmpty()) {
            while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
            while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
        }
    }

    private fun ScanModel.shoot(): Boolean {
        var added: Boolean? = null
        addJpeg(ByteArray(16) { 7 }) { added = it }
        runWork()
        return added!!
    }

    /** The finder and Smart look at a small copy of this drawn page. */
    private fun seePage(page: ScanPageFixtures.Page = ScanPageFixtures.letter(600, 800)) {
        platform.pixelsFor = { _, _ -> ScanArgb(page.img.px.copyOf(), page.img.width, page.img.height) }
    }

    private fun near(a: ScanQuad, b: ScanQuad, tol: Float): Boolean =
        (0 until 4).all { abs(a.corner(it).x - b.corner(it).x) <= tol && abs(a.corner(it).y - b.corner(it).y) <= tol }

    // ---- Pages arrive on found edges with Smart's look (Q1) ----

    @Test
    fun aShotStartsOnTheFoundEdgesWithSmartsLookAndTheCopyIsZeroed() {
        val page = ScanPageFixtures.letter(600, 800)
        seePage(page)
        val m = model()
        assertTrue(m.shoot())
        val p = m.session.pages.single()
        val found = assertNotNull(p.found, "the finder saw the sheet")
        assertEquals(found, p.quad, "the corners start on it")
        val image = p.image
        assertTrue(near(found.normalised(image.width, image.height), page.quad, 0.05f), "on the drawn sheet: ${found.normalised(image.width, image.height)}")
        assertEquals(CleanUp.CLEAN, p.cleanUp, "a letter is Clean")
        assertTrue(p.picked, "Smart's choice, shown as Picked")
        assertTrue(platform.pixelCopies.single().px.all { it == 0 }, "the finder's copy is zeroed")
        assertTrue(m.canAutoCorners)
    }

    @Test
    fun aPictureGetsVividAndPickingAnotherLookIsNoLongerSmarts() {
        seePage(ScanPageFixtures.picture(600, 800))
        val m = model()
        m.shoot()
        val p = m.session.pages.single()
        assertEquals(CleanUp.VIVID, p.cleanUp)
        m.edit(p.id)
        m.setCleanUp(CleanUp.GREY)
        assertFalse(p.picked)
    }

    @Test
    fun withNoCopyAPageKeepsTheWholePhotoAndTheLookBefore() {
        val m = model()
        m.shoot()
        val p = m.session.pages.single()
        assertNull(p.found)
        assertEquals(ScanQuad.full(p.image.width, p.image.height), p.quad)
        assertEquals(CleanUp.ORIGINAL, p.cleanUp)
        assertFalse(m.canAutoCorners)
    }

    @Test
    fun autoAndWholePhotoMoveTheCornersAndKeepTheTurns() {
        seePage()
        val m = model()
        m.shoot()
        val p = m.session.pages.single()
        val found = p.found!!
        m.edit(p.id)
        m.rotate()
        m.resetCorners()
        assertEquals(ScanQuad.full(p.image.width, p.image.height).rotated(), p.quad, "Whole photo, turned")
        assertTrue(m.autoCorners())
        assertEquals(found.rotated(), p.quad, "Auto, turned")
    }

    @Test
    fun picksFromTheGalleryAndAVaultPhotoAlsoGetTheFinderAndSmart() {
        seePage()
        val gallery = object : ScanGallery {
            override fun pick(max: Int, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {}
            override fun read(handle: Any): ByteArray = ByteArray(8) { 1 }
        }
        val m = ScanModel(store, platform, { ioQueue.addLast(it) }, { it() }, { 0L }, scanWorker = { scanQueue.addLast(it) }, gallery = gallery)
        m.addPicked(listOf("a", "b"))
        runWork()
        assertEquals(2, m.session.pages.size)
        assertTrue(m.session.pages.all { it.found != null && it.picked })
    }

    // ---- The corner model: loaded while wanted, closed when the scan ends (plan §3.8) ----

    @Test
    fun theModelLoadsOnTheScannersThreadWhenDocScanOpensAndClosesOnLeavingAndOnEnd() {
        val nets = mutableListOf<FakeCornerNet>()
        platform.net = { FakeCornerNet { null }.also { nets += it } }
        val m = model()
        m.docScanOpen(true)
        assertEquals(0, platform.netsOpened, "not on the main thread")
        assertEquals(1, scanQueue.size)
        runWork()
        assertTrue(m.hasCornerModel)
        m.docScanOpen(true)
        assertEquals(1, platform.netsOpened, "loaded once")
        m.docScanOpen(false)
        assertTrue(nets.single().closed, "leaving Doc scan lets it go")
        assertFalse(m.hasCornerModel)
        m.docScanOpen(true)
        runWork()
        assertEquals(2, nets.size)
        m.end()
        assertTrue(nets[1].closed, "the scan ending (and so the vault locking) closes it")
        assertFalse(m.hasCornerModel)
    }

    @Test
    fun aModelThatArrivesAfterTheScanEndedIsClosedAtOnce() {
        val nets = mutableListOf<FakeCornerNet>()
        platform.net = { FakeCornerNet { null }.also { nets += it } }
        val m = model()
        m.docScanOpen(true)
        m.end()
        runWork()
        assertFalse(m.hasCornerModel)
        assertTrue(nets.all { it.closed })
    }

    @Test
    fun makeAScanOfAPhotoLoadsTheModelToo() {
        platform.net = { FakeCornerNet { null } }
        val m = model()
        m.addPhoto(ItemV2Stub.photo())
        runWork()
        assertEquals(1, platform.netsOpened)
    }

    // ---- Frames, the live outline and Auto scan ----

    private fun frameOf(page: ScanPageFixtures.Page, at: Long, rotation: Int = 0, mirrored: Boolean = false): ScanFrame =
        ScanFrame(page.img.px.copyOf(), page.img.width, page.img.height, rotation, mirrored, at)

    @Test
    fun framesAreReadOnlyInDocScanOnTheCameraAndAutoScanFiresOnce() {
        val page = ScanPageFixtures.letter(320, 427)
        val m = model()
        var shots = 0
        m.setAutoShot { shots++ }
        m.analyse(frameOf(page, 0))
        assertNull(m.track, "not before Doc scan opens")
        m.docScanOpen(true)
        runWork()
        var t = 0L
        repeat(20) {
            m.analyse(frameOf(page, t))
            t += 125
        }
        val track = assertNotNull(m.track)
        assertTrue(near(track.quad!!, page.quad, 0.06f), "the outline is on the sheet")
        assertEquals(1, shots, "Auto scan fires once for one sheet")
        assertEquals(m.liveQuad, track.quad)
        // A page step covers the camera: no frames are read, and the outline is forgotten.
        m.shoot()
        m.review()
        assertNull(m.track)
        m.analyse(frameOf(page, t))
        assertNull(m.track)
    }

    /** Build 19: opening a picker forgot the sheet just taken, and Auto scan took it a second time. */
    @Test
    fun theSameSheetIsNotTakenAgainAfterAPicker() {
        val page = ScanPageFixtures.letter(320, 427)
        val m = model(NoPhotos)
        var shots = 0
        m.setAutoShot { shots++ }
        m.docScanOpen(true)
        runWork()
        var t = 0L
        fun hold() = repeat(20) {
            m.analyse(frameOf(page, t))
            t += 125
        }
        hold()
        assertEquals(1, shots)
        m.chooseFromVault(true)
        assertNull(m.track, "no outline under the list")
        m.chooseFromVault(false)
        hold()
        assertEquals(1, shots, "the same sheet, still lying there")
        assertNotNull(m.track?.quad)
    }

    @Test
    fun withAutoScanOffTheOutlineStillShowsButNothingFires() {
        val page = ScanPageFixtures.letter(320, 427)
        val m = model()
        var shots = 0
        m.setAutoShot { shots++ }
        m.chooseAutoCapture(false)
        m.docScanOpen(true)
        runWork()
        repeat(20) { m.analyse(frameOf(page, it * 125L)) }
        assertNotNull(m.track?.quad)
        assertEquals(0, shots)
        assertFalse(m.autoCapture)
    }

    @Test
    fun aSidewaysFrameIsTurnedUprightAndTheFrontCamerasIsMirroredOnlyOnScreen() {
        val q = ScanQuad(ScanPoint(0.1f, 0.2f), ScanPoint(0.6f, 0.2f), ScanPoint(0.6f, 0.9f), ScanPoint(0.1f, 0.9f))
        val f = ScanFrame(IntArray(4), 2, 2, 90, true, 0)
        val up = f.upright(q)
        // Turned a quarter clockwise: x' = 1 - y, y' = x; the old bottom-left is the new top-left.
        val want = ScanQuad(ScanPoint(0.1f, 0.1f), ScanPoint(0.8f, 0.1f), ScanPoint(0.8f, 0.6f), ScanPoint(0.1f, 0.6f))
        assertTrue(near(up, want, 0.0001f), "$up")
        assertEquals(q, f.upright(q).let { var b = it; repeat(3) { b = ScanFrame.turnedCw(b) }; b }.let { if (near(it, q, 0.0001f)) q else it })
        val shown = ScanFrame.mirror(up)
        assertEquals(up, ScanFrame.mirror(shown), "mirroring twice gives it back")
        assertTrue(shown.topLeft.x < shown.topRight.x, "corners stay in reading order")
    }

    @Test
    fun theLiveOutlineIsWhereAShotLooksForItsEdges() {
        // The camera saw the sheet; the photo's own copy has none to find, so the live outline is used.
        val page = ScanPageFixtures.letter(320, 427)
        val m = model()
        m.docScanOpen(true)
        runWork()
        repeat(4) { m.analyse(frameOf(page, it * 125L)) }
        val live = m.liveQuad!!
        platform.pixelsFor = { _, _ -> ScanArgb(IntArray(400 * 300) { 0xFF404040.toInt() }, 300, 400) }
        m.shoot()
        val p = m.session.pages.single()
        assertTrue(near(p.quad.normalised(p.image.width, p.image.height), live, 0.001f))
    }

    // ---- The ID card ----

    @Test
    fun anIdCardsFrontAndBackBecomeOneFlatPageAndBothPhotosAreWiped() {
        seePage(ScanPageFixtures.picture(600, 800))
        val m = model()
        m.shoot()
        m.startCard()
        assertEquals(CardStep.FRONT, m.card)
        m.shoot()
        assertEquals(CardStep.BACK, m.card)
        assertEquals(2, m.session.pages.size)
        val front = m.session.pages[1]
        assertTrue(m.shoot())
        assertNull(m.card)
        assertEquals(2, m.session.pages.size, "the back took the front's place")
        val sheet = m.session.pages[1]
        assertTrue(sheet.flat)
        assertEquals(CleanUp.ORIGINAL, sheet.cleanUp)
        assertEquals(ScanQuad.full(sheet.image.width, sheet.image.height), sheet.quad)
        assertTrue((front.image as FakeScanImage).wiped, "the front's photo is wiped")
        val backImage = platform.cardSpecs.single().second.image as FakeScanImage
        assertTrue(backImage.wiped, "the back's photo is wiped")
        assertNotEquals(front.id, sheet.id)
        // The sheet is drawn flat when saved.
        m.review()
        m.toSave()
        m.save()
        runWork()
        assertEquals(listOf(false, true), platform.lastSpecs.map { it.flat })
    }

    @Test
    fun aCardSheetThatCannotBeMadeKeepsTheFrontAndCountsAFailure() {
        platform.cardFails = true
        val m = model()
        m.startCard()
        m.shoot()
        assertFalse(m.shoot())
        assertEquals(1, m.session.pages.size)
        assertFalse(m.session.pages.single().flat)
        assertEquals(1, m.failed)
    }

    @Test
    fun leavingTheCardAfterTheFrontKeepsTheFrontAsAPage() {
        val m = model()
        m.startCard()
        m.shoot()
        m.cancelCard()
        m.shoot()
        assertEquals(2, m.session.pages.size)
        assertTrue(platform.cardSpecs.isEmpty())
    }

    // ---- Marks, the signature, the watermark, Small and PNG ----

    @Test
    fun marksTurnWithThePageReachThePdfAndTheSignatureIsWipedWhenTheScanEnds() {
        val m = model()
        m.shoot()
        m.edit(m.session.pages.single().id)
        m.markup()
        assertEquals(ScanStep.MARKUP, m.step)
        val sig = Signature(listOf(floatArrayOf(0f, 0f, 1f, 1f)), 2f)
        m.useSignature(sig)
        val box = MarkBox(0.1f, 0.2f, 0.3f, 0.25f)
        m.setMarks(listOf(PageMark.Hide(box), PageMark.Sign(sig, box)))
        assertTrue(m.back())
        assertEquals(ScanStep.EDIT, m.step)
        m.rotate()
        val turned = m.session.pages.single().marks
        assertEquals(box.turnedCw(), turned[0].box)
        m.chooseWatermark("  Copy   for KYC only ")
        m.chooseQuality(ScanQuality.SMALL)
        m.review()
        m.toSave()
        m.save()
        runWork()
        assertEquals(turned, platform.lastSpecs.single().marks)
        assertEquals("Copy for KYC only", platform.lastWatermark)
        assertEquals(SMALL_JPEG_QUALITY, platform.lastJpegQuality)
        assertEquals(SMALL_SIDE, platform.lastLongSide)
        m.end()
        assertTrue(sig.strokes.single().all { it == 0f }, "the signature is wiped (Q5: one scan only)")
        assertNull(m.signature)
        assertNull(m.watermark)
    }

    @Test
    fun standardAndHighKeepTheirJpegQualityAndSmallIsEstimatedBelowStandard() {
        assertEquals(ScanPdfWriter.JPEG_QUALITY, ScanQuality.STANDARD.jpegQuality)
        assertEquals(ScanPdfWriter.JPEG_QUALITY, ScanQuality.HIGH.jpegQuality)
        assertEquals(listOf(ScanQuality.SMALL, ScanQuality.STANDARD, ScanQuality.HIGH), ScanQuality.entries.toList())
        val looks = listOf(CleanUp.CLEAN, CleanUp.BLACK_WHITE)
        assertTrue(ScanEstimate.bytes(looks, ScanQuality.SMALL) < ScanEstimate.bytes(looks, ScanQuality.STANDARD))
    }

    @Test
    fun aBlackAndWhitePageSavedAsPhotosIsAPngNamedSo() {
        val m = model()
        m.shoot()
        m.shoot()
        m.edit(m.session.pages[1].id)
        m.setCleanUp(CleanUp.BLACK_WHITE)
        m.review()
        m.toSave()
        m.chooseFormat(ScanFormat.PHOTOS)
        m.save()
        runWork()
        assertEquals(
            listOf("Scan 21 Nov 2026 13.25 (1 of 2).jpg" to ScanModel.JPEG_MIME, "Scan 21 Nov 2026 13.25 (2 of 2).png" to ScanModel.PNG_MIME),
            store.photos,
        )
    }

    @Test
    fun aCoverIsDrawnAgainWhenTheMarksChange() {
        val m = model()
        m.shoot()
        val p = m.session.pages.single()
        m.requestCovers()
        runWork()
        val first = p.cover
        m.edit(p.id)
        m.setMarks(listOf(PageMark.Hide(MarkBox(0f, 0f, 0.5f, 0.5f))))
        m.requestCovers()
        runWork()
        assertNotEquals(first, p.cover)
        assertEquals(p.marks, platform.renderedMarks.last())
    }

    @Test
    fun scanAnotherForgetsTheSignatureAndWatermark() {
        val m = model()
        m.shoot()
        val sig = Signature(listOf(floatArrayOf(0.5f, 0.5f)), 1f)
        m.useSignature(sig)
        m.chooseWatermark("Draft")
        m.review()
        m.toSave()
        m.save()
        runWork()
        assertEquals(ScanStep.SAVED, m.step)
        m.scanAnother()
        assertNull(m.signature)
        assertNull(m.watermark)
        assertContentEquals(floatArrayOf(0f, 0f), sig.strokes.single())
    }
}

/** A photo item for "Make a scan"; the fake store decodes nothing, so only the model's load is seen. */
private object ItemV2Stub {
    fun photo(): ItemV2 = ItemV2(
        id = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 1 }),
        thumbId = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = ItemV2.MEDIA_PHOTO,
        mimeType = "image/jpeg",
        plaintextSize = 1000,
        createdAt = 0,
        addedAt = 0,
        width = 4,
        height = 3,
        durationMs = 0,
        albumIds = emptyList(),
        modifiedOnImport = false,
    )
}

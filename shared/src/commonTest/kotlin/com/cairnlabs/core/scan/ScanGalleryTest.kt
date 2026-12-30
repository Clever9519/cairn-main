package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.PickResult
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P32.3: "+" in the scanner's camera, photos from the gallery as pages, in the order picked. */
class ScanGalleryTest {

    private lateinit var vault: UnlockedVaultV2
    private val platform = FakeScanPlatform().apply { widthFromFirstByte = true }
    private val scanQueue = ArrayDeque<() -> Unit>()
    private val ioQueue = ArrayDeque<() -> Unit>()

    /** The picker and the reader, faked: each handle is a number, read as bytes starting with it. */
    private inner class FakeGallery : ScanGallery {
        var asked = mutableListOf<Int>()
        var answer: ((PickResult) -> Unit)? = null
        val reads = mutableListOf<Any>()
        val given = mutableListOf<ByteArray>()
        val unreadable = mutableSetOf<Int>()

        override fun pick(max: Int, onResult: (PickResult) -> Unit) {
            asked += max
            answer = onResult
        }

        override fun read(handle: Any): ByteArray? {
            reads += handle
            val n = handle as Int
            if (n in unreadable) return null
            return ByteArray(8) { n.toByte() }.also { given += it }
        }

        fun picked(vararg handles: Int) = answer!!(PickResult.Picked(handles.toList()))
    }

    private val gallery = FakeGallery()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun model(withGallery: Boolean = true) = ScanModel(
        vault, platform,
        worker = { ioQueue.addLast(it) },
        main = { it() },
        now = { 0L },
        scanWorker = { scanQueue.addLast(it) },
        gallery = if (withGallery) gallery else null,
    )

    private fun runWork() {
        while (scanQueue.isNotEmpty() || ioQueue.isNotEmpty()) {
            while (scanQueue.isNotEmpty()) scanQueue.removeFirst()()
            while (ioQueue.isNotEmpty()) ioQueue.removeFirst()()
        }
    }

    private fun ScanModel.shoot(first: Byte) {
        addJpeg(ByteArray(8) { first }) {}
        runWork()
    }

    /** The first byte each page was made from, in the scan's order. */
    private fun ScanModel.order(): List<Int> = session.pages.map { it.image.width - 1000 }

    @Test
    fun picksBecomePagesInTheOrderPickedAfterThePagesShot() {
        val m = model()
        m.shoot(1)
        m.shoot(2)
        assertTrue(m.canPickPhotos)
        m.pickPhotos()
        assertTrue(m.picking)
        assertFalse(m.canPickPhotos, "one picker at a time")
        assertEquals(listOf(28), gallery.asked, "the picker is told the room left: 30 less the 2 pages")
        gallery.picked(40, 30, 50)
        assertFalse(m.picking)
        assertEquals(5, m.pageCount, "the picks count at once, before they are decoded")
        runWork()
        assertEquals(listOf(1, 2, 40, 30, 50), m.order())
        assertEquals(listOf<Any>(40, 30, 50), gallery.reads)
        assertNull(m.pickNote)
    }

    @Test
    fun shotsAfterAPickComeAfterIt() {
        val m = model()
        m.pickPhotos()
        gallery.picked(10, 11)
        // The camera shoots before the picks are read: it still lands after them.
        m.addJpeg(ByteArray(8) { 3 }) {}
        runWork()
        assertEquals(listOf(10, 11, 3), m.order())
    }

    @Test
    fun everyReadPhotoIsWipedOnceDecoded() {
        val m = model()
        m.pickPhotos()
        gallery.picked(5, 6, 7)
        runWork()
        assertEquals(3, gallery.given.size)
        assertTrue(gallery.given.all { bytes -> bytes.all { it == 0.toByte() } }, "no picked photo's bytes are left")
    }

    @Test
    fun onlyWhatFitsIsTakenAndTheRestIsSaid() {
        val m = model()
        repeat(27) { m.shoot(1) }
        m.pickPhotos()
        assertEquals(listOf(3), gallery.asked)
        // A picker that ignores the limit (older phones): the first three are kept.
        gallery.picked(60, 61, 62, 63, 64)
        runWork()
        assertEquals(30, m.session.pages.size)
        assertEquals(listOf(60, 61, 62), m.order().takeLast(3))
        assertEquals(listOf<Any>(60, 61, 62), gallery.reads, "the ones left out are never read")
        assertEquals("Only 30 pages fit in one scan; 2 photos were left out.", m.pickNote)
        assertFalse(m.canPickPhotos, "a full scan offers no +")
    }

    @Test
    fun anUnreadablePhotoIsSkippedAndSaid() {
        val m = model()
        gallery.unreadable += 21
        m.pickPhotos()
        gallery.picked(20, 21, 22)
        runWork()
        assertEquals(listOf(20, 22), m.order())
        assertEquals("1 photo could not be read.", m.pickNote)
        assertEquals(2, m.pageCount)
    }

    @Test
    fun cancelledOrLockedAddsNothing() {
        val m = model()
        m.pickPhotos()
        gallery.answer!!(PickResult.Cancelled)
        assertFalse(m.picking)
        m.pickPhotos()
        gallery.answer!!(PickResult.Locked)
        runWork()
        assertEquals(0, m.pageCount)
        assertTrue(gallery.reads.isEmpty())
    }

    @Test
    fun aScanEndedWhileThePickerIsOpenOrWhilePhotosAreReadKeepsNothing() {
        val m = model()
        m.pickPhotos()
        m.end()
        gallery.picked(1, 2)
        runWork()
        assertTrue(gallery.reads.isEmpty(), "nothing is read for a scan that is over")
        assertEquals(0, m.session.pages.size)

        val n = model()
        n.pickPhotos()
        gallery.picked(3, 4)
        n.end()
        runWork()
        assertEquals(0, n.session.pages.size)
        assertTrue(platform.decoded.all { it.wiped }, "anything decoded after the end is wiped")
    }

    @Test
    fun noPlusWithoutAGalleryWhileRetakingOrOverAVaultPhoto() {
        val none = model(withGallery = false)
        assertFalse(none.hasGallery)
        assertFalse(none.canPickPhotos)
        none.pickPhotos()
        assertTrue(gallery.asked.isEmpty())

        val m = model()
        assertTrue(m.hasGallery)
        m.shoot(1)
        m.review()
        m.edit(m.session.pages.single().id)
        m.retake()
        assertFalse(m.canPickPhotos, "a retake takes a shot, not photos")
    }

    // ---- "From the Vault" (iPhone, build 18) ----

    private fun photo(name: String) = vault.addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1, originalName = name, width = 4, height = 3),
        com.cairnlabs.core.camera.arraySource(ByteArray(8)), null,
    )

    @Test
    fun vaultPhotosBecomePagesInTheOrderChosenAndStayInTheVault() {
        val m = model(withGallery = true)
        val a = photo("a.jpg")
        val b = photo("b.jpg")
        m.shoot(1)
        m.chooseFromVault(true)
        assertTrue(m.choosing)
        assertFalse(m.canPickPhotos, "one picker at a time")
        m.addVaultPhotos(listOf(b, a))
        assertFalse(m.choosing, "choosing closes the list")
        assertEquals(3, m.pageCount, "they count at once")
        runWork()
        assertEquals(3, m.session.pages.size)
        assertEquals(listOf(b.id, a.id), platform.photoIds)
        assertEquals(setOf(a.id, b.id), vault.items.map { it.id }.toSet(), "the originals stay")
        assertNull(m.pickNote)
    }

    @Test
    fun onlyTheVaultPhotosThatFitAreOpened() {
        val m = model()
        repeat(29) { m.shoot(1) }
        m.chooseFromVault(true)
        m.addVaultPhotos(listOf(photo("a.jpg"), photo("b.jpg")))
        runWork()
        assertEquals(30, m.session.pages.size)
        assertEquals(1, platform.photosDecoded)
        assertEquals("Only 30 pages fit in one scan; 1 photo was left out.", m.pickNote)
    }

    @Test
    fun aScanThatEndsWithTheListOpenAddsNothing() {
        val m = model()
        val a = photo("a.jpg")
        m.chooseFromVault(true)
        m.end()
        assertFalse(m.choosing)
        m.addVaultPhotos(listOf(a))
        runWork()
        assertEquals(0, platform.photosDecoded)
        assertEquals(0, m.session.pages.size)
    }

    /** P36.9 with "From the Vault": photos added end a waiting Undo, and the one-window editor then holds them. */
    @Test
    fun photosAddedInTheOneWindowEditorEndAnUndoAndCanBeUndoneThemselves() {
        val m = model().apply { oneWindow = true }
        m.shoot(1)
        m.review()
        m.deletePage()
        assertEquals(ScanStep.CAMERA, m.step, "the only page went")
        assertTrue(m.undo != null && m.session.hasWaiting)
        m.chooseFromVault(true)
        assertTrue(m.undo != null, "opening the list changes nothing yet")
        m.addVaultPhotos(listOf(photo("a.jpg"), photo("b.jpg")))
        assertNull(m.undo)
        assertFalse(m.session.hasWaiting, "the deleted page is wiped")
        runWork()
        assertEquals(2, m.session.pages.size)
        assertEquals(m.session.pages.first().id, m.selectedId)
        m.review()
        assertEquals(ScanStep.EDIT, m.step, "no Pages page")
        val ids = m.session.pages.map { it.id }
        m.deletePage()
        assertEquals(1, m.pageCount)
        assertTrue(m.undoLast())
        assertEquals(ids, m.session.pages.map { it.id })
    }

    /** On iPhone the camera goes on behind a picker: Auto scan must not take what lies there. */
    @Test
    fun noFrameIsLookedAtUnderAPicker() {
        var looks = 0
        platform.net = { FakeCornerNet { looks++; null } }
        val m = model()
        m.docScanOpen(true)
        runWork()
        fun looked(): Boolean {
            val before = looks
            m.analyse(com.cairnlabs.core.camera.ScanFrame(IntArray(64 * 64), 64, 64, 0, false, 0))
            return looks > before
        }
        assertTrue(looked(), "on the camera, frames are looked at")
        m.pickPhotos()
        assertFalse(looked(), "under Apple's picker")
        gallery.answer!!(PickResult.Cancelled)
        assertTrue(looked())
        m.chooseFromVault(true)
        assertFalse(looked(), "under the vault's list")
        m.chooseFromVault(false)
        assertTrue(looked())
    }

    @Test
    fun scanAnotherClearsTheNote() {
        val m = model()
        repeat(30) { m.shoot(1) }
        m.addPicked(listOf(9))
        assertEquals("Only 30 pages fit in one scan; 1 photo was left out.", m.pickNote)
        m.end()
        assertNull(m.pickNote)
    }
}

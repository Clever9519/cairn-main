package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P17.2, plan E2: the locked camera's session previews, in memory only, capped, and wiped at the end. */
class LockedSessionTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { (it * 7 + seed or 1).toByte() }

    private fun ByteArray.zeroed() = all { it == 0.toByte() }

    @Test
    fun theNewestTwentyPhotosKeepTheirPictureAndOlderOnesOnlyTheThumbnail() {
        val session = LockedSession()
        val photos = (1..25).map { bytes(1_000, it) to bytes(100, it) }
        photos.forEach { (jpeg, thumb) -> session.addPhoto(jpeg, thumb) }
        val shown = session.previews
        assertEquals(25, shown.size)
        assertEquals((1..25).toList(), shown.map { it.serial })
        assertTrue(shown.take(5).all { it.full == null && it.thumbnail != null }, "the 5 oldest keep only their thumbnail")
        assertTrue(shown.drop(5).all { it.full != null }, "the newest 20 keep their picture")
        assertTrue(photos.take(5).all { it.first.zeroed() }, "the pictures let go of are wiped")
        assertTrue(photos.drop(5).none { it.first.zeroed() })
        assertSame(shown.last(), session.latest)
    }

    @Test
    fun theFullPicturesAlsoStayUnderTheByteCap() {
        val session = LockedSession(maxFull = 20, maxFullBytes = 2_500, maxPreviews = 200)
        val big = (1..4).map { bytes(1_000, it) }
        big.forEach { session.addPhoto(it, bytes(10, 1)) }
        assertEquals(listOf(false, false, true, true), session.previews.map { it.full != null }, "only the newest two fit in 2,500 bytes")
        assertTrue(big.take(2).all { it.zeroed() })
    }

    @Test
    fun atMostTwoHundredPreviewsAndTheOldestGoWiped() {
        val session = LockedSession()
        val thumbs = (1..205).map { bytes(50, it) }
        thumbs.forEachIndexed { i, t -> if (i % 2 == 0) session.addVideo(t) else session.addPhoto(null, t) }
        assertEquals(200, session.previews.size)
        assertEquals(6, session.previews.first().serial, "the five oldest went")
        assertTrue(thumbs.take(5).all { it.zeroed() }, "and their thumbnails were wiped")
        assertTrue(thumbs.drop(5).none { it.zeroed() })
        assertTrue(session.previews.filter { it.isVideo }.all { it.full == null }, "a video's preview is its still frame only")
    }

    @Test
    fun endWipesEveryArrayAndNothingIsKeptAfterIt() {
        val session = LockedSession()
        val given = mutableListOf<ByteArray>()
        repeat(3) { n ->
            val jpeg = bytes(800, n)
            val thumb = bytes(80, n)
            given += jpeg
            given += thumb
            session.addPhoto(jpeg, thumb)
        }
        val frame = bytes(80, 9).also { given += it }
        session.addVideo(frame)
        val held = session.previews
        session.end()
        assertTrue(given.all { it.zeroed() }, "every array, read back, is zeros")
        assertTrue(held.all { it.full == null && it.thumbnail == null })
        assertTrue(session.previews.isEmpty())
        assertNull(session.latest)

        // A recording still being sealed when the camera was left arrives after the end.
        val late = bytes(80, 3)
        session.addVideo(late)
        assertTrue(late.zeroed(), "wiped at once")
        assertTrue(session.previews.isEmpty())
    }

    @Test
    fun aNewSessionStartsEmpty() {
        val first = LockedSession()
        first.addPhoto(bytes(10, 1), bytes(10, 2))
        first.end()
        val second = LockedSession()
        assertTrue(second.previews.isEmpty())
        assertNull(second.latest)
    }

    /**
     * Nothing in a session comes from the inbox or the vault: the previews are exactly the copies the saver
     * handed back for what this session took, and a capture already waiting in the inbox (an earlier session's)
     * never appears.
     */
    @Test
    fun onlyWhatThisSessionTookIsShownNothingFromTheInboxOrTheVault() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val writer = InboxWriterV2(fs)
        val savers = InboxSavers(
            describePhoto = { jpeg -> PhotoFacts(byteArrayOf(jpeg.size.toByte(), 1, 2), 10, 10) },
            temp = MemoryFileSystem(),
            describeVideo = { null },
            now = { 1 },
        )
        // An earlier session's capture is waiting in the inbox.
        InboxSavers.wipe(savers.savePhotoLocked(writer, PhoneCameraFixtures.jpegWithGps()))
        val session = LockedSession()
        val taken = PhoneCameraFixtures.jpegWithGps(PhoneCameraFixtures.makerSegment)
        val saved = savers.savePhotoLocked(writer, taken.copyOf(), keepPreview = true)
        session.addPhoto(saved.jpeg, saved.thumbnail)
        val only = session.previews.single()
        assertSame(saved.jpeg, only.full)
        assertNotNull(only.thumbnail)
        assertContentEquals(saved.thumbnail, only.thumbnail)
        assertEquals(4, fs.list("vault/inbox").size, "both captures are in the inbox; the session shows only its own")
    }
}

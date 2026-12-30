package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P7.2: a camera photo goes into the vault as the camera made it, and its memory is wiped. */
class PhotoSaverTest {

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    /** A JPEG-shaped stream: SOI, a comment segment, SOS and "image data". */
    private fun jpeg(): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0, 6, 'h'.code.toByte(), 'i'.code.toByte(), 0, 0) +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2) + ByteArray(90_000) { (it * 11).toByte() } +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    private var thumbnailGiven: ByteArray? = null

    private val saver = PhotoSaver(
        describe = { PhotoFacts(ByteArray(500) { 7 }.also { thumbnailGiven = it }, width = 4000, height = 3000) },
        now = { 1_762_000_000_000 },
    )

    private fun read(item: ItemV2): ByteArray {
        val out = ArrayList<Byte>()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> for (i in o until o + n) out += b[i] }) }
        return out.toByteArray()
    }

    @Test
    fun thePhotoIsStoredByteForByteWithItsDetailsAndThumbnail() {
        val input = jpeg()
        val copy = input.copyOf()
        val item = saver.save(vault, input)
        assertContentEquals(copy, read(item), "as the camera made it")
        assertEquals(ItemV2.MEDIA_PHOTO, item.mediaType)
        assertEquals("image/jpeg", item.mimeType)
        assertEquals(1_762_000_000_000, item.createdAt)
        assertEquals(4000, item.width)
        assertEquals(3000, item.height)
        assertFalse(item.modifiedOnImport, "the camera adds no location, so nothing was removed")
        assertEquals(ItemV2.SOURCE_VAULT_CAMERA, item.source, "spec §8.3 field 25 (P17.2 review M3)")
        assertContentEquals(ByteArray(500) { 7 }, vault.readThumbnail(item.id))
    }

    @Test
    fun theCamerasBytesAndTheThumbnailAreWipedAfterwards() {
        val input = jpeg()
        saver.save(vault, input)
        assertTrue(input.all { it == 0.toByte() }, "the JPEG in memory is wiped")
        assertTrue(thumbnailGiven!!.all { it == 0.toByte() }, "and the thumbnail")
    }

    /** P8.8: the camera's photo has no other copy, so a thumbnail that cannot be made must not cost it. */
    @Test
    fun aThumbnailThatCannotBeMadeDoesNotCostThePhoto() {
        val failing = PhotoSaver(describe = { throw IllegalStateException("the decoder gave up") }, now = { 5 })
        val input = jpeg()
        val copy = input.copyOf()
        val item = failing.save(vault, input)
        assertContentEquals(copy, read(item), "the photo is stored all the same")
        assertEquals(0, vault.readThumbnail(item.id).size, "a placeholder thumbnail, which the gallery fills in after the next unlock")
        assertEquals(0, item.width)
        assertEquals(0, item.height)
        assertTrue(input.all { it == 0.toByte() }, "and the camera's bytes are still wiped")
    }

    @Test
    fun aLockedVaultKeepsNothingAndStillWipes() {
        val input = jpeg()
        vault.lock()
        assertFailsWith<VaultLockedException> { saver.save(vault, input) }
        assertTrue(input.all { it == 0.toByte() })
    }

    @Test
    fun aJpegWhoseHeaderWillNotWalkIsStillStored() {
        val bad = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x12, 0x34) + ByteArray(100)
        val item = saver.save(vault, bad.copyOf())
        assertContentEquals(bad, read(item), "P21.21: stored as the camera made it")
    }

    @Test
    fun theMakersSegmentsAreKept() {
        val vendor = byteArrayOf(0xFF.toByte(), 0xE6.toByte(), 0, 10) + ByteArray(8) { 5 }
        val withVendor = jpeg().let { j -> j.copyOfRange(0, 2) + vendor + j.copyOfRange(2, j.size) }
        val camera = withVendor.copyOf()
        val item = PhotoSaver(describe = { PhotoFacts(null, 4000, 3000) }, now = { 1 }).save(vault, camera)
        assertContentEquals(withVendor, read(item), "P21.21: no setting; as the camera made it")
        assertTrue(camera.all { it == 0.toByte() }, "the camera's copy is wiped")
    }
}

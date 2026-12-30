package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P7.3: a finished recording goes into the vault and its temp file is deleted, whatever happens. */
class VideoSaverTest {

    private lateinit var vault: UnlockedVaultV2
    private val rec = MemoryFileSystem()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        rec.createDirectories("rec")
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
    }

    private val clip = ByteArray(300_000).also { Random(2).nextBytes(it) }
    private var thumbnail: ByteArray? = null

    private fun saver(describe: (String) -> VideoFacts? = { VideoFacts(ByteArray(400) { 3 }.also { thumbnail = it }, 1920, 1080, 3_250) }) =
        VideoSaver(rec, describe, now = { 1_762_000_009_000 })

    @Test
    fun theRecordingIsStoredByteForByteAndItsTempFileDeleted() {
        rec.writeDurably("rec/a.mp4", clip)
        val progress = mutableListOf<Float>()
        val item = saver().save(vault, "rec/a.mp4", startedAt = 1_762_000_000_000) { progress += it }
        val out = ArrayList<Byte>()
        vault.openItem(item.id).use { it.reader.readAll(ByteSink { b, o, n -> for (i in o until o + n) out += b[i] }) }
        assertContentEquals(clip, out.toByteArray())
        assertEquals(ItemV2.MEDIA_VIDEO, item.mediaType)
        assertEquals("video/mp4", item.mimeType)
        assertEquals(1_762_000_000_000, item.createdAt, "when recording started")
        assertEquals(1_762_000_009_000, item.addedAt)
        assertEquals(1920, item.width)
        assertEquals(3_250, item.durationMs)
        assertEquals(ItemV2.SOURCE_VAULT_CAMERA, item.source, "spec §8.3 field 25 (P17.2 review M3)")
        assertTrue(item.thumbId != null)
        assertFalse(rec.exists("rec/a.mp4"), "the plaintext temp file is gone")
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a }, "progress only goes up")
        assertTrue(thumbnail!!.all { it == 0.toByte() }, "the thumbnail is wiped")
    }

    @Test
    fun aRecordingThatWillNotDecodeIsStillKeptWithoutAThumbnail() {
        rec.writeDurably("rec/b.mp4", clip)
        val item = saver(describe = { null }).save(vault, "rec/b.mp4", startedAt = 5)
        assertEquals(0, vault.readThumbnail(item.id).size, "a placeholder thumbnail")
        assertEquals(0, item.durationMs)
        assertFalse(rec.exists("rec/b.mp4"))
    }

    @Test
    fun aLockWhileSavingKeepsNothingAndStillDeletesTheTempFile() {
        rec.writeDurably("rec/c.mp4", clip)
        vault.lock()
        assertFailsWith<VaultLockedException> { saver().save(vault, "rec/c.mp4", startedAt = 5) }
        assertFalse(rec.exists("rec/c.mp4"))
    }
}

package com.cairnlabs.core.viewer

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.ArrivingCopy
import com.cairnlabs.core.engine.v2.BackupParts
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.fetchToPlay
import com.cairnlabs.core.engine.v2.isArriving
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.media.TestVideos
import com.cairnlabs.core.sync.SyncNames
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * docs/HANDOFF_STEP_6.md on a phone: the real player on a video whose file still arrives, from a backup that is slow. It starts before the file is whole
 * and plays to the end, and a lock in the middle of a wait is instant. **Written in a cloud session and only compiled there: no phone has run it yet.**
 *
 * The clip made here is small, so an empty `free` box of 4 MB is put behind it: the file is far from whole when the clip is. Jumping to what is not here
 * is in `PlayWhileDownloadingTest`, and by hand with a real video.
 */
@UnstableApi
class ArrivingVideoDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "arriving-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        dir.deleteRecursively()
        dir.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(File(dir, "root").also { it.mkdirs() }, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
        dir.deleteRecursively()
    }

    private class Recorder : VideoEvents {
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val error = CountDownLatch(1)
        override fun onReady(durationMs: Long) = ready.countDown()
        override fun onVideoSize(width: Int, height: Int) = Unit
        override fun onPlayingChanged(playing: Boolean) = Unit
        override fun onEnded() = ended.countDown()
        override fun onError() = error.countDown()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** A video that only "the backup" has; each part of it takes [msPerPart]. */
    private fun arriving(seconds: Int, msPerPart: (part: Int) -> Long): Pair<ObjectId, CountDownLatch> {
        val clip = File(dir, "clip.mp4")
        TestVideos.encode(clip, 1280, 720, seconds, withAudio = true)
        val item = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", 0, 1), AppVaults.source(clip.readBytes() + byteArrayOf(0, 0x40, 0, 0) + "free".encodeToByteArray() + ByteArray(FREE - 8)), null)
        val file = File(dir, "root/vault/files/${SyncNames.blob(item.id)}")
        val sealed = file.readBytes()
        assertTrue(file.delete())
        val begun = CountDownLatch(1)
        val whole = CountDownLatch(1)
        var part = 0
        thread(isDaemon = true) {
            runCatching {
                vault.fetchToPlay(
                    item.id, kept = null,
                    open = { BackupParts(sealed.size.toLong()) { from, to -> Thread.sleep(msPerPart(part++)); sealed.copyOfRange(from.toInt(), to.toInt() + 1) } },
                    arrived = { null }, now = System::currentTimeMillis, started = { _: ArrivingCopy -> begun.countDown() }, progress = { _, _ -> }, ask = {},
                )
                whole.countDown()
            }
        }
        assertTrue(begun.await(10, TimeUnit.SECONDS), "the first piece")
        return item.id to whole
    }

    @Test
    fun itStartsBeforeItIsWholeAndPlaysToTheEnd() {
        val (id, whole) = arriving(seconds = 5) { 800 }
        val events = Recorder()
        val engine = onMain { ExoVideoEngine(context, vault, id, events) }
        try {
            assertTrue(events.ready.await(20, TimeUnit.SECONDS), "ready")
            assertEquals(1L, whole.count, "ready before the file is whole")
            onMain { engine.play() }
            assertTrue(events.ended.await(60, TimeUnit.SECONDS), "played to the end")
            assertEquals(1L, events.error.count, "no error")
        } finally {
            onMain { engine.release() }
        }
    }

    @Test
    fun aLockAndAReleaseDoNotWaitForTheInternet() {
        val (id, _) = arriving(seconds = 12) { part -> if (part < 1) 0 else 60_000 }
        val engine = onMain { ExoVideoEngine(context, vault, id, Recorder()) }
        Thread.sleep(1_000)
        assertTrue(vault.isArriving(id))
        val began = System.currentTimeMillis()
        onMain { engine.release() }
        onMain { vault.lock() }
        assertTrue(System.currentTimeMillis() - began < 2_000, "it waited")
        assertEquals(emptyList(), File(dir, "root/vault/tmp").list().orEmpty().toList())
    }

    private companion object {
        const val FREE = 0x400000
    }
}

package com.cairnlabs.core.viewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.media.TestVideos
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * P6.4 on a phone: a video encoded here (H.264 with a silent AAC track) is
 * put in a vault and played by the real player through [VaultDataSource]:
 * it gets ready with its length, seeks exactly, plays to the end, and a lock
 * stops it.
 */
@UnstableApi
class ExoVideoEngineTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "video-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        dir.deleteRecursively()
        dir.mkdirs()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() {
        if (!vault.isLocked) vault.close()
        dir.deleteRecursively()
    }

    private fun addVideo(seconds: Int): Pair<ItemV2, ByteArray> {
        val file = File(dir, "clip.mp4")
        TestVideos.encode(file, 640, 360, seconds, withAudio = true)
        val bytes = file.readBytes()
        val item = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", 0, 1), AppVaults.source(bytes), null)
        return item to bytes
    }

    /** Records events; latches let the test wait for them. */
    private class Recorder : VideoEvents {
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val error = CountDownLatch(1)
        @Volatile var duration = 0L
        @Volatile var width = 0
        @Volatile var height = 0
        @Volatile var played = false
        override fun onReady(durationMs: Long) { duration = durationMs; ready.countDown() }
        override fun onVideoSize(width: Int, height: Int) { this.width = width; this.height = height }
        override fun onPlayingChanged(playing: Boolean) { if (playing) played = true }
        override fun onEnded() = ended.countDown()
        override fun onError() = error.countDown()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun theDataSourceReadsTheRightBytesAnywhere() {
        val content = ByteArray(300_000).also { Random(3).nextBytes(it) }
        val item = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", 0, 1), AppVaults.source(content), null)
        val shared = SharedReader(vault, item.id)
        val random = Random(5)
        repeat(20) {
            val from = random.nextLong(0, content.size.toLong())
            val source = VaultDataSource(shared)
            val length = source.open(DataSpec.Builder().setUri(Uri.parse("vault://item")).setPosition(from).build())
            assertEquals(content.size - from, length)
            val want = minOf(100_000L, length).toInt()
            val out = ByteArray(want)
            var got = 0
            while (got < want) {
                val n = source.read(out, got, want - got)
                assertTrue(n > 0)
                got += n
            }
            assertContentEquals(content.copyOfRange(from.toInt(), from.toInt() + want), out, "from $from")
            source.close()
        }
        val end = VaultDataSource(shared)
        end.open(DataSpec.Builder().setUri(Uri.parse("vault://item")).setPosition(content.size.toLong()).build())
        assertEquals(C.RESULT_END_OF_INPUT, end.read(ByteArray(10), 0, 10))
        shared.close()
    }

    @Test
    fun aVideoFromTheVaultGetsReadySeeksAndPlaysToTheEnd() {
        val (item, _) = addVideo(seconds = 3)
        val events = Recorder()
        val engine = onMain { ExoVideoEngine(context, vault, item.id, events) }
        try {
            assertTrue(events.ready.await(10, TimeUnit.SECONDS), "ready")
            assertTrue(events.duration in 2_500..3_600, "about 3 s: ${events.duration}")
            assertEquals(640, events.width)
            assertEquals(360, events.height)

            onMain { engine.seekTo(2_000, exact = true) }
            Thread.sleep(500)
            val at = onMain { engine.positionMs }
            assertTrue(at in 1_900..2_300, "seeked to about 2 s: $at")

            onMain { engine.play() }
            assertTrue(events.ended.await(10, TimeUnit.SECONDS), "played to the end")
            assertTrue(events.played)
            assertEquals(1L, events.error.count, "no error")
        } finally {
            onMain { engine.release() }
        }
    }

    @Test
    fun afterALockEveryReadFails() {
        val content = ByteArray(200_000).also { Random(4).nextBytes(it) }
        val item = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", 0, 1), AppVaults.source(content), null)
        val shared = SharedReader(vault, item.id)
        val source = VaultDataSource(shared)
        source.open(DataSpec.Builder().setUri(Uri.parse("vault://item")).build())
        assertTrue(source.read(ByteArray(1000), 0, 1000) > 0)
        vault.lock()
        // The chunk already decrypted was wiped by the lock too: reading further, or anywhere else, fails.
        assertFailsWith<java.io.IOException> { source.read(ByteArray(1000), 0, 1000).also { if (it > 0) source.read(ByteArray(150_000), 0, 150_000) } }
        assertFailsWith<java.io.IOException> {
            VaultDataSource(shared).open(DataSpec.Builder().setUri(Uri.parse("vault://item")).setPosition(150_000).build())
            VaultDataSource(shared).apply {
                open(DataSpec.Builder().setUri(Uri.parse("vault://item")).setPosition(150_000).build())
                read(ByteArray(10), 0, 10)
            }
        }
        shared.close()
    }

    @Test
    fun releaseIsIdempotentAndCallsAfterItAreIgnored() {
        val (item, _) = addVideo(seconds = 1)
        val engine = onMain { ExoVideoEngine(context, vault, item.id, Recorder()) }
        onMain {
            engine.release()
            engine.release()
            engine.play()
            engine.seekTo(100, exact = true)
            assertEquals(0L, engine.positionMs)
        }
    }
}

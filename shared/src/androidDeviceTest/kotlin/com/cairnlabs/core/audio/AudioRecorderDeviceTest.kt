package com.cairnlabs.core.audio

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.viewer.ExoVideoEngine
import com.cairnlabs.core.viewer.VideoEvents
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P18.1 on a phone: the real microphone and AAC encoder record into a vault
 * through [AudioRecorderModel]; the saved item is ADTS frames end to end, of
 * the right length, with a waveform thumbnail; Media3 plays it and seeks in
 * it; no file appears anywhere in the app's folders; and a lock part-way
 * loses the recording and says so. Run with the test APK installed with `-g`
 * (RECORD_AUDIO), the phone unlocked.
 */
@UnstableApi
class AudioRecorderDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val vaultDir = File(context.cacheDir, "audio-test-vault")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        assumeTrue(
            "RECORD_AUDIO is not granted: install the test APK with -g",
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
        VaultCrypto.initialize()
        vaultDir.deleteRecursively()
        vaultDir.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(vaultDir, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        if (::vault.isInitialized && !vault.isLocked) vault.close()
        vaultDir.deleteRecursively()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** Every file under the app's own folders, except the test vault: nothing may appear while recording. */
    private fun appFiles(): Set<String> = listOf(context.filesDir, context.cacheDir, context.noBackupFilesDir)
        .flatMap { root -> root.walkTopDown().filter { it.isFile && !it.path.startsWith(vaultDir.path) }.map { it.path }.toList() }
        .toSet()

    private fun recorder(saved: CountDownLatch, item: Array<ItemV2?>, ended: CountDownLatch? = null) = AudioRecorderModel(
        newCapture = { AndroidAudioCapture(context) },
        beginDraft = { com.cairnlabs.core.audio.RecordingDraft.inVault(vault.beginItem()) },
        makeThumbnail = AndroidWaveform::render,
        main = { task -> instrumentation.runOnMainSync(task); ended?.countDown() },
        clock = System::currentTimeMillis,
        onSaved = { item[0] = it; saved.countDown() },
    )

    @Test
    fun aRealRecordingIsSavedAsAdtsFramesWithItsLengthAndAWaveformAndNoFileAnywhere() {
        val before = appFiles()
        val saved = CountDownLatch(1)
        val item = arrayOfNulls<ItemV2>(1)
        val model = onMain { recorder(saved, item) }
        onMain { model.start() }
        assertEquals(RecorderStatus.RECORDING, onMain { model.status }, "the microphone started: ${onMain { model.problem }}")
        Thread.sleep(2_500)
        assertEquals(before, appFiles(), "nothing but the encrypted draft in the vault's own tmp/ while recording")
        onMain { model.stop() }
        assertTrue(saved.await(10, TimeUnit.SECONDS), "saved: ${onMain { model.problem }}")
        val recording = assertNotNull(item[0])

        assertEquals(ItemV2.MEDIA_AUDIO, recording.mediaType)
        assertEquals("audio/aac", recording.mimeType)
        assertTrue(recording.durationMs in 2_000..3_500, "length ${recording.durationMs} ms")
        val bytes = AppVaults.readAll(vault, recording)
        var at = 0
        var frames = 0
        while (at < bytes.size) {
            val length = Adts.frameLength(bytes, at)
            assertTrue(length > Adts.HEADER_BYTES, "an ADTS frame at $at")
            at += length
            frames++
        }
        assertEquals(bytes.size, at, "frames end to end, nothing else")
        // AAC: 1024 samples a frame at 48 kHz.
        val framesMs = frames * 1024L * 1000 / Adts.SAMPLE_RATE
        assertTrue(kotlin.math.abs(framesMs - recording.durationMs) < 200, "frames ($framesMs ms) match the length (${recording.durationMs} ms)")

        val thumb = assertNotNull(vault.readThumbnail(recording.id), "a waveform thumbnail")
        assertTrue(thumb.size < 64 * 1024)
        val picture = assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        assertEquals(AndroidWaveform.WIDTH to AndroidWaveform.HEIGHT, picture.width to picture.height)

        assertEquals(before, appFiles(), "no file anywhere in the app's folders afterwards either")
        assertTrue(File(vaultDir, "vault/tmp").listFiles().isNullOrEmpty())
    }

    @Test
    fun media3PlaysARecordingAndSeeksInIt() {
        val saved = CountDownLatch(1)
        val item = arrayOfNulls<ItemV2>(1)
        val model = onMain { recorder(saved, item) }
        onMain { model.start() }
        Thread.sleep(4_000)
        onMain { model.stop() }
        assertTrue(saved.await(10, TimeUnit.SECONDS))
        val recording = assertNotNull(item[0])

        val ready = CountDownLatch(1)
        var reported = 0L
        var failed = false
        val events = object : VideoEvents {
            override fun onReady(durationMs: Long) { reported = durationMs; ready.countDown() }
            override fun onVideoSize(width: Int, height: Int) {}
            override fun onPlayingChanged(playing: Boolean) {}
            override fun onEnded() {}
            override fun onError() { failed = true; ready.countDown() }
        }
        val engine = onMain { ExoVideoEngine(context, vault, recording.id, events) }
        try {
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            assertTrue(!failed, "Media3 opened the recording")
            assertTrue(kotlin.math.abs(reported - recording.durationMs) < 500, "Media3's length $reported ms, recorded ${recording.durationMs} ms")
            onMain {
                engine.seekTo(2_000, exact = true)
                engine.play()
            }
            Thread.sleep(600)
            val position = onMain { engine.positionMs }
            assertTrue(position in 2_000..3_200, "after seeking to 2 s and playing a moment: $position ms")
            onMain { engine.setSpeed(2f) }
        } finally {
            onMain { engine.release() }
        }
    }

    @Test
    fun aLockWhileRecordingLosesTheRecordingAndSaysSo() {
        val saved = CountDownLatch(1)
        val item = arrayOfNulls<ItemV2>(1)
        val model = onMain { recorder(saved, item) }
        onMain { model.start() }
        Thread.sleep(1_500)
        vault.lock()
        val deadline = System.currentTimeMillis() + 5_000
        while (onMain { model.problem } == null && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(RecorderProblem.LOCKED, onMain { model.problem })
        assertEquals(RecorderStatus.IDLE, onMain { model.status })
        assertTrue(File(vaultDir, "vault/tmp").listFiles().isNullOrEmpty(), "the draft's file is gone")
        assertTrue(File(vaultDir, "vault/files").listFiles().isNullOrEmpty())
        assertEquals(null, item[0])
    }
}

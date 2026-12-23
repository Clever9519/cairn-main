package com.cairnlabs.core.audio

import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P18.1: the recorder model, with a fake microphone driven by the test and a real vault in memory. */
class AudioRecorderModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** The test plays the capture thread: it calls [events] itself. */
    private class FakeCapture(private val starts: Boolean = true) : AudioCapture {
        var events: AudioCaptureEvents? = null
        val calls = mutableListOf<String>()
        override fun start(events: AudioCaptureEvents): Boolean {
            calls += "start"
            if (starts) this.events = events
            return starts
        }
        override fun pause() { calls += "pause" }
        override fun resume() { calls += "resume" }
        override fun stop() { calls += "stop" }
    }

    private class FakePermission(var allowed: Boolean, private val answer: Boolean) : CameraPermission {
        var asked = 0
        override fun granted() = allowed
        override fun request(onResult: (Boolean) -> Unit) {
            asked++
            allowed = answer
            onResult(answer)
        }
        override fun openSettings() {}
    }

    private val frames = ByteArray(150_000) { (it * 13 % 251).toByte() }
    private val thumbnail = ByteArray(900) { 7 }
    private var holds = 0
    private var screenOn = false
    private val saved = mutableListOf<ItemV2>()
    private var lost = 0
    private var thumbnailLevels: FloatArray? = null

    private fun model(capture: FakeCapture, permission: CameraPermission? = null) = AudioRecorderModel(
        newCapture = { capture },
        beginDraft = { com.cairnlabs.core.audio.RecordingDraft.inVault(vault.beginItem()) },
        makeThumbnail = { levels -> thumbnailLevels = levels; thumbnail.copyOf() },
        main = { it() },
        clock = { 1_763_000_000_000 },
        holdIdle = { holds++; { holds-- } },
        keepScreenOn = { screenOn = it },
        onSaved = { saved += it },
        onLost = { lost++ },
        markFavourite = { id -> vault.setFavourite(id, true) },
        microphone = permission,
    )

    private fun AudioCaptureEvents.feed(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            val n = minOf(512, bytes.size - at)
            onAudio(bytes, at, n)
            at += n
        }
    }

    @Test
    fun aRecordingIsWrittenAsItGoesAndSavedAsAnAudioItem() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        assertEquals(RecorderStatus.RECORDING, m.status)
        assertEquals(1, holds, "the idle lock is held off")
        assertTrue(screenOn)
        val events = capture.events!!
        events.feed(frames)
        events.onLevel(0.5f, 1_000)
        events.onLevel(0.8f, 1_050)
        assertEquals(1_050L, m.elapsedMs)
        assertEquals(listOf(0.5f, 0.8f), m.recentLevels)
        assertTrue(vault.manifest.items.isEmpty(), "nothing is in the vault until it is saved")
        assertEquals(1, fs.list("vault/tmp").size, "but it is in tmp/, encrypted, as it goes")

        m.stop()
        assertEquals(RecorderStatus.SAVING, m.status)
        assertEquals(listOf("start", "stop"), capture.calls)
        events.onEnded(61_250, failed = false)

        val item = vault.manifest.items.single()
        assertEquals(listOf(item), saved)
        assertEquals(ItemV2.MEDIA_AUDIO, item.mediaType)
        assertEquals("audio/aac", item.mimeType)
        assertEquals(61_250L, item.durationMs)
        assertEquals(ItemV2.SOURCE_RECORDER, item.source, "spec §8.3 field 25: made by the recorder (P18.8 fix round)")
        assertEquals(1_763_000_000_000, item.createdAt)
        assertContentEquals(frames, AppVaults.readAll(vault, item))
        assertContentEquals(thumbnail, vault.readThumbnail(item.id))
        assertContentEquals(floatArrayOf(0.5f, 0.8f), thumbnailLevels)
        assertEquals(RecorderStatus.IDLE, m.status)
        assertEquals(0, holds)
        assertFalse(screenOn)
        assertNull(m.problem)
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun aNameTypedWhileRecordingIsSavedWithTheRecordingAndAnUnnamedOneHasNone() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        assertEquals("", m.name)
        m.changeName("  Meeting with\nAnna  ")
        assertEquals("  Meeting with Anna  ", m.name, "shown as typed, with the line break made a space")
        val events = capture.events!!
        events.feed(frames)
        m.stop()
        events.onEnded(5_000, failed = false)
        assertEquals("Meeting with Anna", vault.manifest.items.single().originalName)

        // The next recording starts with no name, not the last one's.
        val next = FakeCapture()
        val m2 = model(next)
        m2.start()
        assertEquals("", m2.name)
        next.events!!.feed(frames)
        m2.stop()
        next.events!!.onEnded(5_000, failed = false)
        assertEquals(listOf("", "Meeting with Anna"), vault.manifest.items.map { it.originalName }.sorted())
    }

    @Test
    fun aNoteAndAStarTypedWhileRecordingAreSavedWithTheRecordingAndNotCarriedOver() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        m.changeNote("  call about the roof\r\n")
        m.changeFavourite(true)
        capture.events!!.feed(frames)
        m.stop()
        capture.events!!.onEnded(5_000, failed = false)
        val kept = vault.manifest.items.single()
        assertEquals("call about the roof", kept.caption)
        assertTrue(kept.favourite)

        val next = FakeCapture()
        val m2 = model(next)
        m2.start()
        assertEquals("", m2.note)
        assertEquals(false, m2.favourite)
        next.events!!.feed(frames)
        m2.stop()
        next.events!!.onEnded(5_000, failed = false)
        val plain = vault.manifest.items.single { it.id != kept.id }
        assertEquals("", plain.caption)
        assertEquals(false, plain.favourite)
    }

    @Test
    fun pauseAndResumeReachTheMicrophone() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        m.pause()
        assertEquals(RecorderStatus.PAUSED, m.status)
        assertEquals(1, holds, "still held while paused")
        m.resume()
        assertEquals(RecorderStatus.RECORDING, m.status)
        assertEquals(listOf("start", "pause", "resume"), capture.calls)
    }

    @Test
    fun aDiscardedRecordingLeavesNothing() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames)
        m.discard()
        capture.events!!.onEnded(3_000, failed = false)
        assertTrue(vault.manifest.items.isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())
        assertTrue(saved.isEmpty())
        assertNull(m.problem)
        assertEquals(RecorderStatus.IDLE, m.status)
    }

    @Test
    fun aLockWhileRecordingLosesItAndSaysSoAfterwards() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        val events = capture.events!!
        events.feed(frames.copyOf(70_000))
        vault.lock()
        assertTrue(fs.list("vault/tmp").isEmpty(), "the lock wiped the draft and deleted its file")
        // The capture thread's next frame is refused; the capture ends as failed.
        assertTrue(runCatching { events.onAudio(frames, 0, 512) }.isFailure)
        events.onEnded(1_000, failed = true)
        assertEquals(RecorderProblem.LOCKED, m.problem)
        assertEquals(1, lost)
        assertEquals(0, holds)
        AppVaults.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
    }

    @Test
    fun aFailureThatIsNotALockIsSaidAsAFailure() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames.copyOf(10_000))
        capture.events!!.onEnded(500, failed = true)
        assertEquals(RecorderProblem.FAILED, m.problem)
        assertEquals(0, lost)
        assertTrue(vault.manifest.items.isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun leavingTheAppFinishesAndSavesItThenSaysItIsSettled() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames)
        var settled = 0
        assertTrue(m.finish { settled++ })
        assertEquals(listOf("start", "stop"), capture.calls)
        assertEquals(0, settled, "not until the capture has ended and the save is done")
        capture.events!!.onEnded(4_000, failed = false)
        assertEquals(1, settled)
        assertEquals(1, vault.manifest.items.size, "saved before the host lets the vault lock")
    }

    @Test
    fun finishingWithNothingRecordingSaysSoAndNeverCallsBack() {
        val m = model(FakeCapture())
        assertFalse(m.finish { error("not called") })
    }

    @Test
    fun aMicrophoneThatWillNotStartLeavesNoDraft() {
        val m = model(FakeCapture(starts = false))
        m.start()
        assertEquals(RecorderProblem.COULD_NOT_START, m.problem)
        assertEquals(RecorderStatus.IDLE, m.status)
        assertEquals(0, holds)
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun theMicrophoneIsAskedForOnceAndARefusalStartsNothing() {
        val refused = FakePermission(allowed = false, answer = false)
        val capture = FakeCapture()
        val m = model(capture, refused)
        m.start()
        assertEquals(1, refused.asked)
        assertEquals(RecorderProblem.NO_PERMISSION, m.problem)
        assertTrue(capture.calls.isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())

        val granted = FakePermission(allowed = false, answer = true)
        val capture2 = FakeCapture()
        val m2 = model(capture2, granted)
        m2.start()
        assertEquals(RecorderStatus.RECORDING, m2.status)
        m2.start() // already recording: nothing more
        assertEquals(listOf("start"), capture2.calls)
        assertEquals(1, granted.asked)
    }

    @Test
    fun anEmptyRecordingIsNotKept() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        m.stop()
        capture.events!!.onEnded(0, failed = false)
        assertTrue(vault.manifest.items.isEmpty())
        assertNull(m.problem)
    }

    @Test
    fun startingWhileLockedSaysSo() {
        vault.lock()
        val m = model(FakeCapture())
        m.start()
        assertEquals(RecorderProblem.LOCKED, m.problem)
        assertEquals(RecorderStatus.IDLE, m.status)
    }
}

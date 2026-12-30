package com.cairnlabs.core.audio

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.LockedRecorderText
import com.cairnlabs.core.ui.lockedRecorderProblemText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P23.4: the locked recorder, the vault's recorder model writing into the locked inbox, with a fake microphone. */
class LockedRecorderTest {

    private lateinit var fs: MemoryFileSystem

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        TestVaultsV2.create(fs).close()
    }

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

    private val frames = ByteArray(150_000) { (it * 13 % 251).toByte() }
    private val thumbnail = ByteArray(900) { 7 }
    private val saved = mutableListOf<ItemV2>()
    private var seals = 0
    private var screenOn = false

    private fun model(capture: FakeCapture) = AudioRecorderModel(
        newCapture = { capture },
        beginDraft = { RecordingDraft.inInbox(InboxWriterV2(fs).begin(), serially = { seal -> seals++; seal() }) },
        makeThumbnail = { thumbnail.copyOf() },
        main = { it() },
        clock = { 1_763_000_000_000 },
        keepScreenOn = { screenOn = it },
        onSaved = { saved += it },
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
    fun aRecordingMadeWhileLockedIsSealedIntoTheInboxAndPlaysAfterTheUnlock() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        assertEquals(RecorderStatus.RECORDING, m.status)
        assertTrue(screenOn)
        val events = capture.events!!
        events.feed(frames)
        events.onLevel(0.4f, 1_000)
        assertTrue(fs.list("vault/inbox").isEmpty(), "nothing in the inbox until it ends")
        assertEquals(1, fs.list("vault/tmp").size, "encrypted in tmp/ as it goes")
        m.stop()
        events.onEnded(61_250, failed = false)

        assertEquals(1, m.savedCount, "the Saved page shows")
        assertTrue(saved.isEmpty(), "no vault entry exists until the fold-in")
        assertNull(m.problem)
        assertEquals(RecorderStatus.IDLE, m.status)
        assertFalse(screenOn)
        assertEquals(1, seals, "sealed through the serial worker (vault-io), never beside a fold-in")
        assertEquals(2, fs.list("vault/inbox").size)
        assertTrue(fs.list("vault/tmp").isEmpty())

        TestVaultsV2.open(fs).use { v ->
            val item = v.manifest.items.single()
            assertEquals(ItemV2.MEDIA_AUDIO, item.mediaType)
            assertEquals(AudioRecorderModel.MIME_TYPE, item.mimeType)
            assertEquals(ItemV2.SOURCE_RECORDER, item.source)
            assertEquals(61_250L, item.durationMs)
            assertEquals(1_763_000_000_000, item.createdAt)
            assertContentEquals(frames, TestVaultsV2.readAll(v, item))
            assertContentEquals(thumbnail, v.readThumbnail(item.id))
        }
    }

    @Test
    fun aNameNoteOrStarIsNeverKeptWhileLocked() {
        // The screen does not offer them (they live in the index); even if set, the sealed payload has no room for them.
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        m.changeName("Meeting")
        m.changeNote("private words")
        m.changeFavourite(true)
        capture.events!!.feed(frames)
        m.stop()
        capture.events!!.onEnded(5_000, failed = false)
        TestVaultsV2.open(fs).use { v ->
            val item = v.manifest.items.single()
            assertEquals("", item.originalName)
            assertEquals("", item.caption)
            assertFalse(item.favourite)
        }
    }

    @Test
    fun leavingOrTheScreenTurningOffStopsAndSealsWhatWasRecorded() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        val events = capture.events!!
        events.feed(frames)
        var settled = 0
        // RecordCapture.endSession: Back, Home, recents or the screen turning off.
        assertTrue(m.finish { settled++ })
        assertEquals(listOf("start", "stop"), capture.calls)
        assertEquals(RecorderStatus.SAVING, m.status)
        // The encoder drains its last frames, then ends, after the window has gone.
        events.feed(frames.copyOf(1_000))
        events.onEnded(9_000, failed = false)
        assertEquals(1, settled)
        assertEquals(1, m.savedCount)
        TestVaultsV2.open(fs).use { v -> assertContentEquals(frames + frames.copyOf(1_000), TestVaultsV2.readAll(v, v.manifest.items.single())) }
        assertFalse(m.finish { settled++ }, "nothing left to stop")
    }

    @Test
    fun discardKeepsNothing() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames)
        m.discard()
        capture.events!!.onEnded(4_000, failed = false)
        assertEquals(0, m.savedCount)
        assertNull(m.problem)
        assertTrue(fs.list("vault/tmp").isEmpty() && fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun anErrorPartWayKeepsNothingAndSaysSo() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames)
        capture.events!!.onEnded(4_000, failed = true)
        assertEquals(RecorderProblem.FAILED, m.problem)
        assertEquals(0, m.savedCount)
        assertTrue(fs.list("vault/tmp").isEmpty() && fs.list("vault/inbox").isEmpty())
        assertEquals(LockedRecorderText.FAILED, lockedRecorderProblemText(RecorderProblem.FAILED))
    }

    @Test
    fun withoutInboxPubNothingStarts() {
        fs.delete("vault/inbox.pub")
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        assertEquals(RecorderProblem.CANNOT_SEAL, m.problem)
        assertEquals(RecorderStatus.IDLE, m.status)
        assertTrue(capture.calls.isEmpty(), "the microphone is never opened")
        assertTrue(fs.list("vault/tmp").isEmpty())
        assertEquals(LockedRecorderText.NOT_READY, lockedRecorderProblemText(RecorderProblem.CANNOT_SEAL))
    }

    @Test
    fun aMicrophoneThatWillNotStartLeavesNoDraft() {
        val capture = FakeCapture(starts = false)
        val m = model(capture)
        m.start()
        assertEquals(RecorderProblem.COULD_NOT_START, m.problem)
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    @Test
    fun aKillMidRecordingLeavesNothingAfterTheNextLaunch() {
        val capture = FakeCapture()
        val m = model(capture)
        m.start()
        capture.events!!.feed(frames)
        // The process is killed: onEnded never comes. The next launch sweeps tmp/; the unlock finds nothing.
        VaultStoreV2(fs).launchSweep()
        TestVaultsV2.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
        assertTrue(fs.list("vault/tmp").isEmpty() && fs.list("vault/inbox").isEmpty())
    }

    @Test
    fun recordAnotherSealsASecondRecording() {
        val first = FakeCapture()
        val m = model(first)
        m.start()
        first.events!!.feed(frames)
        m.stop()
        first.events!!.onEnded(3_000, failed = false)
        // The same model, a new capture for the second (newCapture is asked each time).
        val second = FakeCapture()
        val m2 = AudioRecorderModel(
            newCapture = { second },
            beginDraft = { RecordingDraft.inInbox(InboxWriterV2(fs).begin()) },
            makeThumbnail = { null },
            main = { it() },
            clock = { 1 },
        )
        m2.start()
        second.events!!.feed(frames.copyOf(70_000))
        m2.stop()
        second.events!!.onEnded(2_000, failed = false)
        TestVaultsV2.open(fs).use { v -> assertEquals(listOf(70_000L, 150_000L), v.manifest.items.map { it.plaintextSize }.sorted()) }
    }

    @Test
    fun theLockedWordsNeverSpeakOfAVaultLocking() {
        for (p in RecorderProblem.entries) {
            val text = lockedRecorderProblemText(p)
            assertFalse("vault locked" in text.lowercase(), "$p: $text")
        }
        assertEquals(LockedRecorderText.FAILED, lockedRecorderProblemText(RecorderProblem.LOCKED))
    }
}

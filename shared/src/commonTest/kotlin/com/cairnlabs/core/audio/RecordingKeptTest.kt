package com.cairnlabs.core.audio

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.lockedRecorderProblemText
import com.cairnlabs.core.ui.recorderProblemText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * docs/SAFETY_REVIEW_CLOUD_3.md, fault 7 (Owner, 2026-12-27: "the sound should be saved"): a recording that ended by a microphone or encoder error,
 * or because the phone ran out of room, was thrown away whole. What was recorded until then is now kept, and the recorder says that it stopped early.
 */
class RecordingKeptTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private var free = Long.MAX_VALUE
    private val frames = ByteArray(150_000) { (it * 13 % 251).toByte() }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private class FakeCapture : AudioCapture {
        var events: AudioCaptureEvents? = null
        var stops = 0
        override fun start(events: AudioCaptureEvents): Boolean {
            this.events = events
            return true
        }
        override fun pause() {}
        override fun resume() {}
        override fun stop() { stops++ }
    }

    private val capture = FakeCapture()

    private fun model(locked: Boolean = false) = AudioRecorderModel(
        newCapture = { capture },
        beginDraft = { if (locked) RecordingDraft.inInbox(InboxWriterV2(fs).begin()) else RecordingDraft.inVault(vault.beginItem()) },
        makeThumbnail = { null },
        main = { it() },
        clock = { 1_763_000_000_000 },
        freeSpace = { free },
    ).also { it.start() }

    private fun feed(bytes: ByteArray = frames) {
        for (at in bytes.indices step 512) capture.events!!.onAudio(bytes, at, minOf(512, bytes.size - at))
    }

    private fun stored(): ByteArray = AppVaults.readAll(vault, vault.items.single())

    @Test
    fun aMicrophoneErrorKeepsWhatWasRecorded() {
        val m = model()
        feed()
        capture.events!!.onStoppedEarly()
        capture.events!!.onEnded(61_250, failed = false)
        assertContentEquals(frames, stored())
        assertEquals(61_250L, vault.items.single().durationMs)
        assertEquals(RecorderProblem.STOPPED_EARLY, m.problem)
        assertEquals(1, m.savedCount)
        assertEquals(RecorderStatus.IDLE, m.status)
    }

    @Test
    fun theLockedRecorderKeepsItToo() {
        val m = model(locked = true)
        feed()
        capture.events!!.onStoppedEarly()
        capture.events!!.onEnded(61_250, failed = false)
        assertEquals(1, m.savedCount)
        assertEquals(RecorderProblem.STOPPED_EARLY, m.problem)
        assertEquals(1, fs.list("vault/inbox").count { it.endsWith(".blob") })
        assertTrue("saved" in lockedRecorderProblemText(RecorderProblem.STOPPED_EARLY))
        assertTrue("saved" in lockedRecorderProblemText(RecorderProblem.PHONE_FULL))
    }

    @Test
    fun aPhoneThatFillsUpStopsTheRecordingWhileItCanStillBeSaved() {
        val m = model()
        feed()
        capture.events!!.onLevel(0.5f, 60_000)
        assertEquals(0, capture.stops, "there is room")
        free = 1L shl 20
        capture.events!!.onLevel(0.5f, 61_000)
        assertEquals(0, capture.stops, "asked every few seconds only")
        capture.events!!.onLevel(0.5f, 66_000)
        assertEquals(1, capture.stops)
        assertEquals(RecorderStatus.SAVING, m.status)
        capture.events!!.onLevel(0.5f, 72_000)
        assertEquals(1, capture.stops)
        capture.events!!.onEnded(66_100, failed = false)
        assertContentEquals(frames, stored())
        assertEquals(RecorderProblem.PHONE_FULL, m.problem)
        assertTrue("saved" in recorderProblemText(RecorderProblem.PHONE_FULL))
    }

    @Test
    fun theRoomThatTheSaveItselfNeedsIsKept() {
        // An hour of sound is stored rounded up (VAULT_FORMAT §8.3), which can take megabytes more at the end.
        val length = 45_000_000L
        assertTrue(AudioRecorderModel.roomToSave(length) >= com.cairnlabs.core.format.v2.V2.paddedItemLength(length) - length + (8L shl 20))
    }

    @Test
    fun whatHasNoSoundInItIsNotKept() {
        val m = model()
        capture.events!!.onStoppedEarly()
        capture.events!!.onEnded(0, failed = false)
        assertTrue(vault.items.isEmpty())
        assertEquals(RecorderProblem.FAILED, m.problem)
    }

    @Test
    fun discardStillThrowsItAway() {
        val m = model()
        feed()
        m.discard()
        capture.events!!.onStoppedEarly()
        capture.events!!.onEnded(61_250, failed = false)
        assertTrue(vault.items.isEmpty())
        assertNull(m.problem)
    }

    /** CLAUDE.md rule 5 as it was: a lock that comes first deletes it. */
    @Test
    fun aLockStillDeletesIt() {
        val m = model()
        feed()
        vault.lock()
        capture.events!!.onStoppedEarly()
        capture.events!!.onEnded(61_250, failed = false)
        assertEquals(RecorderProblem.LOCKED, m.problem)
        assertEquals(0, m.savedCount)
    }
}

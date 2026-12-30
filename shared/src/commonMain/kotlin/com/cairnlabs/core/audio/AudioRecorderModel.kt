package com.cairnlabs.core.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.InboxUnavailableException
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.format.v2.ItemV2

enum class RecorderStatus { IDLE, RECORDING, PAUSED, SAVING }

/** Why a recording was not kept, or ([kept]) stopped by itself. The screen says each once. */
enum class RecorderProblem {
    /** RECORD_AUDIO was refused. The screen offers the phone's settings. */
    NO_PERMISSION,

    /** The microphone or encoder would not start: no permission, or another app has the microphone. */
    COULD_NOT_START,

    /** It stopped by error part-way, or could not be written. Nothing was kept. */
    FAILED,

    /** The vault locked before it was saved (CLAUDE.md rule 5), so it was deleted. */
    LOCKED,

    /** P23.4, the locked recorder: there is nowhere to seal it (no `inbox.pub`, VAULT_FORMAT §14.2). Nothing was recorded. */
    CANNOT_SEAL,

    /** The microphone or the encoder gave up. What was recorded until then is saved. */
    STOPPED_EARLY,

    /** The phone was almost full, so it was stopped while there was room to save it. What was recorded until then is saved. */
    PHONE_FULL,
    ;

    /** The recording is saved all the same. */
    val kept: Boolean get() = this == STOPPED_EARLY || this == PHONE_FULL
}

/**
 * The sound recorder (P18.1; P23.4 also with the vault locked). Main thread, except where a parameter says.
 *
 * **Nothing is ever written in plaintext.** [start] opens a [RecordingDraft] (the vault's, or the locked inbox's), and
 * every AAC frame the [AudioCapture] makes goes straight into it on the
 * capture thread, encrypted chunk by chunk. [stop] ends the capture; once
 * the encoder is drained the draft is committed, with a waveform picture as
 * its thumbnail, on the capture thread too. [discard] throws the draft away.
 *
 * While it records (or is paused) the idle lock is held off and the screen
 * kept on, as for the vault's video recorder. **Leaving the app saves it:**
 * the host calls [finish] before the lock manager looks, and waits a moment
 * for the save ([finish]'s `onSettled`). A lock that comes first wipes the
 * draft (the engine does it), and the recording is lost: [problem] says so.
 */
class AudioRecorderModel(
    private val newCapture: () -> AudioCapture,
    /**
     * Opens where the recording goes ([RecordingDraft]): the vault's [com.cairnlabs.core.engine.v2.UnlockedVaultV2.beginItem], or with
     * the vault locked the inbox's [com.cairnlabs.core.engine.v2.InboxWriterV2.begin] (P23.4). May throw if it has locked, or
     * (locked) if there is no `inbox.pub`.
     */
    private val beginDraft: () -> RecordingDraft,
    /** Renders the levels as the recording's thumbnail (JPEG, at most 64 KiB), or null. Capture thread. */
    private val makeThumbnail: (FloatArray) -> ByteArray?,
    /** Runs a block on the main thread. */
    private val main: (() -> Unit) -> Unit,
    /** Milliseconds since the epoch: the recording's `created_at` and `added_at`. */
    private val clock: () -> Long,
    /** Pauses the idle lock; returns the function that resumes it. */
    private val holdIdle: () -> (() -> Unit) = { {} },
    private val keepScreenOn: (Boolean) -> Unit = {},
    /** A recording was saved; main thread. */
    private val onSaved: (ItemV2) -> Unit = {},
    /**
     * A recording was lost because the vault locked first; main thread, after
     * the lock. Its screen is gone by then, so the app says it on the home
     * screen after the next unlock.
     */
    private val onLost: () -> Unit = {},
    /**
     * Stars the saved recording [id] (P18.1b): the favourite chosen while recording. Capture thread; may
     * throw if the vault has locked, in which case the recording stays saved, unstarred.
     */
    private val markFavourite: (com.cairnlabs.core.format.ObjectId) -> Unit = {},
    /** RECORD_AUDIO, asked the first time (the camera's video asks the same way, P7.3). Null: always allowed. */
    val microphone: com.cairnlabs.core.camera.CameraPermission? = null,
    /** The bytes free where the recording goes. Capture thread, every few seconds. */
    private val freeSpace: () -> Long = { Long.MAX_VALUE },
    /** The bytes of the vault's index: saving writes it anew beside the old one, and with many photos it is larger than [ROOM_MARGIN]. As [freeSpace]. */
    private val indexSize: () -> Long = { 0L },
) {
    /** Waiting for the system's permission prompt. */
    var asking by mutableStateOf(false)
        private set

    var status by mutableStateOf(RecorderStatus.IDLE)
        private set

    /** The length recorded so far. */
    var elapsedMs by mutableLongStateOf(0L)
        private set

    /** The most recent loudness readings, 0..1, oldest first, for the live waveform. */
    var recentLevels by mutableStateOf<List<Float>>(emptyList())
        private set

    var problem by mutableStateOf<RecorderProblem?>(null)
        private set

    /** How many recordings this model saved (into the vault, or sealed into the locked inbox). P23.4's Saved page reads it. */
    var savedCount by mutableIntStateOf(0)
        private set

    /**
     * The name typed for the recording in progress (FEEDBACK 2026-11-17), as typed; empty means the
     * automatic "Recording 14 Nov, 21:14". It is saved with the recording, whenever that ends.
     */
    var name by mutableStateOf("")
        private set

    /** [name] for the capture thread, which saves the recording. */
    @kotlin.concurrent.Volatile
    private var nameToSave = ""

    fun changeName(text: String) {
        val clean = text.replace('\n', ' ').take(AudioDays.MAX_NAME_CHARS)
        name = clean
        nameToSave = clean
    }

    /**
     * The note typed for the recording in progress (P18.1b), as typed. Saved as the recording's
     * `caption`. Memory only until the recording is saved; never logged or put in saved state.
     */
    var note by mutableStateOf("")
        private set

    @kotlin.concurrent.Volatile
    private var noteToSave = ""

    fun changeNote(text: String) {
        val clipped = text.take(com.cairnlabs.core.gallery.ItemNotes.MAX_CHARS)
        note = clipped
        noteToSave = clipped
    }

    /** Whether the recording in progress is starred (P18.1b). */
    var favourite by mutableStateOf(false)
        private set

    @kotlin.concurrent.Volatile
    private var favouriteToSave = false

    fun changeFavourite(on: Boolean) {
        favourite = on
        favouriteToSave = on
    }

    private var capture: AudioCapture? = null
    private var resumeIdle: (() -> Unit)? = null

    /** The recording now in progress; touched by the capture thread, so it is handed over whole. */
    @kotlin.concurrent.Volatile
    private var session: Session? = null

    val active: Boolean get() = status == RecorderStatus.RECORDING || status == RecorderStatus.PAUSED

    fun dismissProblem() {
        problem = null
    }

    /** Starts a new recording at once (DESIGN.md: no question first), asking for the microphone the first time. */
    fun start() {
        if (status != RecorderStatus.IDLE || asking) return
        problem = null
        val mic = microphone
        if (mic != null && !mic.granted()) {
            asking = true
            mic.request { granted ->
                asking = false
                if (granted) begin() else problem = RecorderProblem.NO_PERMISSION
            }
            return
        }
        begin()
    }

    private fun begin() {
        if (status != RecorderStatus.IDLE) return
        val draft = try {
            beginDraft()
        } catch (_: InboxUnavailableException) {
            problem = RecorderProblem.CANNOT_SEAL
            return
        } catch (_: Exception) {
            problem = RecorderProblem.LOCKED
            return
        }
        changeName("")
        changeNote("")
        changeFavourite(false)
        val newSession = Session(draft, startedAt = clock())
        val c = newCapture()
        session = newSession
        if (!c.start(newSession)) {
            session = null
            draft.discard()
            problem = RecorderProblem.COULD_NOT_START
            return
        }
        capture = c
        elapsedMs = 0
        recentLevels = emptyList()
        status = RecorderStatus.RECORDING
        holding(true)
    }

    fun pause() {
        if (status != RecorderStatus.RECORDING) return
        capture?.pause()
        status = RecorderStatus.PAUSED
    }

    fun resume() {
        if (status != RecorderStatus.PAUSED) return
        capture?.resume()
        status = RecorderStatus.RECORDING
    }

    /** Stop and save. */
    fun stop() {
        if (!active) return
        status = RecorderStatus.SAVING
        capture?.stop()
    }

    /** Stops and throws the recording away (the screen asks first). */
    fun discard() {
        if (!active) return
        session?.discardRequested = true
        status = RecorderStatus.SAVING
        capture?.stop()
    }

    /**
     * Leaving the app (P7.3's rule for recordings): stop and save now.
     * [onSettled] runs once the recording is saved or given up, on the capture
     * thread, so the host may wait for it on the main thread. Returns false,
     * and never calls it, if nothing was recording.
     */
    fun finish(onSettled: () -> Unit): Boolean {
        val s = session ?: return false
        if (!s.settle(onSettled)) return false
        if (active) {
            status = RecorderStatus.SAVING
            capture?.stop()
        }
        return true
    }

    /** The screen went away: a recording still going is saved, as when leaving the app. */
    fun release() {
        if (active) stop()
    }

    private fun holding(on: Boolean) {
        if (on && resumeIdle == null) {
            resumeIdle = holdIdle()
            keepScreenOn(true)
        } else if (!on && resumeIdle != null) {
            resumeIdle?.invoke()
            resumeIdle = null
            keepScreenOn(false)
        }
    }

    /** One recording, from [start] to its save. Its event methods run on the capture thread. */
    private inner class Session(val draft: RecordingDraft, val startedAt: Long) : AudioCaptureEvents {
        @kotlin.concurrent.Volatile
        var discardRequested = false
        private val levels = LevelHistory()
        private var settled = false
        private var onSettled: (() -> Unit)? = null

        /** A write was refused because the vault locked: the draft is already wiped. */
        @kotlin.concurrent.Volatile
        private var refusedByLock = false

        /** Why it ends though nobody ended it; what was recorded is saved. Capture thread. */
        private var stoppedBy: RecorderProblem? = null
        private var written = 0L
        private var roomAskedAtMs = 0L

        override fun onStoppedEarly() {
            if (stoppedBy == null) stoppedBy = RecorderProblem.STOPPED_EARLY
        }

        /** A write that finds no room loses the whole recording, so it is stopped while there is enough left to save it. */
        private fun stopIfAlmostFull(durationMs: Long) {
            if (stoppedBy != null || durationMs - roomAskedAtMs < ROOM_EVERY_MS) return
            roomAskedAtMs = durationMs
            if (runCatching(freeSpace).getOrDefault(Long.MAX_VALUE) >= roomToSave(written) + runCatching(indexSize).getOrDefault(0L)) return
            stoppedBy = RecorderProblem.PHONE_FULL
            main { if (session === this) stop() }
        }

        override fun onAudio(bytes: ByteArray, offset: Int, length: Int) {
            try {
                draft.write(bytes, offset, length)
                written += length
            } catch (e: VaultLockedException) {
                refusedByLock = true
                throw e
            }
        }

        override fun onLevel(level: Float, durationMs: Long) {
            levels.add(level)
            stopIfAlmostFull(durationMs)
            val recent = levels.recent(RECENT_LEVELS)
            main {
                if (session === this) {
                    elapsedMs = durationMs
                    recentLevels = recent
                }
            }
        }

        override fun onEnded(durationMs: Long, failed: Boolean) {
            var saved: ItemV2? = null
            // P23.4: a recording sealed into the locked inbox has no entry ([saved] stays null) but was kept.
            var kept = false
            var outcome: RecorderProblem? = null
            try {
                when {
                    discardRequested -> draft.discard()
                    failed -> {
                        draft.discard()
                        outcome = RecorderProblem.FAILED
                    }
                    durationMs <= 0 -> {
                        draft.discard()
                        if (stoppedBy != null) outcome = RecorderProblem.FAILED
                    }
                    else -> {
                        val thumbnail = runCatching { makeThumbnail(levels.all()) }.getOrNull()
                        try {
                            saved = draft.commit(
                                NewItemV2(
                                    mediaType = ItemV2.MEDIA_AUDIO,
                                    mimeType = MIME_TYPE,
                                    createdAt = startedAt,
                                    addedAt = clock(),
                                    durationMs = durationMs,
                                    originalName = AudioDays.cleanName(nameToSave),
                                    caption = com.cairnlabs.core.gallery.ItemNotes.clean(noteToSave),
                                    source = ItemV2.SOURCE_RECORDER,
                                ),
                                thumbnail,
                            )
                            kept = true
                            outcome = stoppedBy
                            if (favouriteToSave) saved?.let { s -> runCatching { markFavourite(s.id) } }
                        } finally {
                            thumbnail?.fill(0)
                        }
                    }
                }
            } catch (_: VaultLockedException) {
                outcome = RecorderProblem.LOCKED
            } catch (_: Exception) {
                outcome = RecorderProblem.FAILED
            }
            // A lock that wiped the draft ends the capture as failed: say so as a lock.
            if (outcome == RecorderProblem.FAILED && refusedByLock) outcome = RecorderProblem.LOCKED
            levels.clear()
            val settledCallback = synchronizedSettle()
            main {
                if (session === this) {
                    session = null
                    capture = null
                    status = RecorderStatus.IDLE
                    elapsedMs = 0
                    recentLevels = emptyList()
                    holding(false)
                }
                if (kept) savedCount++
                if (outcome != null) problem = outcome
                if (outcome == RecorderProblem.LOCKED) onLost()
                saved?.let(onSaved)
            }
            settledCallback?.invoke()
        }

        /** Registers [callback] to run when this ends; false if it has already ended. */
        fun settle(callback: () -> Unit): Boolean = synchronizedBlock {
            if (settled) false else {
                onSettled = callback
                true
            }
        }

        private fun synchronizedSettle(): (() -> Unit)? = synchronizedBlock {
            settled = true
            onSettled.also { onSettled = null }
        }

        private val guard = com.cairnlabs.core.crypto.UseGuard()

        private fun <R> synchronizedBlock(block: () -> R): R = guard.exclusive(block)
    }

    companion object {
        const val MIME_TYPE = "audio/aac"

        /** About six seconds of readings at twenty a second: what the live waveform shows. */
        const val RECENT_LEVELS = 120

        private const val ROOM_EVERY_MS = 5_000L

        /** Beside the recording itself: its thumbnail, what the index grows by, and what other apps write in the seconds between two looks. */
        private const val ROOM_MARGIN = 16L shl 20

        /** The free bytes needed to save a recording of [length] bytes that is already written: its padding (VAULT_FORMAT §8.3) and [ROOM_MARGIN]. */
        internal fun roomToSave(length: Long): Long =
            com.cairnlabs.core.format.v2.V2.paddedItemLength(length) - length + ROOM_MARGIN
    }
}

/**
 * Every loudness reading of one recording, for its waveform thumbnail: four
 * bytes a reading, twenty a second, so an hour is under 300 KB. Capture
 * thread only.
 */
internal class LevelHistory {
    private var values = FloatArray(1024)
    private var size = 0

    fun add(level: Float) {
        if (size == values.size) values = values.copyOf(values.size * 2)
        values[size++] = level.coerceIn(0f, 1f)
    }

    fun recent(n: Int): List<Float> = (maxOf(0, size - n) until size).map { values[it] }

    fun all(): FloatArray = values.copyOf(size)

    fun clear() {
        values.fill(0f)
        size = 0
    }
}

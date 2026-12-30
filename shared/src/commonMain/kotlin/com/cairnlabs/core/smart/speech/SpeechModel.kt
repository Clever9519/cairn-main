package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartFile
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.SmartModel

/** A recording's sound as 16 kHz mono samples from −1 to 1, decoded in memory as it is read. [close] wipes its buffers. */
interface PcmSource : AutoCloseable {
    /** Up to [length] samples into [into] from [offset]; 0 at the end. Worker thread. */
    fun read(into: FloatArray, offset: Int, length: Int): Int
}

/**
 * The id of the speech model and its preparation (§27.2.4): a change reads every recording again (§27.3). `r2`
 * (2026-12-25): the same files, read with Whisper's own times, a segment for each phrase; `r1` had one for each window.
 */
const val SPEECH_MODEL_ID = "whisper-base.en-int8-r2"

/**
 * Speech to text (Owner 2026-12-25, §27.1 kind 4): Whisper base.en reads each recording once, after it was made, 30
 * seconds at a time, while the owner has it on ([SpeechReading]). A window that is all but silent is skipped unread, and
 * one the model finds quiet ([WhisperGreedy.isQuiet]) gives no text. Each phrase is a segment with the times the model
 * gave it, split for reading when long ([SpeechPhrases]). At most the first hour is read.
 *
 * The shortest recording is read first ([inOrder]). One that takes longer to read than the vault stays open starts from
 * zero at every unlock (nothing is kept in parts), and must not hold up the others (review 9.1, 2026-12-25).
 *
 * [openAudio] decodes a file's sound in memory, never to a file; null when it cannot. [loadModels] gives the encoder and
 * decoder, each opened on first use, [loadVocab] the token bytes; null: they cannot be used on this phone now.
 */
class SpeechModel(
    private val loadModels: () -> WhisperModels?,
    private val loadVocab: () -> WhisperVocab?,
    private val openAudio: (SmartFile) -> PcmSource?,
) : SmartModel {
    override val kind: Long = SmartShard.KIND_TRANSCRIPTS
    override val modelId: String = SPEECH_MODEL_ID

    private var models: WhisperModels? = null
    private var blocked: BooleanArray? = null
    private var vocab: WhisperVocab? = null
    private var failed = false

    /** Recordings only: a video's sound is not read. */
    override fun wants(item: ItemV2): Boolean = item.mediaType == ItemV2.MEDIA_AUDIO

    override fun isOn(vault: UnlockedVaultV2): Boolean = vault.speechOn

    override fun inOrder(items: List<ItemV2>): List<ItemV2> = items.sortedBy(::lengthMs)

    override fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook {
        if (!load()) return SmartLook.NoModel
        val m = models ?: return SmartLook.NoModel
        val v = vocab ?: return SmartLook.NoModel
        val block = blocked ?: return SmartLook.NoModel
        val pcm = openAudio(file) ?: return SmartLook.Unreadable
        val segments = ArrayList<TranscriptSegment>()
        try {
            if (!SpeechReading.read(m, v, block, pcm, segments, keepGoing)) return SmartLook.Stopped
            SpeechPhrases.fit(segments)
            return SmartLook.Found(TranscriptData.encode(segments))
        } catch (_: ModelNotLoaded) {
            failed = true
            return SmartLook.NoModel
        } finally {
            segments.forEach { it.wipe() }
            runCatching { pcm.close() }
        }
    }

    private fun load(): Boolean {
        if (failed) return false
        if (models != null) return true
        val v = vocab ?: runCatching { loadVocab() }.getOrNull()
        val m = if (v == null) null else runCatching { loadModels() }.getOrNull()
        if (v == null || m == null) {
            failed = true
            return false
        }
        vocab = v
        blocked = WhisperGreedy.blocked(v)
        models = m
        return true
    }

    override fun close() {
        rest()
        // Models that would not load are tried again after the next unlock.
        failed = false
    }

    /** No recording left to read in this run: the networks go. The token bytes are small and stay. */
    override fun rest() {
        runCatching { models?.close() }
        models = null
    }

    companion object {
        /**
         * How long [item] plays, for [inOrder]. A recording whose length is not known is taken as [BYTES_PER_MS] of sound
         * (128 kbit/s), so both kinds sort together.
         */
        fun lengthMs(item: ItemV2): Long = if (item.durationMs > 0) item.durationMs else item.plaintextSize / BYTES_PER_MS

        private const val BYTES_PER_MS = 16L
    }
}

package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.smartEntry
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.smart.text.TextFold

/**
 * What was said in one open area's recordings, folded ([TextFold]) and held in byte arrays for search, one array per
 * segment: a recording is found by its words. Filled from the transcript shards after an unlock and after each indexing
 * commit; [wipe] at the lock zero-fills every array. Any thread.
 */
class TranscriptWords : com.cairnlabs.core.find.FoundWords {
    private val guard = UseGuard()
    private var segments: Map<ObjectId, List<ByteArray>> = emptyMap()

    /** Replaces everything with what [entries] (item id to a shard's `data`) hold. Wipes the old arrays; leaves [entries] to the caller. */
    fun load(entries: Map<ObjectId, ByteArray>) {
        val next = HashMap<ObjectId, List<ByteArray>>(entries.size)
        for ((id, data) in entries) {
            val read = TranscriptData.decode(data)
            if (read.isEmpty()) continue
            next[id] = read.map { s -> TextFold.fold(s.text).also { s.wipe() } }
        }
        val old = guard.exclusive { segments.also { segments = next } }
        old.values.forEach { list -> list.forEach(VaultCrypto::wipe) }
    }

    override fun has(item: ObjectId, foldedWord: ByteArray): Boolean = guard.exclusive {
        segments[item]?.any { TextFold.contains(it, foldedWord) } == true
    }

    override val isEmpty: Boolean get() = guard.exclusive { segments.isEmpty() }

    fun wipe() = load(emptyMap())
}

/**
 * The text "Show text" shows for a recording (§27.2.4): what speech to text saved for it, as Strings, since a screen and
 * the clipboard take only those. They live while "Show text" is open, and are made only while the vault is open.
 * Worker thread; a lock mid-read throws.
 */
object TranscriptText {
    fun load(vault: UnlockedVaultV2, item: ItemV2, now: Long): TranscriptShown {
        val saved = vault.smartEntry(SmartShard.KIND_TRANSCRIPTS, SPEECH_MODEL_ID, item.id, now) ?: return TranscriptShown(emptyList(), read = false)
        val segments = try { TranscriptData.decode(saved) } finally { VaultCrypto.wipe(saved) }
        try {
            check(!vault.isLocked) { "locked" }
            return TranscriptShown(segments.map { TranscriptLine(it.startMs, it.endMs, it.text.decodeToString()) }, read = true)
        } finally {
            segments.forEach { it.wipe() }
        }
    }

    /** "Copy all": every line, one per line, at most [MAX_COPY_CHARS] characters; [cut] when that was not all. */
    fun all(lines: List<TranscriptLine>): Pair<String, Boolean> {
        val whole = lines.joinToString("\n") { it.text }
        return if (whole.length <= MAX_COPY_CHARS) whole to false else whole.take(MAX_COPY_CHARS) to true
    }

    const val MAX_COPY_CHARS = 128 * 1024
}

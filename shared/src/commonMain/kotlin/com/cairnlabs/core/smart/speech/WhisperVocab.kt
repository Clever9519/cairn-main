package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Whisper base.en's tokens as bytes (speech to text): what each token id writes, for turning the model's output back
 * into UTF-8 with no `String` on the way, and the ids Whisper never lets it write. Made from the model's
 * `tokenizer.json` and `generation_config.json` into `assets/smart/whisper_vocab.bin.gz` (how: that folder's README).
 *
 * The file, after gunzip: the mark `cairn/whisper-vocab/1` and a zero byte, u32 LE count, then for each id from 0 a
 * u8 length and that many bytes (special tokens: 0), then u16 LE count and that many u32 LE suppressed ids.
 */
class WhisperVocab private constructor(private val tokens: Array<ByteArray>, val suppressed: IntArray) {
    val size: Int get() = tokens.size

    /** The bytes [ids] write, special tokens left out. The caller wipes the result. */
    fun bytesOf(ids: IntArray, from: Int = 0, to: Int = ids.size): ByteArray {
        var n = 0
        for (i in from until to) n += tokens.getOrNull(ids[i])?.size ?: 0
        val out = ByteArray(n)
        var at = 0
        for (i in from until to) {
            val t = tokens.getOrNull(ids[i]) ?: continue
            t.copyInto(out, at)
            at += t.size
        }
        return out
    }

    companion object {
        private val MARK = "cairn/whisper-vocab/1".encodeToByteArray() + byteArrayOf(0)

        /** Null for anything that is not a whole vocabulary of [Whisper.VOCAB] tokens. [bytes] stays the caller's. */
        fun parse(bytes: ByteArray): WhisperVocab? {
            if (bytes.size < MARK.size + 4 || MARK.indices.any { bytes[it] != MARK[it] }) return null
            var at = MARK.size
            val count = VaultCrypto.readU32(bytes, at).toInt()
            at += 4
            if (count != Whisper.VOCAB) return null
            val tokens = arrayOfNulls<ByteArray>(count)
            for (i in 0 until count) {
                if (at >= bytes.size) return null
                val n = bytes[at].toInt() and 0xFF
                at++
                if (at + n > bytes.size) return null
                tokens[i] = bytes.copyOfRange(at, at + n)
                at += n
            }
            if (at + 2 > bytes.size) return null
            val s = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
            at += 2
            if (at + 4 * s != bytes.size) return null
            val suppressed = IntArray(s) { VaultCrypto.readU32(bytes, at + 4 * it).toInt() }
            if (suppressed.any { it !in 0 until count }) return null
            @Suppress("UNCHECKED_CAST")
            return WhisperVocab(tokens as Array<ByteArray>, suppressed)
        }
    }
}

/** Whisper base.en's fixed token ids and limits (its `generation_config.json`). */
object Whisper {
    const val VOCAB = 51_864
    const val END = 50_256
    const val START = 50_257
    /** `<|nocaptions|>`: its weight after the start says how likely the window holds no speech. */
    const val NO_SPEECH = 50_361
    const val NO_TIMESTAMPS = 50_362
    /** `<|0.00|>`; the ids from here to the last are times in the window, [TIME_STEP] samples apart, up to 30.00 s. */
    const val TIME_0 = 50_363
    /** 0.02 s of 16 kHz sound: one step of a timestamp. */
    const val TIME_STEP = 320
    /** The first timestamp is at most this many steps in (`max_initial_timestamp`, 1.0 s). */
    const val MAX_FIRST_TIME = 50

    /** At most this many tokens are written for one window (Whisper's own half of its 448). */
    const val MAX_TOKENS = 224
}

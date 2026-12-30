package com.cairnlabs.core.smart.speech

import kotlin.math.exp
import kotlin.math.ln

/**
 * Whisper's two halves on the phone (speech to text): the encoder reads one window's features, the decoder writes the
 * text a token at a time, keeping what it worked out for earlier tokens (its key and value cache) so each step costs
 * one token. The platform holds the cache; common code only feeds tokens and reads the scores.
 */
interface WhisperModels : AutoCloseable {
    /**
     * Encodes one window ([WhisperMel.features]) and starts writing its text. Throws
     * [com.cairnlabs.core.smart.ModelNotLoaded] when the encoder or the decoder would not open. Worker thread.
     */
    fun begin(features: FloatArray): WhisperWindow

    override fun close() {}
}

/** One window being written. [close] lets go of its encoder output and cache. */
interface WhisperWindow : AutoCloseable {
    /**
     * Feeds [tokens]: the whole start the first time, then the last token written each time. Returns the scores of
     * every fed position, [Whisper.VOCAB] each, one position after the other.
     */
    fun feed(tokens: IntArray): FloatArray
}

/**
 * One window's text as token ids, its timestamps among them, how likely it held no speech, and the mean log weight of
 * what was written. [looped]: it began to say one run again and again, and was cut there ([WhisperGreedy.repeats]).
 */
class Decoded(val tokens: IntArray, val noSpeech: Float, val meanLogWeight: Float, val looped: Boolean = false)

/**
 * Greedy decoding with Whisper's own timestamps, as openai/whisper's `decoding.py` does it: start with
 * `<|startoftranscript|>` (English only: base.en has no language token), take the best token each step with the model's
 * suppressed ids, every special token but the end and the timestamps, and what `ApplyTimestampRules` forbids left out
 * ([pick]). Stops at the end, at [Whisper.MAX_TOKENS], when one short run of words repeats ([repeats], timestamps not
 * counted), or when [keepGoing] is false (null then).
 */
object WhisperGreedy {
    private val START = intArrayOf(Whisper.START)

    /** The ids never written: the model's own list and every special token but the end and the timestamps. */
    fun blocked(vocab: WhisperVocab): BooleanArray {
        val out = BooleanArray(Whisper.VOCAB)
        for (i in Whisper.START until Whisper.TIME_0) out[i] = true
        for (i in vocab.suppressed) out[i] = true
        out[Whisper.END] = false
        return out
    }

    fun decode(window: WhisperWindow, blocked: BooleanArray, keepGoing: () -> Boolean): Decoded? {
        val out = IntArray(Whisper.MAX_TOKENS)
        // The words alone, and where each stands in [out]: a loop is said again at new times.
        val words = IntArray(Whisper.MAX_TOKENS)
        val at = IntArray(Whisper.MAX_TOKENS)
        var n = 0
        var said = 0
        var looped = false
        var noSpeech = 0f
        var logSum = 0.0
        var chosen = 0
        val choice = Choice()
        var scores = window.feed(START)
        try {
            noSpeech = weightOf(scores, Whisper.NO_SPEECH)
            while (true) {
                if (!keepGoing()) return null
                pick(scores, out, n, blocked, choice)
                logSum += choice.logWeight
                chosen++
                val best = choice.id
                if (best < 0 || best == Whisper.END) break
                out[n++] = best
                if (best < Whisper.TIME_0) {
                    words[said] = best
                    at[said++] = n - 1
                    val cut = repeats(words, said)
                    if (cut > 0) {
                        // Kept up to the first time round, with the time that closed it if there was one.
                        val end = at[cut - 1] + 1
                        n = if (end < n && out[end] >= Whisper.TIME_0) end + 1 else end
                        looped = true
                        break
                    }
                }
                if (n >= Whisper.MAX_TOKENS) break
                scores.fill(0f)
                scores = window.feed(intArrayOf(best))
            }
        } finally {
            scores.fill(0f)
            words.fill(0)
        }
        val tokens = out.copyOf(n)
        out.fill(0)
        return Decoded(tokens, noSpeech, (logSum / maxOf(1, chosen)).toFloat(), looped)
    }

    /** The token [pick] took (-1: none may be), and its log weight among those it could take. */
    class Choice {
        var id = -1
        var logWeight = 0.0
    }

    /**
     * The next token after [written]'s first [n], from the scores in [s]: Whisper's `ApplyTimestampRules`.
     * - The first is a timestamp, at most [Whisper.MAX_FIRST_TIME].
     * - Timestamps come in pairs (one phrase's end, the next one's start), but for the last before the end: after one
     *   that follows words comes a timestamp or the end, after a pair (or the first) comes no third.
     * - They never go back, and a phrase never ends where it starts.
     * - When all timestamps together weigh more than the best word (or the end), a timestamp is taken.
     */
    fun pick(s: FloatArray, written: IntArray, n: Int, blocked: BooleanArray, into: Choice) {
        val timeLast = n >= 1 && written[n - 1] >= Whisper.TIME_0
        val timeBefore = n < 2 || written[n - 2] >= Whisper.TIME_0
        var last = -1
        for (i in n - 1 downTo 0) if (written[i] >= Whisper.TIME_0) { last = written[i]; break }
        // Words are ids up to the end; timestamps follow the special tokens.
        val wordFrom = if (n == 0) Whisper.TIME_0 else if (timeLast && !timeBefore) Whisper.END else 0
        val timeFrom = when {
            timeLast && timeBefore -> Whisper.VOCAB
            last < 0 -> Whisper.TIME_0
            timeLast -> last
            else -> last + 1
        }
        val timeTo = if (n == 0) Whisper.TIME_0 + Whisper.MAX_FIRST_TIME else Whisper.VOCAB - 1

        var word = -1
        var topWord = Float.NEGATIVE_INFINITY
        for (i in wordFrom until Whisper.TIME_0) if (!blocked[i] && s[i] > topWord) { topWord = s[i]; word = i }
        var time = -1
        var topTime = Float.NEGATIVE_INFINITY
        for (i in timeFrom..timeTo) if (s[i] > topTime) { topTime = s[i]; time = i }
        val times = if (time < 0) Double.NEGATIVE_INFINITY else topTime + ln((timeFrom..timeTo).sumOf { exp((s[it] - topTime).toDouble()) })
        val takeTime = time >= 0 && times > topWord
        into.id = if (takeTime) time else word
        into.logWeight = 0.0
        if (into.id < 0) return
        // Among what is left: a forced timestamp is weighed against the timestamps alone, as in Whisper.
        val top = s[into.id].toDouble()
        var sum = if (time < 0) 0.0 else exp(times - top)
        if (!takeTime) for (i in wordFrom until Whisper.TIME_0) if (!blocked[i]) sum += exp(s[i] - top)
        into.logWeight = -ln(sum)
    }

    /** Over this, a window may be quiet: then it is kept only if what was written is likely enough ([isQuiet]). */
    const val NO_SPEECH = 0.6f

    /** Whisper's `logprob_threshold`: under this mean log weight it does not trust a text and tries again; here it is left out. */
    private const val MADE_UP = -1.0f
    private const val MADE_UP_IN_QUIET = -0.8f

    /**
     * Whether [d] is no speech: Whisper's rules, a little stricter (−0.8, not −1) where it also thinks nobody speaks.
     * Measured 2026-12-25 with these files: over noise, hum and clicks base.en makes words up at −0.97 to −2.9; real
     * speech, also in an echoing room or as loud as the noise around it, was at −0.77 or better.
     */
    fun isQuiet(d: Decoded): Boolean =
        d.tokens.isEmpty() || d.meanLogWeight < MADE_UP || (d.noSpeech > NO_SPEECH && d.meanLogWeight < MADE_UP_IN_QUIET)

    /**
     * When the last tokens are one run of up to 16 tokens said again and again (eight times for a single token, else
     * at least four times and 12 tokens), the length to keep, the first time only; else 0. Greedy decoding can loop on a sound it cannot place.
     */
    fun repeats(t: IntArray, n: Int): Int {
        for (p in 1..16) {
            // At least 12 tokens of repeats for a run of two or more, so a spoken "no, no, no, no" is kept.
            val times = if (p == 1) 8 else maxOf(4, (12 + p - 1) / p)
            if (n < p * times) continue
            var same = true
            for (i in n - p * times until n - p) if (t[i] != t[i + p]) { same = false; break }
            if (same) return n - p * (times - 1)
        }
        return 0
    }

    /** Softmax weight of [id] among the whole vocabulary, in the first row of [s]. */
    private fun weightOf(s: FloatArray, id: Int): Float {
        var top = Float.NEGATIVE_INFINITY
        for (i in 0 until Whisper.VOCAB) if (s[i] > top) top = s[i]
        var sum = 0.0
        for (i in 0 until Whisper.VOCAB) sum += exp((s[i] - top).toDouble())
        return (exp((s[id] - top).toDouble()) / sum).toFloat()
    }
}

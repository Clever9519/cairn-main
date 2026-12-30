package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import kotlin.math.sqrt

/** Some of a window's tokens as one phrase, and its times in samples from the window's start; [end] null: not said. */
class Phrase(val from: Int, val to: Int, val start: Int, val end: Int?)

/**
 * A window's tokens cut at Whisper's timestamps, as openai/whisper's `transcribe.py` does: [whole], the phrases with a
 * start and an end; [rest], the words after the last of them, whose end was not said; and [next], where the next window
 * starts, in samples from this one's start, or null when it starts after this one.
 */
class WindowPhrases(val whole: List<Phrase>, val rest: Phrase?, val next: Int?) {
    companion object {
        fun of(tokens: IntArray): WindowPhrases {
            fun isTime(i: Int) = tokens[i] >= Whisper.TIME_0
            fun time(i: Int) = (tokens[i] - Whisper.TIME_0) * Whisper.TIME_STEP
            val whole = ArrayList<Phrase>()
            var from = 0
            // Two times side by side: one phrase's end and the next one's start.
            for (i in 1 until tokens.size) if (isTime(i - 1) && isTime(i)) {
                if (i - from >= 2) whole += Phrase(from, i, if (isTime(from)) time(from) else 0, time(i - 1))
                from = i
            }
            val pairs = from > 0
            if (from >= tokens.size) return WindowPhrases(whole, null, null)
            val start = if (isTime(from)) time(from) else 0
            val last = tokens.size - 1
            // One time at the very end: nothing was said after it, so the whole window has been read.
            if (last > from && isTime(last)) return WindowPhrases(whole + Phrase(from, tokens.size, start, time(last)), null, null)
            val rest = if (last > from || !isTime(from)) Phrase(from, tokens.size, start, null) else null
            // Whisper reads the unfinished phrase again from the last end; with no pair it takes the window as it is.
            return WindowPhrases(whole, rest, if (pairs) time(from - 1) else null)
        }
    }
}

/**
 * Where a window sounds, in steps of 0.02 s ([Whisper.TIME_STEP]): louder than twice its quietest tenth. Whisper gives
 * poor times next to a long silence (words after ten quiet seconds are said to start at 0) and is a few tenths of a
 * second off elsewhere. So a window starts at its first sound, and a time in a silence, or [REACH] steps from one, is
 * moved to that silence's edge. No words are judged by this.
 */
class Sounding private constructor(private val steps: BooleanArray) {
    /** Where the next window should start instead, just before the first sound, or 0 when it starts soon enough. */
    val lead: Int = (steps.indexOf(true) * Whisper.TIME_STEP - LEAD).let { if (it >= WORTH) it else 0 }

    /** Where the words said to start at sample [at] do: just before the sound after the nearest silence, before [end]. */
    fun startNear(at: Int, end: Int): Int {
        val quiet = silenceNear(at) ?: return at
        val moved = maxOf(quiet.first, quiet.last - NEAR)
        return if (quiet.last < end && quiet.last < steps.size * Whisper.TIME_STEP) moved else at
    }

    /** Where the words said to end at sample [at] do: just after the sound before the nearest silence, after [start]. */
    fun endNear(at: Int, start: Int): Int {
        val quiet = silenceNear(at) ?: return at
        return if (quiet.first > start) minOf(quiet.first + NEAR, quiet.last) else at
    }

    /** The silence that [at] lies in, or the nearest one within [REACH] steps, in samples. */
    private fun silenceNear(at: Int): IntRange? {
        val step = (at / Whisper.TIME_STEP).coerceAtMost(steps.size - 1)
        for (d in 0..REACH) for (i in intArrayOf(step - d, step + d)) {
            if (i !in steps.indices || steps[i]) continue
            var from = i
            while (from > 0 && !steps[from - 1]) from--
            var to = i + 1
            while (to < steps.size && !steps[to]) to++
            if (to - from >= PAUSE) return from * Whisper.TIME_STEP..to * Whisper.TIME_STEP
        }
        return null
    }

    companion object {
        private const val LEAD = WhisperMel.SAMPLE_RATE / 4
        private const val WORTH = WhisperMel.SAMPLE_RATE / 2
        /** How close to a sound its words start and end: 0.1 s, half of the shortest [PAUSE], so that two never cross. */
        private const val NEAR = WhisperMel.SAMPLE_RATE / 10
        private const val PAUSE = 10
        private const val REACH = 20
        /** A sound shorter than this many steps is a click. */
        private const val SHORTEST = 3

        /** For the first [have] samples of [window]; null when nothing in it stands out from the rest. */
        fun of(window: FloatArray, have: Int): Sounding? {
            val n = have / Whisper.TIME_STEP
            if (n == 0) return null
            val levels = FloatArray(n) { SpeechReading.level(window, it * Whisper.TIME_STEP, Whisper.TIME_STEP) }
            val over = maxOf(SpeechReading.SILENT_RMS, 2 * levels.copyOf().apply { sort() }[n / 10])
            val steps = BooleanArray(n) { levels[it] > over }
            var from = 0
            for (i in 0..n) if (i == n || !steps[i]) {
                if (i - from < SHORTEST) steps.fill(false, from, i)
                from = i + 1
            }
            return if (steps.any { it }) Sounding(steps) else null
        }
    }
}

/**
 * Reads a recording's sound with Whisper into phrases with their own times (§27.2.4, "How the app reads"): windows of 30
 * seconds, the next one from the end of the last phrase that was heard whole, as `transcribe.py` does, so that no phrase
 * is cut by a window's edge. At most the first hour. What keeps it moving, whatever the model writes:
 * - every window starts later than the one before it, and at most [EXTRA_WINDOWS] more than twice the windows the sound
 *   read so far fills are read: over that, the next one starts after this one, the unfinished phrase kept;
 * - a window that looped, or that would leave under [TAIL_SAMPLES] of the recording, is not read again either, and so
 *   short a rest is read only when the words before it had no end;
 * - a phrase with no usable time gets the window's own.
 *
 * A window starts just before its first sound, and a phrase's times are moved out of silence ([Sounding]).
 */
object SpeechReading {
    /** An hour of 30-second windows: a longer recording's text is that of its first hour. */
    const val MAX_WINDOWS = 120
    const val EXTRA_WINDOWS = 3

    /** A second. Over so short a rest Whisper makes words up (whisper.cpp stops there too). */
    const val TAIL_SAMPLES = WhisperMel.SAMPLE_RATE

    /** Under this root-mean-square level (about −60 dB) a window is taken as silence and not read. */
    const val SILENT_RMS = 0.001f

    private const val MAX_SAMPLES = MAX_WINDOWS.toLong() * WhisperMel.WINDOW_SAMPLES

    /**
     * Reads [pcm] into [into], in order; false when [keepGoing] ended it. The segments are the caller's to wipe, also
     * after a throw. The caller closes [pcm].
     */
    fun read(models: WhisperModels, vocab: WhisperVocab, blocked: BooleanArray, pcm: PcmSource, into: MutableList<TranscriptSegment>, keepGoing: () -> Boolean): Boolean {
        val window = FloatArray(WhisperMel.WINDOW_SAMPLES)
        try {
            var start = 0L
            var have = 0
            var ended = false
            var read = 0
            // The window before ended in words whose end it did not hear.
            var owed = false
            // This window was already moved to its first sound.
            var moved = false
            while (true) {
                if (!keepGoing()) return false
                if (!ended) {
                    val most = minOf((window.size - have).toLong(), MAX_SAMPLES - start - have).toInt()
                    // A sound that cannot be decoded further keeps what was read so far, so it is not decoded again
                    // at every unlock (review, 2026-12-25). A lock still ends the look.
                    val n = try {
                        fill(pcm, window, have, most)
                    } catch (e: Exception) {
                        if (e is VaultLockedException) throw e
                        0
                    }
                    ended = n < most || start + have + n >= MAX_SAMPLES
                    have += n
                }
                if (have <= 0 || (ended && start > 0 && have < TAIL_SAMPLES && !owed)) return true
                window.fill(0f, have)
                var step = have
                val quiet = silent(window, have)
                val sounding = if (quiet) null else Sounding.of(window, have)
                val lead = if (moved) 0 else sounding?.lead ?: 0
                moved = lead > 0
                if (moved) step = lead else owed = false
                if (!moved && !quiet) {
                    read++
                    val features = WhisperMel.features(window)
                    val decoded = try {
                        models.begin(features).use { WhisperGreedy.decode(it, blocked, keepGoing) }
                    } finally {
                        features.fill(0f)
                    } ?: return false
                    if (!WhisperGreedy.isQuiet(decoded)) {
                        val phrases = WindowPhrases.of(decoded.tokens)
                        val again = phrases.next?.let { sounding?.startNear(it, have) ?: it }?.takeIf {
                            it in 1 until have && !decoded.looped && !(ended && have - it < TAIL_SAMPLES) &&
                                read < 2 * (start / window.size) + EXTRA_WINDOWS
                        }
                        // The unfinished phrase is read again with the next window, or kept when that starts after it.
                        val kept = if (again != null || phrases.rest == null) phrases.whole else phrases.whole + phrases.rest
                        for (p in kept) add(vocab, decoded.tokens, p, sounding, start, have, into)
                        if (again != null) step = again
                        owed = phrases.rest != null
                    }
                    decoded.tokens.fill(0)
                }
                window.copyInto(window, 0, step, have)
                window.fill(0f, have - step, have)
                have -= step
                start += step
                if (ended && have == 0) return true
            }
        } finally {
            window.fill(0f)
        }
    }

    private fun add(vocab: WhisperVocab, tokens: IntArray, p: Phrase, sounding: Sounding?, start: Long, have: Int, into: MutableList<TranscriptSegment>) {
        val text = SpeechPhrases.trim(vocab.bytesOf(tokens, p.from, p.to))
        if (text.isEmpty()) return
        var to = minOf(p.end ?: have, have)
        // A start past the sound (in the silence that fills the window up) is not real: then it is the window's own.
        var from = if (p.start < to) p.start else 0
        if (sounding != null) {
            from = sounding.startNear(from, to)
            to = sounding.endNear(to, from)
        }
        // Never before the end of the phrase before it, whatever the model wrote.
        val before = into.lastOrNull()?.endMs ?: 0L
        val endMs = ms(start + to)
        into += SpeechPhrases.split(text, maxOf(ms(start + from), minOf(before, endMs)), endMs)
    }

    private fun ms(sample: Long) = sample * 1000 / WhisperMel.SAMPLE_RATE

    /** Reads up to [most] samples from [pcm] into [window] at [from]: how many came, fewer only at the sound's end. */
    fun fill(pcm: PcmSource, window: FloatArray, from: Int, most: Int): Int {
        var n = 0
        while (n < most) {
            val k = pcm.read(window, from + n, most - n)
            if (k <= 0) break
            n += k
        }
        return n
    }

    fun silent(window: FloatArray, n: Int): Boolean = n <= 0 || level(window, 0, n) < SILENT_RMS

    /** The root-mean-square level of [n] samples of [window] from [from]. */
    fun level(window: FloatArray, from: Int, n: Int): Float {
        var sum = 0.0
        for (i in from until from + n) sum += window[i].toDouble() * window[i]
        return sqrt(sum / n).toFloat()
    }
}

/** A phrase's text as saved segments: short enough to read, and all of a recording's within what one entry holds. */
object SpeechPhrases {
    /** Over this many bytes (some ten seconds of speech) a phrase is split for reading. */
    const val LONG_BYTES = 160
    private const val SHORTEST_BYTES = 40

    /** [text] without the spaces Whisper puts at its ends; [text] itself is wiped. */
    fun trim(text: ByteArray): ByteArray {
        var from = 0
        var to = text.size
        while (from < to && isSpace(text[from])) from++
        while (to > from && isSpace(text[to - 1])) to--
        val out = text.copyOfRange(from, to)
        VaultCrypto.wipe(text)
        return out
    }

    private fun isSpace(b: Byte) = b == ' '.code.toByte() || b == '\n'.code.toByte() || b == '\t'.code.toByte() || b == '\r'.code.toByte()

    /**
     * [text] (moved in) as one segment from [startMs] to [endMs], or, when over [LONG_BYTES], as pieces cut after a
     * sentence, else after a comma, else at a space, with the time shared out by their length. Text with no space is cut
     * only at [TranscriptData.MAX_TEXT_BYTES], at a character's start.
     */
    fun split(text: ByteArray, startMs: Long, endMs: Long): List<TranscriptSegment> {
        if (text.size <= LONG_BYTES) return listOf(TranscriptSegment(text, startMs, endMs))
        val out = ArrayList<TranscriptSegment>()
        val span = endMs - startMs
        var from = 0
        while (from < text.size) {
            val to = cut(text, from)
            val piece = trim(text.copyOfRange(from, to))
            if (piece.isNotEmpty()) out += TranscriptSegment(piece, startMs + span * from / text.size, startMs + span * to / text.size)
            from = to
        }
        VaultCrypto.wipe(text)
        return out
    }

    /** Where the piece of [text] that starts at [from] ends: the best cut nearest to pieces of one size. */
    private fun cut(text: ByteArray, from: Int): Int {
        val left = text.size - from
        if (left <= LONG_BYTES) return text.size
        val even = from + left / ((left + LONG_BYTES - 1) / LONG_BYTES)
        val last = from + LONG_BYTES
        for (ends in listOf(".?!", ",;:", "")) {
            var best = -1
            for (i in from + SHORTEST_BYTES..last) {
                if (text[i] != ' '.code.toByte() || (ends.isNotEmpty() && text[i - 1].toInt().toChar() !in ends)) continue
                if (best < 0 || kotlin.math.abs(i - even) < kotlin.math.abs(best - even)) best = i
            }
            if (best > 0) return best
        }
        // No space near: as far as one segment goes, at the start of a UTF-8 character (not 10xxxxxx) when there is one.
        var to = last
        while (to < text.size && to - from < TranscriptData.MAX_TEXT_BYTES && text[to] != ' '.code.toByte()) to++
        if (to == text.size || text[to] == ' '.code.toByte()) return to
        while (to > last && (text[to].toInt() and 0xC0) == 0x80) to--
        return if (to > last) to else from + TranscriptData.MAX_TEXT_BYTES
    }

    /**
     * Joins neighbours in [segments] until they fit one entry ([TranscriptData.fits]), short ones first: an hour of
     * unbroken speech has more phrases than that, and its end would be left out. The joined texts are wiped.
     */
    fun fit(segments: MutableList<TranscriptSegment>) {
        var size = LONG_BYTES / 2
        while (!TranscriptData.fits(segments) && size <= TranscriptData.MAX_TEXT_BYTES) {
            var kept = 0
            for (i in 1 until segments.size) {
                val a = segments[kept]
                val b = segments[i]
                if (a.text.size + 1 + b.text.size <= size) {
                    val text = ByteArray(a.text.size + 1 + b.text.size)
                    a.text.copyInto(text)
                    text[a.text.size] = ' '.code.toByte()
                    b.text.copyInto(text, a.text.size + 1)
                    segments[kept] = TranscriptSegment(text, a.startMs, maxOf(a.endMs, b.endMs))
                    a.wipe()
                    b.wipe()
                } else {
                    segments[++kept] = b
                }
            }
            while (segments.size > kept + 1) segments.removeAt(segments.size - 1)
            size += LONG_BYTES / 2
        }
    }
}

/** The recording page's place in what was said (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"). */
object TranscriptPlace {
    /**
     * Which of [lines] (in order, as [TranscriptText.load] gives them) is being said at [positionMs]: the last one that
     * has started, also in the quiet after it; null before the first.
     */
    fun current(lines: List<TranscriptLine>, positionMs: Long): Int? {
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) / 2
            if (lines[mid].startMs <= positionMs) low = mid + 1 else high = mid
        }
        return (low - 1).takeIf { it >= 0 }
    }

    /** Where to play from when the line at [index] is tapped: its start, null when there is no such line. */
    fun seekMs(lines: List<TranscriptLine>, index: Int): Long? = lines.getOrNull(index)?.startMs
}

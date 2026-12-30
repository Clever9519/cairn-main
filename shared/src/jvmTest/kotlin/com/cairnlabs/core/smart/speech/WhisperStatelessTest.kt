package com.cairnlabs.core.smart.speech

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's decoder has no cache (Core ML, 2026-12-25): [StatelessWhisperWindow] keeps the tokens and asks for every
 * fed place. With a fake model whose scores depend only on the tokens up to the place asked (as a causal decoder's do),
 * the shared greedy decoding writes the same tokens through it as through a window that keeps a cache (Android's way).
 */
class WhisperStatelessTest {
    /** Scores that depend only on the tokens up to [last]: a scripted text keyed by how many were written. */
    private fun scoresFor(tokens: IntArray, last: Int, script: IntArray, into: FloatArray, at: Int) {
        into.fill(-10f, at, at + Whisper.VOCAB)
        val written = last // the start is one token
        val next = if (written in script.indices) script[written] else Whisper.END
        into[at + next] = 10f
        // Something every place reads, so a padded place that leaked in would change the scores.
        var sum = 0L
        for (i in 0..last) sum += tokens[i]
        into[at + 7] = (sum % 5).toFloat()
    }

    /** Android's shape: the whole start the first time, then one token, scores for every fed place. */
    private class Cached(private val script: IntArray, private val score: (IntArray, Int, FloatArray, Int) -> Unit) : WhisperWindow {
        private val all = ArrayList<Int>()
        override fun feed(tokens: IntArray): FloatArray {
            val out = FloatArray(tokens.size * Whisper.VOCAB)
            for ((k, t) in tokens.withIndex()) {
                all += t
                score(all.toIntArray(), all.size - 1, out, k * Whisper.VOCAB)
            }
            return out
        }
        override fun close() {}
    }

    private val blocked = BooleanArray(Whisper.VOCAB).also { for (i in Whisper.START until Whisper.VOCAB) it[i] = true; it[Whisper.END] = false }

    @Test
    fun theSameTokensAsADecoderWithACache() {
        // Two phrases with their times, as Whisper writes them: a phrase's end and the next one's start come as a pair.
        val script = intArrayOf(Whisper.TIME_0, 18435, 995, 13, Whisper.TIME_0 + 100, Whisper.TIME_0 + 100, 400, 401, Whisper.TIME_0 + 200)
        val asked = ArrayList<Pair<Int, IntArray>>()
        val window = StatelessWhisperWindow({ tokens, last, into, at ->
            assertEquals(StatelessWhisperWindow.PLACES, tokens.size, "all 224 places every time")
            for (i in last + 1 until tokens.size) assertEquals(0, tokens[i], "padded with zero after the last real token")
            asked += last to tokens.copyOf(last + 1)
            scoresFor(tokens, last, script, into, at)
        })
        val stateless = assertNotNull(WhisperGreedy.decode(window, blocked) { true })
        val cached = assertNotNull(WhisperGreedy.decode(Cached(script) { t, l, o, a -> scoresFor(t, l, script, o, a) }, blocked) { true })
        assertContentEquals(script, stateless.tokens)
        assertContentEquals(cached.tokens, stateless.tokens)
        assertEquals(cached.noSpeech, stateless.noSpeech)
        assertEquals(cached.meanLogWeight, stateless.meanLogWeight)
        // The start's place, then one place per written token, each with the whole list before it.
        assertEquals((0..script.size).toList(), asked.map { it.first })
        assertContentEquals(intArrayOf(Whisper.START), asked[0].second)
        assertContentEquals(intArrayOf(Whisper.START) + script, asked.last().second)
    }

    @Test
    fun theFirstFeedGivesARowForEachStartToken() {
        val window = StatelessWhisperWindow({ _, last, into, at -> into.fill(last.toFloat() + 1, at, at + Whisper.VOCAB) })
        val rows = window.feed(intArrayOf(Whisper.START, Whisper.NO_TIMESTAMPS))
        assertEquals(2 * Whisper.VOCAB, rows.size)
        assertEquals(1f, rows[5])
        assertEquals(2f, rows[Whisper.VOCAB + 5])
        assertEquals(2, window.placed)
    }

    @Test
    fun pastTheLastPlaceOnlyTheEndScoresSoTheTextEnds() {
        // A model that never ends: the window ends it once its 224 places are full.
        var calls = 0
        val window = StatelessWhisperWindow({ _, _, into, at ->
            calls++
            into.fill(-10f, at, at + Whisper.VOCAB)
            into[at + 1000 + calls % 50] = 10f
        })
        val d = assertNotNull(WhisperGreedy.decode(window, blocked) { true })
        assertEquals(Whisper.MAX_TOKENS, d.tokens.size, "223 places of text, and the one their last scores chose: 224 tokens, as on Android")
        assertEquals(StatelessWhisperWindow.PLACES, calls, "never asked past the last place")
        val row = window.feed(intArrayOf(5))
        assertEquals(0f, row[Whisper.END])
        assertTrue((0 until Whisper.VOCAB).all { it == Whisper.END || row[it] == StatelessWhisperWindow.NO_PLACE })
    }

    @Test
    fun closingZeroesTheTokensAndLetsGo() {
        var held: IntArray? = null
        var let = false
        val window = StatelessWhisperWindow({ tokens, _, into, at -> held = tokens; into.fill(0f, at, at + Whisper.VOCAB) }, onClose = { let = true })
        window.feed(intArrayOf(Whisper.START, Whisper.NO_TIMESTAMPS, 345))
        assertTrue(held!!.take(3).all { it != 0 })
        window.close()
        assertTrue(held!!.all { it == 0 }, "the tokens are zeroed")
        assertTrue(let)
        assertEquals(0, window.placed)
    }
}

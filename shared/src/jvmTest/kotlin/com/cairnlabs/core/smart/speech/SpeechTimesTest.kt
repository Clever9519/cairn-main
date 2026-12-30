package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The time of each spoken phrase (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"): Whisper's timestamp rules,
 * the windows that follow them, phrases for reading, and the phrase at a place in the recording. Scores are scripted; the
 * real model was run on a PC (docs/VAULT_FORMAT.md §27.2.4).
 */
class SpeechTimesTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val vocab: WhisperVocab by lazy {
        val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
        val bytes = GZIPInputStream(root.resolve("testvectors/smart-models/whisper_vocab.bin.gz").inputStream()).use { it.readBytes() }
        assertNotNull(WhisperVocab.parse(bytes))
    }
    private val blocked by lazy { WhisperGreedy.blocked(vocab) }

    /** " Hello world." */
    private val hello = intArrayOf(18435, 995, 13)

    private fun t(seconds: Double) = Whisper.TIME_0 + (seconds * 50 + 0.5).toInt()

    // --- Whisper's rules ---

    private fun pick(written: IntArray, vararg scores: Pair<Int, Float>): Int {
        val s = FloatArray(Whisper.VOCAB) { -50f }
        for ((id, v) in scores) s[id] = v
        return WhisperGreedy.Choice().also { WhisperGreedy.pick(s, written, written.size, blocked, it) }.id
    }

    @Test
    fun theFirstTokenIsATimeOfAtMostOneSecond() {
        assertEquals(t(0.4), pick(intArrayOf(), 995 to 9f, Whisper.END to 8f, t(1.02) to 7f, t(0.4) to 1f))
        assertEquals(t(1.0), pick(intArrayOf(), t(1.0) to 1f, t(5.0) to 7f))
    }

    @Test
    fun timesComeInPairsAndNeverGoBack() {
        // After the first time, and after a pair: words, or the end.
        assertEquals(995, pick(intArrayOf(t(0.0)), t(3.0) to 9f, 995 to 1f))
        assertEquals(Whisper.END, pick(intArrayOf(t(0.0), 995, t(3.0), t(3.0)), t(4.0) to 9f, Whisper.END to 1f))
        // After words: a later time, never the same (a phrase has a length).
        assertEquals(t(2.02), pick(intArrayOf(t(2.0), 995), t(1.0) to 9f, t(2.0) to 8f, t(2.02) to 7f, 995 to 1f))
        // After the time that ends words: the next start (the same time or later) or the end, no words.
        assertEquals(t(3.0), pick(intArrayOf(t(0.0), 995, t(3.0)), 995 to 9f, t(2.0) to 8f, t(3.0) to 7f))
        assertEquals(Whisper.END, pick(intArrayOf(t(0.0), 995, t(3.0)), 995 to 9f, t(2.0) to 8f, Whisper.END to 7f, t(5.0) to 1f))
        // What is suppressed is never written.
        assertEquals(995, pick(intArrayOf(t(0.0)), Whisper.NO_TIMESTAMPS to 9f, vocab.suppressed[0] to 8f, 995 to 1f))
        // The last time there is: only the end can follow its words.
        assertEquals(Whisper.END, pick(intArrayOf(t(30.0), 995), t(30.0) to 9f, Whisper.END to 1f))
    }

    @Test
    fun aTimeIsTakenWhenAllTimesTogetherWeighMore() {
        val near = (0 until 10).map { t(3.0) + it to 1f }.toTypedArray()
        assertEquals(995, pick(intArrayOf(t(0.0), 995), 995 to 2f, near[0]), "one time weighs less than the word")
        assertEquals(t(3.0), pick(intArrayOf(t(0.0), 995), 995 to 2f, *near), "ten together weigh more (ln 10 + 1)")
        assertEquals(995, pick(intArrayOf(t(0.0), 995), 995 to 3.5f, *near))
    }

    @Test
    fun aWindowIsCutAtItsTimesAsWhisperCutsIt() {
        fun of(vararg tokens: Int) = WindowPhrases.of(tokens).let { p ->
            Triple(p.whole.map { it.start to it.end }, p.rest?.let { it.start to tokens.copyOfRange(it.from, it.to).toList() }, p.next)
        }
        val s = WhisperMel.SAMPLE_RATE
        // Two phrases and a third cut off by the window's edge: read again from the second one's end.
        assertEquals(
            Triple(listOf(0 to 2 * s, 2 * s to 5 * s), 5 * s to listOf(t(5.0), 7), 5 * s),
            of(t(0.0), 5, t(2.0), t(2.0), 6, t(5.0), t(5.0), 7),
        )
        // A pair at the end and no words after it: from there too.
        assertEquals(Triple(listOf(0 to 2 * s), null, 2 * s), of(t(0.0), 5, t(2.0), t(2.0)))
        // One time at the end: nothing is said after it, and the next window starts after this one.
        assertEquals(Triple(listOf(0 to 2 * s, 3 * s to 5 * s), null, null), of(t(0.0), 5, t(2.0), t(3.0), 6, t(5.0)))
        // No time after the words, or none at all: the window's own.
        assertEquals(Triple(emptyList(), s / 2 to listOf(t(0.5), 5), null), of(t(0.5), 5))
        assertEquals(Triple(emptyList(), 0 to listOf(5, 6), null), of(5, 6))
        assertEquals(Triple(emptyList(), null, null), of(t(0.0)))
        assertEquals(Triple(emptyList(), null, null), of())
    }

    // --- Windows ---

    /** Writes each window's script in turn (the last one again and again), then the end. */
    private inner class Models(private vararg val scripts: IntArray, private val likely: Float = 40f) : WhisperModels {
        var windows = 0
        override fun begin(features: FloatArray): WhisperWindow {
            val script = scripts[minOf(windows++, scripts.size - 1)]
            return object : WhisperWindow {
                var step = 0
                override fun feed(tokens: IntArray) = FloatArray(tokens.size * Whisper.VOCAB).also {
                    it[script.getOrNull(step++) ?: Whisper.END] = likely
                }
                override fun close() {}
            }
        }
    }

    /** [seconds] of a tone, silent (or a faint hiss) where [quiet] says. */
    private class Sound(seconds: Double, private val quiet: (Double) -> Boolean = { false }) : PcmSource {
        private val total = (seconds * WhisperMel.SAMPLE_RATE).toLong()
        var at = 0L
        override fun read(into: FloatArray, offset: Int, length: Int): Int {
            val n = minOf(length.toLong(), total - at, 5000L).toInt()
            for (i in 0 until n) {
                val s = (at + i).toDouble() / WhisperMel.SAMPLE_RATE
                into[offset + i] = if (quiet(s)) (if ((at + i) % 2 == 0L) 0.002f else -0.002f) else (0.3 * sin(2 * PI * 300 * s)).toFloat()
            }
            at += n
            return n
        }
        override fun close() {}
    }

    private fun read(models: WhisperModels, pcm: PcmSource, keepGoing: () -> Boolean = { true }): List<Triple<Long, Long, String>>? {
        val out = ArrayList<TranscriptSegment>()
        if (!SpeechReading.read(models, vocab, blocked, pcm, out, keepGoing)) return null
        // What is saved is what was read: in order, within the sound.
        assertEquals(out.size, TranscriptData.decode(TranscriptData.encode(out)).size)
        return out.map { Triple(it.startMs, it.endMs, it.text.decodeToString()) }
    }

    @Test
    fun theNextWindowStartsWhereTheLastWholePhraseEnds() {
        // 50 s: the second phrase is cut off by the first window's edge and read whole in the next one, from 20 s.
        val models = Models(
            intArrayOf(t(0.0)) + hello + t(20.0) + t(20.0) + 995,
            intArrayOf(t(0.0)) + 995 + t(12.5) + t(14.0) + hello + t(30.0),
        )
        val text = "Hello world."
        assertEquals(listOf(Triple(0L, 20_000L, text), Triple(20_000L, 32_500L, "world"), Triple(34_000L, 50_000L, text)), read(models, Sound(50.0)))
        assertEquals(2, models.windows)
    }

    @Test
    fun withNoTimesAPhraseHasItsWindows() {
        val models = Models(hello.let { intArrayOf(t(0.0)) + it })
        assertEquals(listOf(0L to 30_000L, 30_000L to 45_000L), read(models, Sound(45.0))!!.map { it.first to it.second })
        // Times after the sound's end, in the silence that fills the window up: within the sound, and the words are kept.
        val late = Models(intArrayOf(t(0.0)) + 995 + t(3.0) + t(9.0) + hello + t(12.0))
        assertEquals(listOf(Triple(0L, 3_000L, "world"), Triple(3_000L, 5_000L, "Hello world.")), read(late, Sound(5.0)))
    }

    @Test
    fun aModelThatHardlyMovesOnCannotHoldTheReadingUp() {
        // Every window: a phrase of 0.02 s, then words cut off. By Whisper's rule alone an hour would be 180,000 windows.
        val stuck = Models(intArrayOf(t(0.0)) + 995 + t(0.02) + t(0.02) + hello)
        val all = assertNotNull(read(stuck, Sound(4000.0)))
        assertTrue(stuck.windows <= 2 * SpeechReading.MAX_WINDOWS + SpeechReading.EXTRA_WINDOWS, "${stuck.windows} windows")
        assertTrue(all.size <= TranscriptData.MAX_SEGMENTS && all.last().second == 3_600_000L, "an hour is the most")
        assertTrue(all.zipWithNext().all { (a, b) -> a.first <= b.first && a.first <= a.second })
        // The same time again at the very end leaves nothing to read.
        val end = Models(intArrayOf(t(0.0)) + hello + t(29.6) + t(29.6))
        assertEquals(1, read(end, Sound(30.0))!!.size)
        assertEquals(1, end.windows, "the last 0.4 s, after a whole phrase, are not a window")
        val more = Models(intArrayOf(t(0.0)) + hello + t(29.6) + t(29.6) + 995, intArrayOf(t(0.0)) + 995)
        assertEquals(listOf("Hello world.", "world"), read(more, Sound(30.0))!!.map { it.third }, "words with no end there are read again")
    }

    @Test
    fun aLoopIsCutAlsoWithNewTimesEachTimeAndTheWindowIsNotReadAgain() {
        val loop = intArrayOf(t(0.0)) + 995 + t(1.0) + (0 until 8).flatMap { listOf(t(1.0 + it)) + hello.toList() + t(2.0 + it) }
        val models = Models(loop, intArrayOf(t(0.0)) + 995 + t(2.0))
        assertEquals(
            listOf(Triple(0L, 1_000L, "world"), Triple(1_000L, 2_000L, "Hello world."), Triple(30_000L, 32_000L, "world")),
            read(models, Sound(40.0)),
        )
        assertEquals(2, models.windows)
    }

    @Test
    fun aLockStopsWithinAWindowAndBetweenThem() {
        var asked = 0
        val models = Models(intArrayOf(t(0.0)) + hello + t(30.0))
        assertNull(read(models, Sound(60.0)) { ++asked < 4 }, "in the first window")
        assertEquals(1, models.windows)
        asked = 0
        assertNull(read(Models(intArrayOf(t(0.0)) + hello + t(30.0)), Sound(60.0)) { ++asked < 8 })
        // While it only moves through quiet parts too.
        asked = 0
        assertNull(read(Models(hello), Sound(60.0) { it < 20 }) { ++asked < 2 })
    }

    @Test
    fun wordsAfterASilenceStartWhereTheSoundDoes() {
        // 12 s of hiss, then sound: the window starts at the sound, so the model's 0.00 is 11.75 s.
        val models = Models(intArrayOf(t(0.0)) + hello + t(8.0))
        val (start, end, text) = read(models, Sound(20.0) { it < 12 })!!.single()
        assertEquals("Hello world.", text)
        assertTrue(start in 11_700..12_000 && end in 19_000..20_000, "$start to $end")
        assertEquals(1, models.windows, "and the silence costs no window")
        // Within a window: a phrase said to start in a long silence starts at the next sound, and one ends at its own.
        val two = Models(intArrayOf(t(0.0)) + 995 + t(9.0) + t(9.0) + hello + t(20.0))
        val got = read(two, Sound(20.0) { it in 5.0..12.0 })!!
        assertTrue(got[0].second in 5_000..5_200 && got[1].first in 11_800..12_000, "$got")
    }

    @Test
    fun wordsTheModelHardlyBelievesAreLeftOut() {
        assertEquals(1, read(Models(hello), Sound(5.0))!!.size)
        assertEquals(emptyList(), read(Models(hello, likely = 2f), Sound(5.0)), "made up over noise")
    }

    // --- Phrases for reading ---

    @Test
    fun aLongPhraseIsSplitAtSentencesThenCommasThenSpaces() {
        fun split(s: String) = SpeechPhrases.split(s.encodeToByteArray(), 10_000, 20_000)
        fun texts(s: String) = split(s).map { it.text.decodeToString() }
        val a = "This is the first sentence, and it says a little about the day we had"
        val b = "Then we went home and slept, as everybody does after a long walk in the hills"
        assertEquals(1, split("$a. $b.").size, "150 characters are read at once")
        assertEquals(listOf("$a.", "$b. Yes, we did!"), texts("$a. $b. Yes, we did!"))
        val c = "as everybody does after a long walk in the hills"
        assertEquals(listOf("$b, Then we went home and slept,", "$c, $b"), texts("$b, $b, $b"), "no sentence ends: after the comma nearest the middle")
        val plain = (1..60).joinToString(" ") { "word$it" }
        val pieces = split(plain)
        assertEquals(plain, pieces.joinToString(" ") { it.text.decodeToString() }, "no word is lost or cut")
        assertTrue(pieces.all { it.text.size in 60..SpeechPhrases.LONG_BYTES }, "pieces of about one size")
        assertEquals(10_000L to 20_000L, pieces.first().startMs to pieces.last().endMs)
        assertTrue(pieces.zipWithNext().all { (x, y) -> x.endMs == y.startMs && x.startMs < x.endMs })
        // No spaces at all: cut only at the limit of a segment, between characters.
        val solid = texts("é".repeat(1200))
        assertTrue(solid.size >= 3 && solid.joinToString("") == "é".repeat(1200))
    }

    @Test
    fun anHourOfFastSpeechFitsWholeWithItsPhrasesJoined() {
        val list = MutableList(1800) { TranscriptSegment("phrase number ${it + 1000} here.".encodeToByteArray(), it * 2000L, it * 2000L + 1900) }
        val whole = list.joinToString(" ") { it.text.decodeToString() }
        assertFalse(TranscriptData.fits(list))
        SpeechPhrases.fit(list)
        assertTrue(TranscriptData.fits(list) && list.size > 500, "${list.size} left")
        val back = TranscriptData.decode(TranscriptData.encode(list))
        assertEquals(whole, back.joinToString(" ") { it.text.decodeToString() })
        assertEquals(0L to 3_599_900L, back.first().startMs to back.last().endMs)
        // Too many for one entry, though short.
        val many = MutableList(2500) { TranscriptSegment("no".encodeToByteArray(), it * 1000L, it * 1000L + 500) }
        SpeechPhrases.fit(many)
        assertTrue(many.size <= TranscriptData.MAX_SEGMENTS)
        // What fits is left as it is.
        val few = MutableList(3) { TranscriptSegment("no".encodeToByteArray(), it * 1000L, it * 1000L + 500) }
        SpeechPhrases.fit(few)
        assertEquals(3, few.size)
    }

    // --- The recording page ---

    @Test
    fun thePhraseBeingSpokenAndWhereATapPlaysFrom() {
        val lines = listOf(TranscriptLine(500, 2_000, "a"), TranscriptLine(2_000, 4_000, "b"), TranscriptLine(9_000, 12_000, "c"))
        assertNull(TranscriptPlace.current(lines, 0), "none before the first")
        assertNull(TranscriptPlace.current(lines, 499))
        assertEquals(listOf(0, 0, 1, 1, 1, 2, 2), listOf(500L, 1_999, 2_000, 4_000, 8_999, 9_000, 99_000).map { TranscriptPlace.current(lines, it) })
        assertNull(TranscriptPlace.current(emptyList(), 5))
        for (i in lines.indices) assertEquals(i, TranscriptPlace.current(lines, TranscriptPlace.seekMs(lines, i)!!), "a tapped phrase is the one marked")
        assertNull(TranscriptPlace.seekMs(lines, 3))
        assertNull(TranscriptPlace.seekMs(lines, -1))
    }
}

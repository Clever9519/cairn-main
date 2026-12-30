package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.smartEntries
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.ModelNotLoaded
import com.cairnlabs.core.smart.SmartIndexer
import com.cairnlabs.core.smart.SmartLook
import com.cairnlabs.core.smart.smartFile
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Speech to text (Owner 2026-12-25): tokens to text, greedy decoding, windows and segments, the switch and search. */
class SpeechTest {
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val vocab: WhisperVocab by lazy {
        val bytes = GZIPInputStream(root.resolve("testvectors/smart-models/whisper_vocab.bin.gz").inputStream()).use { it.readBytes() }
        assertNotNull(WhisperVocab.parse(bytes))
    }

    @Test
    fun tokensBecomeTheTokenizersOwnText() {
        // Ids and text from Hugging Face's WhisperTokenizer for base.en (testvectors/smart-speech/tokens.txt).
        val lines = File(root, "testvectors/smart-speech/tokens.txt").readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        for (line in lines) {
            val (ids, text) = line.split('\t', limit = 2)
            val got = vocab.bytesOf(ids.split(' ').map(String::toInt).toIntArray())
            assertContentEquals(text.encodeToByteArray(), got, text)
        }
        // Special tokens write nothing.
        assertEquals(0, vocab.bytesOf(intArrayOf(Whisper.START, Whisper.NO_TIMESTAMPS, Whisper.END)).size)
    }

    @Test
    fun theVocabularyIsCheckedWhole() {
        assertEquals(Whisper.VOCAB, vocab.size)
        assertEquals(90, vocab.suppressed.size, "generation_config's suppress_tokens")
        val blocked = WhisperGreedy.blocked(vocab)
        assertFalse(blocked[Whisper.END])
        assertTrue(blocked[Whisper.START] && blocked[Whisper.NO_TIMESTAMPS] && blocked[Whisper.NO_SPEECH])
        assertTrue((Whisper.TIME_0 until Whisper.VOCAB).none { blocked[it] }, "times are written")
        assertEquals(1501, Whisper.VOCAB - Whisper.TIME_0, "0.00 to 30.00 s")
        assertEquals(0, vocab.bytesOf(IntArray(1501) { Whisper.TIME_0 + it }).size, "and say nothing")
        assertTrue(vocab.suppressed.all { blocked[it] })
        assertNull(WhisperVocab.parse(ByteArray(10)))
        val good = GZIPInputStream(root.resolve("testvectors/smart-models/whisper_vocab.bin.gz").inputStream()).use { it.readBytes() }
        assertNull(WhisperVocab.parse(good.copyOf(good.size - 1)), "cut short")
    }

    /** A decoder that writes [words] (with times or without), then the end; the no-speech weight comes from [quiet]. */
    private class Scripted(words: IntArray, private val quiet: Boolean = false, private val fed: MutableList<IntArray> = ArrayList()) : WhisperWindow {
        /** A quiet window's tokens are barely above the rest, as over silence. */
        private val score = if (quiet) 2f else 40f
        private val script = if ((words.firstOrNull() ?: 0) >= Whisper.TIME_0) words else intArrayOf(Whisper.TIME_0) + words
        private var step = 0
        var closed = false

        override fun feed(tokens: IntArray): FloatArray {
            fed += tokens
            val out = FloatArray(tokens.size * Whisper.VOCAB)
            if (step == 0) out[Whisper.NO_SPEECH] = if (quiet) 70f else -30f
            val last = (tokens.size - 1) * Whisper.VOCAB
            // A word and the end score high at first: neither may come before a time.
            if (step == 0) {
                out[last + 995] = 50f
                out[last + Whisper.END] = 49f
            }
            out[last + (script.getOrNull(step) ?: Whisper.END)] = score
            // A suppressed token scores highest of all, and is never taken.
            out[last + Whisper.NO_TIMESTAMPS] = 60f
            step++
            return out
        }

        override fun close() {
            closed = true
        }

        val feeds: List<IntArray> get() = fed
    }

    @Test
    fun greedyDecodingStartsRightAndStopsAtTheEnd() {
        val window = Scripted(intArrayOf(18435, 995, 13))
        val d = assertNotNull(WhisperGreedy.decode(window, WhisperGreedy.blocked(vocab)) { true })
        assertContentEquals(intArrayOf(Whisper.TIME_0, 18435, 995, 13), d.tokens)
        assertContentEquals(intArrayOf(Whisper.START), window.feeds.first(), "the start alone: with timestamps")
        assertTrue(window.feeds.drop(1).all { it.size == 1 }, "then one token a step, with the cache")
        assertContentEquals(" Hello world.".encodeToByteArray(), vocab.bytesOf(d.tokens))
        assertFalse(WhisperGreedy.isQuiet(d))
        assertNull(WhisperGreedy.decode(Scripted(intArrayOf(1, 2)), WhisperGreedy.blocked(vocab)) { false }, "a lock stops it")
    }

    @Test
    fun aQuietWindowGivesNoText() {
        val d = assertNotNull(WhisperGreedy.decode(Scripted(intArrayOf(345), quiet = true), WhisperGreedy.blocked(vocab)) { true })
        assertTrue(d.noSpeech > 0.99f)
        assertTrue(d.meanLogWeight < -0.8f, "${d.meanLogWeight}")
        assertTrue(WhisperGreedy.isQuiet(d))
    }

    @Test
    fun aLoopIsCut() {
        val t = IntArray(30)
        var n = 0
        for (x in listOf(5, 6, 7, 8, 7, 8, 7, 8, 7)) t[n++] = x
        assertEquals(0, WhisperGreedy.repeats(t, n))
        t[n++] = 8
        assertEquals(0, WhisperGreedy.repeats(t, n), "7 8 said four times is speech (\"no, no, no, no\")")
        for (x in listOf(7, 8, 7, 8)) t[n++] = x
        assertEquals(4, WhisperGreedy.repeats(t, n), "7 8 said six times keeps the first")
        val same = IntArray(8) { 9 }
        assertEquals(1, WhisperGreedy.repeats(same, 8))
        assertEquals(0, WhisperGreedy.repeats(same, 7))
    }

    @Test
    fun textOfOnlyContinuationBytesStillSplits() {
        val odd = ByteArray(TranscriptData.MAX_TEXT_BYTES * 2 + 5) { 0x80.toByte() }
        val pieces = SpeechPhrases.split(odd, 0, 1_000)
        assertTrue(pieces.isNotEmpty() && pieces.all { it.text.size <= TranscriptData.MAX_TEXT_BYTES })
    }

    @Test
    fun longTextIsSplitAtSpacesWithTheTimeShared() {
        val words = (0 until 300).joinToString(" ") { "word$it" }.encodeToByteArray()
        val pieces = SpeechPhrases.split(words, 30_000, 60_000)
        assertTrue(pieces.size >= 2 && pieces.all { it.text.size in 1..TranscriptData.MAX_TEXT_BYTES })
        assertEquals(30_000, pieces.first().startMs)
        assertEquals(60_000, pieces.last().endMs)
        assertTrue(pieces.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
        assertTrue(pieces.all { it.text.first() != ' '.code.toByte() && it.text.last() != ' '.code.toByte() })
        val short = SpeechPhrases.split(" hi ".encodeToByteArray().let(SpeechPhrases::trim), 0, 1000)
        assertContentEquals("hi".encodeToByteArray(), short.single().text)
    }

    /** Sound for the model: [seconds] of a tone. */
    private class Tone(seconds: Int) : PcmSource {
        private val total = seconds.toLong() * WhisperMel.SAMPLE_RATE
        var at = 0L
        var closed = false

        override fun read(into: FloatArray, offset: Int, length: Int): Int {
            val n = minOf(length.toLong(), total - at).toInt()
            for (i in 0 until n) {
                val s = at + i
                into[offset + i] = (0.3 * sin(2 * PI * 300 * s / 16000.0)).toFloat()
            }
            at += n
            return n
        }

        override fun close() {
            closed = true
        }
    }

    private class Models(private val script: IntArray) : WhisperModels {
        var windows = 0
        var closed = false
        override fun begin(features: FloatArray): WhisperWindow {
            assertEquals(WhisperMel.N_MELS * WhisperMel.FRAMES, features.size)
            windows++
            return Scripted(script)
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun aRecordingIsReadInWindowsWithTheirTimes() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1, durationMs = 70_000), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        // 70 s, silent from 30 s to 60 s: two windows read, the silent one skipped unread.
        var tones = 0
        val models = Models(intArrayOf(Whisper.TIME_0, 18435, 995, 13, Whisper.TIME_0 + 1500))
        val model = SpeechModel({ models }, { vocab }, { _ -> tones++; QuietMiddle() })
        assertFalse(model.wants(ItemV2(item.id, item.thumbId, ItemV2.MEDIA_VIDEO, "video/mp4", 1, 1, 1)), "a video's sound is left")
        assertTrue(model.wants(item))
        val data = assertIs<SmartLook.Found>(model.look(v.smartFile(item)!!) { true }).data
        val segments = TranscriptData.decode(data)
        assertEquals(listOf(0L to 30_000L, 60_000L to 70_000L), segments.map { it.startMs to it.endMs })
        assertTrue(segments.all { it.text.contentEquals("Hello world.".encodeToByteArray()) })
        assertEquals(2, models.windows, "the silent window is not encoded")
        model.close()
        assertTrue(models.closed, "closed at the lock")
        assertEquals(1, tones)
    }

    /** 70 s: a tone, then 30 s of silence, then 10 s of tone. */
    private class QuietMiddle : PcmSource {
        private val total = 70L * WhisperMel.SAMPLE_RATE
        private var at = 0L
        override fun read(into: FloatArray, offset: Int, length: Int): Int {
            val n = minOf(length.toLong(), total - at).toInt()
            for (i in 0 until n) {
                val s = at + i
                val sec = s / WhisperMel.SAMPLE_RATE
                into[offset + i] = if (sec in 30 until 60) 0f else (0.3 * sin(2 * PI * 300 * s / 16000.0)).toFloat()
            }
            at += n
            return n
        }
        override fun close() {}
    }

    @Test
    fun aLockBetweenWindowsKeepsNothingAndAnHourIsTheMost() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        var asked = 0
        val tone = Tone(90)
        val model = SpeechModel({ Models(intArrayOf(345)) }, { vocab }, { _ -> tone })
        assertEquals(SmartLook.Stopped, model.look(v.smartFile(item)!!) { ++asked < 3 }, "stopped: tried again later")
        assertTrue(tone.closed, "the sound is let go of")
        // Endless silence: read for an hour, then it stops; nothing said.
        val endless = object : PcmSource {
            var read = 0L
            override fun read(into: FloatArray, offset: Int, length: Int): Int { into.fill(0f, offset, offset + length); read += length; return length }
            override fun close() {}
        }
        val m2 = SpeechModel({ Models(intArrayOf(345)) }, { vocab }, { _ -> endless })
        assertEquals(0, assertIs<SmartLook.Found>(m2.look(v.smartFile(item)!!) { true }).data.size, "looked, nothing said")
        assertEquals(SpeechReading.MAX_WINDOWS.toLong() * WhisperMel.WINDOW_SAMPLES, endless.read)
    }

    @Test
    fun withoutModelsNothingIsRead() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        var opened = false
        val model = SpeechModel({ null }, { vocab }, { _ -> opened = true; Tone(5) })
        assertEquals(SmartLook.NoModel, model.look(v.smartFile(item)!!) { true })
        assertFalse(opened)
    }

    @Test
    fun aFailedLoadIsNoModelNotABadRecordingAndIsTriedAgainAfterClose() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        val file = v.smartFile(item)!!
        var bad = true
        var loads = 0
        val model = SpeechModel(
            {
                loads++
                object : WhisperModels {
                    // The networks open lazily, on the first window, as on Android.
                    override fun begin(features: FloatArray): WhisperWindow = if (bad) throw ModelNotLoaded() else Scripted(intArrayOf(345))
                }
            },
            { vocab }, { _ -> Tone(5) },
        )
        assertEquals(SmartLook.NoModel, model.look(file) { true })
        assertEquals(SmartLook.NoModel, model.look(file) { true })
        assertEquals(1, loads, "not loaded again for each recording")
        bad = false
        assertEquals(SmartLook.NoModel, model.look(file) { true }, "still this unlock")
        model.close()
        assertIs<SmartLook.Found>(model.look(file) { true }, "after the lock, tried again")
        // A sound this phone cannot decode is the recording's fault, not the model's.
        assertEquals(SmartLook.Unreadable, SpeechModel({ Models(intArrayOf(345)) }, { vocab }, { _ -> null }).look(file) { true })
    }

    @Test
    fun theNetworksRestWhenNoRecordingIsLeftAndComeBack() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        val made = ArrayList<Models>()
        var vocabs = 0
        val model = SpeechModel({ Models(intArrayOf(345)).also { made += it } }, { vocabs++; vocab }, { _ -> Tone(5) })
        assertIs<SmartLook.Found>(model.look(v.smartFile(item)!!) { true })
        model.rest()
        assertTrue(made.single().closed)
        assertIs<SmartLook.Found>(model.look(v.smartFile(item)!!) { true })
        assertEquals(2, made.size)
        assertEquals(1, vocabs, "the token bytes stay")
    }

    @Test
    fun theShortestRecordingIsReadFirst() {
        fun audio(n: Int, ms: Long, bytes: Long) = ItemV2(ObjectId.of(ByteArray(16) { n.toByte() }), ObjectId.of(ByteArray(16) { (n + 100).toByte() }), ItemV2.MEDIA_AUDIO, "audio/aac", bytes, 1, 1, durationMs = ms)
        val long = audio(1, 3_600_000, 10)
        val short = audio(2, 5_000, 9_000_000)
        // No length known: 960,000 bytes are taken as a minute.
        val unknown = audio(3, 0, 960_000)
        val same = audio(4, 5_000, 1)
        val model = SpeechModel({ null }, { null }, { _ -> null })
        assertEquals(listOf(short, same, unknown, long), model.inOrder(listOf(long, short, unknown, same)), "newest first among equals")
        assertEquals(listOf(long, short), com.cairnlabs.core.smart.NeedsModels(com.cairnlabs.core.smart.colour.ColourModel({ _, _ -> null })) { true }.inOrder(listOf(long, short)), "the others keep newest first")
        assertEquals(listOf(short, long), com.cairnlabs.core.smart.NeedsModels(model) { true }.inOrder(listOf(long, short)))
    }

    @Test
    fun resamplingKeepsTheToneAndTheLength() {
        for (rate in listOf(48_000, 44_100, 8_000, 16_000)) {
            val r = Resampler(rate)
            val seconds = 2
            val input = FloatArray(rate * seconds) { (0.5 * sin(2 * PI * 1000 * it / rate)).toFloat() }
            val out = FloatArray(16_000 * seconds + 100)
            var n = 0
            // In pieces, as a decoder gives them.
            var at = 0
            while (at < input.size) {
                val k = minOf(1024, input.size - at)
                r.push(input, at, k)
                at += k
                n += r.take(out, n, out.size - n)
            }
            r.finish()
            while (true) {
                val k = r.take(out, n, out.size - n)
                if (k == 0) break
                n += k
            }
            assertTrue(abs(n - 16_000 * seconds) <= 2, "$rate: $n samples")
            // The 1 kHz tone at 16 kHz: correlate the middle with a sine and a cosine.
            var s = 0.0
            var c = 0.0
            for (i in 4000 until 28000) {
                s += out[i] * sin(2 * PI * 1000 * i / 16000)
                c += out[i] * kotlin.math.cos(2 * PI * 1000 * i / 16000)
            }
            val amplitude = 2 * sqrt(s * s + c * c) / 24000
            assertTrue(abs(amplitude - 0.5) < 0.02, "$rate: amplitude $amplitude")
        }
        // 7 kHz at 48 kHz is kept; 12 kHz, over the new Nyquist, is taken out instead of folding back to 4 kHz.
        val r = Resampler(48_000)
        val high = FloatArray(48_000) { (0.5 * sin(2 * PI * 12_000 * it / 48_000.0)).toFloat() }
        r.push(high, 0, high.size)
        r.finish()
        val out = FloatArray(17_000)
        var n = 0
        while (true) { val k = r.take(out, n, out.size - n); if (k == 0) break; n += k }
        val rms = sqrt((2000 until 14000).sumOf { out[it].toDouble() * out[it] } / 12000)
        assertTrue(rms < 0.01, "aliased level $rms")
    }

    @Test
    fun theSwitchKeepsTranscriptsAndSearchFindsARecordingByItsWords() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val item = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1, originalName = "Memo.aac"), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        val data = TranscriptData.encode(listOf(TranscriptSegment("Call the bank about the mortgage".encodeToByteArray(), 0, 30_000)))
        val kind = SmartShard.KIND_TRANSCRIPTS
        assertFalse(v.speechOn)
        assertEquals(0, v.addSmartEntries(kind, SPEECH_MODEL_ID, listOf(SmartEntry(item.id, data.copyOf()))), "off: not kept")
        v.setSpeechOn(true)
        assertEquals(1, v.addSmartEntries(kind, SPEECH_MODEL_ID, listOf(SmartEntry(item.id, data.copyOf()))))
        val words = TranscriptWords()
        val entries = v.smartEntries(kind, SPEECH_MODEL_ID, 2)
        words.load(entries)
        entries.values.forEach(VaultCrypto::wipe)
        val shown = TranscriptText.load(v, item, 2)
        assertTrue(shown.read)
        assertEquals("Call the bank about the mortgage", shown.lines.single().text)
        try {
            ItemSearch.otherWords = listOf(words)
            val live = v.manifest.items.single()
            assertTrue(ItemSearch.matches(live, ItemSearch.terms("MORTGAGE bank")))
            assertFalse(ItemSearch.matches(live, ItemSearch.terms("mortgage loan")))
            assertEquals(1, ItemSearch.counts(v.manifest.items, ItemSearch.terms("mortgage")) { "" }[com.cairnlabs.core.ui.VaultTab.AUDIO])
        } finally {
            ItemSearch.otherWords = emptyList()
        }
        words.wipe()
        assertTrue(words.isEmpty)
        // Off keeps the transcript and shows none.
        v.setSpeechOn(false)
        assertFalse(TranscriptText.load(v, item, 2).read)
    }

    @Test
    fun theIndexerReadsOnlyRecordingsWhileOn() = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val audio = v.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/aac", 1, 1), TestVaultsV2.source(TestVaultsV2.content(500, 1)), null)
        v.addItem(TestVaultsV2.photo(2), TestVaultsV2.source(TestVaultsV2.content(500, 2)), null)
        val opened = ArrayList<Pair<Long, Long>>()
        val model = SpeechModel({ Models(intArrayOf(18435, 995, 13)) }, { vocab }, { file -> opened += file.mediaType to file.size; Tone(3) })
        SmartIndexer(v, listOf(model), { it() }, { 2 }).start()
        assertTrue(opened.isEmpty(), "off: nothing read")
        v.setSpeechOn(true)
        SmartIndexer(v, listOf(model), { it() }, { 2 }).start()
        assertEquals(listOf(ItemV2.MEDIA_AUDIO to 500L), opened)
        assertEquals(setOf(audio.id), v.smartIndexed(SmartShard.KIND_TRANSCRIPTS, SPEECH_MODEL_ID))
    }
}

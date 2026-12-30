package com.cairnlabs.core.smart.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.zip.GZIPInputStream

/**
 * Whisper base.en (OpenAI, MIT; onnx-community's int8 export) on ONNX Runtime, on the CPU, downloaded once when speech to
 * text is turned on (Owner 2026-12-25, [com.cairnlabs.core.smart.ModelList]), each opened from its checked file in the
 * app's private `noBackupFilesDir/models` ([com.cairnlabs.core.smart.ModelFiles]) rather than read whole into the heap. Telemetry is off before any
 * session (rule 3). Two threads, as photo search: a recording is
 * read after it was made, so a few seconds more cost nothing, and more threads only heat the phone. The sessions are
 * made on the first window and let go of when no recording is left to read and at the lock ([close]).
 *
 * The decoder is the merged export: one graph with and without the cache, picked by `use_cache_branch`. The first step
 * feeds the start tokens with placeholder caches of length one (the branch without the cache never reads them); each
 * later step feeds one token, the decoder's own cache from the step before and the encoder's from the first step, and
 * asks only for the scores and the decoder's cache.
 */
class AndroidWhisperModels private constructor(
    private val env: OrtEnvironment,
    private val encoderFile: com.cairnlabs.core.smart.ModelFiles.Copy,
    private val decoderFile: com.cairnlabs.core.smart.ModelFiles.Copy,
    private val threads: Int,
) : WhisperModels {
    private var encoder: OrtSession? = null
    private var decoder: OrtSession? = null
    private var placeholders: Map<String, OnnxTensor>? = null
    private var withCache: OnnxTensor? = null
    private var withoutCache: OnnxTensor? = null

    /** A session from [file]'s copy; a copy it cannot be made from is copied again once ([com.cairnlabs.core.smart.ModelFiles.Copy.open]). */
    private fun session(file: com.cairnlabs.core.smart.ModelFiles.Copy): OrtSession {
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
        }
        try {
            return file.open { path -> env.createSession(path, options) }
        } catch (e: Throwable) {
            // The file, not what was being read, is at fault: the loop then leaves this model until the next unlock.
            throw com.cairnlabs.core.smart.ModelNotLoaded(e)
        } finally {
            options.close()
        }
    }

    @Synchronized
    override fun begin(features: FloatArray): WhisperWindow {
        val enc = encoder ?: session(encoderFile).also { encoder = it }
        val dec = decoder ?: session(decoderFile).also { decoder = it }
        val names = dec.inputNames.filter { it.startsWith(PAST) }
        val holders = placeholders ?: names.associateWith { n ->
            val shape = longArrayOf(1, HEADS, 1, HEAD_DIM)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(HEADS.toInt() * HEAD_DIM.toInt())), shape)
        }.also { placeholders = it }
        val yes = withCache ?: OnnxTensor.createTensor(env, booleanArrayOf(true)).also { withCache = it }
        val no = withoutCache ?: OnnxTensor.createTensor(env, booleanArrayOf(false)).also { withoutCache = it }
        val encoded = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, WhisperMel.N_MELS.toLong(), WhisperMel.FRAMES.toLong())).use { input ->
            enc.run(mapOf(enc.inputNames.first() to input))
        }
        return Window(dec, names, holders, yes, no, encoded)
    }

    private inner class Window(
        private val dec: OrtSession,
        private val pastNames: List<String>,
        private val holders: Map<String, OnnxTensor>,
        private val yes: OnnxTensor,
        private val no: OnnxTensor,
        private val encoded: OrtSession.Result,
    ) : WhisperWindow {
        private val hidden = encoded.get(0) as OnnxTensor
        private var first: OrtSession.Result? = null
        private var last: OrtSession.Result? = null
        private val laterOutputs = setOf(LOGITS) + pastNames.filter { ".decoder." in it }.map { it.replace(PAST, PRESENT) }

        override fun feed(tokens: IntArray): FloatArray {
            val ids = LongArray(tokens.size) { tokens[it].toLong() }
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { input ->
                val start = first == null
                val feeds = HashMap<String, OnnxTensor>()
                feeds[INPUT_IDS] = input
                feeds[HIDDEN] = hidden
                feeds[USE_CACHE] = if (start) no else yes
                for (n in pastNames) {
                    feeds[n] = if (start) holders.getValue(n) else {
                        val from = if (".encoder." in n) first!! else last!!
                        from.get(n.replace(PAST, PRESENT)).get() as OnnxTensor
                    }
                }
                val result = if (start) dec.run(feeds) else dec.run(feeds, laterOutputs)
                // The step before's cache is no longer needed once this one has run; the first step's holds the encoder's.
                if (start) first = result else last?.takeIf { it !== first }?.close()
                last = result
                val logits = result.get(LOGITS).get() as OnnxTensor
                val out = FloatArray(tokens.size * Whisper.VOCAB)
                val buffer = logits.floatBuffer
                // The scores of every fed position, as the shape [1, tokens, vocabulary] holds them.
                buffer.get(out, 0, minOf(out.size, buffer.remaining()))
                return out
            }
        }

        override fun close() {
            runCatching { if (last !== first) last?.close() }
            runCatching { first?.close() }
            runCatching { encoded.close() }
            first = null
            last = null
        }
    }

    @Synchronized
    override fun close() {
        runCatching { placeholders?.values?.forEach(OnnxValue::close) }
        runCatching { withCache?.close() }
        runCatching { withoutCache?.close() }
        runCatching { encoder?.close() }
        runCatching { decoder?.close() }
        placeholders = null
        withCache = null
        withoutCache = null
        encoder = null
        decoder = null
    }

    companion object {
        private const val HEADS = 8L
        private const val HEAD_DIM = 64L
        private const val PAST = "past_key_values"
        private const val PRESENT = "present"
        private const val INPUT_IDS = "input_ids"
        private const val HIDDEN = "encoder_hidden_states"
        private const val USE_CACHE = "use_cache_branch"
        private const val LOGITS = "logits"

        /** The models, loaded on the first window from the downloaded files; null if ONNX Runtime cannot start. */
        fun open(context: Context, threads: Int = 2): AndroidWhisperModels? = try {
            val app = context.applicationContext
            val env = OrtEnvironment.getEnvironment()
            env.setTelemetry(false)
            AndroidWhisperModels(
                env,
                com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.WHISPER_ENCODER),
                com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.WHISPER_DECODER),
                threads,
            )
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }

        /** The token bytes from the downloaded, checked file; null while it is not here. */
        fun vocab(context: Context): WhisperVocab? = runCatching {
            val path = com.cairnlabs.core.smart.ModelFiles.path(context, com.cairnlabs.core.smart.ModelList.WHISPER_VOCAB) ?: return null
            GZIPInputStream(java.io.FileInputStream(path)).use { WhisperVocab.parse(it.readBytes()) }
        }.getOrNull()
    }
}

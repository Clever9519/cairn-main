package com.cairnlabs.core.smart.photo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.zip.GZIPInputStream

/**
 * Photo search's two encoders on ONNX Runtime, on the CPU, downloaded once when photo search is turned on (Owner
 * 2026-12-25, [com.cairnlabs.core.smart.ModelList]) and opened from the checked file in the app's private
 * `noBackupFilesDir/models` ([com.cairnlabs.core.smart.ModelFiles]) rather than read whole into the heap.
 * Telemetry is off before any session (rule 3). Two threads: a photo is one small picture, and more threads would only
 * heat the phone for little gain (Owner 2026-12-24: minimal heat and battery). The text encoder is loaded only when a
 * search needs it, so reading photos keeps one model in memory.
 */
class AndroidClipModels private constructor(
    private val env: OrtEnvironment,
    private val imageFile: com.cairnlabs.core.smart.ModelFiles.Copy,
    private val textFile: com.cairnlabs.core.smart.ModelFiles.Copy,
    private val threads: Int,
) : ClipModels {
    private var imageSession: OrtSession? = null
    private var textSession: OrtSession? = null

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
    override fun image(pixels: FloatArray): FloatArray {
        val s = imageSession ?: session(imageFile).also { imageSession = it }
        val side = ClipModels.IMAGE_SIDE.toLong()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(pixels), longArrayOf(1, 3, side, side)).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val out = FloatArray(ClipModels.DIM)
                (r.get(0) as OnnxTensor).floatBuffer.get(out)
                return out
            }
        }
    }

    @Synchronized
    override fun text(tokens: List<IntArray>): List<FloatArray> {
        if (tokens.isEmpty()) return emptyList()
        val s = textSession ?: session(textFile).also { textSession = it }
        val flat = LongArray(tokens.size * com.cairnlabs.core.smart.photo.ClipTokenizer.CONTEXT)
        tokens.forEachIndexed { i, row -> row.forEachIndexed { j, v -> flat[i * ClipTokenizer.CONTEXT + j] = v.toLong() } }
        OnnxTensor.createTensor(env, LongBuffer.wrap(flat), longArrayOf(tokens.size.toLong(), ClipTokenizer.CONTEXT.toLong())).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val buf = (r.get(0) as OnnxTensor).floatBuffer
                return List(tokens.size) { FloatArray(ClipModels.DIM).also { buf.get(it) } }
            }
        }
    }

    /** Reading has nothing left: the image encoder goes, the text encoder stays for a search ([PhotoSearchModel.rest]). */
    @Synchronized
    override fun closeImage() {
        runCatching { imageSession?.close() }
        imageSession = null
    }

    /** The text encoder is loaded. */
    val textOpen: Boolean @Synchronized get() = textSession != null

    /** Lets go of the text encoder only; the next search loads it again. */
    @Synchronized
    fun closeText() {
        runCatching { textSession?.close() }
        textSession = null
    }

    @Synchronized
    override fun close() {
        runCatching { imageSession?.close() }
        runCatching { textSession?.close() }
        imageSession = null
        textSession = null
    }

    companion object {

        /** The encoders, loaded on first use from the downloaded files; null if ONNX Runtime cannot start. */
        fun open(context: Context, threads: Int = 2): AndroidClipModels? = try {
            val app = context.applicationContext
            val env = OrtEnvironment.getEnvironment()
            env.setTelemetry(false)
            AndroidClipModels(
                env,
                com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.CLIP_IMAGE),
                com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.CLIP_TEXT),
                threads,
            )
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }

        /** The tokenizer's merges from the downloaded, checked file; null while it is not here. */
        fun tokenizer(context: Context): ClipTokenizer? = runCatching {
            val path = com.cairnlabs.core.smart.ModelFiles.path(context, com.cairnlabs.core.smart.ModelList.CLIP_BPE) ?: return null
            GZIPInputStream(java.io.FileInputStream(path)).bufferedReader().use { r ->
                ClipTokenizer(r.readLines().drop(1))
            }
        }.getOrNull()
    }
}

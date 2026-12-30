package com.cairnlabs.core.smart.text

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.FloatBuffer

/**
 * Text search's two networks on ONNX Runtime, on the CPU (private gallery 2b; Marble Scan's `OnnxOcrModels`). Downloaded once
 * when text reading is turned on (Owner 2026-12-25, [com.cairnlabs.core.smart.ModelList]) and opened from the checked files
 * in the app's private `noBackupFilesDir/models` ([com.cairnlabs.core.smart.ModelFiles]), by path. Telemetry is off before any session, as for the corner model (rule 3).
 * Plain Java API, so the same file runs on a PC against the real models.
 *
 * ONNX Runtime copies each input into its own native memory, which it frees but does not zero (the platform limit
 * written in SECURITY_REVIEW for the corner model); our own arrays are zeroed by [PageReader].
 */
class AndroidOcrModels private constructor(
    private val env: OrtEnvironment,
    private val det: OrtSession,
    private val rec: OrtSession,
    override val characters: List<String>,
) : OcrModels {
    override fun detect(input: FloatArray, height: Int, width: Int): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, height.toLong(), width.toLong())).use { t ->
            det.run(mapOf(det.inputNames.first() to t)).use { result ->
                val out = (result.get(0) as OnnxTensor).floatBuffer
                val prob = FloatArray(height * width)
                out.get(prob, 0, minOf(prob.size, out.remaining()))
                return prob
            }
        }
    }

    override fun recognize(input: FloatArray, count: Int, width: Int): RecOutput {
        val shape = longArrayOf(count.toLong(), 3, PageReader.REC_HEIGHT.toLong(), width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { t ->
            rec.run(mapOf(rec.inputNames.first() to t)).use { result ->
                val tensor = result.get(0) as OnnxTensor
                val dims = tensor.info.shape // [count, steps, classes]
                val steps = dims[1].toInt()
                val classes = dims[2].toInt()
                val buf = tensor.floatBuffer
                val index = IntArray(count * steps)
                val prob = FloatArray(count * steps)
                val row = FloatArray(classes)
                for (i in 0 until count * steps) {
                    buf.get(row)
                    var best = 0
                    for (c in 1 until classes) if (row[c] > row[best]) best = c
                    index[i] = best
                    prob[i] = row[best]
                }
                return RecOutput(steps, index, prob)
            }
        }
    }

    override fun close() {
        runCatching { det.close() }
        runCatching { rec.close() }
    }

    companion object {
        /** The models from their downloaded, checked files, or null if they are not here or cannot be loaded. Worker thread. */
        // As Marble Scan: one thread for each core, at most 4 (more only adds waiting on a phone).
        fun open(context: Context, threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)): AndroidOcrModels? = try {
            val app = context.applicationContext
            val det = com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.TEXT_DET)
            val rec = com.cairnlabs.core.smart.ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.TEXT_REC)
            det.open { detPath -> rec.open { recPath -> create(Model.Path(detPath), Model.Path(recPath), threads) } }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }

        /** A model as its file's path (the app) or its bytes (tests on a PC). */
        sealed class Model {
            class Path(val path: String) : Model()
            class Bytes(val bytes: ByteArray) : Model()
        }

        /** Loads the models from their bytes (tests on a PC). */
        fun create(detModel: ByteArray, recModel: ByteArray, threads: Int): AndroidOcrModels? = create(Model.Bytes(detModel), Model.Bytes(recModel), threads)

        /** Loads the models. The character list comes from the reader model's own metadata (RapidOCR's exports carry it). */
        fun create(detModel: Model, recModel: Model, threads: Int): AndroidOcrModels? = try {
            val env = OrtEnvironment.getEnvironment()
            env.setTelemetry(false)
            val options = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setIntraOpNumThreads(threads.coerceIn(1, 4))
            }
            try {
                fun session(m: Model) = when (m) {
                    is Model.Path -> env.createSession(m.path, options)
                    is Model.Bytes -> env.createSession(m.bytes, options)
                }
                val det = session(detModel)
                val rec = try {
                    session(recModel)
                } catch (e: Exception) {
                    det.close(); throw e
                }
                // The reader's output has one class per character, plus the blank and a space.
                val classes = (rec.outputInfo.values.first().info as? TensorInfo)?.shape?.lastOrNull() ?: -1L
                val chars = rec.metadata.customMetadata["character"]?.let { parseDictionary(repairUtf8(it)) }
                if (chars.isNullOrEmpty() || (classes > 0 && chars.size + 2L != classes)) {
                    det.close(); rec.close()
                    null
                } else {
                    AndroidOcrModels(env, det, rec, chars)
                }
            } finally {
                options.close()
            }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }

        /** ONNX Runtime's Java layer can decode metadata with the default charset; turns such Latin-1 back into UTF-8. */
        private fun repairUtf8(s: String): String {
            if (s.any { it.code > 0xFF } || s.none { it.code >= 0x80 }) return s
            return String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        }

        /** One character per line, as PaddleOCR's dictionary files. */
        fun parseDictionary(text: String): List<String> = text.split('\n').map { it.removeSuffix("\r") }.filter { it.isNotEmpty() }
    }
}

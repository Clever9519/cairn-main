package com.cairnlabs.core.smart.face

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.cairnlabs.core.smart.ModelFiles
import com.cairnlabs.core.smart.ModelNotLoaded
import java.nio.FloatBuffer

/**
 * Face grouping's two models on ONNX Runtime, on the CPU (Owner 2026-12-25): YuNet (OpenCV Zoo, MIT, 233 KB) and
 * AuraFace v1 (fal, Apache 2.0, ResNet100, half precision, 130 MB). Both are downloaded once when face grouping is
 * turned on (Owner 2026-12-25, [com.cairnlabs.core.smart.ModelList]), and each is opened from its checked file in the
 * app's private `noBackupFilesDir/models` ([ModelFiles]), not from a byte array in the heap. Telemetry is off before any session (rule 3). Two threads, as the other models: a photo is read once, and
 * more threads only heat the phone. The sessions are made on the first photo and let go of ([close]) when reading has
 * nothing left in a run (review fix 2026-12-25: about 260 MB of native memory is not held while idle) and at the lock.
 */
class AndroidFaceModels private constructor(
    private val env: OrtEnvironment,
    private val detectorFile: ModelFiles.Copy,
    private val recognizerFile: ModelFiles.Copy,
    private val threads: Int,
) : FaceModels {
    private var detector: OrtSession? = null
    private var recognizer: OrtSession? = null

    /** A session from [file]'s copy; a copy it cannot be made from is copied again once ([ModelFiles.Copy.open]). */
    private fun session(file: ModelFiles.Copy): OrtSession {
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
        }
        try {
            return file.open { path -> env.createSession(path, options) }
        } catch (e: Throwable) {
            // The file, not what was being read, is at fault: the loop then leaves this model until the next unlock.
            throw ModelNotLoaded(e)
        } finally {
            options.close()
        }
    }

    @Synchronized
    override fun detect(input: FloatArray): YuNetOutputs {
        val s = detector ?: session(detectorFile).also { detector = it }
        val side = YuNet.SIDE.toLong()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, side, side)).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                fun out(name: String): FloatArray {
                    val buf = (r.get(name).get() as OnnxTensor).floatBuffer
                    return FloatArray(buf.remaining()).also { buf.get(it) }
                }
                return YuNetOutputs(
                    YuNet.STRIDES.map { out("cls_$it") }, YuNet.STRIDES.map { out("obj_$it") },
                    YuNet.STRIDES.map { out("bbox_$it") }, YuNet.STRIDES.map { out("kps_$it") },
                )
            }
        }
    }

    @Synchronized
    override fun embed(face: FloatArray): FloatArray {
        val s = recognizer ?: session(recognizerFile).also { recognizer = it }
        val side = FaceAlign.SIZE.toLong()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(face), longArrayOf(1, 3, side, side)).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val out = FloatArray(FaceData.DIM)
                (r.get(0) as OnnxTensor).floatBuffer.get(out)
                return out
            }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { detector?.close() }
        runCatching { recognizer?.close() }
        detector = null
        recognizer = null
    }

    companion object {
        /** The models, opened on the first photo from the downloaded files; null if ONNX Runtime cannot start. */
        fun open(context: Context, threads: Int = 2): AndroidFaceModels? = try {
            val app = context.applicationContext
            val env = OrtEnvironment.getEnvironment()
            env.setTelemetry(false)
            AndroidFaceModels(
                env,
                ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.FACE_DETECT),
                ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.FACE_RECOGNIZE),
                threads,
            )
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }
}

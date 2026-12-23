package com.cairnlabs.core.scan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * The page-corner model on ONNX Runtime (P34.3, plan §3.8): `assets/scan/corners.onnx` (DocCornerNet, MIT, vendored
 * in the app, never downloaded), on the CPU with two threads, as Sealed Scan runs it. About 1.8 MB.
 *
 * - **Loading:** [open] reads the asset into a `ByteArray` and builds the session from it, on the scanner's thread,
 *   when Doc scan opens or "Make a scan" starts. Before any session is made, ONNX Runtime's telemetry is turned off
 *   ([OrtEnvironment.setTelemetry] false; rule 3, Owner 2026-12-17 "A: switch it off"); its start-up provider is
 *   also removed from the merged manifest, and a build check keeps it out.
 * - **Closing:** the scanner closes the net when it ends (scan saved or left, camera ended, vault locked) and when
 *   Doc scan is left. [run] and [close] share one lock, so a frame being read finishes first and every run after the
 *   close gives null. The model is public, so closing is for memory, not secrecy.
 * - **Plaintext:** the input is a camera frame or a page's colours; ONNX Runtime copies it into its own native memory,
 *   which it frees but does not zero (the same platform limit as zlib, written in SECURITY_REVIEW). The caller zeroes
 *   its own arrays ([CornerModel]).
 */
class AndroidCornerNet private constructor(private val env: OrtEnvironment, session: OrtSession) : CornerNet {
    private val lock = Any()
    private var session: OrtSession? = session
    private val inputName = session.inputNames.first()
    private val shape = longArrayOf(1, CornerModel.SIDE.toLong(), CornerModel.SIDE.toLong(), 3)

    override fun run(input: FloatArray): FloatArray? = synchronized(lock) {
        val s = session ?: return null
        try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                s.run(mapOf(inputName to tensor)).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val coords = (result.get(OUT_COORDS).get().value as Array<FloatArray>)[0]

                    @Suppress("UNCHECKED_CAST")
                    val logit = (result.get(OUT_SCORE).get().value as Array<FloatArray>)[0][0]
                    FloatArray(9) { if (it < 8) coords[it] else logit }
                }
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Lets the session go; runs after this give null. Idempotent. */
    override fun close() {
        val s = synchronized(lock) {
            session.also { session = null }
        } ?: return
        runCatching { s.close() }
    }

    /** Closed: for the device test. */
    val isClosed: Boolean get() = synchronized(lock) { session == null }

    companion object {
        const val ASSET = "scan/corners.onnx"
        private const val OUT_COORDS = "coords"
        private const val OUT_SCORE = "score_logit"

        /** The model from the app's own assets, or null if it is missing or cannot be loaded. Scanner thread. */
        fun open(context: Context): AndroidCornerNet? {
            val model = try {
                context.applicationContext.assets.open(ASSET).use { it.readBytes() }
            } catch (_: Exception) {
                return null
            } catch (_: OutOfMemoryError) {
                return null
            }
            return create(model)
        }

        /** A net from the model's bytes; null if ONNX Runtime cannot load it. */
        fun create(model: ByteArray): AndroidCornerNet? = try {
            val env = OrtEnvironment.getEnvironment()
            // Rule 3: ONNX Runtime's own telemetry off before any session (P34.3).
            env.setTelemetry(false)
            val options = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setIntraOpNumThreads(2)
            }
            val session = try {
                env.createSession(model, options)
            } finally {
                options.close()
            }
            AndroidCornerNet(env, session)
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

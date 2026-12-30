package com.cairnlabs.core.smart.speech

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Whisper's input made on the phone matches Hugging Face's `WhisperFeatureExtractor` (transformers, with base.en's
 * `preprocessor_config.json`): `testvectors/smart-speech/mel-frames.f32` holds 14 of its 3,000 frames, 80 floats each,
 * for 2.5 s of two tones and a little noise made the same way here. Written by a script outside the repo.
 */
class WhisperMelTest {
    private val file = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-speech/mel-frames.f32")
    private val frames = intArrayOf(0, 1, 2, 3, 50, 100, 155, 200, 249, 250, 251, 260, 1000, 2999)

    /** The script's signal: 440 Hz, 1234.5 Hz rising, and noise from a fixed linear congruential generator. */
    private fun signal(): FloatArray {
        val n = 40_000
        val out = FloatArray(WhisperMel.WINDOW_SAMPLES)
        var seed = 12345L
        for (i in 0 until n) {
            seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
            val noise = ((seed.toDouble() / 0x7FFFFFFF - 0.5) * 0.02).toFloat()
            val t = i.toDouble()
            val tone = (0.3 * sin(2 * PI * 440.0 * t / 16000) + 0.2 * sin(2 * PI * 1234.5 * t / 16000) * (t / n)).toFloat()
            out[i] = tone + noise
        }
        return out
    }

    @Test
    fun featuresMatchTheReferenceExtractor() {
        val features = WhisperMel.features(signal())
        assertEquals(WhisperMel.N_MELS * WhisperMel.FRAMES, features.size)
        val reference = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        assertEquals(frames.size * WhisperMel.N_MELS, reference.remaining())
        var worst = 0f
        for (f in frames) {
            for (m in 0 until WhisperMel.N_MELS) {
                val d = abs(features[m * WhisperMel.FRAMES + f] - reference.get())
                if (d > worst) worst = d
            }
        }
        assertTrue(worst < 2e-4f, "largest difference $worst")
    }

    @Test
    fun silenceIsFlat() {
        val features = WhisperMel.features(FloatArray(WhisperMel.WINDOW_SAMPLES))
        // log10(1e-10) = −10, held at the top, (−10 + 4) / 4.
        assertTrue(features.all { abs(it + 1.5f) < 1e-6f })
    }
}

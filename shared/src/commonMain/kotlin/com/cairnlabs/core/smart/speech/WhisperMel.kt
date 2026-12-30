package com.cairnlabs.core.smart.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Whisper's input (speech to text, Owner 2026-12-25): one 30-second window of 16 kHz mono sound as 80 log-mel rows of
 * 3,000 frames, made as OpenAI's and Hugging Face's feature extractor makes it. A 400-sample periodic Hann window every
 * 160 samples, the sound padded by reflection at both ends, the power spectrum through 80 Slaney mel filters from 0 to
 * 8 kHz, log10 of at least 1e-10, held to within 8 of the window's top, then (x + 4) / 4. The last frame is dropped.
 * Checked against the Python extractor in `WhisperMelTest`. Common code, so the iPhone makes the same input.
 */
object WhisperMel {
    const val SAMPLE_RATE = 16_000
    const val N_FFT = 400
    const val HOP = 160
    const val N_MELS = 80
    const val FRAMES = 3_000
    const val WINDOW_SAMPLES = 480_000
    private const val BINS = N_FFT / 2 + 1
    private const val PAD = N_FFT / 2

    // 400 = 20 × 20: a DFT in two stages of 20, of which only bins 0 to 200 are kept.
    private const val R = 20

    private val hann = DoubleArray(N_FFT) { 0.5 - 0.5 * cos(2 * PI * it / N_FFT) }
    private val cosN = DoubleArray(N_FFT) { cos(2 * PI * it / N_FFT) }
    private val sinN = DoubleArray(N_FFT) { sin(2 * PI * it / N_FFT) }

    /** Each mel filter as its first bin and its weights from there. */
    private class Filter(val from: Int, val weights: DoubleArray)

    private val filters: Array<Filter> by lazy { melFilters() }

    /**
     * The features of [audio] (exactly [WINDOW_SAMPLES] samples, zero after the sound ends): [N_MELS] rows of [FRAMES],
     * row after row, as the encoder takes them. The caller zero-fills the result.
     */
    fun features(audio: FloatArray): FloatArray {
        require(audio.size == WINDOW_SAMPLES) { "one window is 480,000 samples" }
        val mel = DoubleArray(N_MELS * FRAMES)
        val frame = DoubleArray(N_FFT)
        val power = DoubleArray(BINS)
        val inRe = DoubleArray(N_FFT)
        val inIm = DoubleArray(N_FFT)
        try {
            for (f in 0 until FRAMES) {
                val start = f * HOP - PAD
                for (i in 0 until N_FFT) frame[i] = sample(audio, start + i) * hann[i]
                spectrum(frame, power, inRe, inIm)
                for (m in 0 until N_MELS) {
                    val filter = filters[m]
                    var s = 0.0
                    for (j in filter.weights.indices) s += filter.weights[j] * power[filter.from + j]
                    mel[m * FRAMES + f] = s
                }
            }
            var top = Double.NEGATIVE_INFINITY
            for (i in mel.indices) {
                val v = log10(max(mel[i], 1e-10))
                mel[i] = v
                if (v > top) top = v
            }
            val floor = top - 8.0
            return FloatArray(mel.size) { ((max(mel[it], floor) + 4.0) / 4.0).toFloat() }
        } finally {
            mel.fill(0.0)
            frame.fill(0.0)
            power.fill(0.0)
            inRe.fill(0.0)
            inIm.fill(0.0)
        }
    }

    /** The window's sample [i], reflected at both ends as numpy's "reflect" pads (the edge itself is not repeated). */
    private fun sample(audio: FloatArray, i: Int): Double {
        val n = audio.size
        val j = when {
            i < 0 -> -i
            i >= n -> 2 * (n - 1) - i
            else -> i
        }
        return audio[j].toDouble()
    }

    /**
     * |DFT|² of [x] (400 real samples) for bins 0 to 200, into [power]. x[n2 + 20·n1]: first 20 DFTs of 20 over n1, each
     * turned by e^(-2πi·n2·k1/400), then DFTs of 20 over n2, giving bin k1 + 20·k2.
     */
    private fun spectrum(x: DoubleArray, power: DoubleArray, re: DoubleArray, im: DoubleArray) {
        for (n2 in 0 until R) {
            for (k1 in 0 until R) {
                var sr = 0.0
                var si = 0.0
                for (n1 in 0 until R) {
                    val v = x[n2 + R * n1]
                    val t = (R * n1 * k1) % N_FFT
                    sr += v * cosN[t]
                    si -= v * sinN[t]
                }
                val t = (n2 * k1) % N_FFT
                val c = cosN[t]
                val s = -sinN[t]
                re[n2 * R + k1] = sr * c - si * s
                im[n2 * R + k1] = sr * s + si * c
            }
        }
        for (k1 in 0 until R) {
            var k2 = 0
            while (k1 + R * k2 < BINS) {
                var sr = 0.0
                var si = 0.0
                for (n2 in 0 until R) {
                    val t = (R * n2 * k2) % N_FFT
                    val c = cosN[t]
                    val s = -sinN[t]
                    val a = re[n2 * R + k1]
                    val b = im[n2 * R + k1]
                    sr += a * c - b * s
                    si += a * s + b * c
                }
                power[k1 + R * k2] = sr * sr + si * si
                k2++
            }
        }
    }

    private fun hzToMel(f: Double): Double = if (f >= 1000.0) 15.0 + ln(f / 1000.0) * (27.0 / ln(6.4)) else 3.0 * f / 200.0

    private fun melToHz(m: Double): Double = if (m >= 15.0) 1000.0 * exp(ln(6.4) / 27.0 * (m - 15.0)) else 200.0 * m / 3.0

    /** Slaney's mel scale and area normalisation, 201 bins from 0 to 8 kHz, as librosa and Hugging Face make them. */
    private fun melFilters(): Array<Filter> {
        val top = hzToMel(SAMPLE_RATE / 2.0)
        val edges = DoubleArray(N_MELS + 2) { melToHz(top * it / (N_MELS + 1)) }
        return Array(N_MELS) { m ->
            val lo = edges[m]
            val mid = edges[m + 1]
            val hi = edges[m + 2]
            val norm = 2.0 / (hi - lo)
            val weights = DoubleArray(BINS) { b ->
                val f = (SAMPLE_RATE / 2.0) * b / (BINS - 1)
                max(0.0, min((f - lo) / (mid - lo), (hi - f) / (hi - mid))) * norm
            }
            val from = weights.indexOfFirst { it > 0.0 }.coerceAtLeast(0)
            val to = weights.indexOfLast { it > 0.0 }.coerceAtLeast(from)
            Filter(from, weights.copyOfRange(from, to + 1))
        }
    }
}

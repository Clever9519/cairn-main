package com.cairnlabs.core.smart.speech

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Sound from any rate to Whisper's 16 kHz (speech to text), as it is decoded: a windowed-sinc low-pass (Blackman, eight
 * zero crossings, cut just under the lower Nyquist) read from a table, so nothing above 8 kHz folds back into what the
 * model hears. Equal rates pass straight through. [wipe] zero-fills every buffer. Not thread-safe.
 */
class Resampler(private val from: Int, private val to: Int = WhisperMel.SAMPLE_RATE) {
    init { require(from in 1000..768_000 && to > 0) { "rate out of range" } }

    private val same = from == to
    private val step = from.toDouble() / to
    private val cutoff = minOf(1.0, to.toDouble() / from) * 0.95
    private val half = ZERO_CROSSINGS / cutoff
    private val reach = ceil(half).toInt()
    private val table = FloatArray((half * PHASES).toInt() + 2) { i ->
        val d = i.toDouble() / PHASES
        if (d >= half) 0f else {
            val x = PI * cutoff * d
            val sinc = if (d == 0.0) 1.0 else sin(x) / x
            val w = d / half
            (cutoff * sinc * (0.42 + 0.5 * cos(PI * w) + 0.08 * cos(2 * PI * w))).toFloat()
        }
    }

    // History: buf[0] is input sample number base.
    private var buf = FloatArray(8192)
    private var base = 0L
    private var count = 0
    private var next = 0L
    private var ended = false

    /** Adds [length] input samples from [input]. */
    fun push(input: FloatArray, offset: Int = 0, length: Int) {
        if (length <= 0) return
        if (count + length > buf.size) {
            val bigger = FloatArray(maxOf(buf.size * 2, count + length))
            buf.copyInto(bigger, 0, 0, count)
            buf.fill(0f)
            buf = bigger
        }
        input.copyInto(buf, count, offset, offset + length)
        count += length
    }

    /** No more input: what is left is read with silence after it. */
    fun finish() {
        ended = true
    }

    /** Up to [length] output samples into [into]; as many as the input so far allows. */
    fun take(into: FloatArray, offset: Int, length: Int): Int {
        if (same) {
            val n = minOf(length, count)
            buf.copyInto(into, offset, 0, n)
            drop(n)
            return n
        }
        var n = 0
        while (n < length) {
            val p = next * step
            val centre = floor(p).toLong()
            val last = base + count
            if (centre + reach >= last && !ended) break
            if (ended && centre >= last) break
            var s = 0f
            val lo = maxOf(base, centre - reach + 1)
            val hi = minOf(last - 1, centre + reach)
            var i = lo
            while (i <= hi) {
                val d = kotlin.math.abs(p - i) * PHASES
                val k = d.toInt()
                if (k + 1 < table.size) {
                    val f = (d - k).toFloat()
                    s += buf[(i - base).toInt()] * (table[k] + (table[k + 1] - table[k]) * f)
                }
                i++
            }
            into[offset + n++] = s
            next++
        }
        // What no later output can reach goes.
        val keepFrom = floor(next * step).toLong() - reach
        if (keepFrom > base) drop(minOf(count.toLong(), keepFrom - base).toInt())
        return n
    }

    private fun drop(n: Int) {
        if (n <= 0) return
        buf.copyInto(buf, 0, n, count)
        buf.fill(0f, count - n, count)
        count -= n
        base += n
    }

    fun wipe() {
        buf.fill(0f)
        count = 0
    }

    private companion object {
        const val ZERO_CROSSINGS = 8
        const val PHASES = 256
    }
}

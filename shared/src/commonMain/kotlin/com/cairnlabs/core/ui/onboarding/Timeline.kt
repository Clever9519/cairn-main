package com.cairnlabs.core.ui.onboarding

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.pow
import kotlin.math.sin

/*
 * Phase 31: the website's GSAP timelines as plain data, so each timing can be read against its line in
 * `hero-demo.ts` and `slides.ts`. All times are seconds. GSAP's power1 is quadratic, power2 cubic, power3 quartic.
 */

internal typealias Curve = (Float) -> Float

internal object Ease {
    val linear: Curve = { it }
    val p1In: Curve = { it * it }
    val p1Out: Curve = { out(it, 2) }
    val p1InOut: Curve = { inOut(it, 2) }
    val p2In: Curve = { it * it * it }
    val p2Out: Curve = { out(it, 3) }
    val p2InOut: Curve = { inOut(it, 3) }
    val p3Out: Curve = { out(it, 4) }
    val p3InOut: Curve = { inOut(it, 4) }
    val sineInOut: Curve = { 0.5f - 0.5f * kotlin.math.cos(PI.toFloat() * it) }
    val expoOut: Curve = { if (it >= 1f) 1f else 1f - 2f.pow(-10f * it) }

    fun backOut(s: Float): Curve = { t -> val u = t - 1f; 1f + (s + 1f) * u * u * u + s * u * u }

    fun elasticOut(amplitude: Float, period: Float): Curve = { t ->
        val a = if (amplitude >= 1f) amplitude else 1f
        val p = period / (if (amplitude < 1f) amplitude else 1f)
        val shift = p / (2f * PI.toFloat()) * asin(1f / a)
        if (t <= 0f) 0f else if (t >= 1f) 1f else a * 2f.pow(-10f * t) * sin((t - shift) * 2f * PI.toFloat() / p) + 1f
    }

    val bounceOut: Curve = { t ->
        val n = 7.5625f
        val d = 2.75f
        when {
            t < 1f / d -> n * t * t
            t < 2f / d -> { val u = t - 1.5f / d; n * u * u + 0.75f }
            t < 2.5f / d -> { val u = t - 2.25f / d; n * u * u + 0.9375f }
            else -> { val u = t - 2.625f / d; n * u * u + 0.984375f }
        }
    }

    private fun out(t: Float, n: Int): Float = 1f - (1f - t).pow(n)
    private fun inOut(t: Float, n: Int): Float = if (t < 0.5f) (2f * t).pow(n) / 2f else 1f - (2f - 2f * t).pow(n) / 2f
}

/** One tween: from [from] to [to] over [duration] seconds, starting at [start]. A duration of 0 is GSAP's `set`. */
internal class Track(val start: Float, val duration: Float, val from: Float, val to: Float, val ease: Curve = Ease.linear) {
    val end: Float get() = start + duration

    fun at(t: Float): Float = if (t >= end) to else from + (to - from) * ease(((t - start) / duration).coerceIn(0f, 1f))
}

/** One value over a scene: [initial] until its first tween starts; after that the latest started tween decides. */
internal class Line(private val initial: Float, tracks: List<Track>) {
    private val tracks = tracks.sortedBy { it.start }

    constructor(initial: Float, vararg tracks: Track) : this(initial, tracks.toList())

    val end: Float get() = tracks.maxOfOrNull { it.end } ?: 0f

    fun at(t: Float): Float {
        var now: Track? = null
        for (track in tracks) if (track.start <= t) now = track else break
        return now?.at(t) ?: initial
    }
}

/** GSAP's `set`. */
internal fun set(at: Float, value: Float): Track = Track(at, 0f, value, value)

/** `yoyo: true, repeat: n`: there and back, each leg [leg] seconds, [legs] legs in all. */
internal fun yoyo(at: Float, leg: Float, from: Float, to: Float, legs: Int = 2, ease: Curve = Ease.p1InOut): List<Track> =
    List(legs) { i -> if (i % 2 == 0) Track(at + i * leg, leg, from, to, ease) else Track(at + i * leg, leg, to, from, ease) }

/** GSAP's array keyframes: [values] spread evenly over [duration], [ease] over the whole, each leg eased in and out. */
internal fun keys(t: Float, start: Float, duration: Float, values: FloatArray, ease: Curve = Ease.linear): Float {
    if (t <= start) return values.first()
    if (t >= start + duration) return values.last()
    val p = ease((t - start) / duration).coerceIn(0f, 1f) * (values.size - 1)
    val i = p.toInt().coerceAtMost(values.size - 2)
    return values[i] + (values[i + 1] - values[i]) * Ease.p1InOut(p - i)
}

package com.cairnlabs.core.session

import kotlin.math.sqrt

/** Why [PanicDetector] fired. Nothing on screen names it: the vault just locks (P15.6). */
enum class PanicSignal {
    /** The phone was laid screen down on something for [PanicDetector.FACE_DOWN_HOLD_MS]. */
    FACE_DOWN,

    /** [PanicDetector.SHAKE_PEAKS] hard jolts within [PanicDetector.SHAKE_WINDOW_MS]. */
    SHAKE,
}

/**
 * Panic lock's detector (P15.6, plan "Panic lock"): a pure state machine fed accelerometer samples
 * (and proximity readings), so it runs on the JVM against recorded sequences. It knows nothing of
 * Android or of the lock; the platform feeds it while the vault is open and on screen and locks when
 * it answers.
 *
 * Samples are `(t, x, y, z)`: [onSample]'s `tMs` is a monotonic time in milliseconds, and x, y, z are
 * the accelerometer's readings in m/s² **including gravity** (Android's `TYPE_ACCELEROMETER`: a phone
 * lying face up on a table reads z of about +9.8, face down about -9.8).
 *
 * - **Face down means laid on something, not just screen towards the floor** (review I1: lying on your
 *   back reading with the phone overhead, or the vault camera aimed at the ceiling, must not lock).
 *   `z <` [FACE_DOWN_Z] on every sample for [FACE_DOWN_HOLD_MS] (400 ms), **and**
 *   - where the phone has a proximity sensor ([hasProximity], fed by [onProximity]): the last proximity
 *     reading is "near" (the screen is against a surface); a phone with no reading yet counts as far;
 *   - where it has none: the phone is **still**, `|a|` varying by less than [STILL_RANGE] over the
 *     hold. A phone resting on a table reads nearly constant; one held in a hand shows tremor.
 *   A gap of more than [MAX_GAP_MS] between samples starts the hold again: the sensor stalled, so
 *   "held" is unproven.
 * - **Shake:** a peak is a sample whose `|a| - g` passes [shakeExcess] ([SHAKE_EXCESS], 12 m/s²) after
 *   one that did not, at least [MIN_PEAK_GAP_MS] after the last peak; [SHAKE_PEAKS] (3) peaks within
 *   [SHAKE_WINDOW_MS] (800 ms) fire. Walking, putting the phone down and one knock do not reach it.
 *   [shakeEnabled] turns it off while the vault camera or a sound records (a shake there is likely;
 *   the face-down rule still locks).
 *
 * The constants are the plan's, except [STILL_RANGE]; they are tuned on both phones in the phone
 * check (TEST_PLAN "P15.6"). After it fires, it starts again from nothing. **One thread** (Android:
 * the main thread).
 */
class PanicDetector(
    var shakeEnabled: Boolean = true,
    /** The phone has a proximity sensor, and the platform feeds [onProximity]. Otherwise face down needs stillness. */
    var hasProximity: Boolean = false,
    /** `|a| - g` that makes a shake peak; the platform lowers it on an accelerometer that cannot reach [SHAKE_EXCESS]. */
    var shakeExcess: Float = SHAKE_EXCESS,
) {

    private var faceDownSince = NONE
    private var minMag = 0f
    private var maxMag = 0f
    private var near = false
    private var lastT = NONE
    private var above = false
    private var lastPeakT = NONE
    private val peaks = ArrayDeque<Long>()

    /** Forgets everything seen: called when the sensors are registered, so old samples never count. */
    fun reset() {
        faceDownSince = NONE
        near = false
        lastT = NONE
        above = false
        lastPeakT = NONE
        peaks.clear()
    }

    /**
     * A proximity reading: [near] is true when something covers the screen side (Android: the value is
     * below the sensor's range). Readings come on change only, so the last one stands until the next.
     */
    fun onProximity(near: Boolean) {
        // Turning near starts the hold from the next sample: before it, only stillness could count.
        if (near && !this.near) faceDownSince = NONE
        this.near = near
    }

    /** Feed one sample; the answer is non-null on the sample that completes a gesture. */
    fun onSample(tMs: Long, x: Float, y: Float, z: Float): PanicSignal? {
        // A clock that went backwards proves nothing. The proximity reading stands: it is a state, not a time.
        if (lastT != NONE && tMs < lastT) resetKeepingProximity()
        val gap = if (lastT == NONE) 0L else tMs - lastT
        lastT = tMs
        val mag = sqrt(x * x + y * y + z * z)

        // Face down, on something: proximity "near", or else still. The S25's proximity sensor never read near
        // lying face down on a table, so it never locked (phone check P15.6 #2, 2026-11-24): stillness now counts
        // there too. A phone held overhead is still refused: a hand's tremor is not still.
        if (z < FACE_DOWN_Z) {
            var restart = faceDownSince == NONE || gap > MAX_GAP_MS
            if (!restart) {
                if (mag < minMag) minMag = mag
                if (mag > maxMag) maxMag = mag
                // Not still, and nothing says it lies on a surface: the hold begins again from this sample.
                if (maxMag - minMag > STILL_RANGE && !(hasProximity && near)) restart = true
            }
            if (restart) {
                faceDownSince = tMs
                minMag = mag
                maxMag = mag
            }
            if (tMs - faceDownSince >= FACE_DOWN_HOLD_MS) {
                resetKeepingProximity()
                return PanicSignal.FACE_DOWN
            }
        } else {
            faceDownSince = NONE
        }

        // Shake.
        val excess = mag - GRAVITY
        if (excess > shakeExcess) {
            if (!above && (lastPeakT == NONE || tMs - lastPeakT >= MIN_PEAK_GAP_MS)) {
                lastPeakT = tMs
                peaks.addLast(tMs)
            }
            above = true
        } else {
            above = false
        }
        while (peaks.isNotEmpty() && tMs - peaks.first() > SHAKE_WINDOW_MS) peaks.removeFirst()
        if (!shakeEnabled) peaks.clear() // jolts seen while it was off never count once it is on
        if (shakeEnabled && peaks.size >= SHAKE_PEAKS) {
            resetKeepingProximity()
            return PanicSignal.SHAKE
        }
        return null
    }

    private fun resetKeepingProximity() {
        val was = near
        reset()
        near = was
    }

    companion object {
        /** Standard gravity, m/s². */
        const val GRAVITY = 9.80665f

        /** Face down: z below this, in m/s² (a phone flat on its screen reads about -9.8). */
        const val FACE_DOWN_Z = -8f

        /** Face down must hold this long. */
        const val FACE_DOWN_HOLD_MS = 400L

        /**
         * With no proximity sensor: `|a|` must vary by less than this, m/s², over the hold (review I1).
         * A phone on a table varies by a few hundredths; a hand's tremor by several tenths. Tuned on the phones.
         */
        const val STILL_RANGE = 0.25f

        /** More than this between two samples breaks a face-down hold (a game-rate sensor sends about every 20 ms). */
        const val MAX_GAP_MS = 250L

        /** A shake peak: `|a| - g` above this, m/s². */
        const val SHAKE_EXCESS = 12f

        /** This many peaks ... */
        const val SHAKE_PEAKS = 3

        /** ... within this long. */
        const val SHAKE_WINDOW_MS = 800L

        /** Peaks closer than this are one jolt ringing (a debounce; a real shake peaks every 100 to 250 ms). */
        const val MIN_PEAK_GAP_MS = 60L

        /**
         * The shake line for an accelerometer whose range is [maximumRange] m/s² (review m3): [SHAKE_EXCESS],
         * or 55% of the range where the range is so small (a 2 g sensor) that a one-axis shake could not pass it.
         */
        fun shakeExcessFor(maximumRange: Float): Float =
            if (maximumRange > 0f) minOf(SHAKE_EXCESS, 0.55f * maximumRange) else SHAKE_EXCESS

        private const val NONE = Long.MIN_VALUE
    }
}

package com.cairnlabs.core.session

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P15.6: the detector against recorded-style sequences, 50 Hz (a sample every 20 ms, as
 * `SENSOR_DELAY_GAME` gives), on the JVM. The sequences are synthetic but shaped like the real
 * motions; the thresholds are tuned on both phones in the phone check.
 */
class PanicDetectorTest {

    private val g = 9.80665f
    private val dt = 20L

    private class Sample(val t: Long, val x: Float, val y: Float, val z: Float)

    /** Runs [samples] through [d]; the (time, signal) of the first answer, or null. */
    private fun firstSignal(d: PanicDetector, samples: List<Sample>): Pair<Long, PanicSignal>? {
        for (s in samples) d.onSample(s.t, s.x, s.y, s.z)?.let { return s.t to it }
        return null
    }

    private fun sequence(fromMs: Long, toMs: Long, f: (tSec: Float) -> Triple<Float, Float, Float>): List<Sample> =
        (fromMs..toMs step dt).map { t ->
            val (x, y, z) = f((t - fromMs) / 1000f)
            Sample(t, x, y, z)
        }

    private fun flat(fromMs: Long, toMs: Long, z: Float) = sequence(fromMs, toMs) { Triple(0.1f, -0.2f, z) }

    // ---- Face down --------------------------------------------------------------------------------

    @Test
    fun aPhoneLyingFaceUpNeverFires() {
        assertNull(firstSignal(PanicDetector(), flat(0, 60_000, g)))
    }

    @Test
    fun aPhoneLyingFaceDownFiresAfterFourHundredMilliseconds() {
        val (at, signal) = checkNotNull(firstSignal(PanicDetector(), flat(1_000, 4_000, -g)))
        assertEquals(PanicSignal.FACE_DOWN, signal)
        assertTrue(at - 1_000 in 400..420, "held 400 ms, no sooner: fired after ${at - 1_000}")
    }

    @Test
    fun faceDownForLessThanFourHundredMillisecondsDoesNotFire() {
        val samples = flat(0, 2_000, g) + flat(2_020, 2_360, -g) + flat(2_380, 6_000, g)
        assertNull(firstSignal(PanicDetector(), samples), "340 ms face down, then back up")
    }

    @Test
    fun turningThePhoneOverFiresOnlyOnceItLiesFaceDown() {
        // Face up, then rotated about x over one second to face down: z = g cos, y = g sin; then held.
        val up = flat(0, 1_000, g)
        val turn = sequence(1_020, 2_000) { t ->
            val theta = (PI * (t / 0.98f)).toFloat()
            Triple(0f, g * sin(theta), g * cos(theta))
        }
        val down = flat(2_020, 4_000, -g)
        val (at, signal) = checkNotNull(firstSignal(PanicDetector(), up + turn + down))
        assertEquals(PanicSignal.FACE_DOWN, signal)
        assertTrue(at in 1_400..2_500, "within about half a second of lying down: fired at $at")
    }

    @Test
    fun aPhoneHeldUprightOrTiltedSlightlyBelowTheLineDoesNotFire() {
        // z = -7.9 is above the line (-8); upright is z of 0.
        assertNull(firstSignal(PanicDetector(), flat(0, 5_000, -7.9f)))
        assertNull(firstSignal(PanicDetector(), sequence(0, 5_000) { Triple(0.2f, g, 0.3f) }))
    }

    @Test
    fun aStalledSensorStartsTheFaceDownHoldAgain() {
        val d = PanicDetector()
        // 200 ms of face down, a half-second silence, then two more samples: 540 ms since the first, but unproven.
        val samples = flat(0, 200, -g) + flat(700, 740, -g)
        assertNull(firstSignal(d, samples))
        // The hold that began at 700 completes at 1,100.
        val (at, _) = checkNotNull(firstSignal(d, flat(760, 2_000, -g)))
        assertTrue(at in 1_100..1_120, "fired at $at")
    }

    @Test
    fun aClockGoingBackwardsStartsAgain() {
        val d = PanicDetector()
        assertNull(firstSignal(d, flat(10_000, 10_300, -g)))
        // Time restarts at 0: the 300 ms before it do not count towards 400.
        assertNull(firstSignal(d, flat(0, 300, -g)))
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(d, flat(320, 1_000, -g))?.second)
    }

    @Test
    fun resetForgetsAHoldInProgress() {
        val d = PanicDetector()
        assertNull(firstSignal(d, flat(0, 380, -g)))
        d.reset()
        assertNull(firstSignal(d, flat(400, 600, -g)), "the 380 ms before the reset do not count")
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(d, flat(620, 2_000, -g))?.second)
    }

    @Test
    fun afterFiringItStartsFromNothing() {
        val d = PanicDetector()
        val (at, _) = checkNotNull(firstSignal(d, flat(0, 2_000, -g)))
        // The next sample begins a fresh hold: it does not fire again at once.
        assertNull(d.onSample(at + dt, 0f, 0f, -g))
        assertNull(d.onSample(at + 2 * dt, 0f, 0f, -g))
    }

    // ---- Shake ------------------------------------------------------------------------------------

    /** A shake along x at [hz] with [amplitude] m/s², gravity on z, for [lengthMs]. */
    private fun shake(fromMs: Long, lengthMs: Long, hz: Float, amplitude: Float) =
        sequence(fromMs, fromMs + lengthMs) { t -> Triple(amplitude * sin(2 * PI.toFloat() * hz * t), 0.5f, g) }

    @Test
    fun aHardShakeFires() {
        val samples = flat(0, 1_000, g) + shake(1_020, 1_500, hz = 4f, amplitude = 32f) + flat(2_540, 3_000, g)
        val (at, signal) = checkNotNull(firstSignal(PanicDetector(), samples))
        assertEquals(PanicSignal.SHAKE, signal)
        assertTrue(at - 1_000 <= PanicDetector.SHAKE_WINDOW_MS + 100, "within the window of the shake's start: $at")
    }

    @Test
    fun aFasterHardShakeFiresToo() {
        val samples = shake(0, 1_500, hz = 6f, amplitude = 35f)
        assertEquals(PanicSignal.SHAKE, firstSignal(PanicDetector(), samples)?.second)
    }

    @Test
    fun aGentleShakeDoesNot() {
        // |a| - g stays below 12: x amplitude 18 gives sqrt(18^2 + 9.8^2) - 9.8 = 10.5.
        assertNull(firstSignal(PanicDetector(), shake(0, 5_000, hz = 4f, amplitude = 18f)))
    }

    @Test
    fun walkingNeverFires() {
        // Heel strikes at 2 Hz: a vertical swing of 5 m/s² and a sideways one of 3, the phone tilted in the hand.
        val tilt = 0.5f
        val samples = sequence(0, 120_000) { t ->
            val v = 5f * sin(2 * PI.toFloat() * 2f * t) + 1.5f * sin(2 * PI.toFloat() * 4f * t)
            val s = 3f * sin(2 * PI.toFloat() * 1f * t)
            Triple(s, g * sin(tilt) + 0.5f * v, g * cos(tilt) + v)
        }
        assertNull(firstSignal(PanicDetector(), samples))
        // And a brisk run, 3 Hz and 9 m/s² on the axis of gravity: |a| - g reaches 9, still below 12.
        val run = sequence(0, 60_000) { t -> Triple(0f, 0f, g + 9f * sin(2 * PI.toFloat() * 3f * t)) }
        assertNull(firstSignal(PanicDetector(), run))
    }

    @Test
    fun puttingThePhoneDownFaceUpOnATableNeverFires() {
        // In the hand, a swing down to the table, a knock of 8 m/s² that rings down, then at rest face up.
        val approach = sequence(0, 800) { t -> Triple(0f, 2f * sin(PI.toFloat() * t), g - 3f * sin(PI.toFloat() * t)) }
        val knock = listOf(8f, 5f, -4f, 2.5f, -1.5f, 0.5f).mapIndexed { i, e -> Sample(820L + i * dt, 0f, 0f, g + e) }
        val rest = flat(940, 10_000, g)
        assertNull(firstSignal(PanicDetector(), approach + knock + rest))
    }

    @Test
    fun aPhoneDroppedFaceDownOnATableFires() {
        // A drop and a bounce, then at rest on its screen: the face-down rule, as intended.
        val fall = flat(0, 400, g)
        val bounce = listOf(15f, -20f, 8f).mapIndexed { i, z -> Sample(420L + i * dt, 0f, 0f, -g + z) }
        val rest = flat(480, 2_000, -g)
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(PanicDetector(), fall + bounce + rest)?.second)
    }

    private fun knock(t: Long, excess: Float, samples: Int = 2): List<Sample> =
        (0 until samples).map { toExcess(Sample(t + it * dt, 0f, 0f, g), excess) }

    /** A sample whose `|a| - g` is [excess], along x with gravity on z. */
    private fun toExcess(s: Sample, excess: Float): Sample {
        val mag = g + excess
        return Sample(s.t, sqrt(mag * mag - g * g), 0f, g)
    }

    private fun quiet(fromMs: Long, toMs: Long) = flat(fromMs, toMs, g)

    @Test
    fun oneOrTwoKnocksDoNotFire() {
        val one = quiet(0, 480) + knock(500, 20f) + quiet(540, 3_000)
        assertNull(firstSignal(PanicDetector(), one))
        val two = quiet(0, 480) + knock(500, 20f) + quiet(540, 760) + knock(780, 20f) + quiet(820, 3_000)
        assertNull(firstSignal(PanicDetector(), two))
    }

    @Test
    fun threeKnocksWithinTheWindowFireAndSlowOnesDoNot() {
        val fast = quiet(0, 480) + knock(500, 20f) + quiet(540, 680) + knock(700, 20f) + quiet(740, 880) + knock(900, 20f) + quiet(940, 2_000)
        assertEquals(PanicSignal.SHAKE, firstSignal(PanicDetector(), fast)?.second)
        // 500 ms apart: the third is 1,000 ms after the first, outside the 800 ms window.
        val slow = quiet(0, 480) + knock(500, 20f) + quiet(540, 980) + knock(1_000, 20f) + quiet(1_040, 1_480) + knock(1_500, 20f) + quiet(1_540, 4_000)
        assertNull(firstSignal(PanicDetector(), slow))
    }

    @Test
    fun oneLongHardPushIsOnePeakNotMany() {
        // 12 samples (240 ms) above the line with a ripple in them: one rising edge, plus ripple dips are not below the line.
        val push = (0 until 12).map { toExcess(Sample(500L + it * dt, 0f, 0f, g), 16f + (it % 2) * 4f) }
        assertNull(firstSignal(PanicDetector(), quiet(0, 480) + push + quiet(760, 3_000)))
    }

    @Test
    fun aRingingSingleKnockDoesNotCountAsThreePeaks() {
        // Above, below, above, below, above, below at 20 ms steps: three rising edges in 80 ms; the debounce counts two, never three.
        val ring = listOf(20f, 5f, 20f, 5f, 20f, 5f).mapIndexed { i, e -> toExcess(Sample(500L + i * dt, 0f, 0f, g), e) }
        assertNull(firstSignal(PanicDetector(), quiet(0, 480) + ring + quiet(620, 3_000)))
    }

    @Test
    fun shakeCanBeSwitchedOffAndFaceDownStillFires() {
        val d = PanicDetector(shakeEnabled = false)
        assertNull(firstSignal(d, shake(0, 2_000, hz = 4f, amplitude = 32f)))
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(d, flat(2_020, 3_000, -g))?.second)
    }

    @Test
    fun jerksSeenWhileShakeWasOffDoNotCountOnceItIsOn() {
        val d = PanicDetector(shakeEnabled = false)
        // Two knocks while off, then it is switched on and a third comes: only one counts.
        val before = quiet(0, 480) + knock(500, 20f) + quiet(540, 680) + knock(700, 20f) + quiet(740, 860)
        assertNull(firstSignal(d, before))
        d.shakeEnabled = true
        assertNull(firstSignal(d, knock(880, 20f) + quiet(920, 3_000)))
    }

    // ---- Face down means laid on something (review I1) ---------------------------------------------

    /** Screen down, resting: the readings barely move. */
    private fun restingFaceDown(fromMs: Long, toMs: Long) =
        sequence(fromMs, toMs) { t -> Triple(0.1f, -0.2f, -g + 0.04f * sin(2 * PI.toFloat() * 7f * t)) }

    /** Screen down in a hand, overhead: a tremor of a few tenths of a m/s². */
    private fun heldFaceDown(fromMs: Long, toMs: Long) =
        sequence(fromMs, toMs) { t -> Triple(0.3f * sin(2 * PI.toFloat() * 5f * t), 0.2f, -g + 0.3f * sin(2 * PI.toFloat() * 8f * t)) }

    private fun withProximity(near: Boolean?) = PanicDetector(hasProximity = true).also { d -> if (near != null) d.onProximity(near) }

    @Test
    fun lyingOnYourBackWithThePhoneOverheadDoesNotLock() {
        // Screen down, in the hand, nothing near it: with a proximity sensor (far) ...
        assertNull(firstSignal(withProximity(near = false), heldFaceDown(0, 60_000)))
        // (A perfectly steady phone on a stand over the bed now locks: stillness counts even when far, since the
        // S25's sensor never reads near on a table. Phone check P15.6 #2, 2026-11-24.)
        // ... and with no proximity sensor, the hand's tremor stops the hold.
        assertNull(firstSignal(PanicDetector(), heldFaceDown(0, 60_000)))
    }

    @Test
    fun theVaultCameraAimedAtTheCeilingDoesNotLock() {
        // The rear camera up, the screen to the floor, a hand under it: far, and trembling.
        assertNull(firstSignal(withProximity(near = false), heldFaceDown(0, 30_000)))
        assertNull(firstSignal(PanicDetector(), heldFaceDown(0, 30_000)))
    }

    @Test
    fun faceDownOnATableWithTheScreenCoveredLocksAfterFourHundredMilliseconds() {
        val (at, signal) = checkNotNull(firstSignal(withProximity(near = true), restingFaceDown(1_000, 4_000)))
        assertEquals(PanicSignal.FACE_DOWN, signal)
        assertTrue(at - 1_000 in 400..420, "fired after ${at - 1_000}")
    }

    @Test
    fun aCoveredScreenThatFacesUpDoesNotLock() {
        // In a pocket or at the ear: near, but the screen is not down.
        assertNull(firstSignal(withProximity(near = true), flat(0, 10_000, g)))
        assertNull(firstSignal(withProximity(near = true), sequence(0, 10_000) { Triple(0f, g, 0f) }))
    }

    @Test
    fun withAProximitySensorAPhoneThatHasGivenNoReadingYetCountsAsFar() {
        val d = withProximity(near = null)
        assertNull(firstSignal(d, heldFaceDown(0, 2_000)))
        d.onProximity(true)
        // Near: on a surface, so even a trembling reading counts.
        val (at, _) = checkNotNull(firstSignal(d, heldFaceDown(2_020, 4_000)))
        assertTrue(at - 2_020 in 400..420, "the hold began with the reading: fired after ${at - 2_020}")
    }

    @Test
    fun theScreenLeavingTheSurfaceBreaksTheHold() {
        val d = withProximity(near = true)
        assertNull(firstSignal(d, heldFaceDown(0, 300)))
        d.onProximity(false) // picked up a little: the screen no longer covered, and trembling
        assertNull(firstSignal(d, heldFaceDown(320, 600)))
        d.onProximity(true)
        val (at, _) = checkNotNull(firstSignal(d, heldFaceDown(620, 2_000)))
        assertTrue(at - 620 in 400..420, "a new hold from 620: fired after ${at - 620}")
    }

    @Test
    fun theProximityReadingSurvivesTheDetectorsOwnRestartsButNotAReset() {
        val d = withProximity(near = true)
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(d, restingFaceDown(0, 2_000))?.second)
        // After a signal it starts again, still covered: the next hold fires too.
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(d, restingFaceDown(2_020, 4_000))?.second)
        // reset() is a new registration: the reading must come again.
        d.reset()
        assertNull(firstSignal(d, heldFaceDown(5_000, 7_000)))
    }

    @Test
    fun aProximitySensorThatNeverReadsNearStillLocksAPhoneLyingStill() {
        // The S25: laid face down on a table, its proximity sensor still said far (phone check P15.6 #2, 2026-11-24).
        val (at, signal) = checkNotNull(firstSignal(withProximity(near = false), restingFaceDown(1_000, 4_000)))
        assertEquals(PanicSignal.FACE_DOWN, signal)
        assertTrue(at - 1_000 in 360..440, "fired after ${at - 1_000}")
        assertNull(firstSignal(withProximity(near = false), heldFaceDown(0, 20_000)), "far and trembling: no")
    }

    @Test
    fun withNoProximitySensorStillnessIsRequired() {
        assertEquals(PanicSignal.FACE_DOWN, firstSignal(PanicDetector(), restingFaceDown(0, 2_000))?.second)
        assertNull(firstSignal(PanicDetector(), heldFaceDown(0, 20_000)))
        // Trembling in the hand, then laid down: the hold counts from when it is still.
        val d = PanicDetector()
        assertNull(firstSignal(d, heldFaceDown(0, 1_000)))
        val (at, signal) = checkNotNull(firstSignal(d, restingFaceDown(1_020, 3_000)))
        assertEquals(PanicSignal.FACE_DOWN, signal)
        assertTrue(at - 1_020 in 360..440, "fired after ${at - 1_020}")
    }

    @Test
    fun aKnockWhileLayingItDownRestartsTheStillnessHold() {
        // Face down, a thump (a variation of 3 m/s²) at 300 ms, then still: 400 ms counted from the thump.
        val thump = listOf(Sample(300, 0.1f, -0.2f, -g - 3f), Sample(320, 0.1f, -0.2f, -g + 1f))
        val d = PanicDetector()
        assertNull(firstSignal(d, restingFaceDown(0, 280) + thump + restingFaceDown(340, 700)))
        val (at, _) = checkNotNull(firstSignal(d, restingFaceDown(720, 2_000)))
        assertTrue(at in 740..800, "the hold restarts as it settles, then 400 ms: fired at $at")
    }

    @Test
    fun theShakeLineFollowsTheAccelerometersRange() {
        assertEquals(12f, PanicDetector.shakeExcessFor(78.4f), "an 8 g sensor: the plan's line")
        assertEquals(12f, PanicDetector.shakeExcessFor(39.2f))
        assertEquals(0.55f * 19.6f, PanicDetector.shakeExcessFor(19.6f), "a 2 g sensor cannot reach 12")
        assertEquals(12f, PanicDetector.shakeExcessFor(0f), "an unknown range: the plan's line")
        // A shake that tops out at |a| - g = 10.7 fires with the line lowered for a 15 m/s² sensor only.
        val gentle = shake(0, 1_500, hz = 4f, amplitude = 18f)
        assertNull(firstSignal(PanicDetector(), gentle))
        assertEquals(PanicSignal.SHAKE, firstSignal(PanicDetector(shakeExcess = PanicDetector.shakeExcessFor(15f)), gentle)?.second)
    }

    @Test
    fun theThresholdsAreThePlans() {
        assertEquals(0.25f, PanicDetector.STILL_RANGE)
        assertEquals(-8f, PanicDetector.FACE_DOWN_Z)
        assertEquals(400L, PanicDetector.FACE_DOWN_HOLD_MS)
        assertEquals(12f, PanicDetector.SHAKE_EXCESS)
        assertEquals(3, PanicDetector.SHAKE_PEAKS)
        assertEquals(800L, PanicDetector.SHAKE_WINDOW_MS)
    }
}

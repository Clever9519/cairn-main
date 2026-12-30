package com.cairnlabs.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The calibration selection logic, driven by **fake timings**.
 *
 * This is the only honest way to test it. The decisions that matter are about
 * devices this machine is not — a 3 GB phone that cannot allocate 64 MiB, a slow
 * phone that overshoots a second, a fast phone that finishes in 40 ms — and
 * waiting on real `crypto_pwhash` runs would test the clock, not the logic.
 * [LibsodiumArgon2idProbe] is the real measurement and is exercised separately.
 *
 * The property every one of these guards is spec §2.1's: **memory may only move
 * downward from 64 MiB and never below 19 MiB.** Calibrating upward would let a
 * vault become unopenable on the phone it is restored onto, which is permanent
 * loss of the recovery path.
 */
class Argon2idCalibratorTest {

    private val ceiling = VaultCrypto.MEMLIMIT_MAX // 64 MiB
    private val floor = VaultCrypto.MEMLIMIT_MIN // 19 MiB

    /**
     * A probe whose timing is a function of the cost, as a real device's would
     * be: linear in passes, linear in memory, scaled by how fast the device is.
     *
     * @param millisPerPassAt64MiB how long one pass of 64 MiB takes.
     * @param maxAllocatableBytes anything above this fails to allocate.
     */
    private class FakeDevice(
        val millisPerPassAt64MiB: Long,
        val maxAllocatableBytes: Long = Long.MAX_VALUE,
    ) : Argon2idProbe {
        val calls = mutableListOf<Pair<Long, Long>>()

        override fun measure(opsLimit: Long, memLimit: Long): Argon2idProbeResult {
            calls += opsLimit to memLimit
            if (memLimit > maxAllocatableBytes) return Argon2idProbeResult.AllocationFailed
            val perPass = millisPerPassAt64MiB * memLimit / VaultCrypto.MEMLIMIT_MAX
            return Argon2idProbeResult.Completed(opsLimit * perPass)
        }
    }

    // ---- The invariant that matters most ------------------------------------

    @Test
    fun memoryIsNeverRaisedAboveTheCeilingOnAnyDevice() {
        // Sweep from absurdly fast to very slow. No device, however quick, may
        // ever be given more than 64 MiB.
        listOf(1L, 2L, 5L, 10L, 50L, 100L, 250L, 500L, 1000L, 5000L).forEach { perPass ->
            val result = Argon2idCalibrator.calibrate(FakeDevice(perPass))
            assertTrue(
                result.parameters.memLimit <= ceiling,
                "memlimit ${result.parameters.memLimit} exceeds the ceiling at ${perPass}ms/pass",
            )
            assertTrue(
                result.parameters.memLimit >= floor,
                "memlimit ${result.parameters.memLimit} is below the floor at ${perPass}ms/pass",
            )
            assertTrue(
                result.parameters.opsLimit >= VaultCrypto.OPSLIMIT_MIN,
                "opslimit below the floor at ${perPass}ms/pass",
            )
        }
    }

    @Test
    fun everyLadderRungIsInsideTheSpecBounds() {
        Argon2idCalibrator.MEMORY_LADDER.forEach { mem ->
            assertTrue(mem in floor..ceiling, "$mem is outside the spec §2.1 bounds")
            assertEquals(0L, mem % 1024, "$mem is not a whole number of KiB")
        }
        assertEquals(ceiling, Argon2idCalibrator.MEMORY_LADDER.first(), "must start at the ceiling")
        assertEquals(floor, Argon2idCalibrator.MEMORY_LADDER.last(), "must end at the floor")
        assertEquals(
            Argon2idCalibrator.MEMORY_LADDER.sortedDescending(),
            Argon2idCalibrator.MEMORY_LADDER,
            "the ladder must descend; calibration only ever steps memory down",
        )
    }

    // ---- A typical phone ----------------------------------------------------

    @Test
    fun aMidRangePhoneKeepsTheFullSixtyFourMiB() {
        // 250 ms per pass at 64 MiB: 3 passes is 750 ms, already on target.
        val device = FakeDevice(millisPerPassAt64MiB = 250)
        val result = Argon2idCalibrator.calibrate(device)

        assertEquals(ceiling, result.parameters.memLimit, "memory should not be reduced")
        assertEquals(3L, result.parameters.opsLimit)
        assertEquals(750L, result.measuredMillis)
        assertEquals(1, result.probeCount, "one probe is enough when the default is on target")
        assertFalse(result.steppedDownForMemory)
        assertFalse(result.steppedDownForSpeed)
        assertFalse(result.atFloor)
    }

    @Test
    fun aFastPhoneGetsMorePassesAndKeepsTheFullMemory() {
        // 20 ms per pass: the default 3 passes takes 60 ms, far too quick.
        val result = Argon2idCalibrator.calibrate(FakeDevice(millisPerPassAt64MiB = 20))

        assertEquals(ceiling, result.parameters.memLimit, "memory stays at the ceiling")
        assertTrue(result.parameters.opsLimit > 3L, "passes should rise on a fast device")
        assertTrue(
            result.measuredMillis!! in
                Argon2idCalibrator.TARGET_MIN_MILLIS..Argon2idCalibrator.TARGET_MAX_MILLIS,
            "landed at ${result.measuredMillis} ms, outside the target window",
        )
        assertFalse(result.steppedDownForMemory)
    }

    @Test
    fun anAbsurdlyFastDeviceIsClampedRatherThanTrusted() {
        // 0 ms per pass. A real device cannot do this; a bad measurement can.
        val result = Argon2idCalibrator.calibrate(FakeDevice(millisPerPassAt64MiB = 0))
        assertEquals(
            Argon2idParameters.MAX_OPSLIMIT,
            result.parameters.opsLimit,
            "passes must be clamped, not taken from a nonsense timing",
        )
        assertEquals(ceiling, result.parameters.memLimit)
    }

    // ---- The 3 GB phone, which is the case P3.2 exists for ------------------

    @Test
    fun aPhoneThatCannotAllocateSixtyFourMiBStepsMemoryDown() {
        // Allocation fails above 32 MiB.
        val device = FakeDevice(millisPerPassAt64MiB = 250, maxAllocatableBytes = 33_554_432L)
        val result = Argon2idCalibrator.calibrate(device)

        assertEquals(33_554_432L, result.parameters.memLimit, "should settle at 32 MiB")
        assertTrue(result.steppedDownForMemory, "must record that memory was reduced")
        assertFalse(result.atFloor)

        // It tried the bigger rungs first, in order, and only stepped down on
        // failure. Preferring memory over passes is the point.
        assertEquals(
            listOf(67_108_864L, 50_331_648L, 33_554_432L),
            device.calls.map { it.second }.distinct(),
            "must try the most memory first and step down",
        )
    }

    @Test
    fun aVerySlowPhoneTradesMemoryForTime() {
        // 2000 ms per pass at 64 MiB: even 2 passes is 4 s, far over budget.
        // Dropping memory is the only lever left.
        val result = Argon2idCalibrator.calibrate(FakeDevice(millisPerPassAt64MiB = 2000))

        assertTrue(
            result.parameters.memLimit < ceiling,
            "memory should have been reduced for speed",
        )
        assertTrue(result.steppedDownForSpeed, "must record why memory was reduced")
        assertFalse(
            result.steppedDownForMemory,
            "nothing failed to allocate; this was a speed decision, not a memory one",
        )
    }

    @Test
    fun anExtremelySlowPhoneStopsAtTheFloorAndAcceptsASlowUnlock() {
        // 20 s per pass. Nothing in the permitted range gets near the budget.
        val result = Argon2idCalibrator.calibrate(FakeDevice(millisPerPassAt64MiB = 20_000))

        assertEquals(Argon2idParameters.FLOOR, result.parameters)
        assertTrue(result.atFloor)
        assertTrue(
            result.measuredMillis!! > Argon2idCalibrator.TARGET_MAX_MILLIS,
            "the unlock really is over budget here, and that is the correct outcome",
        )
        // The floor is a format rule. A slow unlock is the right answer; a weak
        // vault is not.
        assertEquals(floor, result.parameters.memLimit)
        assertEquals(VaultCrypto.OPSLIMIT_MIN, result.parameters.opsLimit)
    }

    @Test
    fun aPhoneThatCannotAllocateEvenTheFloorIsRefusedAVault() {
        val device = FakeDevice(millisPerPassAt64MiB = 100, maxAllocatableBytes = 1024L)
        val failure = assertFailsWith<Argon2idCalibrationException> {
            Argon2idCalibrator.calibrate(device)
        }
        assertTrue(
            failure.message!!.contains("19 MiB"),
            "the message should name the floor it could not reach: ${failure.message}",
        )
        // It must have genuinely tried every rung before giving up.
        assertEquals(
            Argon2idCalibrator.MEMORY_LADDER,
            device.calls.map { it.second }.distinct(),
        )
    }

    // ---- Budget ------------------------------------------------------------

    @Test
    fun calibrationStaysWithinItsProbeBudget() {
        // Worst case: every rung is tried and each uses its full allowance.
        val maximum = Argon2idCalibrator.MEMORY_LADDER.size *
            Argon2idCalibrator.MAX_PROBES_PER_RUNG
        listOf(0L, 1L, 20L, 250L, 400L, 900L, 2000L, 20_000L).forEach { perPass ->
            val device = FakeDevice(perPass)
            val result = Argon2idCalibrator.calibrate(device)
            assertTrue(
                result.probeCount <= maximum,
                "${result.probeCount} probes at ${perPass}ms/pass exceeds the budget of $maximum",
            )
            assertEquals(result.probeCount, device.calls.size, "probeCount must be the truth")
        }
    }

    @Test
    fun aDeviceUnderMemoryPressureMidCalibrationDoesNotProduceBadParameters() {
        // Allocation succeeds at first and then starts failing: a plausible
        // thing for Android to do while another app is being killed.
        val device = object : Argon2idProbe {
            var callCount = 0
            override fun measure(opsLimit: Long, memLimit: Long): Argon2idProbeResult {
                callCount++
                if (callCount == 1) return Argon2idProbeResult.Completed(60)
                return Argon2idProbeResult.AllocationFailed
            }
        }
        val result = Argon2idCalibrator.calibrate(device)
        // Whatever it settles on must still be a legal parameter set — the
        // Argon2idParameters constructor guarantees that, and this is the test
        // that the calibrator cannot talk its way around it.
        assertTrue(result.parameters.memLimit in floor..ceiling)
        assertTrue(result.parameters.opsLimit >= VaultCrypto.OPSLIMIT_MIN)
    }

    // ---- The extrapolation -------------------------------------------------

    @Test
    fun passesForScalesLinearlyAndClamps() {
        // 250 ms per pass measured at 3 passes -> 750 ms, 3 passes is right.
        assertEquals(3L, Argon2idCalibrator.passesFor(measuredMillis = 750, atOpsLimit = 3))
        // 60 ms at 3 passes is 20 ms per pass -> 37 passes for 750 ms.
        assertEquals(37L, Argon2idCalibrator.passesFor(measuredMillis = 60, atOpsLimit = 3))
        // Far too slow: clamped to the floor, never below it.
        assertEquals(
            VaultCrypto.OPSLIMIT_MIN,
            Argon2idCalibrator.passesFor(measuredMillis = 9_000, atOpsLimit = 3),
        )
        // A zero measurement must not divide by zero, and must clamp.
        assertEquals(
            Argon2idParameters.MAX_OPSLIMIT,
            Argon2idCalibrator.passesFor(measuredMillis = 0, atOpsLimit = 3),
        )
    }
}

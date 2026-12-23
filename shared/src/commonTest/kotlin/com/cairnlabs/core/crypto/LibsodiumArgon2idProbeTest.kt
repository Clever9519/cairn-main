package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The real probe and a real end-to-end calibration, against actual libsodium.
 *
 * **This test asserts invariants, never specific parameters or timings.** What
 * it picks depends entirely on the machine it runs on, which is the point of
 * calibration — a CI runner, this laptop and a 3 GB phone should all get
 * different answers and all of them are correct. [Argon2idCalibratorTest] is
 * where the decisions themselves are pinned, with fake timings.
 *
 * What this does prove, and nothing else does: that [LibsodiumArgon2idProbe]
 * actually runs `crypto_pwhash`, times it, reports a sane duration, and that the
 * calibrator drives it to a legal parameter set without throwing.
 *
 * It costs a few seconds, because each probe deliberately takes about as long as
 * a real unlock.
 */
class LibsodiumArgon2idProbeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun theProbeRunsARealDerivationAndTimesIt() {
        val result = LibsodiumArgon2idProbe().measure(
            opsLimit = Argon2idParameters.FLOOR.opsLimit,
            memLimit = Argon2idParameters.FLOOR.memLimit,
        )

        val completed = result as? Argon2idProbeResult.Completed
            ?: error(
                "The floor parameters (19 MiB, 2 passes) failed to allocate on the " +
                    "machine running the tests. That is a real problem: the format " +
                    "cannot go lower, so this machine could not create a vault.",
            )

        assertTrue(completed.durationMillis >= 0, "a duration cannot be negative")
        assertTrue(
            completed.durationMillis < 60_000,
            "19 MiB / 2 passes took ${completed.durationMillis} ms, which means " +
                "either the measurement is wrong or something is badly misconfigured",
        )
    }

    @Test
    fun aRealCalibrationProducesLegalParameters() {
        val result = Argon2idCalibrator.calibrate(LibsodiumArgon2idProbe())

        // Spec §2.1's bounds. The Argon2idParameters constructor already
        // enforces these, so this is belt and braces on the one path that uses
        // real timings rather than fabricated ones.
        assertTrue(
            result.parameters.memLimit in VaultCrypto.MEMLIMIT_MIN..VaultCrypto.MEMLIMIT_MAX,
            "memlimit out of bounds: ${result.parameters}",
        )
        assertTrue(
            result.parameters.opsLimit >= VaultCrypto.OPSLIMIT_MIN,
            "opslimit below the floor: ${result.parameters}",
        )
        assertTrue(
            result.probeCount <= Argon2idCalibrator.MEMORY_LADDER.size *
                Argon2idCalibrator.MAX_PROBES_PER_RUNG,
            "probe budget exceeded: ${result.probeCount}",
        )

        // Printed rather than asserted: it is genuinely useful to see what this
        // machine chose when reading a CI log, and genuinely wrong to depend on
        // it. No secrets here — cost parameters and a duration.
        println(
            "Argon2id calibration on this machine: ${result.parameters}, " +
                "measured ${result.measuredMillis} ms over ${result.probeCount} probe(s), " +
                "steppedDownForMemory=${result.steppedDownForMemory}, " +
                "steppedDownForSpeed=${result.steppedDownForSpeed}, " +
                "atFloor=${result.atFloor}",
        )
    }
}

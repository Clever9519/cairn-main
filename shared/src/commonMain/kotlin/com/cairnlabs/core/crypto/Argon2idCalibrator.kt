package com.cairnlabs.core.crypto

/**
 * What one timed `crypto_pwhash` run produced.
 */
sealed interface Argon2idProbeResult {

    /** It ran, and took this long. */
    data class Completed(val durationMillis: Long) : Argon2idProbeResult

    /**
     * It could not allocate the memory it was asked for.
     *
     * libsodium returns `-1` for both a bad parameter set and a failed
     * allocation, and does not distinguish them. Since the calibrator only ever
     * probes parameter sets that are valid by construction (every rung of
     * [Argon2idCalibrator.MEMORY_LADDER] is inside the spec §2.1 bounds, and
     * passes are always at least the floor), an allocation failure is the only
     * cause that can actually occur — so a failure is reported as this. The
     * ambiguity is real and is why the probe must not be handed arbitrary
     * parameters.
     */
    data object AllocationFailed : Argon2idProbeResult
}

/**
 * Runs `crypto_pwhash` once at the given cost and reports how long it took.
 *
 * Injected so that [Argon2idCalibrator] can be unit-tested with fake timings:
 * the selection logic is what has to be right, and it cannot be tested by
 * actually waiting on a real device that this machine does not have.
 */
fun interface Argon2idProbe {
    fun measure(opsLimit: Long, memLimit: Long): Argon2idProbeResult
}

/**
 * The outcome of calibration: the parameters to store in the header, plus
 * enough context to explain them.
 *
 * @param parameters what to write into the vault header.
 * @param measuredMillis the last measured unlock time at [parameters]. Null when
 *   the chosen parameters were never measured directly, which happens only when
 *   calibration ran out of its probe budget and accepted a corrected estimate.
 * @param probeCount how many `crypto_pwhash` runs it took. Useful for the
 *   progress indicator in P5.2 and for asserting the budget in tests.
 * @param steppedDownForMemory true when the device could not allocate 64 MiB and
 *   calibration had to settle for less. **Worth surfacing to the user** in P5.4,
 *   because it means this vault is protected by less memory hardness than the
 *   format's default, and that is a fact about their device they cannot see
 *   anywhere else.
 * @param steppedDownForSpeed true when 64 MiB allocated fine but was too slow
 *   even at the minimum passes, so memory was reduced to stay inside the time
 *   budget.
 * @param atFloor true when calibration ended at [Argon2idParameters.FLOOR] and
 *   could not go lower by format rule, whatever the timing said.
 */
data class Argon2idCalibration(
    val parameters: Argon2idParameters,
    val measuredMillis: Long?,
    val probeCount: Int,
    val steppedDownForMemory: Boolean,
    val steppedDownForSpeed: Boolean,
    val atFloor: Boolean,
)

/** Not even the floor parameters could be allocated. A vault cannot be created. */
class Argon2idCalibrationException(message: String) : Exception(message)

/**
 * Chooses Argon2id parameters for a new vault on this device.
 *
 * ### The two rules that are not ours to bend
 *
 * Spec §2.1 makes 64 MiB a **ceiling, not a default**, and the reasoning is the
 * one thing to understand before changing anything here. Parameters travel with
 * the vault, inside the key slots' associated data. If calibration raised memory
 * on a fast phone, the backup from that phone could need more memory to unlock
 * than the phone it is restored onto has — and there is no way out, because you
 * cannot unwrap a slot without running the KDF at the parameters it was wrapped
 * under, and you cannot lower those without first unwrapping. That is permanent
 * loss of the recovery path, so:
 *
 * - **memory only ever moves downward** from 64 MiB, toward the 19 MiB floor;
 * - **passes may rise freely**, because passes cost time and not memory, and
 *   time is portable.
 *
 * ### The search
 *
 * Walk [MEMORY_LADDER] from most memory to least, and at each rung try to land
 * the unlock time inside [TARGET_MIN_MILLIS]..[TARGET_MAX_MILLIS]:
 *
 * 1. Measure at the default 3 passes. If the memory will not allocate, drop to
 *    the next rung.
 * 2. Extrapolate: Argon2id's time is close to linear in passes for fixed memory,
 *    so scale the measurement toward [TARGET_MILLIS] and measure again.
 * 3. If that is still outside the window, correct once more from the second
 *    measurement and accept.
 *
 * A rung is abandoned for being too slow only when even the minimum passes would
 * overshoot the budget — there is nothing else left to reduce at that point
 * except memory. The last rung is never abandoned: at the floor the format
 * forbids going lower, so a slow unlock is accepted rather than a weak vault.
 *
 * Prefer more memory over fewer passes throughout. Memory hardness is what makes
 * GPU and ASIC attacks expensive; passes only buy linear time.
 *
 * ### What this cannot decide
 *
 * The caller runs this **off the main thread** (P5.2 wires it to a progress
 * indicator) and stores [Argon2idCalibration.parameters] in the vault header.
 * Nothing here touches a header or a thread, which is also what makes it
 * testable.
 */
object Argon2idCalibrator {

    /** Spec P3.2's budget: half a second to a second per unlock. */
    const val TARGET_MIN_MILLIS = 500L
    const val TARGET_MAX_MILLIS = 1000L

    /** What the search aims at, the middle of the window. */
    const val TARGET_MILLIS = 750L

    /** At most this many `crypto_pwhash` runs per memory rung. */
    const val MAX_PROBES_PER_RUNG = 3

    /**
     * Memory, most to least, every rung inside the spec §2.1 bounds and every
     * rung an exact multiple of 1024 so libsodium's conversion to KiB is lossless.
     *
     * 64, 48, 32, 24 and 19 MiB. The gaps widen toward the top because the
     * difference between 64 and 48 MiB matters far less than the difference
     * between 24 and 19.
     */
    val MEMORY_LADDER = listOf(
        67_108_864L, // 64 MiB, the default and the ceiling
        50_331_648L, // 48 MiB
        33_554_432L, // 32 MiB
        25_165_824L, // 24 MiB
        19_922_944L, // 19 MiB, the OWASP floor
    )

    fun calibrate(probe: Argon2idProbe): Argon2idCalibration {
        var probeCount = 0
        var memoryStepDowns = 0
        var speedStepDowns = 0

        MEMORY_LADDER.forEachIndexed { rung, memLimit ->
            val isLastRung = rung == MEMORY_LADDER.lastIndex

            // --- 1. Measure at the default passes. ---
            var opsLimit = VaultCrypto.OPSLIMIT_DEFAULT
            var measured = when (val r = probe.measure(opsLimit, memLimit).also { probeCount++ }) {
                is Argon2idProbeResult.AllocationFailed -> {
                    memoryStepDowns++
                    return@forEachIndexed // try less memory
                }
                is Argon2idProbeResult.Completed -> r.durationMillis
            }

            // --- 2. Would even the minimum passes overshoot the budget? ---
            // Extrapolation, not a probe: it costs nothing and there is nothing
            // left to reduce at this rung except memory.
            val millisAtMinimumPasses = scale(measured, opsLimit, VaultCrypto.OPSLIMIT_MIN)
            if (millisAtMinimumPasses > TARGET_MAX_MILLIS && !isLastRung) {
                speedStepDowns++
                return@forEachIndexed // too slow here; try less memory
            }

            // --- 3. Aim at the middle of the window, then verify. ---
            // Hold on to the last parameters that actually ran. A refinement
            // probe can fail even though memory did not change, if the device
            // came under pressure in between — and in that case the right answer
            // is the measurement already in hand, not to discard a working
            // parameter set and go looking for less memory. (An earlier version
            // of this loop did exactly that, and a test of a device whose
            // allocations start failing mid-calibration caught it: it threw away
            // a good 64 MiB measurement and then refused to create a vault at
            // all.)
            var bestOps = opsLimit
            var bestMillis = measured
            var probesHere = 1
            while (probesHere < MAX_PROBES_PER_RUNG) {
                if (measured in TARGET_MIN_MILLIS..TARGET_MAX_MILLIS) break

                val next = passesFor(measured, opsLimit)
                if (next == opsLimit) break // clamped; no further move possible

                opsLimit = next
                when (val r = probe.measure(opsLimit, memLimit).also { probeCount++ }) {
                    is Argon2idProbeResult.AllocationFailed -> {
                        opsLimit = bestOps
                        measured = bestMillis
                        break
                    }
                    is Argon2idProbeResult.Completed -> {
                        measured = r.durationMillis
                        bestOps = opsLimit
                        bestMillis = measured
                    }
                }
                probesHere++
            }

            val parameters = Argon2idParameters(opsLimit = opsLimit, memLimit = memLimit)
            return Argon2idCalibration(
                parameters = parameters,
                measuredMillis = measured,
                probeCount = probeCount,
                steppedDownForMemory = memoryStepDowns > 0,
                steppedDownForSpeed = speedStepDowns > 0,
                atFloor = parameters == Argon2idParameters.FLOOR,
            )
        }

        throw Argon2idCalibrationException(
            "Argon2id could not run at any permitted memory cost, down to " +
                "${VaultCrypto.MEMLIMIT_MIN / 1024 / 1024} MiB. This device cannot " +
                "create a vault safely, and lowering the cost further is not " +
                "permitted by the format (spec §2.1).",
        )
    }

    /**
     * Passes needed to move [measuredMillis] at [atOpsLimit] toward
     * [TARGET_MILLIS], clamped to the permitted range.
     *
     * Linear in passes, which is how Argon2id behaves for fixed memory. The
     * estimate is slightly conservative: the first pass also pays for filling
     * the memory, so per-pass cost is overstated and the result errs toward
     * fewer passes — the direction that risks a fast unlock rather than one that
     * blows the budget.
     */
    internal fun passesFor(measuredMillis: Long, atOpsLimit: Long): Long {
        // A measurement of zero means the clock was too coarse to see it, not
        // that the work was free. Treat it as one millisecond so the estimate
        // pushes passes up rather than dividing by zero.
        val perPass = maxOf(1L, measuredMillis / atOpsLimit)
        val wanted = TARGET_MILLIS / perPass
        return wanted.coerceIn(VaultCrypto.OPSLIMIT_MIN, Argon2idParameters.MAX_OPSLIMIT)
    }

    /** Linear scaling of a measurement from one pass count to another. */
    private fun scale(measuredMillis: Long, fromOps: Long, toOps: Long): Long =
        measuredMillis * toOps / fromOps
}

package com.cairnlabs.core.crypto

import kotlin.time.TimeSource

/**
 * The real probe: runs `crypto_pwhash` on this device and times it.
 *
 * **Run this off the main thread.** Each call deliberately takes on the order of
 * a second, which is the whole point of the measurement. P5.2 wires it to the
 * first-run progress indicator.
 *
 * The inputs are throwaway random bytes of the size a real pattern produces.
 * Argon2id's cost does not depend on the password's contents and, for inputs
 * this short, not meaningfully on its length either — so a measurement taken
 * with random bytes predicts the real unlock accurately. They are random rather
 * than fixed so that nothing here could ever be mistaken for a derivation whose
 * output matters, and they are wiped like any other key material.
 *
 * Uses a monotonic clock, not wall time: a clock adjustment mid-measurement
 * would otherwise produce a nonsensical duration and, through the calibrator, a
 * nonsensical parameter choice.
 */
class LibsodiumArgon2idProbe : Argon2idProbe {

    override fun measure(opsLimit: Long, memLimit: Long): Argon2idProbeResult {
        val password = VaultCrypto.randomBytes(PROBE_PASSWORD_BYTES)
        val salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES)
        try {
            val start = TimeSource.Monotonic.markNow()
            val derived = try {
                VaultCrypto.deriveKeyFromPassword(
                    password = password,
                    salt = salt,
                    opsLimit = opsLimit,
                    memLimit = memLimit,
                )
            } catch (e: IllegalStateException) {
                // libsodium returned non-zero. It does not distinguish a bad
                // parameter set from a failed allocation, and the calibrator
                // only ever asks for parameter sets that are valid by
                // construction — so this is an allocation failure.
                return Argon2idProbeResult.AllocationFailed
            }
            val elapsed = start.elapsedNow().inWholeMilliseconds
            derived.close()
            return Argon2idProbeResult.Completed(elapsed)
        } finally {
            VaultCrypto.wipe(password)
            VaultCrypto.wipe(salt)
        }
    }

    private companion object {
        /** Six dots is the shortest pattern P5.1 permits, one byte per dot. */
        const val PROBE_PASSWORD_BYTES = 6
    }
}

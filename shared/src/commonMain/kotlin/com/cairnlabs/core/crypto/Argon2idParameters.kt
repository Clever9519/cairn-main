package com.cairnlabs.core.crypto

/**
 * The Argon2id cost parameters of one vault, as stored in its header.
 *
 * **These live in the vault header, never in a global setting** (spec §2.1). A
 * vault created years ago on a slow phone keeps the parameters it was created
 * with, because they are what its key slots were wrapped under; and a vault
 * created on a fast phone is not weakened by later being opened on a slow one.
 *
 * The bounds are checked here as well as in
 * [VaultCrypto.deriveKeyFromPassword], because this type is also what
 * calibration returns and what Phase 4 will write into a header. An
 * out-of-bounds value must be impossible to construct, not merely rejected at
 * the point of use.
 */
data class Argon2idParameters(
    val opsLimit: Long,
    val memLimit: Long,
) {
    init {
        require(opsLimit >= VaultCrypto.OPSLIMIT_MIN) {
            "opslimit $opsLimit is below the floor of ${VaultCrypto.OPSLIMIT_MIN} (spec §2.1)"
        }
        require(opsLimit <= MAX_OPSLIMIT) {
            "opslimit $opsLimit exceeds the format ceiling of $MAX_OPSLIMIT (spec §2.1)"
        }
        require(memLimit in VaultCrypto.MEMLIMIT_MIN..VaultCrypto.MEMLIMIT_MAX) {
            "memlimit $memLimit is outside the format bounds " +
                "${VaultCrypto.MEMLIMIT_MIN}..${VaultCrypto.MEMLIMIT_MAX} (spec §2.1)"
        }
    }

    /** For logs and the Settings screen. Carries no secrets. */
    override fun toString(): String =
        "Argon2idParameters(passes=$opsLimit, memory=${memLimit / 1024 / 1024} MiB)"

    companion object {
        /**
         * Spec §2.1's starting point, which is **also the memory ceiling**:
         * 64 MiB and 3 passes.
         */
        val DEFAULT = Argon2idParameters(
            opsLimit = VaultCrypto.OPSLIMIT_DEFAULT,
            memLimit = VaultCrypto.MEMLIMIT_DEFAULT,
        )

        /**
         * The weakest the format permits: 19 MiB and 2 passes, the OWASP floor.
         * Calibration may arrive here on a slow or memory-starved phone and must
         * never go past it.
         */
        val FLOOR = Argon2idParameters(
            opsLimit = VaultCrypto.OPSLIMIT_MIN,
            memLimit = VaultCrypto.MEMLIMIT_MIN,
        )

        /**
         * The format's ceiling on passes (spec §2.1), so calibration can never
         * write a vault that a reader refuses.
         *
         * Memory is capped at 64 MiB, so raising passes is the only way
         * calibration can add work on a fast device — a real defence, since
         * passes multiply the attacker's cost as much as ours. Up to this
         * ceiling. Beyond it, a value is either a mismeasurement (a timing of
         * near zero, a descheduled thread) or, in a header, a hang.
         */
        const val MAX_OPSLIMIT = VaultCrypto.OPSLIMIT_MAX
    }
}

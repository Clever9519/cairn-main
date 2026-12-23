package com.cairnlabs.core.unlock

/**
 * How long each wrong pattern or PIN locks the pad (P5.3, decision 1).
 * [com.cairnlabs.core.format.Lockout] measures the time; this only decides it.
 *
 * The first [FREE_ATTEMPTS] wrong guesses cost nothing. Then 30 s, 1 min,
 * 5 min, 15 min and 30 min, and an hour for every one from the tenth on. At an
 * hour a guess, trying every 6-dot pattern takes about three years.
 *
 * Only the pattern or PIN is rate-limited, never the recovery phrase: 128
 * bits cannot be guessed, so a damaged counter can never keep the owner out
 * of their own phrase.
 */
object LockoutPolicy {
    const val FREE_ATTEMPTS = 4
    private const val SECOND = 1_000L
    private const val MINUTE = 60 * SECOND

    /** The longest step, and the count at which it starts. */
    const val LONGEST_MS = 60 * MINUTE
    const val LONGEST_FROM = 10L

    private val steps = longArrayOf(30 * SECOND, MINUTE, 5 * MINUTE, 15 * MINUTE, 30 * MINUTE)

    /** The lockout that follows the [failedAttempts]-th wrong guess in a row. */
    fun delayAfter(failedAttempts: Long): Long {
        require(failedAttempts >= 0)
        if (failedAttempts <= FREE_ATTEMPTS) return 0
        val i = failedAttempts - FREE_ATTEMPTS - 1
        return if (i < steps.size) steps[i.toInt()] else LONGEST_MS
    }

    /**
     * What a damaged `vault.attempts` becomes (spec §8): the count at which
     * the longest step starts, and that step from now. It fails closed for
     * delays. It is the count of a damaged file, not of real failures, which
     * P5.4's auto-wipe must not treat as recorded failures (§8 rule 2).
     */
    const val DAMAGED_FAILED_ATTEMPTS = LONGEST_FROM
}

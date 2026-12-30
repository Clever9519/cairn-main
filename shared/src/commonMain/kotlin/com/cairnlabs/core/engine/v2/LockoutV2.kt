package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.format.v2.AttemptsV2

/**
 * The v2 wrong-guess rule (spec v2 §11, W-4), as arithmetic on the 32-byte
 * counter. The delays and the auto-wipe stay v1's, by the count
 * (`unlock/LockoutPolicy`); what changes is how the count comes down.
 *
 * - **Every wrong guess** is written with `lockout_started_at` = now, even
 *   one of the four free ones: that time is the clock both for the delay and
 *   for the fall.
 * - **An unlock clears the count** and ends any delay: [afterUnlock] (since
 *   2026-11-25; W-4 had it put back the count from before the guess). Any
 *   other right entry (a current PIN, a new secret checked) still puts back
 *   the state written before this guess, its delay ended: [afterSuccess].
 * - **The count falls by one for every 2 hours** since the last wrong guess,
 *   measured from boot like a delay; a reboot starts the 2 hours again:
 *   [fall]. When a fall is applied the clock moves forward by the hours
 *   used. No delay is running by then: the longest is one hour.
 */
object LockoutV2 {

    /** The state to write for a wrong guess that brings the count to [failedAttempts], with [delayMs] to wait. */
    fun wrongGuess(failedAttempts: Long, delayMs: Long, clock: LockoutClock): AttemptsState.Known =
        AttemptsState.Known(
            failedAttempts = failedAttempts,
            bootCount = clock.bootCount() ?: 0,
            lockoutStartedAt = clock.sinceBootMs(),
            lockoutMs = delayMs,
        )

    /** A right entry anywhere but the unlock screen (a current PIN, a new secret checked): the state from before this guess, its delay ended. */
    fun afterSuccess(before: AttemptsState.Known): AttemptsState.Known = before.copy(lockoutMs = 0)

    /**
     * An unlock from the unlock screen: the count goes back to 0 and any delay ends (Owner, 2026-11-25, undoing W-4
     * for the unlock: "once I login with the correct password the wrong password timeout to be reset"). He accepted
     * the cost: whoever knows a decoy's PIN can reset the count by opening the decoy, so the delays no longer limit
     * their guesses at the real PIN (spec v2 §11, SECURITY_REVIEW). Checking a new secret never clears it.
     */
    fun afterUnlock(before: AttemptsState.Known): AttemptsState.Known = before.copy(failedAttempts = 0, lockoutMs = 0)

    /**
     * [state] with whatever fall is due now, or the same state if none is.
     * A reboot (another boot count, or time since boot behind the clock)
     * restarts the clock from now with no fall: rebooting never speeds
     * anything up.
     */
    fun fall(state: AttemptsState.Known, clock: LockoutClock): AttemptsState.Known {
        if (state.failedAttempts == 0L) return state
        val now = clock.sinceBootMs()
        val boot = clock.bootCount()
        val rebooted = (state.bootCount != 0L && boot != null && boot != state.bootCount) || now < state.lockoutStartedAt
        if (rebooted) return state.copy(bootCount = boot ?: 0, lockoutStartedAt = now)
        val elapsed = now - state.lockoutStartedAt
        if (elapsed < state.lockoutMs) return state // a delay is still running
        val steps = elapsed / AttemptsV2.FALL_MS
        if (steps == 0L) return state
        return state.copy(
            failedAttempts = (state.failedAttempts - steps).coerceAtLeast(0),
            lockoutStartedAt = state.lockoutStartedAt + steps * AttemptsV2.FALL_MS,
            lockoutMs = 0,
        )
    }
}

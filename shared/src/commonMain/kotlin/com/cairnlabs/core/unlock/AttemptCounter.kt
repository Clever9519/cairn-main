package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.GuessSpentException
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.Lockout
import com.cairnlabs.core.format.LockoutClock
import com.cairnlabs.core.format.VaultAttemptsCodec

/**
 * Spec §8's rules around one guess, shared by the unlock screen (P5.3) and
 * the current-pattern check before a change in Settings (P5.4), so neither
 * can be guessed at more cheaply than the other. Worker thread only.
 *
 * - **Count first:** the guess is written as a failure, with the next step's
 *   delay already running, before it is evaluated. On a v1 vault success
 *   resets it; on a v2 vault (spec v2 §11, P14.7) success puts back the count
 *   from before the guess, and the count falls by one every 2 hours.
 * - **Only a wrong guess stays counted:** any other failure writes the count
 *   from before back (P5.3 decision 2), except [GuessSpentException] (iPhone,
 *   P33.4): the hardware had answered, so it stays counted too.
 * - **A damaged counter fails closed:** it becomes
 *   [LockoutPolicy.DAMAGED_FAILED_ATTEMPTS] failures and the longest delay,
 *   written at once, and [onDamaged] is told.
 */
class AttemptCounter private constructor(
    private val read: () -> AttemptsState,
    private val write: (AttemptsState.Known) -> Unit,
    /** True for spec v2 §11: a right entry does not clear the count, which falls by one every 2 hours. */
    private val v2: Boolean,
    private val clock: LockoutClock,
    private val onDamaged: () -> Unit,
) {
    /** A v2 vault's counter, under v2's rule (P14.7). */
    constructor(store: VaultStoreV2, clock: LockoutClock, onDamaged: () -> Unit = {}) :
        this(store::readAttempts, store::writeAttempts, true, clock, onDamaged)

    /** A v1 vault's counter, under v1's rule: only for its last unlock, before the upgrade. */
    constructor(store: com.cairnlabs.core.engine.VaultStore, clock: LockoutClock, onDamaged: () -> Unit = {}) :
        this(store::readAttempts, store::writeAttempts, false, clock, onDamaged)

    /** The stored counter now. [damaged] when it had to be reset just now. */
    class Current(val state: AttemptsState.Known, val damaged: Boolean)

    sealed interface Result<out T> {
        /** The counter after the guess, for the screen. */
        val state: AttemptsState.Known
        val damaged: Boolean

        class Opened<T>(val value: T, override val state: AttemptsState.Known, override val damaged: Boolean) : Result<T>

        class Wrong(override val state: AttemptsState.Known, override val damaged: Boolean) : Result<Nothing>

        /** A delay is running; the guess was not evaluated or counted. */
        class Refused(override val state: AttemptsState.Known, override val damaged: Boolean) : Result<Nothing>

        /** Not a guess at all; the count from before was written back. */
        class NotAGuess(
            override val state: AttemptsState.Known,
            override val damaged: Boolean,
            val cause: Exception,
        ) : Result<Nothing>
    }

    /** Reads the counter, restarting a delay a reboot interrupted, and resetting a damaged one. */
    fun current(): Current = when (val stored = read()) {
        is AttemptsState.Known -> {
            // v2: the fall first (it also restarts the clock after a reboot), then a delay a reboot cut short.
            val fallen = if (v2) LockoutV2.fall(stored, clock) else stored
            val status = Lockout.status(fallen, clock)
            val now = status.restarted ?: fallen
            if (now != stored) write(now)
            Current(now, damaged = false)
        }
        AttemptsState.Damaged -> {
            val state = Lockout.start(LockoutPolicy.DAMAGED_FAILED_ATTEMPTS, LockoutPolicy.LONGEST_MS, clock)
            write(state)
            onDamaged()
            Current(state, damaged = true)
        }
    }

    fun remainingMs(state: AttemptsState.Known): Long = Lockout.status(state, clock).remainingMs

    /**
     * Counts, then runs [evaluate], which throws [WrongCredentialException]
     * for a wrong guess. If writing the count fails, this throws and
     * [evaluate] never runs. [clearsOnOpen]: the unlock screen's guess, whose success clears the count (v2, 2026-11-25).
     */
    fun <T> guess(clearsOnOpen: Boolean = false, evaluate: () -> T): Result<T> {
        val now = current()
        val before = now.state
        if (remainingMs(before) > 0) return Result.Refused(before, now.damaged)
        val failures = before.failedAttempts + 1
        val counted = if (v2) {
            LockoutV2.wrongGuess(failures, LockoutPolicy.delayAfter(failures), clock)
        } else {
            Lockout.start(failures, LockoutPolicy.delayAfter(failures), clock)
        }
        write(counted) // spec §8 rule 1: durable before evaluating
        val value = try {
            evaluate()
        } catch (_: WrongCredentialException) {
            return Result.Wrong(counted, now.damaged)
        } catch (e: GuessSpentException) {
            return Result.NotAGuess(counted, now.damaged, e) // the hardware answered first: stays counted (P33.4)
        } catch (e: Exception) {
            runCatching { write(before) }
            return Result.NotAGuess(before, now.damaged, e)
        }
        // Opened. v1 clears the count; v2 puts back the count from before this
        // guess, its delay ended (spec v2 §11). A failed write must not lose
        // what was opened; the count then stays one higher, which errs the safe way.
        val after = when {
            !v2 -> VaultAttemptsCodec.ZERO
            clearsOnOpen -> LockoutV2.afterUnlock(before)
            else -> LockoutV2.afterSuccess(before)
        }
        runCatching { write(after) }
        return Result.Opened(value, after, now.damaged)
    }
}

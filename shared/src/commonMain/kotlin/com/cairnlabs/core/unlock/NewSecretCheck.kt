package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.LockoutClock

/**
 * **One rule for every new pattern or PIN, and for every other check of a
 * secret that is not an unlock** (P15.1 fix round, coordinator ruling on
 * review C1/I4): a new secret that already opens any slot is refused, as spec
 * §2 says, and **each try goes through the attempt counter (§11) exactly like
 * an unlock guess**:
 * - the attempt is written first ([AttemptCounter.guess]);
 * - an accepted secret puts the count back, as a slot opening does;
 * - a refused one stays counted, with the same delays and the same auto-wipe;
 * - while a delay runs nothing is checked, and the screen shows the unlock
 *   screen's wait ([Status]).
 *
 * So a refusal tells no more than a guess at the unlock screen, which already
 * opens the vault when it is right. Used by the decoy setup and "Find my
 * decoy" (P15.1) and Change pattern or PIN (P5.4), in every area alike; P15.2's
 * duress setup uses it too. Worker thread, except [Status].
 */
class NewSecretCheck(
    private val counter: AttemptCounter,
    private val autoWipe: AutoWipe,
) {
    sealed interface Outcome {
        /** The counter after the try, for the screen. */
        val state: AttemptsState.Known

        /** Not refused: the count is back where it was. */
        class Accepted(override val state: AttemptsState.Known) : Outcome

        /** Refused, and counted as a wrong guess. */
        class Refused(override val state: AttemptsState.Known) : Outcome

        /** A delay is running: nothing was checked or counted. */
        class Waiting(override val state: AttemptsState.Known) : Outcome

        /** Refused on the auto-wipe's last try: everything was erased, as at the unlock screen. */
        class Erased(override val state: AttemptsState.Known) : Outcome

        /** Not a try at all (the Keystore was busy, a write failed): the count from before was written back. */
        class Failed(override val state: AttemptsState.Known, val cause: Exception) : Outcome
    }

    /** The setting is on and not disarmed; for the screen's warning. Worker thread. */
    fun wipeArmed(): Boolean = runCatching { autoWipe.isArmed() }.getOrDefault(false)

    /** The counter now, a damaged one reset (and the auto-wipe told to stand down). Null if it cannot be read or written. */
    fun current(): AttemptsState.Known? = runCatching { counter.current().state }.getOrNull()

    /**
     * One counted try. [refuses] runs the derivation and answers true to
     * refuse (a slot opens, or for "Find my decoy" none does). If writing the
     * count fails, this throws and [refuses] never runs.
     */
    fun check(refuses: () -> Boolean): Outcome =
        when (val r = counter.guess { if (refuses()) throw WrongCredentialException(WrongCredentialException.Credential.PATTERN) }) {
            is AttemptCounter.Result.Opened -> Outcome.Accepted(r.state)
            is AttemptCounter.Result.Refused -> Outcome.Waiting(r.state)
            is AttemptCounter.Result.NotAGuess -> Outcome.Failed(r.state, r.cause)
            is AttemptCounter.Result.Wrong -> {
                // As UnlockFlow: only a count read intact, on the last try, with the setting armed.
                val erase = !r.damaged && r.state.failedAttempts >= AutoWipe.AFTER_FAILURES && wipeArmed()
                if (erase && autoWipe.erase()) Outcome.Erased(r.state) else Outcome.Refused(r.state)
            }
        }

    /** What a screen shows of the counter: the wait and the auto-wipe's warning. Main thread. */
    class Status(private val clock: LockoutClock) {
        var failedAttempts by mutableLongStateOf(0L)
            private set
        var wipeArmed by mutableStateOf(false)
            private set
        private var endsAt by mutableLongStateOf(0L)

        fun show(state: AttemptsState.Known, armed: Boolean) {
            failedAttempts = state.failedAttempts
            wipeArmed = armed
            endsAt = if (state.lockoutMs == 0L) 0 else state.lockoutStartedAt + state.lockoutMs
        }

        fun remainingMs(): Long = (endsAt - clock.sinceBootMs()).coerceAtLeast(0)
    }
}

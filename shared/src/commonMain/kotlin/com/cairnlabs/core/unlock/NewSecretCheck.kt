package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.LockoutClock

/**
 * **One rule for every new pattern or PIN in an open vault** ([checkNew]: Change pattern or PIN (P5.4), the decoy setup (P15.1) and
 * the duress setup (P15.2), in every area alike), and for "Find my decoy" ([check]). A new secret that already opens any slot is
 * refused, as spec §2 says, and **each try goes through the attempt counter (§11)**:
 * - the attempt is written first ([AttemptCounter]);
 * - an accepted secret puts the count back;
 * - a refused one stays counted, with the unlock screen's delays;
 * - while a delay runs nothing is checked, and the screen shows the unlock screen's wait ([Status]). The delay is the counter's
 *   own, so it also holds after the app was closed or the phone restarted.
 *
 * **A refused new secret never erases** (Owner, 2026-12-29): it raises the count to [LockoutPolicy.LONGEST_FROM] at most, and from
 * there each refusal brings the longest delay. Before, the 20th erased everything, by a choice and not by a guess. Someone inside a
 * decoy who tries out PINs here learns no more than at the unlock screen, whose tries cost them less (§11).
 *
 * "Find my decoy" asks for a secret that exists, so a wrong one there is a guess like one at the unlock screen: [check], with the
 * auto-wipe. Worker thread, except [Status].
 */
class NewSecretCheck(
    private val counter: AttemptCounter,
    /** For [check] alone. */
    private val autoWipe: AutoWipe = AutoWipe.Off,
) {
    sealed interface Outcome {
        /** The counter after the try, for the screen. */
        val state: AttemptsState.Known

        /** What [checkNew] can end in: never the erase. */
        sealed interface OfNew : Outcome

        /** Not refused: the count is back where it was. */
        class Accepted(override val state: AttemptsState.Known) : OfNew

        /** Refused, and counted. */
        class Refused(override val state: AttemptsState.Known) : OfNew

        /** A delay is running: nothing was checked or counted. */
        class Waiting(override val state: AttemptsState.Known) : OfNew

        /** [check] only: refused on the auto-wipe's last try: everything was erased, as at the unlock screen. */
        class Erased(override val state: AttemptsState.Known) : Outcome

        /** Not a try at all (the Keystore was busy, a write failed): the count from before was written back. */
        class Failed(override val state: AttemptsState.Known, val cause: Exception) : OfNew
    }

    /** The setting is on and not disarmed; for the screen's warning. Worker thread. */
    fun wipeArmed(): Boolean = runCatching { autoWipe.isArmed() }.getOrDefault(false)

    /** The counter now, a damaged one reset (and the auto-wipe told to stand down). Null if it cannot be read or written. */
    fun current(): AttemptsState.Known? = runCatching { counter.current().state }.getOrNull()

    /**
     * One counted try of a new pattern or PIN. [refuses] runs the derivation and answers true to refuse: a slot opens. If writing
     * the count fails, this throws and [refuses] never runs. It cannot erase, and its count cannot bring the erase nearer.
     */
    fun checkNew(refuses: () -> Boolean): Outcome.OfNew =
        when (val r = counter.guessNew { refuseIf(refuses) }) {
            is AttemptCounter.Result.Opened -> Outcome.Accepted(r.state)
            is AttemptCounter.Result.Refused -> Outcome.Waiting(r.state)
            is AttemptCounter.Result.NotAGuess -> Outcome.Failed(r.state, r.cause)
            is AttemptCounter.Result.Wrong -> Outcome.Refused(r.state)
        }

    private fun refuseIf(refuses: () -> Boolean) {
        if (refuses()) throw WrongCredentialException(WrongCredentialException.Credential.PATTERN)
    }

    /**
     * One counted try of "Find my decoy", which can erase as the unlock screen's can. [refuses] answers true when no decoy opens. If
     * writing the count fails, this throws and [refuses] never runs.
     */
    fun check(refuses: () -> Boolean): Outcome =
        when (val r = counter.guess { refuseIf(refuses) }) {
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

package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes

/**
 * A flow with the "choose a new pattern or PIN" steps: setup (P5.2) and the
 * recovery-phrase reset (P5.3). The shared screens drive it through this.
 */
interface ChoosesNewSecret {
    val choice: SecretChoice
    val screenReaderOn: Boolean

    /**
     * The first entry is held and is easy to guess: its page says so and offers [useAnyway] (P22.13). The same page as
     * before it was entered, so the screens key the two steps alike.
     */
    val warned: Boolean

    fun choose(kind: UnlockKind)

    /** The first entry. Takes ownership of [secret]. */
    fun entered(secret: SecretBytes)

    fun useAnyway()

    fun tryAnother()

    /** The second entry. Takes ownership of [secret]. */
    fun confirmed(secret: SecretBytes)

    /** Forget the first entry and choose again. */
    fun startOver()

    /**
     * P24.3, P27.2 (F1): the length at which the repeat of a PIN is compared without a Continue button: the first
     * PIN's length. Null for a pattern (compared when the finger lifts) and while no first entry is held. Every flow
     * does this now (setup, restore, repair, Change PIN, the decoy and the duress PIN). The screen compares only once
     * this many digits (or more) are in, never at a shorter length.
     */
    val repeatContinuesAt: Int? get() =
        if (choice.hasFirst && choice.kind == UnlockKind.PIN) choice.assessment?.length else null
}

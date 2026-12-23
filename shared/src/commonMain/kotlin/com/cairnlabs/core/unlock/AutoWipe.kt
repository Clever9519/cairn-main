package com.cairnlabs.core.unlock

/**
 * The optional auto-wipe (P5.4c, decision 4), as the unlock screen sees it.
 * Both calls are on the worker thread.
 *
 * It fires on the [AFTER_FAILURES]th wrong pattern or PIN in a row, and only
 * when all of these hold:
 * - the setting is on and not disarmed ([isArmed]): a damaged counter
 *   disarms it until the next successful unlock (spec §8 rule 2);
 * - the guess was wrong against a header that passed spec §2.1's structural
 *   checks, which is the only way a guess is ever counted wrong, so a
 *   damaged header can never trigger it;
 * - the counter it was counted in was read intact for this guess.
 */
interface AutoWipe {
    /** The setting is on and not disarmed. Reads the settings file, not a cached copy. */
    fun isArmed(): Boolean

    /** Erases everything ([com.cairnlabs.core.engine.VaultEraser]). False if it could not even start. */
    fun erase(): Boolean

    companion object {
        /** About 11 hours of waiting with P5.3's delays before the 20th guess can be made. */
        const val AFTER_FAILURES = 20L

        /** Show "N more wrong tries erase the vault" from this many failures on. */
        const val WARN_FROM = 15L

        val Off: AutoWipe = object : AutoWipe {
            override fun isArmed() = false
            override fun erase() = false
        }
    }
}

package com.cairnlabs.core.unlock

/**
 * Whether the owner is waiting on the vault's worker (P17.4 fix round I2): a guess has been submitted and not yet answered, or the
 * fingerprint prompt is up. Long background jobs on that worker (sealing an intruder photo) look at [busy] and let it go first.
 * Each count has one writer, so nothing here needs a lock: `guessStarted` and `fingerprintStarted` change on the main thread, the
 * ends on the worker (guesses) or the main thread (the prompt).
 */
class UnlockTraffic {
    @kotlin.concurrent.Volatile
    private var guessesStarted = 0L

    @kotlin.concurrent.Volatile
    private var guessesEnded = 0L

    @kotlin.concurrent.Volatile
    private var prompting = false

    /** Main thread: a guess is about to be queued. */
    fun guessStarted() {
        guessesStarted++
    }

    /** Worker thread: that guess has been answered (and its notes made). */
    fun guessEnded() {
        guessesEnded++
    }

    /** Main thread: the fingerprint prompt opened or closed. */
    fun fingerprintPrompt(up: Boolean) {
        prompting = up
    }

    val busy: Boolean get() = prompting || guessesStarted != guessesEnded
}

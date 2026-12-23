package com.cairnlabs.core.session

/**
 * What the app does with a [PanicSignal] (P15.6 fix round, review I2). **Either signal** (a shake or a
 * face-down phone; the shake was at once until the S25 check of 2026-11-24 lost a note) first gives a sound recording or an unsaved note a quick chance to save, as
 * leaving the app does, capped at [capMs] (1 s) however many things there are to save, and then locks.
 * The screen faces the table, so a delay of that order shows nothing. A video being recorded in the
 * vault camera is not saved: it is lost, as at the Lock button.
 *
 * [saveFirst] runs on the calling thread (Android: the main thread) with the vault still open and
 * must stay inside the budget it is given; if it throws, the lock still happens. [lockNow] is the
 * lock manager's panic lock: the same `lock()` as the Lock button's tap.
 */
class PanicResponder(
    private val lockNow: () -> Unit,
    private val saveFirst: (SaveBudget) -> Unit,
    private val clock: () -> Long,
    val capMs: Long = FACE_DOWN_SAVE_CAP_MS,
) {
    init {
        require(capMs in 0..FACE_DOWN_SAVE_CAP_MS) { "the quick save before a face-down lock is at most 1 s" }
    }

    fun onPanic(signal: PanicSignal) {
        // Every signal saves first: a shake locked at once and lost an open note or recording (phone check P15.6 #10,
        // 2026-11-24). The cap keeps it quick.
        runCatching { saveFirst(SaveBudget(capMs, clock)) }
        lockNow()
    }

    companion object {
        /** Review I2, coordinator ruling: at most 1 s for everything saved before a face-down lock. */
        const val FACE_DOWN_SAVE_CAP_MS = 1_000L
    }
}

/** The time left of one cap, shared by everything saved before the lock: the second waits only for what the first left. */
class SaveBudget(val capMs: Long, private val clock: () -> Long) {
    private val start = clock()

    fun remainingMs(): Long = (capMs - (clock() - start)).coerceIn(0L, capMs)
}

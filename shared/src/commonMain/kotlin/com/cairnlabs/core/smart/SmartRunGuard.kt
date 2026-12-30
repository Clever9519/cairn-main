package com.cairnlabs.core.smart

/**
 * Stop after two crashes (private gallery, built on Owner's go-ahead of 2026-12-23, awaiting his check).
 *
 * A hostile picture can crash a native decoder or model, and indexing starts by itself after each unlock, so without this
 * the app could crash at every unlock. A one-number marker outside the vault says only how many runs in a row began and
 * never ended: no item, area or time. [begin] counts one up as a run starts; [ended] puts it back to 0 when a run ends,
 * stops for a lock or is stopped. At two or more, [tripped] keeps indexing off until the owner turns it on again ([reset]).
 *
 * The marker is the same for every area and the decoy, so it says nothing about one. [read] and [write] never throw.
 */
class SmartRunGuard(private val read: () -> Int, private val write: (Int) -> Unit) {
    @kotlin.concurrent.Volatile
    private var running = false

    /** Indexing stays off: two runs in a row never ended. */
    val tripped: Boolean get() = read() >= LIMIT

    /** A run with work is about to start. Worker thread. */
    fun begin() {
        running = true
        write((read() + 1).coerceIn(1, MAX))
    }

    /** The run ended, or stopped for a lock. Only after [begin]; any thread. */
    fun ended() {
        if (!running) return
        running = false
        write(0)
    }

    /** The owner turned smart features on again. */
    fun reset() {
        running = false
        write(0)
    }

    companion object {
        /** Two runs in a row that never ended. */
        const val LIMIT = 2

        /** The marker never grows past one digit. */
        const val MAX = 9

        /** Reads what [write] wrote; anything else, or nothing, is 0. */
        fun parse(bytes: ByteArray?): Int = bytes?.decodeToString()?.trim()?.toIntOrNull()?.takeIf { it in 0..MAX } ?: 0
    }
}

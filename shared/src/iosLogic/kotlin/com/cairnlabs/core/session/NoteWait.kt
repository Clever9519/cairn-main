package com.cairnlabs.core.session

/**
 * How long the main thread may be held for the notes being written: [capMs] in all. Leaving the app waits first, and the lock
 * that follows in the same turn only for what is left of it, since both wait behind the same busy worker. Main thread.
 */
internal class NoteWait(
    private val capMs: Long,
    private val clock: () -> Long,
    private val main: (() -> Unit) -> Unit,
) {
    private var ends: Long? = null

    /** The app is leaving, or was shaken, and may wait [mayMs] now. */
    fun leaving(mayMs: Long): Long {
        val ms = mayMs.coerceIn(0L, capMs)
        val end = clock() + ms
        ends = end
        // Once the main thread is free again no lock followed (a share sheet): the next one has its own time.
        main { if (ends == end) ends = null }
        return ms
    }

    /** A lock: how long it may wait. */
    fun locking(): Long = ends?.let { (it - clock()).coerceIn(0L, capMs) } ?: capMs
}

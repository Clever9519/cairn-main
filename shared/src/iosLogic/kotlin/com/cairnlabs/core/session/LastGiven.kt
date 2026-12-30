package com.cairnlabs.core.session

/**
 * The last page handed to Swift, which closes it: closed here too as the next is given, and with [close], so one that was
 * made and never shown holds nothing (the timers' sweep waits for an open photo). Closing one twice must be harmless.
 * Main thread.
 */
internal class LastGiven<T : Any>(private val close: (T) -> Unit) {
    private var last: T? = null

    fun give(made: T): T {
        close()
        last = made
        return made
    }

    fun close() {
        val gone = last ?: return
        last = null
        close(gone)
    }
}

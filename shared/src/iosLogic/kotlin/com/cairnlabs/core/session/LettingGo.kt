package com.cairnlabs.core.session

/**
 * Waits for every queue that can hold something decrypted before the app may be suspended (rule 6 on iPhone). A queue is
 * given as what runs a block on the main thread once all that is already queued there is done: a serial queue, then main.
 *
 * Twice round: what a queue finishes with can be a last step on the main thread, and that one can ask for something on
 * another queue (a picture erased, a model closed). Main thread only.
 */
class LettingGo {
    private val queues = mutableListOf<(done: () -> Unit) -> Unit>()

    fun add(queue: (done: () -> Unit) -> Unit) {
        queues += queue
    }

    /** [done] once every queue has let go; at once when there is none. [go]: whether it still matters. */
    fun wait(go: () -> Boolean, done: () -> Unit) = round(ROUNDS, go, done)

    private fun round(left: Int, go: () -> Boolean, done: () -> Unit) {
        if (!go()) return
        if (left == 0 || queues.isEmpty()) return done()
        var waiting = queues.size
        for (queue in queues.toList()) queue { if (--waiting == 0) round(left - 1, go, done) }
    }

    private companion object {
        const val ROUNDS = 2
    }
}

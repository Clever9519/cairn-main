package com.cairnlabs.core.backup

import com.cairnlabs.core.crypto.UseGuard
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSURL

/** [IosCoordination.interrupt] ended the wait. */
internal class CoordinationInterrupted : Exception("interrupted")

/**
 * Coordinated reads and writes (`NSFileCoordinator`) that can be ended from outside: a cloud service or a server that does
 * not answer would otherwise hold its thread for as long as it likes, and a lock or iOS taking its time back cannot wait.
 * Once interrupted it stays so. One call at a time; [interrupt] from any thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosCoordination {
    private val guard = UseGuard()
    private var waiting: NSFileCoordinator? = null
    private var interrupted = false

    fun interrupt() {
        guard.exclusive {
            interrupted = true
            waiting
        }?.cancel()
    }

    /** [change] on [full], on this thread. False when the coordination itself failed, so [change] did not run. */
    fun write(full: String, options: ULong, change: (String) -> Unit): Boolean {
        var result: Result<Unit>? = null
        waitingWith { coordinator ->
            coordinator.coordinateWritingItemAtURL(NSURL.fileURLWithPath(full), options = options, error = null) { url ->
                result = runCatching { change(url?.path ?: full) }
            }
        }
        val done = result
        if (done == null) {
            throwIfInterrupted()
            return false
        }
        done.getOrThrow()
        return true
    }

    /** As [coordinatedRead]. */
    fun <T> read(full: String, read: (String) -> T): T {
        var result: Result<T>? = null
        waitingWith { coordinator ->
            coordinator.coordinateReadingItemAtURL(
                NSURL.fileURLWithPath(full), options = NSFileCoordinatorReadingWithoutChanges, error = null,
            ) { url -> result = runCatching { read(url?.path ?: full) } }
        }
        result?.let { return it.getOrThrow() }
        throwIfInterrupted()
        return read(full)
    }

    private fun throwIfInterrupted() {
        if (guard.exclusive { interrupted }) throw CoordinationInterrupted()
    }

    private fun waitingWith(block: (NSFileCoordinator) -> Unit) {
        val coordinator = NSFileCoordinator(filePresenter = null)
        val before = guard.exclusive {
            waiting = coordinator
            interrupted
        }
        try {
            if (before) throw CoordinationInterrupted()
            block(coordinator)
        } finally {
            guard.exclusive { waiting = null }
        }
    }
}

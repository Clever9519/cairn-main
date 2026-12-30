package com.cairnlabs.core.io

import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

/**
 * The iPhone's [WaitGate]: one condition. iPhone has no thread that another one interrupts, so a wait here ends only with
 * [wakeAll] or its time; only the cloud player waits, and it is off (CLOUD_ITEMS). As on the JVM, [hold] may be nested in
 * one thread: the depth is kept, and a wait gives it all up.
 */
internal actual class WaitGate actual constructor() {

    private val condition = NSCondition()
    private var holder: platform.posix.pthread_t? = null
    private var depth = 0

    private fun mine() = depth > 0 && platform.posix.pthread_equal(holder, platform.posix.pthread_self()) != 0

    actual fun <R> hold(block: () -> R): R {
        condition.lock()
        while (depth > 0 && !mine()) condition.wait()
        holder = platform.posix.pthread_self()
        depth++
        condition.unlock()
        try {
            return block()
        } finally {
            condition.lock()
            if (--depth == 0) holder = null
            condition.broadcast()
            condition.unlock()
        }
    }

    actual fun await(millis: Long?) {
        condition.lock()
        check(mine()) { "only inside hold" }
        val had = depth
        depth = 0
        holder = null
        condition.broadcast()
        if (millis == null) condition.wait() else condition.waitUntilDate(NSDate.dateWithTimeIntervalSinceNow(millis / 1000.0))
        while (depth > 0) condition.wait()
        depth = had
        holder = platform.posix.pthread_self()
        condition.unlock()
    }

    actual fun wakeAll() {
        condition.lock()
        condition.broadcast()
        condition.unlock()
    }
}

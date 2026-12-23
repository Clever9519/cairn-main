package com.cairnlabs.core.testing

import platform.Foundation.NSThread
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal actual class TestThread actual constructor(block: () -> Unit) {
    @Volatile
    private var ended = false

    init {
        NSThread.detachNewThreadWithBlock {
            try {
                block()
            } finally {
                ended = true
            }
        }
    }

    actual fun join(timeoutMs: Long): Boolean {
        val until = TimeSource.Monotonic.markNow() + timeoutMs.milliseconds
        while (!ended && until.hasNotPassedNow()) testSleep(1)
        return ended
    }
}

internal actual fun testSleep(ms: Long) = NSThread.sleepForTimeInterval(ms / 1000.0)

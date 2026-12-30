package com.cairnlabs.core.testing

internal actual class TestThread actual constructor(block: () -> Unit) {
    private val thread = Thread(block).apply { start() }

    actual fun join(timeoutMs: Long): Boolean {
        thread.join(timeoutMs)
        return !thread.isAlive
    }
}

internal actual fun testSleep(ms: Long) = Thread.sleep(ms)

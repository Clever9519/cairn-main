package com.cairnlabs.core.testing

/** A real thread for the few tests that race two of them; each platform has its own. */
internal expect class TestThread(block: () -> Unit) {
    /** Waits up to [timeoutMs]; true if the thread has ended. */
    fun join(timeoutMs: Long): Boolean
}

internal expect fun testSleep(ms: Long)

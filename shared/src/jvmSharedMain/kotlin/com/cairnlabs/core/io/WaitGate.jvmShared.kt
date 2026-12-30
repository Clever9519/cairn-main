package com.cairnlabs.core.io

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

internal actual class WaitGate actual constructor() {

    private val lock = ReentrantLock()
    private val news = lock.newCondition()

    actual fun <R> hold(block: () -> R): R {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    actual fun await(millis: Long?) {
        if (millis == null) news.await() else news.await(millis, TimeUnit.MILLISECONDS)
    }

    actual fun wakeAll() = news.signalAll()
}

package com.cairnlabs.core.crypto

import java.util.concurrent.locks.ReentrantReadWriteLock

internal actual class UseGuard actual constructor() {

    private val lock = ReentrantReadWriteLock()

    actual fun <R> shared(block: () -> R): R {
        lock.readLock().lock()
        try {
            return block()
        } finally {
            lock.readLock().unlock()
        }
    }

    // Deliberately not kotlin.concurrent.write: that helper releases the
    // caller's own read holds to upgrade, which would let a key be wiped from
    // inside its own use { }. A write lock taken while holding a read lock
    // would deadlock instead, so SecretBytes refuses that case before calling.
    actual fun <R> exclusive(block: () -> R): R {
        lock.writeLock().lock()
        try {
            return block()
        } finally {
            lock.writeLock().unlock()
        }
    }

    actual val heldSharedByCurrentThread: Boolean get() = lock.readHoldCount > 0
}

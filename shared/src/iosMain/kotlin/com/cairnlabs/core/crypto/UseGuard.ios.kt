package com.cairnlabs.core.crypto

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toLong
import platform.Foundation.NSCondition
import platform.posix.pthread_self

/**
 * The iPhone's [UseGuard]: one condition, a count of shared holds per thread, and the thread holding it
 * exclusively. As the JVM's `ReentrantReadWriteLock`: both kinds are reentrant, and the exclusive holder may
 * take a shared hold. `SecretBytes` refuses the one deadlock (exclusive inside one's own shared) before calling.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual class UseGuard actual constructor() {

    private val condition = NSCondition()
    private val sharedHolds = HashMap<Long, Int>()
    private var exclusiveThread = 0L
    private var exclusiveDepth = 0

    private fun me(): Long = pthread_self().toLong()

    private inline fun <T> locked(block: () -> T): T {
        condition.lock()
        try {
            return block()
        } finally {
            condition.unlock()
        }
    }

    actual fun <R> shared(block: () -> R): R {
        val me = me()
        locked {
            while (exclusiveDepth > 0 && exclusiveThread != me) condition.wait()
            sharedHolds[me] = (sharedHolds[me] ?: 0) + 1
        }
        try {
            return block()
        } finally {
            locked {
                val left = (sharedHolds[me] ?: 1) - 1
                if (left == 0) sharedHolds.remove(me) else sharedHolds[me] = left
                condition.broadcast()
            }
        }
    }

    actual fun <R> exclusive(block: () -> R): R {
        val me = me()
        locked {
            while (exclusiveThread != me && (exclusiveDepth > 0 || sharedHolds.isNotEmpty())) condition.wait()
            exclusiveThread = me
            exclusiveDepth++
        }
        try {
            return block()
        } finally {
            locked {
                if (--exclusiveDepth == 0) exclusiveThread = 0L
                condition.broadcast()
            }
        }
    }

    actual val heldSharedByCurrentThread: Boolean get() = locked { (sharedHolds[me()] ?: 0) > 0 }
}

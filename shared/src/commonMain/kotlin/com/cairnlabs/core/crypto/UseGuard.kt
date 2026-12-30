package com.cairnlabs.core.crypto

/**
 * A many-readers, one-writer lock for [SecretBytes]: any number of `use { }`
 * blocks at once, and [exclusive] waits until none is running. Platform code
 * because common Kotlin has no lock; the JVM and Android share one
 * implementation, and an iOS target will add its own.
 */
internal expect class UseGuard() {

    /** Runs [block] while holding a shared hold. Reentrant. */
    fun <R> shared(block: () -> R): R

    /** Runs [block] once every shared hold is released, holding all others off. */
    fun <R> exclusive(block: () -> R): R

    /** True if the calling thread is inside [shared] right now. */
    val heldSharedByCurrentThread: Boolean
}

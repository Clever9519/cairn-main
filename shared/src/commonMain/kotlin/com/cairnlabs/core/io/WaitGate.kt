package com.cairnlabs.core.io

/**
 * One thread at a time inside [hold], and a way to wait in there until another thread has something new. Platform code because common
 * Kotlin has no such wait; the JVM and Android share one, and an iOS target adds its own.
 *
 * **A wait ends when its thread is interrupted,** with an exception: a player interrupts its loading thread to jump somewhere else.
 */
internal expect class WaitGate() {

    fun <R> hold(block: () -> R): R

    /** Only inside [hold], which is given up meanwhile. Comes back after [wakeAll], after [millis] if given, or for no reason: the caller looks again. */
    fun await(millis: Long? = null)

    /** Only inside [hold]. */
    fun wakeAll()
}

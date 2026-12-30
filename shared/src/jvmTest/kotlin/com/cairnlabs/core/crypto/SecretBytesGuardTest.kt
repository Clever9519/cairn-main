package com.cairnlabs.core.crypto

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The P4.2 lock race: `close()` must never wipe a key while another thread is
 * inside `use { }`. Threads, so JVM-only; the guard is shared with Android.
 */
class SecretBytesGuardTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun closeWaitsForAUseInFlight() {
        val key = SecretBytes.of(ByteArray(32) { 9 })
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var seenAtEnd: ByteArray? = null

        val user = thread {
            key.use { bytes ->
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                seenAtEnd = bytes.copyOf() // still the key, not zeroes
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))

        val closer = thread { key.close() }
        closer.join(300)
        assertTrue(closer.isAlive, "close() must wait while use { } is running")
        assertFalse(key.isClosed)

        release.countDown()
        user.join(5000)
        closer.join(5000)
        assertFalse(closer.isAlive)
        assertTrue(key.isClosed)
        assertContentEquals(ByteArray(32) { 9 }, seenAtEnd)
    }

    @Test
    fun useAfterCloseThrows() {
        val key = SecretBytes.of(ByteArray(32) { 1 })
        key.close()
        assertFailsWith<IllegalStateException> { key.use { } }
        assertFailsWith<IllegalStateException> { key.copyToUnmanagedByteArray() }
    }

    @Test
    fun closeFromInsideItsOwnUseThrowsInsteadOfDeadlocking() {
        val key = SecretBytes.of(ByteArray(32) { 1 })
        assertFailsWith<IllegalStateException> { key.use { key.close() } }
        assertFalse(key.isClosed)
        key.use { other -> SecretBytes.of(other).close() } // closing a different key inside is fine
        key.close()
        assertTrue(key.isClosed)
    }

    @Test
    fun manyConcurrentUsesThenOneClose() {
        val key = SecretBytes.of(ByteArray(32) { 3 })
        val wrongBytes = java.util.concurrent.atomic.AtomicInteger()
        val users = List(8) {
            thread {
                repeat(2000) {
                    try {
                        key.use { b -> if (b.any { it != 3.toByte() }) wrongBytes.incrementAndGet() }
                    } catch (e: IllegalStateException) {
                        // closed already: the expected way to fail
                    }
                }
            }
        }
        Thread.sleep(5)
        key.close()
        users.forEach { it.join(10_000) }
        assertTrue(wrongBytes.get() == 0, "no use { } ever saw a half-wiped key")
    }
}

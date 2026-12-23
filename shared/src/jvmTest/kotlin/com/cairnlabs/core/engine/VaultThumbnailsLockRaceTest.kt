package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.io.MemoryFileSystem
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P4.4: lock() racing a thumbnail being drawn or decoded on another thread. */
class VaultThumbnailsLockRaceTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun ByteArray.isZero() = all { it == 0.toByte() }

    @Test
    fun lockWaitsForABlockInFlightThenWipesIt() {
        val vault = TestVaults.create(MemoryFileSystem())
        val item = vault.addItem(photo(), source(content(100)), content(2_000))
        val cache = vault.thumbnailBytes()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var kept: ByteArray? = null
        var intactAtEnd = false

        val drawer = thread {
            cache.use(item.id) { bytes ->
                kept = bytes
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                intactAtEnd = !bytes.isZero()
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))

        val locker = thread { vault.lock() }
        locker.join(300)
        assertTrue(locker.isAlive, "lock() waits for the block")
        assertTrue(vault.isLocked, "but the keys are already wiped")

        release.countDown()
        drawer.join(5000)
        locker.join(5000)
        assertFalse(locker.isAlive)
        assertTrue(intactAtEnd, "never wiped under its reader")
        assertTrue(kept!!.isZero(), "wiped by the time lock() returned")
    }

    @Test
    fun aDecodeInFlightWhenTheVaultLocksIsWipedAndNeverCached() {
        val vault = TestVaults.create(MemoryFileSystem())
        val item = vault.addItem(photo(), source(content(100)), content(2_000))
        val decoding = CountDownLatch(1)
        val release = CountDownLatch(1)
        var decoded: ByteArray? = null
        var decrypted: ByteArray? = null
        var failure: Throwable? = null

        val cache = vault.thumbnails(1L shl 20, { it.size.toLong() }, VaultCrypto::wipe) { bytes ->
            decrypted = bytes
            decoding.countDown()
            release.await(5, TimeUnit.SECONDS)
            bytes.copyOf().also { decoded = it }
        }
        val drawer = thread {
            try {
                cache.use(item.id) { error("never runs: the vault locked during the decode") }
            } catch (e: Throwable) {
                failure = e
            }
        }
        assertTrue(decoding.await(5, TimeUnit.SECONDS))
        val locker = thread { vault.lock() }
        locker.join(300)
        assertTrue(locker.isAlive, "lock() waits for the decode")

        release.countDown()
        drawer.join(5000)
        locker.join(5000)
        assertTrue(failure is VaultLockedException, "got $failure")
        assertTrue(decrypted!!.isZero())
        assertTrue(decoded!!.isZero())
        assertEquals(0, cache.count)
    }

    /** P22 B2: tiles asking for what is cached while the vault locks: whatever they got is zeros once lock() returns. */
    @Test
    fun cachedLeasesTakenWhileTheVaultLocksAreAllWiped() {
        repeat(40) {
            val vault = TestVaults.create(MemoryFileSystem())
            val item = vault.addItem(photo(), source(content(100)), content(2_000))
            val wipes = java.util.concurrent.atomic.AtomicInteger()
            val cache = vault.thumbnails(1L shl 20, { it.size.toLong() }, { bytes -> bytes.fill(0); wipes.incrementAndGet() }) { bytes -> bytes.copyOf() }
            cache.use(item.id) { }
            val started = CountDownLatch(1)
            val taken = java.util.concurrent.CopyOnWriteArrayList<ThumbnailLease<ByteArray>>()
            var failure: Throwable? = null
            val tiles = thread {
                try {
                    while (true) {
                        val lease = cache.leaseIfCached(item.id)
                        started.countDown()
                        if (lease == null) break
                        // Keep a few open across the lock; give the rest back as scrolling does.
                        if (taken.size < 20) taken.add(lease) else lease.close()
                    }
                } catch (e: Throwable) {
                    failure = e
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            vault.lock()
            assertTrue(taken.all { it.value.isZero() }, "wiped by the time lock() returned")
            tiles.join(5000)
            assertFalse(tiles.isAlive)
            assertEquals(null, failure)
            assertTrue(taken.all { it.value.isZero() })
            taken.forEach { it.close() }
            assertEquals(1, wipes.get(), "wiped exactly once")
        }
    }
}

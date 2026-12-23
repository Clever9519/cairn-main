package com.cairnlabs.core.engine

import com.cairnlabs.core.format.ObjectId
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P4.4: the thumbnail cache across threads. Threads, so JVM-only; the guard is shared with Android. */
class ThumbnailCacheConcurrencyTest {

    private class Thumb(size: Int) {
        val bytes = ByteArray(size) { 7 }
        val wipes = AtomicInteger()
        val isWiped get() = wipes.get() > 0 && bytes.all { it == 0.toByte() }
    }

    private val made: MutableList<Thumb> = Collections.synchronizedList(mutableListOf())

    private fun cache(maxBytes: Long) =
        ThumbnailCache<Thumb>(maxBytes, sizeOf = { it.bytes.size.toLong() }, wipe = { it.bytes.fill(0); it.wipes.incrementAndGet() })

    private fun thumb(size: Int = 10) = Thumb(size).also { made += it }

    private fun id(n: Int) = ObjectId.of(ByteArray(ObjectId.BYTES) { n.toByte() })

    @Test
    fun closeWaitsForABlockInFlightThenEverythingIsWiped() {
        val cache = cache(100)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var intactAtEnd = false

        val reader = thread {
            cache.use(id(1), { thumb() }) { t ->
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                intactAtEnd = !t.isWiped
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))

        val closer = thread { cache.close() }
        closer.join(300)
        assertTrue(closer.isAlive, "close() must wait while a block is running")
        assertTrue(cache.isClosed, "but it refuses new uses at once")

        release.countDown()
        reader.join(5000)
        closer.join(5000)
        assertFalse(closer.isAlive)
        assertTrue(intactAtEnd, "never wiped under its reader")
        assertTrue(made.single().isWiped, "wiped by the time close() returned")
    }

    @Test
    fun closeWaitsForALoadInFlightAndThatLoadIsWiped() {
        val cache = cache(100)
        val loading = CountDownLatch(1)
        val release = CountDownLatch(1)
        var failed: Throwable? = null

        val reader = thread {
            try {
                cache.use(id(1), {
                    loading.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    thumb()
                }) { error("never runs: the cache closed during the load") }
            } catch (e: IllegalStateException) {
                failed = e
            }
        }
        assertTrue(loading.await(5, TimeUnit.SECONDS))
        val closer = thread { cache.close() }
        closer.join(300)
        assertTrue(closer.isAlive, "close() waits for the load too")

        release.countDown()
        reader.join(5000)
        closer.join(5000)
        assertTrue(failed is IllegalStateException)
        assertTrue(made.single().isWiped)
        assertEquals(0, cache.count)
    }

    @Test
    fun evictionByAnotherThreadWaitsForTheReaderToFinish() {
        val cache = cache(10)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var intactAtEnd = false

        val reader = thread {
            cache.use(id(1), { thumb() }) { t ->
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                intactAtEnd = !t.isWiped
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        cache.use(id(2), { thumb() }) { } // evicts id(1) from this thread
        assertFalse(made[0].isWiped, "evicted, but still pinned")

        release.countDown()
        reader.join(5000)
        assertTrue(intactAtEnd)
        assertTrue(made[0].isWiped)
    }

    /** Many threads hitting a small cache. Every value wiped once; no block ever sees a wiped value. */
    @Test
    fun manyThreadsNeverSeeAWipedValueAndEveryValueIsWipedOnce() {
        val cache = cache(maxBytes = 60)
        val sawWiped = AtomicInteger()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val start = CountDownLatch(1)

        val workers = (0 until 8).map { w ->
            thread {
                val random = Random(w)
                start.await()
                repeat(2_000) {
                    val n = random.nextInt(12)
                    try {
                        when (random.nextInt(20)) {
                            0 -> cache.remove(id(n))
                            1 -> cache.clear()
                            else -> cache.use(id(n), { thumb(size = 5 + random.nextInt(20)) }) { t ->
                                if (t.bytes.any { it == 0.toByte() }) sawWiped.incrementAndGet()
                            }
                        }
                    } catch (e: Throwable) {
                        errors += e
                    }
                }
            }
        }
        start.countDown()
        workers.forEach { it.join(30_000) }
        assertTrue(errors.isEmpty(), "unexpected: ${errors.firstOrNull()}")
        assertEquals(0, sawWiped.get())
        assertTrue(cache.sizeBytes <= 60)

        cache.close()
        val wrong = made.count { it.wipes.get() != 1 }
        assertEquals(0, wrong, "of ${made.size} values, $wrong were not wiped exactly once")
        assertEquals(0, cache.sizeBytes)
    }
}

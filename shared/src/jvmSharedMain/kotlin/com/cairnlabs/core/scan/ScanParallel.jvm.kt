package com.cairnlabs.core.scan

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

internal actual val scanCoreCount: Int = Runtime.getRuntime().availableProcessors()

/** One thread per core besides the caller's, shared by every page being made. */
private val pool by lazy {
    val n = AtomicInteger()
    Executors.newFixedThreadPool(maxOf(1, scanCoreCount - 1)) { task ->
        Thread(task, "scan-page-${n.incrementAndGet()}").apply { isDaemon = true }
    }
}

/**
 * The calling thread works through the bands too, and only waits for bands another thread has already
 * started. So a busy pool (a preview and a save at once) slows a page down but can never stall it.
 */
internal actual fun runScanParallel(count: Int, block: (Int) -> Unit) {
    val next = AtomicInteger()
    val done = CountDownLatch(count)
    val failure = AtomicReference<Throwable?>()
    val work = Runnable {
        while (true) {
            val i = next.getAndIncrement()
            if (i >= count) break
            try {
                block(i)
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }
    }
    repeat(min(scanCoreCount, count) - 1) { pool.execute(work) }
    work.run()
    // Don't return while another thread is still writing into the image, even if interrupted.
    var interrupted = false
    while (true) {
        try {
            done.await()
            break
        } catch (e: InterruptedException) {
            interrupted = true
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
    failure.get()?.let { throw it }
}

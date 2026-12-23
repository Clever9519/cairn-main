package com.cairnlabs.core.scan

import kotlin.concurrent.Volatile
import kotlin.math.min

/**
 * Splits the page pipeline's loops into bands of rows that run on all cores. A block must write only to
 * its own rows and read nothing another band writes, so the result is the same as running it in one go.
 * From Sealed Scan (P34). The iPhone adds a serial `actual`.
 */
internal object ScanParallel {
    /** Images with fewer pixels than this (previews, swatches) are not worth handing to other threads. */
    private const val MIN_PIXELS = 300_000

    /**
     * More bands than cores: phones mix fast and slow cores, and whichever is free takes the next band,
     * so the page is not held up by the slowest.
     */
    private const val BANDS_PER_CORE = 4

    /** Runs everything on the calling thread; for the tests that compare the two. */
    @Volatile var serial = false

    /** [block] over 0 until [h], in bands. [pixels] is the size of the image being worked on. */
    fun rows(h: Int, pixels: Int, block: (from: Int, to: Int) -> Unit) {
        val bands = bands(h, pixels)
        if (bands <= 1) block(0, h) else runScanParallel(bands) { block(start(it, bands, h), start(it + 1, bands, h)) }
    }

    /**
     * A histogram over 0 until [h]: each band counts into its own, and they are added up at the end.
     * [count] adds rows from until to into the array it is given.
     */
    fun histogram(h: Int, pixels: Int, size: Int = 256, count: (from: Int, to: Int, hist: IntArray) -> Unit): IntArray {
        val bands = bands(h, pixels)
        val total = IntArray(size)
        if (bands <= 1) {
            count(0, h, total)
            return total
        }
        val parts = Array(bands) { IntArray(size) }
        runScanParallel(bands) { count(start(it, bands, h), start(it + 1, bands, h), parts[it]) }
        for (part in parts) for (i in 0 until size) total[i] += part[i]
        for (part in parts) part.fill(0)
        return total
    }

    private fun bands(h: Int, pixels: Int): Int =
        if (serial || pixels < MIN_PIXELS || scanCoreCount <= 1) 1 else min(h, scanCoreCount * BANDS_PER_CORE)

    private fun start(band: Int, bands: Int, h: Int): Int = (h.toLong() * band / bands).toInt()
}

internal expect val scanCoreCount: Int

/** Runs [block] for 0 until [count] on a shared pool and the calling thread; returns when all are done. */
internal expect fun runScanParallel(count: Int, block: (Int) -> Unit)

package com.cairnlabs.core.scan

/**
 * The iPhone runs the page pipeline on one thread for now, as ScanParallel's comment plans: with one core
 * reported, [ScanParallel] never splits an image into bands, so [runScanParallel] is only a fallback.
 * Spreading the bands over the cores (Grand Central Dispatch) waits for P33.11, the iPhone camera and
 * doc scan, where its speed on the iPhone 12 can be measured.
 */
internal actual val scanCoreCount: Int = 1

/** Runs [block] for 0 until [count] in order on the calling thread. */
internal actual fun runScanParallel(count: Int, block: (Int) -> Unit) {
    for (i in 0 until count) block(i)
}

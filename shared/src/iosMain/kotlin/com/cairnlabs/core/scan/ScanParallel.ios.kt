package com.cairnlabs.core.scan

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSProcessInfo
import platform.darwin.dispatch_apply
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_USER_INITIATED
import kotlin.concurrent.AtomicReference

/** The cores iOS gives this app now: two fast and four slow ones on an iPhone 12. */
internal actual val scanCoreCount: Int = NSProcessInfo.processInfo.activeProcessorCount.toInt().coerceAtLeast(1)

/**
 * P33.23 (Owner, build 19: the editor is slow): the bands on every core through Grand Central Dispatch, as Android's
 * pool does it. `dispatch_apply` uses the calling thread too and returns when every band is done.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun runScanParallel(count: Int, block: (Int) -> Unit) {
    if (count <= 0) return
    val failure = AtomicReference<Throwable?>(null)
    dispatch_apply(count.toULong(), dispatch_get_global_queue(QOS_CLASS_USER_INITIATED.toLong(), 0u)) { i ->
        // An exception must not leave a block Apple's code runs; the first is thrown again below.
        try {
            block(i.toInt())
        } catch (t: Throwable) {
            failure.compareAndSet(null, t)
        }
    }
    failure.value?.let { throw it }
}

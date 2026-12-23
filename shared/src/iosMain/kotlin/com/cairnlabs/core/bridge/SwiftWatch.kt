package com.cairnlabs.core.bridge

import androidx.compose.runtime.snapshots.Snapshot
import kotlin.concurrent.AtomicInt
import platform.Foundation.NSThread
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * P33.7: the Swift side's way to watch a shared model (plan §3.3). Swift passes [read], which reads the fields a view
 * shows, and [changed], which bumps an `@Observable` property (`iosApp/Cairn/KotlinWatch.swift`). [changed] is
 * always called on the main thread. Call [close] when the view's model goes.
 *
 * It also makes sure changes are applied when no Compose screen is up: Compose sends the global snapshot's changes
 * each frame, and once SwiftUI draws every screen nothing else would. Sending them twice does no harm.
 * **Main thread.**
 */
class SwiftWatch(read: () -> Any?, changed: () -> Unit) {
    private val watch: StateWatch

    init {
        check(NSThread.isMainThread) { "main thread only" }
        sendChangesWhenWritten()
        watch = StateWatch(read, post = ::onMain, changed = changed)
    }

    fun close() {
        watch.close()
    }

    private companion object {
        private val started = AtomicInt(0)
        private val scheduled = AtomicInt(0)

        /** Once per run: after any write to the global snapshot, its changes are sent on the main thread. */
        fun sendChangesWhenWritten() {
            if (!started.compareAndSet(0, 1)) return
            Snapshot.registerGlobalWriteObserver {
                if (scheduled.compareAndSet(0, 1)) {
                    onMain {
                        scheduled.value = 0
                        Snapshot.sendApplyNotifications()
                    }
                }
            }
        }

        fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)
    }
}

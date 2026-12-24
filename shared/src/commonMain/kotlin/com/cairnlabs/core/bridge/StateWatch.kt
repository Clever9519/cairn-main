package com.cairnlabs.core.bridge

import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot

/**
 * P33.7, the Swift bridge (Phase 33 plan §3.3): the shared models keep their state in Compose snapshot state, which
 * SwiftUI cannot watch. A watch runs [read] once to learn which state it reads, then calls [changed] (through [post],
 * on the main thread) each time any of that state changes, and runs [read] again to follow what it reads now. This is
 * how `snapshotFlow` works, without a coroutine, so Swift can call it plainly. The Swift side
 * (`iosApp/Cairn/KotlinWatch.swift`) turns [changed] into an `@Observable` property.
 *
 * [read] returns nothing useful to the watch: Swift reads the model's fields itself after [changed]. Keys, PINs and
 * words never pass through here (plan §3.4); a watch only says "something changed".
 *
 * Changes are seen when they are applied: at the end of a mutable snapshot, or when the global snapshot's changes are
 * sent (Compose does this each frame; the iPhone's `SwiftWatch` does it too, for when no Compose screen is up). **Main thread**; [close] once, when the Swift side no longer needs it.
 */
class StateWatch(
    private val read: () -> Any?,
    private val post: (() -> Unit) -> Unit,
    private val changed: () -> Unit,
) {
    // The state objects [read] read last time. Replaced whole, never changed in place, so the apply observer (which
    // may run on another thread) only ever sees a finished set.
    @kotlin.concurrent.Volatile
    private var reads: Set<Any> = emptySet()

    @kotlin.concurrent.Volatile
    private var closed = false

    private val handle: ObserverHandle = Snapshot.registerApplyObserver { applied, _ ->
        val watched = reads
        if (!closed && applied.any { it in watched }) post(::deliver)
    }

    init {
        follow()
    }

    /** Stops the watch: [changed] is not called again. */
    fun close() {
        if (closed) return
        closed = true
        handle.dispose()
        reads = emptySet()
    }

    private fun deliver() {
        if (closed) return
        follow()
        changed()
    }

    private fun follow() {
        val seen = HashSet<Any>()
        Snapshot.observe(readObserver = { seen.add(it) }) { read() }
        reads = seen
        // Compose does not report a write to state made since the global snapshot last moved on, and [read] may have just
        // made some (a page's pattern pad): the first pattern was not seen while it was drawn (build 18). A snapshot moves
        // it on, so the first change after this is reported as every other is.
        Snapshot.takeSnapshot().dispose()
    }
}

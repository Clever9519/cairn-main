package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.TimerActions
import com.cairnlabs.core.gallery.Timers

/**
 * The auto-delete timers of the open vault on iPhone: **one [TimerActions] per open vault**, for the shared screens (whose
 * loop sweeps once a minute) and the SwiftUI ones, so that a sweep knows of every change still to be written and of every
 * item that is open. [sweep] runs on the vault's worker, behind those changes, as on Android. [forget] at a lock: the next
 * vault, a decoy too, starts with its own. Main thread, but for what the worker runs.
 */
internal class OpenTimers(
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val now: () -> Long,
    private val zoneOffsetMs: (Long) -> Int,
    /** What the host itself knows to be open: the camera. Read on the worker. */
    private val alsoHeld: () -> Boolean = { false },
) {
    private var vault: UnlockedVaultV2? = null
    private var timers: TimerActions? = null

    fun of(vault: UnlockedVaultV2): TimerActions {
        timers?.let { if (this.vault === vault) return it }
        val made = TimerActions(vault, worker = worker, main = main, now = now, zoneOffsetMs = zoneOffsetMs)
        made.hold(alsoHeld)
        // A screen that is still going after the lock gets one of its own, and nothing of a locked vault is kept.
        if (!vault.isLocked) {
            this.vault = vault
            timers = made
        }
        return made
    }

    /** An item of [vault] is open: the minute sweep waits until the returned function runs. */
    fun hold(vault: UnlockedVaultV2): () -> Unit = of(vault).hold { true }

    /** Always answered, even with 0: the caller queues no second sweep while one is waiting. */
    fun sweep(vault: UnlockedVaultV2, timers: TimerActions?, minute: Boolean, onDone: (Int?) -> Unit) = worker {
        val swept = Timers.sweepFor(vault, now(), timers, minute)
        // The vault may have locked meanwhile: what went is not said over the vault that opens next, a decoy too.
        main { onDone(if (vault.isLocked) 0 else swept) }
    }

    fun forget() {
        vault = null
        timers = null
    }
}

/**
 * One SwiftUI screen's hand on the vault's [TimerActions]: it hears every change and every sweep, holds the minute sweep
 * while [held], and says only its own [problem]. [close] when the screen goes.
 */
internal class TimerHand(private val timers: TimerActions, held: () -> Boolean, onChanged: () -> Unit) {
    private var closed = false

    /** The worker may answer after a lock: nothing of that vault is read again or said then. */
    private val over: Boolean get() = closed || timers.vaultLocked

    /** Why a change this screen asked for could not be made; null: nothing to say. */
    var problem by mutableStateOf<String?>(null)
        private set

    private val unlisten = timers.listen { if (!over) onChanged() }
    private val unhold = timers.hold { !closed && held() }

    fun watched(): Any? {
        timers.version
        problem
        return null
    }

    fun timerOf(id: ObjectId): Long? = timers.timerOf(id)

    fun attachedCount(items: List<ItemV2>): Int = timers.attachedCount(items.map { it.id })

    fun set(items: List<ItemV2>, preset: Timers.Preset) {
        problem = null
        timers.ask(items)
        timers.set(preset, ::told)
    }

    /** False if [day] is not after today. */
    fun setDay(items: List<ItemV2>, day: Int): Boolean {
        problem = null
        timers.ask(items)
        val ok = timers.setDay(day, ::told)
        if (!ok) timers.cancel()
        return ok
    }

    fun keep(items: List<ItemV2>) {
        problem = null
        timers.keep(items, ::told)
    }

    private fun told(why: String) {
        if (!over) problem = why
    }

    fun dismissProblem() {
        problem = null
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        unhold()
    }
}

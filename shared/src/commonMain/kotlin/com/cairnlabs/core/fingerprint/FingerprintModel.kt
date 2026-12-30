package com.cairnlabs.core.fingerprint

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2

/** What a Details sheet shows under the fingerprint (P18.8). */
sealed interface CheckState {
    /** Nothing asked yet. */
    data object Idle : CheckState

    /** Reading the item back; [percent] is 0 to 100. */
    data class Running(val percent: Int) : CheckState

    data class Done(val outcome: CheckOutcome) : CheckState
}

/**
 * The state of Check and Copy on a Details sheet (P18.8). One model per open vault, for one item at a time (the
 * sheet shown): [stateFor] and [copiedFor] answer for that item only. Public calls on the main thread; the check
 * runs on [worker] (the vault's I/O thread) and reports on [main]. A result that comes back after [reset], or
 * after another Check began, is dropped.
 *
 * **The idle lock is held off while a check runs** ([holdIdle], as every long job does: a 2 GB video can take
 * longer than the shortest idle time), and released when it ends, is stopped, or the sheet goes. The background
 * and screen-off locks still apply.
 *
 * [copier] puts text on the clipboard, **marked sensitive** (the clipboard is readable by other apps and a hash
 * of a file can confirm that a known file is in the vault).
 */
class FingerprintModel(
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val copier: (String) -> Unit,
    private val holdIdle: () -> (() -> Unit) = { {} },
) {
    /** Compose state, as [state] is: [stateFor] reads it first, so a sheet that asked before any Check is still told. */
    private var shownId by mutableStateOf<ObjectId?>(null)
    private var state by mutableStateOf<CheckState>(CheckState.Idle)
    private var copiedId by mutableStateOf<ObjectId?>(null)
    private var resumeIdle: (() -> Unit)? = null

    /** Which run is current; a run that finds it has moved on stops reading. */
    @kotlin.concurrent.Volatile
    private var generation = 0

    fun stateFor(id: ObjectId): CheckState = if (shownId == id) state else CheckState.Idle

    fun copiedFor(id: ObjectId): Boolean = copiedId == id

    private fun releaseIdle() {
        resumeIdle?.invoke()
        resumeIdle = null
    }

    /** Reads [item] back and compares it with its fingerprint. A check already running is ignored. */
    fun check(item: ItemV2) {
        if (state is CheckState.Running && shownId == item.id) return
        val mine = ++generation
        releaseIdle()
        shownId = item.id
        state = CheckState.Running(0)
        resumeIdle = holdIdle()
        var lastPercent = 0
        worker {
            val outcome = FingerprintCheck.run(
                vault, item,
                progress = { done, total ->
                    val percent = if (total <= 0) 100 else (done * 100 / total).toInt().coerceIn(0, 100)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        main { if (generation == mine) state = CheckState.Running(percent) }
                    }
                },
                cancelled = { generation != mine },
            )
            main {
                if (generation == mine) {
                    releaseIdle()
                    state = if (outcome == CheckOutcome.Cancelled) CheckState.Idle else CheckState.Done(outcome)
                }
            }
        }
    }

    /** Stops a running check; its sheet goes back to the button. */
    fun cancel() {
        generation++
        releaseIdle()
        if (state is CheckState.Running) state = CheckState.Idle
    }

    /** Puts the item's fingerprint, 64 lower-case hex characters without spaces, on the clipboard. */
    fun copy(item: ItemV2) {
        val sha = item.captureSha256 ?: return
        copier(CaptureFingerprint.hex(sha))
        copiedId = item.id
    }

    /** The sheet is gone: nothing keeps running, and the next sheet starts clean. */
    fun reset() {
        generation++
        releaseIdle()
        shownId = null
        state = CheckState.Idle
        copiedId = null
    }
}

package com.cairnlabs.core.share

import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.LockManager

/** How asking another app to open a file went (P16.5). */
enum class ViewStart {
    /** The chooser is open; the launcher calls back once that app is done. */
    OPENED,

    /** No app on the phone takes this file: the chooser could not start. */
    NO_APP,

    /** The share sheet, or another app with a file, is still open; nothing was started. */
    BUSY,

    /** It could not be started for another reason (no screen to start it from, an error). */
    FAILED,
}

/**
 * Knows when what the vault started for the owner is over (P9.1, P16.5): the
 * platform launcher's common part, so the rules are the same everywhere and
 * the JVM tests can drive them. One at a time. Main thread only.
 *
 * - **The share sheet** is over when its result comes back ([onResult]).
 * - **Another app opening a file** goes through the system chooser, which
 *   reports the app chosen ([onChosen]; on Android through the chooser's
 *   `IntentSender`). A result with no app chosen (the chooser cancelled, or
 *   no app takes the file) ends it at once (P16.5 final review). Once an app
 *   is chosen the result is not the end: Android may start a viewer in a
 *   task of its own and answer at once, before it has read anything. It is
 *   then over when the vault's app comes back to the foreground
 *   ([onAppStarted]) after having left it ([onAppStopped]) since the launch;
 *   when a new launch is asked for while the vault never left the screen
 *   (the owner is tapping in the vault, so nothing covers it); or when its
 *   [viewLimitMs] (rule 5's 60 s) run out.
 * - **A lock** ([onLock]) ends either at once, with no callback.
 *
 * Each ends its grace token, and runs its own clean-up, exactly once.
 */
class LaunchWatch(
    /** Takes rule 5's grace of that kind; returns its release. */
    private val beginGrace: (GraceKind) -> (() -> Unit),
    /** Runs the task after the delay on the main thread; returns a cancel. */
    private val schedule: (delayMs: Long, task: () -> Unit) -> (() -> Unit),
    private val viewLimitMs: Long = LockManager.MAX_GRACE_MS,
) {
    private var pending: (() -> Unit)? = null
    private var endGrace: (() -> Unit)? = null
    private var cancelTimer: (() -> Unit)? = null
    private var cleanUp: (() -> Unit)? = null
    private var isView = false
    private var chosen = false
    private var leftSinceLaunch = false
    private var launches = 0

    /** Something started here is still open. */
    val busy: Boolean get() = pending != null

    /**
     * Before starting something of [kind] (the share sheet, or
     * [GraceKind.OPEN_IN_APP]): takes its grace, and [onReturned] is called once
     * it is over. [onEnd] runs once whenever it ends, reported or not (Android
     * unregisters its chosen-app listener there). False, and nothing taken
     * (nor [onEnd] run), while another is still open.
     */
    fun begin(kind: GraceKind, onEnd: () -> Unit = {}, onReturned: () -> Unit): Boolean {
        if (pending != null) {
            // A view the vault never left since: it is over (see the class comment).
            if (isView && !leftSinceLaunch) returned() else return false
        }
        isView = kind == GraceKind.OPEN_IN_APP
        leftSinceLaunch = false
        chosen = false
        cleanUp = onEnd
        endGrace = beginGrace(kind)
        pending = onReturned
        val mine = ++launches
        // A timer that fires late, for a launch already over, ends nothing.
        if (isView) cancelTimer = schedule(viewLimitMs) { if (launches == mine && pending != null) returned() }
        return true
    }

    /** The start threw: nothing was shown, nothing is reported. */
    fun failed() = finish()

    /** The chooser reported the app the owner chose for the view open now. */
    fun onChosen() {
        if (isView && pending != null) chosen = true
    }

    /**
     * The activity result came back: the share sheet is over, and so is a
     * view no app was chosen for. A view an app was chosen for is not.
     */
    fun onResult() {
        if (!isView || !chosen) returned()
    }

    /** The vault's app left the foreground. */
    fun onAppStopped() {
        if (pending != null) leftSinceLaunch = true
    }

    /** The vault's app is in the foreground again: a view it left for is over. */
    fun onAppStarted() {
        if (isView && leftSinceLaunch) returned()
    }

    /** The vault locked: whatever is open is over, and nothing is reported. */
    fun onLock() = finish()

    private fun returned() {
        val callback = pending
        finish()
        callback?.invoke()
    }

    private fun finish() {
        pending = null
        isView = false
        leftSinceLaunch = false
        chosen = false
        cancelTimer?.invoke()
        cancelTimer = null
        endGrace?.invoke()
        endGrace = null
        val end = cleanUp
        cleanUp = null
        end?.invoke()
    }
}

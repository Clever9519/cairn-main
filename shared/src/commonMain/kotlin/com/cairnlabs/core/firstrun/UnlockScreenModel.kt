package com.cairnlabs.core.firstrun

import com.cairnlabs.core.ui.UnlockStatus
import com.cairnlabs.core.ui.unlockStatus
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockStep

/**
 * P33.9: the iPhone's unlock screen on [UnlockFlow], as Android's `Pad` in `ui/UnlockScreens.kt`: the pad for the kind
 * `unlock.kind` names, one status line, the wait, Face ID from its button only (P33.6), the other pad one tap away.
 *
 * Swift draws; this holds the pads and passes each guess to the flow. Every guess goes through [UnlockFlow.submit],
 * which counts it. Main thread. [close] wipes the pads and closes any Face ID prompt.
 */
class UnlockScreenModel(
    val flow: UnlockFlow,
    private val shuffle: () -> Boolean = { false },
) {
    private var padKind: UnlockKind? = null
    private var pinPad: PinPadModel? = null
    private var patternPad: PatternPadModel? = null
    private var closed = false

    val pattern: Boolean get() = flow.kind == UnlockKind.PATTERN

    val pin: PinPadModel? get() = pads().let { pinPad }
    val patternPadModel: PatternPadModel? get() = pads().let { patternPad }

    val checking: Boolean get() = flow.step == UnlockStep.CHECKING

    /** The cat covers its eyes: digits typed, or a finger on the pattern. Nothing else. */
    val catCovers: Boolean get() = catCovers(pin, patternPadModel)

    /** What the screen says now; [remainingMs] is read from the flow, so call it again for the countdown. */
    fun status(): UnlockStatus = unlockStatus(
        pattern = pattern,
        remainingMs = flow.remainingMs(),
        checking = checking,
        tryAgain = flow.tryAgain,
        wrong = flow.wrong,
        failed = flow.failedAttempts,
        wipeArmed = flow.wipeArmed,
    )

    /** Milliseconds of the wait left; the pad is off while it is above 0. */
    fun remainingMs(): Long = flow.remainingMs()

    /** The pad takes keys: not while a guess is checked or a wait runs. */
    fun padEnabled(): Boolean = !checking && flow.remainingMs() <= 0

    /** Reads every field the SwiftUI screen draws, for its `KotlinWatch`. */
    fun watched(): Any? {
        flow.step; flow.kind; flow.wrong; flow.tryAgain; flow.failedAttempts; flow.counterWasDamaged; flow.wipeArmed
        flow.fingerprintOffered; flow.fingerprintNotice; flow.remainingMs()
        pin?.watched()
        patternPadModel?.watched()
        return null
    }

    /** The screen appeared: reads the counter (and offers Face ID only where the phone's prompt allows it at open). */
    fun opened() {
        flow.start()
        flow.opened()
    }

    fun press(place: Int) {
        if (!padEnabled()) return
        pin?.press(place)
    }

    fun delete() {
        pin?.delete()
    }

    /** The OK key: from the shortest PIN there is. */
    fun ok() {
        if (!padEnabled()) return
        val secret = pin?.take() ?: return
        flow.submit(secret)
    }

    fun patternBegin() {
        if (!padEnabled()) return
        patternPadModel?.begin()
    }

    fun patternTouch(dot: Int) {
        patternPadModel?.touch(dot)
    }

    fun patternEnd() {
        val secret = patternPadModel?.end() ?: return
        if (!padEnabled()) {
            secret.close()
            return
        }
        flow.submit(secret)
    }

    /** A drawing cut short (a system alert, leaving the app): wiped, and no guess is made. */
    fun patternCancel() {
        patternPad?.clear()
    }

    /** The flow said "wrong": the dots or the trail turn rose and a shuffled pad draws new places. */
    fun wrongSeen() {
        pinPad?.wrong()
        patternPad?.wrong()
    }

    fun useFaceId() = flow.useFingerprint()

    fun switchKind() {
        flow.switchKind()
        pads()
    }

    /** The app went to the background: what was typed goes. */
    fun background() {
        pinPad?.clear()
        patternPad?.clear()
    }

    fun close() {
        if (closed) return
        closed = true
        flow.stop()
        pinPad?.close()
        patternPad?.close()
        pinPad = null
        patternPad = null
    }

    private fun pads() {
        if (closed) return
        val kind = flow.kind
        if (kind == padKind) return
        padKind = kind
        pinPad?.close()
        patternPad?.close()
        pinPad = if (kind == UnlockKind.PIN) PinPadModel(shuffle) else null
        patternPad = if (kind == UnlockKind.PATTERN) PatternPadModel() else null
    }
}

package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/**
 * What the lock cover shows (CLAUDE.md, rule 4 on iPhone). [CAPTURED] wins over [INACTIVE], so the cover can say why
 * while the screen is recorded, mirrored or shared (DECISIONS 2026-12-16, 2).
 *
 * @property line the one line the cover shows, or null for a plain cover: no text, no logo.
 */
enum class Cover(val line: String?) {
    /** Active and not captured: vault content may show. */
    NONE(null),

    /** Not active: Control Centre, a call, a system sheet, the app switcher, or on the way out. */
    INACTIVE(null),

    /** The screen is recorded, mirrored or shared. Every screen is covered, unlock, setup and the 12 words too. */
    CAPTURED("Hidden while the screen is recorded or shared."),
}

/** One timer on the main thread. [set] replaces the one before it. */
interface LockTimer {
    fun set(delayMs: Long, fire: () -> Unit)
    fun cancel()
}

/** The time iOS gives an app that has left the screen (`beginBackgroundTask`). */
fun interface BackgroundTime {
    /**
     * Asks for time. `ranOut` is called on the main thread just before it ends; the app is suspended soon after it
     * returns. Returns what gives the time back, or null when iOS gives none. Giving it back twice is harmless.
     */
    fun ask(ranOut: () -> Unit): (() -> Unit)?
}

/**
 * Drives a [LockManager] on iPhone (P33.5; CLAUDE.md, rules 4 and 5 on iPhone). The app's lifecycle calls [resigned],
 * [background], [foreground] and [active]; what differs from Android is here, and the rest is [LockManager]'s.
 *
 * - **The cover** (`onCover`, [cover]) is up whenever the app is not active, and while the screen is recorded, mirrored
 *   or shared. It is up from the start: [cover] is [Cover.INACTIVE] until the app is first active, and the cover window
 *   is created with it. `onCover` is called on every change of [cover], never for the first value.
 * - **A grace only for what takes the owner out of the app** ([beginGrace]). Apple's pickers and questions open on top
 *   of it and get none.
 * - **Every grace also ends before iOS suspends the app**: when the background time runs out the vault locks, so keys
 *   are never in memory while the app is suspended.
 * - **The phone being locked under a grace locks the vault** ([phoneLocking]); a recording being sealed goes first.
 *
 * **Main thread only.** Anything that changes a deadline goes through here, so the timer moves with it.
 *
 * @param post runs a block on the main thread later.
 * @param afterWork runs its block on the main thread once the vault's worker has done what is already queued: the
 * sweep a lock starts should finish before the app is suspended (rule 6). The other queues that can hold something
 * decrypted are given with [waitAlsoFor].
 */
class IosLockDriver(
    val manager: LockManager,
    private val clock: () -> Long,
    private val timer: LockTimer,
    private val backgroundTime: BackgroundTime,
    private val post: (() -> Unit) -> Unit,
    private val afterWork: (() -> Unit) -> Unit,
    private val onCover: (Cover) -> Unit,
) {
    private val graces = mutableListOf<GraceToken>()
    private var isActive = false
    private var inBackground = false
    private var captured = false

    /** What gives the current background time back; null when none is held. */
    private var giveBack: (() -> Unit)? = null

    /** Counts stays in the background, so work that finishes late cannot end a later stay's time. */
    private var stay = 0

    /** The queues beside the vault's worker that iOS must not suspend with something decrypted in them. */
    private val lettingGo = LettingGo()

    /** What the cover shows now. [Cover.INACTIVE] until the app is first active. */
    var cover: Cover = Cover.INACTIVE
        private set

    /** True when vault content must be hidden. True until the app is first active. */
    val covered: Boolean get() = cover != Cover.NONE

    init {
        manager.addLockListener {
            graces.clear()
            if (inBackground) finishThenGiveBack()
        }
    }

    fun unlocked(vault: UnlockedVaultV2) {
        vault.onLockedAfterFailedSave = {
            post {
                manager.lockIfCurrent(vault)
                reschedule()
            }
        }
        manager.unlocked(vault)
        reschedule()
    }

    fun lockNow() = then { manager.lockNow() }

    fun lockdownNow() = then { manager.lockdownNow() }

    fun panicNow() = then { manager.panicNow() }

    fun setIdleTimeout(ms: Long) = then { manager.idleTimeoutMs = ms }

    fun userInteraction() = manager.onUserInteraction()

    /** The owner used the app, as a window reports it (Android's `AndroidLockDriver.used`): the idle lock counts from now. */
    fun used(use: OwnerUse) = when (use) {
        OwnerUse.TOUCH -> manager.onUserInteraction()
        OwnerUse.ACTIVE -> manager.onUserActive()
    }

    /**
     * The background time is given back only once [queue] has let go too: it runs its block on the main thread after all
     * that is queued there. For Smart features' queues: a photo or a recording being read when the vault locks is dropped
     * at that model's next step, and iOS must not suspend the app before.
     */
    fun waitAlsoFor(queue: (done: () -> Unit) -> Unit) = lettingGo.add(queue)

    /**
     * Rule 5's grace, for the share sheet, another app opening a file, Google's sign-in, Apple's purchase screen, and a
     * recording being sealed after the owner left the camera ([sealsFirst]). Any other kind gets a token that covers
     * nothing: the phone's own camera app is not used on iPhone, and the rest open on top of the app.
     */
    fun beginGrace(kind: GraceKind, sealsFirst: Boolean = false): GraceToken {
        val given = when (kind) {
            GraceKind.SHARE_SHEET, GraceKind.OPEN_IN_APP, GraceKind.GOOGLE_ACCOUNT, GraceKind.PLAY_PURCHASE -> true
            GraceKind.CAMERA -> sealsFirst
            GraceKind.PHOTO_PICKER, GraceKind.FILE_PICKER, GraceKind.PHONE_CAMERA_VIDEO -> false
        }
        if (!given || !manager.isUnlocked) return NoGrace
        val token = manager.beginGrace(kind, sealsFirst)
        graces += token
        reschedule()
        return object : GraceToken {
            override fun release() {
                graces -= token
                token.release()
                reschedule()
            }
        }
    }

    fun holdIdle(): IdleHold {
        val hold = manager.holdIdle()
        reschedule()
        return object : IdleHold {
            override fun release() {
                hold.release()
                reschedule()
            }
        }
    }

    /** The app stopped being active: Control Centre, a call, a system question, or on its way out. */
    fun resigned() {
        isActive = false
        updateCover()
    }

    /** The app is active again: on screen and taking touches. */
    fun active() {
        foreground() // if it was not heard: an expired grace must lock before the cover goes
        isActive = true
        updateCover()
    }

    /** The app left the screen. */
    fun background() {
        if (inBackground) return
        resigned()
        inBackground = true
        stay++
        // Asked for before anything else, so the lock and its sweep have time to finish.
        val time = runCatching { backgroundTime.ask { timeRanOut() } }.getOrNull()
        giveBack = time
        val wasUnlocked = manager.isUnlocked
        manager.onBackground()
        if (!wasUnlocked) finishThenGiveBack() // a lock just now did this already, through the listener
        if (time == null) endGraces() // no time: the app could be suspended at any moment
        reschedule()
    }

    /** The app is coming back. An expired grace locks here, before the cover goes. */
    fun foreground() {
        if (!inBackground) return
        manager.onForeground()
        inBackground = false
        giveTimeBack()
        reschedule()
    }

    /** iOS says the phone is being locked (`protectedDataWillBecomeUnavailable`). */
    fun phoneLocking() = then { manager.onScreenOff() }

    /** The screen started or stopped being recorded, mirrored or shared. */
    fun captureChanged(isCaptured: Boolean) {
        captured = isCaptured
        updateCover()
    }

    private fun then(block: () -> Unit) {
        block()
        reschedule()
    }

    /** The background time is ending: lock now, and give it back before returning, or iOS ends the app. */
    private fun timeRanOut() {
        if (inBackground) endGraces()
        giveTimeBack()
        reschedule()
    }

    /** Ends every grace. In the background the manager then locks, as it does when a grace runs out. */
    private fun endGraces() {
        for (token in graces.toList()) token.release()
        graces.clear()
        if (manager.isUnlocked) manager.lockNow() // nothing may keep the keys past this point
    }

    private fun finishThenGiveBack() {
        val mine = stay
        val stillAway = { mine == stay && inBackground }
        // The worker first: by then every lock listener has queued its own wipes on the other queues.
        afterWork { lettingGo.wait(go = stillAway) { giveTimeBack() } }
    }

    private fun giveTimeBack() {
        val end = giveBack ?: return
        giveBack = null
        end()
    }

    private fun updateCover() {
        val now = when {
            captured -> Cover.CAPTURED
            !isActive -> Cover.INACTIVE
            else -> Cover.NONE
        }
        if (now == cover) return
        cover = now
        onCover(now)
    }

    private fun reschedule() {
        timer.cancel()
        val deadline = manager.nextDeadlineMs() ?: return
        timer.set((deadline - clock()).coerceAtLeast(0)) {
            manager.onDeadline()
            reschedule()
        }
    }

    private object NoGrace : GraceToken {
        override fun release() {}
    }
}

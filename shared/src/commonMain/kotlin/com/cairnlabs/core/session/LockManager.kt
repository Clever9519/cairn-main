package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/** System screens that may cover the app for a while without locking it (CLAUDE.md rule 5). */
enum class GraceKind {
    CAMERA,
    PHOTO_PICKER,
    SHARE_SHEET,

    /**
     * The system file picker, to choose where an export is saved (added to
     * rule 5 in P4.5), or to choose files to add (P16.5).
     */
    FILE_PICKER,

    /**
     * Another app opening a file from the vault (P16.5; rule 5): it reads the
     * temp copy in `share/`, at most 60 s as the share sheet.
     */
    OPEN_IN_APP,

    /**
     * The phone's own camera app, recording a video for the vault (P8.7;
     * Owner's decision of 2026-11-13, CLAUDE.md rule 5). **The one kind with
     * no time limit**: see [LockManager.beginGrace].
     */
    PHONE_CAMERA_VIDEO,

    /**
     * Google's account screens, to sign in or allow access for Drive backup
     * (P10.8; CLAUDE.md rule 5, decided 2026-11-17): up to 180 s, since adding
     * an account can need a code from another device.
     */
    GOOGLE_ACCOUNT,

    /**
     * Play's purchase screen, and a payment app or bank page it opens, to buy
     * Pro (P11.1c; CLAUDE.md rule 5, decided 2026-12-02): up to 300 s.
     */
    PLAY_PURCHASE,
}

/** Why the vault locked. */
enum class LockReason {
    /** The app went to the background with no grace token active. */
    BACKGROUND,

    /** The app was in the background under a grace token, and it ran out or was released. */
    GRACE_ENDED,

    /** No touch for the idle timeout while in the foreground. */
    IDLE,

    /** The user, or the app, asked. */
    MANUAL,

    /**
     * The screen turned off while a grace token was active (P8.7 for the
     * phone-camera video; every kind since P11.2, Owner 2026-12-02).
     */
    SCREEN_OFF,

    /**
     * A long press on a Lock button (P15.3, plan D5): locks exactly as [MANUAL] does, and the app turns
     * fingerprint unlock off with it. Nothing says so on screen.
     */
    LOCKDOWN,

    /**
     * Panic lock (P15.6, plan D6): the phone was turned face down or shaken hard while the vault was
     * open (Settings > Protection, off by default). Locks exactly as [MANUAL] does: at once, no grace,
     * whatever a camera, a recording or an idle hold is doing. Nothing says so on screen.
     */
    PANIC,
}

/** Released when the system screen it was taken for returns. Releasing twice is harmless. */
interface GraceToken {
    fun release()
}

/** What the owner did with their own hands, as every window of the app reports it. Never what or where: only that it happened. */
enum class OwnerUse {
    /** A new touch or a key press in a window of the app: the owner is back in the app ([LockManager.onUserInteraction]). */
    TOUCH,

    /** The rest of a touch (a drag, the finger lifting) or typing on the phone's keyboard ([LockManager.onUserActive]). */
    ACTIVE,
}

/** Pauses the idle lock while held — a video playing, loading (step 6, [com.cairnlabs.core.viewer.LoadWatch]) or recording. The background lock is never paused. */
interface IdleHold {
    fun release()
}

/**
 * Decides when the unlocked vault locks (P4.5; CLAUDE.md rule 5).
 *
 * - **In the background, it locks at once**, unless a [GraceToken] is active:
 *   one is taken just before opening the camera, the photo picker, the share
 *   sheet, the file picker, another app opening a file or Google's account
 *   screens, and it allows at most [graceMs] (60 s) from when it was taken,
 *   released or not. The two longer limits are [GraceKind.GOOGLE_ACCOUNT]'s,
 *   [googleGraceMs] (180 s, P10.8), and [GraceKind.PLAY_PURCHASE]'s,
 *   [playGraceMs] (300 s, P11.1c).
 * - **One exception, the phone-camera video (P8.7).** A
 *   [GraceKind.PHONE_CAMERA_VIDEO] token has no time limit, and holds the
 *   idle lock off too. It covers one stay in the background: it ends when it
 *   is released, when the app is next on screen, or when the screen turns
 *   off ([onScreenOff]), which locks at once. Only one can be active.
 * - **The screen turning off under any grace locks at once** (P11.2, Owner
 *   2026-12-02), as P8.7 does for the video: nobody is using a system screen
 *   on a dark phone, and a sleeping phone's timers do not fire, so the keys
 *   would otherwise stay in memory past the limit. A phone that slept under a
 *   token, unheard (a frozen app), locks on return before anything shows.
 * - **A grace that runs out while the app is still on screen locks too**
 *   (P10.10). The share sheet and the photo picker are drawn over the app
 *   without stopping it, so the app never goes to the background and the
 *   rule above never starts. A token whose limit has passed with **no touch
 *   in the app since it was taken** means the system screen is still over
 *   the app: it locks, as [LockReason.GRACE_ENDED]. A touch in the app after
 *   the token was taken means the owner is back, and the token ends quietly
 *   (a result that never came back cannot lock the vault under their hands).
 *   **A return to the foreground is not a touch** (P11.2): the app can come
 *   back under a translucent system screen, so the ceiling stays.
 * - **On return, an expired grace locks before anything is drawn.** Android
 *   may freeze a backgrounded app so its timer never fires; [onForeground]
 *   checks the clock itself.
 * - **A video being saved has its 60 s anew at a leaving only if the owner opened
 *   the app again since the last one** ([openedAgain]; Owner 2026-12-28). A return
 *   that nobody asked for, one out of another app, or any after the screen went
 *   off, gives none.
 * - **In the foreground, it locks after [idleTimeoutMs] without a touch**,
 *   unless an [IdleHold] is held.
 * - **Locking** calls [beforeLock] (keys still open; a throw is ignored),
 *   then [UnlockedVaultV2.lock] (keys, open items and thumbnail
 *   caches wiped), then [onLocked] (the app empties `share/`, spec §1), then
 *   tells every listener. **Work in progress loses**: an import, export or
 *   recording stops at its next key use, and what it half-wrote is swept.
 * - **After each unlock** it runs the orphan sweep (spec §9), then
 *   [afterUnlock], through [background].
 *
 * It owns no thread and no timer. Time is [clock] (monotonic milliseconds;
 * on Android, time since boot); the platform calls [onDeadline] at
 * [nextDeadlineMs]. **Call it from one thread** (Android: the main thread).
 */
class LockManager(
    private val clock: () -> Long,
    private val background: (() -> Unit) -> Unit,
    private val onLocked: () -> Unit = {},
    idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    val graceMs: Long = MAX_GRACE_MS,
    /** The limit of a [GraceKind.GOOGLE_ACCOUNT] token (P10.8; rule 5): at most [MAX_GOOGLE_GRACE_MS] (180 s). */
    val googleGraceMs: Long = MAX_GOOGLE_GRACE_MS,
    /**
     * How long the phone has spent asleep since it started, in milliseconds
     * (Android: `elapsedRealtime − uptimeMillis`). A phone sleeps only with
     * its screen off, so growth in it while a [GraceKind.PHONE_CAMERA_VIDEO]
     * token is held means the screen was off, even if the app was frozen and
     * never heard so (P8.7). Platforms that cannot tell leave it at zero.
     */
    private val asleepMs: () -> Long = { 0L },
    /**
     * Runs just before each lock, on the calling thread, with the keys still
     * open (P10.6: the app seals the owner's backup set head here). A throw
     * is swallowed: **the lock never waits on, or fails because of, a
     * backup** (rule 5), so it must not block either.
     */
    private val beforeLock: (UnlockedVaultV2) -> Unit = {},
    /**
     * Runs after each unlock through [background], after the orphan sweep in
     * the same task (P10.6: the app reads whether this area owns the backup
     * set). A throw is swallowed.
     */
    private val afterUnlock: (UnlockedVaultV2) -> Unit = {},
    /** The limit of a [GraceKind.PLAY_PURCHASE] token (P11.1c; rule 5): at most [MAX_PLAY_GRACE_MS] (300 s). */
    val playGraceMs: Long = MAX_PLAY_GRACE_MS,
) {
    init {
        require(graceMs in 1..MAX_GRACE_MS) { "CLAUDE.md rule 5: the grace period is at most 60 s" }
        require(googleGraceMs in 1..MAX_GOOGLE_GRACE_MS) { "CLAUDE.md rule 5: Google's account screens get at most 180 s" }
        require(playGraceMs in 1..MAX_PLAY_GRACE_MS) { "CLAUDE.md rule 5: Play's purchase screen gets at most 300 s" }
        require(idleTimeoutMs > 0) { "an idle timeout must be positive" }
    }

    /** Settings can change it (P5.4); the next deadline uses the new value. */
    var idleTimeoutMs: Long = idleTimeoutMs
        set(value) {
            require(value > 0) { "an idle timeout must be positive" }
            field = value
        }

    /** Set on the main thread; a backup job asks [isUnlocked] from its own (step 6). */
    @kotlin.concurrent.Volatile
    private var current: UnlockedVaultV2? = null
    private var inBackground = false

    /** Whether any grace token is held now. Only to look: it changes nothing about when the vault locks. */
    val graceHeld: Boolean get() = tokens.isNotEmpty()

    /** True when a grace token covered the current background stay, so the lock says why. */
    private var graceCovered = false

    /** The screen went off while only recordings were being sealed: lock once they are (P11.2 option A). */
    private var lockWhenSealed = false

    /** The owner is leaving by themselves ([onOwnerLeaves]); a call or an alarm that covers the app is not that. */
    private var leaving = false

    /** The last stay in the background began with the owner leaving, and with no system screen that the app had opened. */
    private var leftByOwner = false

    /** The app came to the front out of another app ([onOpenedFromOutside]), since it was left last. */
    private var openedFromOutside = false

    /**
     * Since the app was left last, the owner opened it again: they had left it by themselves, so nothing but they brings it back, and it did not
     * come out of another app. False once the screen went off meanwhile: then the vault locks 60 s after the leaving at the latest (P11.2 option A).
     * Read by who takes a recording's token anew at a leaving (CLAUDE.md rule 5, Owner 2026-12-28); it decides nothing here.
     */
    val openedAgain: Boolean get() = cameBack && !openedFromOutside
    private var cameBack = false
    private var lastInteraction = 0L

    /**
     * The last new touch or key press ([onUserInteraction]) only, not a drag or typing ([onUserActive]). Unlike [lastInteraction] (the idle lock's), a
     * return to the foreground does not move it: coming back under a system screen still drawn over the app (Play's
     * sheet after a UPI app, the share sheet or Google's chooser after Home) is not the owner back in the app
     * (P11.1c review, P11.2). It alone ends a grace token's ceiling early.
     */
    private var lastTouch = 0L
    private val tokens = mutableListOf<Token>()
    private var holds = 0
    private val listeners = mutableListOf<(LockReason) -> Unit>()
    private val backgroundListeners = mutableListOf<() -> Unit>()
    private val foregroundListeners = mutableListOf<() -> Unit>()

    /** The unlocked vault, or null while locked. */
    val vault: UnlockedVaultV2? get() = current

    val isUnlocked: Boolean get() = current != null

    /** Called with the reason every time the vault locks. Returns a function that removes [listener]. */
    fun addLockListener(listener: (LockReason) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    /**
     * Called every time the app goes to the background, locked or not, before
     * any lock. The pattern and PIN pads wipe a half-entered secret with it
     * (P5.1), since a pad on screen while locked never sees a lock. Returns a
     * function that removes [listener].
     */
    fun addBackgroundListener(listener: () -> Unit): () -> Unit {
        backgroundListeners += listener
        return { backgroundListeners -= listener }
    }

    /**
     * Called every time the app comes back to the foreground, after an expired
     * grace has locked (so a listener sees the vault as it will be shown).
     * Another app opening a file is over when this is heard (P16.5). Returns a
     * function that removes [listener].
     */
    fun addForegroundListener(listener: () -> Unit): () -> Unit {
        foregroundListeners += listener
        return { foregroundListeners -= listener }
    }

    /** A successful unlock: from now on this manager decides when [vault] locks. */
    fun unlocked(vault: UnlockedVaultV2) {
        if (current != null && current !== vault) lock(LockReason.MANUAL)
        current = vault
        if (vault.isLocked) {
            // P12.3b review: a save that failed before the hand-over (an unlock note, a repair) already locked it,
            // and its own callback was not set yet. The usual lock runs now, so the app shows the lock screen.
            lock(LockReason.MANUAL)
            return
        }
        lastInteraction = clock()
        if (inBackground) {
            // A vault made or opened on a worker thread can arrive after the
            // app left the screen (P5.2's create). It locks at once, as rule 5
            // says, rather than staying open with no deadline set. No grace
            // token can cover it: one begun while locked is inert.
            check()
            if (current == null) return
        }
        background {
            // Spec §9, the after-unlock half of the sweep. A lock in the middle
            // only stops it; what is left is swept after the next unlock.
            runCatching { vault.sweepOrphans() }
            runCatching { afterUnlock(vault) }
        }
    }

    fun lockNow() = lock(LockReason.MANUAL)

    /**
     * P12.3c 1.8: [vault] locked itself after a save failed part way. Runs the usual lock, so the screens leave it,
     * but only while it is still the open one: a later vault is never locked for an earlier one's failure.
     */
    fun lockIfCurrent(vault: UnlockedVaultV2) {
        if (current === vault) lock(LockReason.MANUAL)
    }

    /** Lockdown (P15.3): the same [lock] as [lockNow], no grace and no waiting; only the reason differs. */
    fun lockdownNow() = lock(LockReason.LOCKDOWN)

    /** Panic lock (P15.6): the same [lock] as [lockNow], no grace and no waiting; only the reason differs. */
    fun panicNow() = lock(LockReason.PANIC)

    /** The owner's own way out of the app: Home, recent apps, or another app they opened (Android: `onUserLeaveHint`, right before the stop). */
    fun onOwnerLeaves() {
        leaving = true
    }

    /** The app is in front and in use: whatever leaving was under way did not come to a stop. */
    fun onResumed() {
        leaving = false
    }

    /** The app was opened by another app's intent, not by its own icon or from the recent apps. Before or after [onForeground]. */
    fun onOpenedFromOutside() {
        openedFromOutside = true
    }

    fun onBackground() {
        inBackground = true
        for (listener in backgroundListeners.toList()) runCatching { listener() }
        // Behind a picker or a sheet that the app opened, the app comes back when that ends, whoever ended it.
        leftByOwner = leaving && tokens.all { it.sealsFirst }
        leaving = false
        cameBack = false
        openedFromOutside = false
        val now = clock()
        graceCovered = tokens.any { it.unlimited || now < it.startedAt + it.limitMs }
        for (token in tokens) token.coveredBackground = true
        check()
    }

    /**
     * The screen turned off, or the phone was locked. With any grace token
     * active the vault locks at once (P8.7 for the phone-camera video, every
     * kind since P11.2): a phone put down under the camera, a picker, a sheet,
     * Google's or Play's screens does not keep the vault open, and its lock
     * does not wait on a timer that stops while the phone sleeps. With none,
     * nothing changes here: leaving the screen already locks.
     */
    fun onScreenOff() = screenWentOff()

    /**
     * The screen is off, heard or found from sleep: lock at once, unless the only tokens are recordings being
     * sealed after the owner left the in-app camera ([beginGrace] with `sealsFirst`; P11.2 option A, Owner
     * 2026-12-02). Then the recording is sealed first, and the vault locks the moment the last such token is
     * released, or at its 60 s limit if sealing is still running, touch or not.
     */
    private fun screenWentOff() {
        if (current == null) return
        // Back in the app since: the 60 s of a recording that ran out there are over, and lock nothing now.
        if (!inBackground && !lockWhenSealed) clock().let { now -> tokens.removeAll { it.sealsFirst && now >= it.startedAt + it.limitMs } }
        if (tokens.isEmpty()) return
        if (tokens.all { it.sealsFirst }) lockWhenSealed = true else lock(LockReason.SCREEN_OFF)
    }

    fun onForeground() {
        if (sleptUnderGrace()) screenWentOff() // before anything shows, as below
        check() // still "in the background" here: an expired grace locks before anything shows
        // P8.7: the unlimited token covered this one stay in the background and ends
        // with it, whether or not the camera app ever sends its result.
        tokens.removeAll { it.unlimited && it.coveredBackground }
        inBackground = false
        graceCovered = false
        cameBack = leftByOwner && !lockWhenSealed
        lastInteraction = clock()
        for (listener in foregroundListeners.toList()) runCatching { listener() }
    }

    fun onUserInteraction() {
        lastInteraction = clock()
        lastTouch = lastInteraction
    }

    /**
     * The owner is using the app without a new touch: a finger still moving or just lifted, or text typed on the
     * phone's keyboard, which is another app's window. It moves the idle lock only. [lastTouch] stays, so a finger
     * still down from before a system screen opened can never end that screen's limit early (rule 5).
     */
    fun onUserActive() {
        lastInteraction = clock()
    }

    /**
     * A token for the system screen about to cover the app. Every kind allows
     * at most [graceMs] (60 s, CLAUDE.md rule 5), except
     * [GraceKind.GOOGLE_ACCOUNT], which allows [googleGraceMs] (180 s, P10.8),
     * [GraceKind.PLAY_PURCHASE], which allows [playGraceMs] (300 s, P11.1c),
     * and [GraceKind.PHONE_CAMERA_VIDEO], which has no time limit (P8.7). Only one
     * of those can be active: a second is an error, never a second open door.
     *
     * [sealsFirst] (a [GraceKind.CAMERA] token only, ignored for others): a
     * recording still being sealed after the owner left the in-app camera
     * (P7.3 decision 3). If the screen turns off while only such tokens are
     * held, the vault locks when they are released (the recording is saved)
     * or at the 60 s limit, not at once (P11.2 option A).
     *
     * While locked it returns an inert token that covers nothing and whose
     * release does nothing (P16.5 final review): a launch that raced a lock
     * cannot hold the next unlocked vault open in the background.
     */
    fun beginGrace(kind: GraceKind, sealsFirst: Boolean = false): GraceToken {
        if (current == null) return InertToken
        if (kind == GraceKind.PHONE_CAMERA_VIDEO) {
            check(tokens.none { it.unlimited }) { "one phone-camera video at a time" }
        }
        return Token(kind, clock(), asleepMs(), sealsFirst && kind == GraceKind.CAMERA).also { tokens += it }
    }

    fun holdIdle(): IdleHold {
        holds++
        return object : IdleHold {
            private var released = false
            override fun release() {
                if (released) return
                released = true
                holds--
            }
        }
    }

    /** When [onDeadline] must next be called, in [clock] time; null if nothing is pending. */
    fun nextDeadlineMs(): Long? {
        if (current == null) return null
        // P8.7: nothing is pending under the unlimited token; only its release, the
        // app's return or the screen turning off ends it.
        if (tokens.any { it.unlimited }) return null
        if (inBackground) return tokens.maxOfOrNull { it.startedAt + it.limitMs }
        // P10.10: a system screen drawn over the app (the share sheet) ends at its limit too.
        val overlayEnd = tokens.filter { it.mayCoverTheApp }.minOfOrNull { it.startedAt + it.limitMs }
        // P11.2 option A: the screen went off while a recording is sealed; its 60 s limit locks, touch or not.
        val sealEnd = if (lockWhenSealed) tokens.filter { it.sealsFirst }.minOfOrNull { it.startedAt + it.limitMs } else null
        val idleEnd = if (holds > 0) null else lastInteraction + idleTimeoutMs
        return listOfNotNull(overlayEnd, sealEnd, idleEnd).minOrNull()
    }

    fun onDeadline() = check()

    private fun check() {
        if (current == null) return
        val now = clock()
        // P10.10, rule 5: read before the expired tokens are dropped below.
        val overlayRanOut = !inBackground && tokens.any { !it.unlimited && it.mayCoverTheApp && now >= it.startedAt + it.limitMs }
        tokens.removeAll { !it.unlimited && now >= it.startedAt + it.limitMs }
        if (lockWhenSealed && tokens.none { it.sealsFirst }) {
            lock(LockReason.SCREEN_OFF) // P11.2 option A: sealed, or out of its 60 s
            return
        }
        if (inBackground) {
            if (tokens.isEmpty()) lock(if (graceCovered) LockReason.GRACE_ENDED else LockReason.BACKGROUND)
        } else if (overlayRanOut) {
            lock(LockReason.GRACE_ENDED)
        } else if (holds == 0 && tokens.none { it.unlimited } && now - lastInteraction >= idleTimeoutMs) {
            lock(LockReason.IDLE)
        }
    }

    /** True if the phone slept, so its screen was off, while a grace token was held (P8.7; every kind since P11.2). */
    private fun sleptUnderGrace(): Boolean {
        if (current == null || tokens.isEmpty()) return false
        val asleep = asleepMs()
        return tokens.any { asleep - it.asleepAtStart >= SLEEP_MEANS_SCREEN_OFF_MS }
    }

    private fun lock(reason: LockReason) {
        val v = current ?: return
        current = null
        tokens.clear()
        graceCovered = false
        lockWhenSealed = false
        runCatching { beforeLock(v) } // rule 5: a backup never stops the lock
        v.lockSecrets()
        runCatching { onLocked() }
        for (listener in listeners.toList()) runCatching { listener(reason) }
        // Last: only sealed files, and the disk may be slow.
        runCatching { v.lockFiles() }
    }

    /** What [beginGrace] gives while locked: nothing to release. */
    private object InertToken : GraceToken {
        override fun release() {}
    }

    private inner class Token(
        val kind: GraceKind,
        val startedAt: Long,
        val asleepAtStart: Long,
        /** A recording being sealed: the screen going off waits for it, within its 60 s (P11.2 option A). */
        val sealsFirst: Boolean,
    ) : GraceToken {
        /** P8.7: no time limit. True for the phone-camera video and nothing else. */
        val unlimited: Boolean get() = kind == GraceKind.PHONE_CAMERA_VIDEO

        /** How long this token allows from [startedAt]: 180 s for Google's account screens, 300 s for Play's purchase screen, else [graceMs]. Unused when [unlimited]. */
        val limitMs: Long
            get() = when (kind) {
                GraceKind.GOOGLE_ACCOUNT -> googleGraceMs
                GraceKind.PLAY_PURCHASE -> playGraceMs
                else -> graceMs
            }

        /**
         * No real touch in the app since this was taken: what it was taken for may still cover the app (P10.10).
         * Only [onUserInteraction] counts, never a return to the foreground: a translucent system screen (the share
         * sheet, the photo picker, Google's account chooser, Play's sheet) is still over the app when the app comes
         * back under it from Home or from another app it opened (P11.1c review for Play's sheet, P11.2 for every
         * other kind). The phone-camera video's token is [unlimited] and never reads this (P8.7).
         */
        val untouched: Boolean get() = lastTouch <= startedAt

        /** Not a recording being sealed: nothing was opened over the app for it, so once the owner is back its 60 s are over nobody's head. */
        val mayCoverTheApp: Boolean get() = untouched && !sealsFirst

        /** The app has gone to the background at least once while this was held. */
        var coveredBackground = inBackground

        override fun release() {
            if (tokens.remove(this) && (inBackground || lockWhenSealed)) check()
        }
    }

    companion object {
        /** CLAUDE.md rule 5: "max 60 s". The phone-camera video is the one kind it does not bound (P8.7). */
        const val MAX_GRACE_MS = 60_000L

        /** CLAUDE.md rule 5 (decided 2026-11-17): Google's account screens get up to 180 s (P10.8). */
        const val MAX_GOOGLE_GRACE_MS = 180_000L

        /** CLAUDE.md rule 5 (decided 2026-12-02): Play's purchase screen gets up to 300 s (P11.1c). */
        const val MAX_PLAY_GRACE_MS = 300_000L

        /**
         * Sleep of a second or more under the unlimited token means the screen
         * was off (P8.7). The two clocks it is taken from are read a moment
         * apart, so a few milliseconds of difference mean nothing.
         */
        const val SLEEP_MEANS_SCREEN_OFF_MS = 1_000L

        /** P4.5, approved: 2 minutes; P5.4 may offer 1, 2, 5 or 10. */
        const val DEFAULT_IDLE_TIMEOUT_MS = 2 * 60_000L
    }
}

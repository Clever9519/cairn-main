package com.cairnlabs.core.session

/**
 * The note after a screenshot of vault content (CLAUDE.md, rule 4 on iPhone; DECISIONS 2026-12-16, 1): iOS gives no way
 * to block one, so the app says once that the picture is now in Photos.
 *
 * - **Once per unlock, in memory only.** Nothing is written anywhere, so the real vault and a decoy behave the same, and
 *   it reminds again after the next unlock.
 * - **Only on a vault screen with the cover down**: never on the lock screen, setup or the 12 words while locked, and not
 *   when the picture can only have caught the cover.
 * - **A lock drops it**: one due or showing when the vault locks is not shown (a late answer after a lock is not shown).
 *
 * The view (P33.6 or later) shows [TEXT] while [showing] is true, listens to [onChange], and calls [dismissed] when the
 * owner closes it. It checks [showing] again just before it appears, since a lock can come in between.
 *
 * **Main thread only.**
 *
 * @param covered true while the lock cover is up ([IosLockDriver.covered]).
 */
class ScreenshotNotice(
    private val manager: LockManager,
    private val covered: () -> Boolean,
) {
    /**
     * True once the notice was shown since the last lock. Never written anywhere. A new unlock always follows a lock:
     * [LockManager.unlocked] locks a vault that is still open first.
     */
    private var shownThisUnlock = false

    /** True while the notice is due or on screen. */
    var showing: Boolean = false
        private set

    /** Called with [showing] every time it changes. */
    var onChange: ((Boolean) -> Unit)? = null

    init {
        manager.addLockListener {
            shownThisUnlock = false
            set(false)
        }
    }

    /**
     * iOS says the owner took a screenshot (`UIApplicationUserDidTakeScreenshotNotification`). True when the notice is
     * to be shown now: the vault is unlocked, the cover is down, and it has not been shown since this unlock.
     */
    fun onScreenshot(): Boolean {
        val vault = manager.vault ?: return false
        if (vault.isLocked || covered() || shownThisUnlock) return false
        shownThisUnlock = true
        set(true)
        return true
    }

    /** The owner closed the notice. */
    fun dismissed() = set(false)

    private fun set(now: Boolean) {
        if (now == showing) return
        showing = now
        onChange?.invoke(now)
    }

    companion object {
        /** The notice's words (DECISIONS 2026-12-16, 1). */
        const val TEXT = "Screenshot saved to Photos. It is outside the vault and may be in iCloud Photos."
    }
}

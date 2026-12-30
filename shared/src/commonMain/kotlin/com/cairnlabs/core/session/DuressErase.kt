package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.EraseList
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The duress erase's session half (P15.2; spec §13 steps 3, 5 and 6; V-5).
 * The engine has done step 1 inside the unlock, before anything is shown; this
 * does the rest, so that **nothing on screen differs from a plain decoy
 * unlock**: no progress, no message, no wait.
 *
 * - **Step 3, after the gallery's first frame** ([galleryShown], once per open
 *   vault): for an unlock by a duress slot not yet spent, the index commit
 *   that marks the erase pending ([UnlockedVaultV2.continueDuressErase]).
 * - **Step 5's list** ([UnlockedVaultV2.eraseList]), built on the worker
 *   whenever the open area has `erase_pending` (a duress unlock, or a later
 *   unlock of the decoy before the erase finished: step 6). It holds file
 *   names and no key, so it is kept past the lock.
 * - **Run only while the app is off the screen** ([left] to [returned]): the
 *   lock manager's background event starts it, and its foreground event stops
 *   it before the next container. Never while the app is on screen, locked or
 *   not, so the storage figure never falls in front of anyone, and an unlock
 *   is never kept waiting behind it (the unlock shares the worker).
 * - **A kill or crash** part-way loses nothing: what is left is found again by
 *   the next unlock of the decoy (the engine's `erase_pending`), and the
 *   launch sweep finishes a container caught in `tmp/`. When nothing is left,
 *   the engine's after-unlock step sets `duress_spent`.
 *
 * Main-thread calls: [attach], [galleryShown], [left], [returned]. The work
 * runs through [worker], the vault's own single worker (Android: `vault-io`),
 * so it never runs beside an unlock, a sweep or a change of the vault.
 *
 * @param fs rooted where `vault/` is (Android: `filesDir`).
 * @param onErasing on the worker, before each run of the erase, so only while the app is off the screen
 *   (P23.9, Android: "Capture while locked" off).
 */
class DuressErase(
    private val fs: VaultFileSystem,
    private val worker: (() -> Unit) -> Unit,
    private val onErasing: () -> Unit = {},
) {
    /** False only while the app is off the screen. Written on the main thread, read on the worker. */
    @kotlin.concurrent.Volatile
    private var onScreen = true

    /** The open vault [galleryShown] has run for. Main thread. */
    private var preparedFor: UnlockedVaultV2? = null

    /** The names still to delete. Worker only. */
    private var pending: EraseList? = null

    /** Listens to [manager]'s background and foreground events, and its locks. Returns a function that stops listening. */
    fun attach(manager: LockManager): () -> Unit {
        val removers = listOf(
            manager.addBackgroundListener { left() },
            manager.addForegroundListener { returned() },
            manager.addLockListener { preparedFor = null },
        )
        return { removers.forEach { it() } }
    }

    /**
     * The gallery of [vault] has drawn its first frame. Once per open vault;
     * on the worker it does nothing unless a duress erase is due
     * ([UnlockedVaultV2.duressEraseDue]).
     */
    fun galleryShown(vault: UnlockedVaultV2) {
        if (preparedFor === vault) return
        preparedFor = vault
        worker { prepare(vault) }
    }

    /** The app left the screen: the erase may run. */
    fun left() {
        onScreen = false
        worker { runPending() }
    }

    /** The app is on the screen again: the erase stops before its next container. */
    fun returned() {
        onScreen = true
    }

    /**
     * The vault these names belong to is gone or about to be replaced (an auto-wipe, a new vault,
     * a restore): the list is dropped, so it can never delete a container of the next vault that
     * reuses a name (a restore copies containers byte for byte; P15.2 fix round M5). Queued on the
     * worker, so it lands after an erase already running and before the work that follows.
     */
    fun forget() {
        worker { pending = null }
    }

    /** Steps 3 and 5's list, on the worker. A vault locked meanwhile does nothing: its next unlock repeats it. */
    private fun prepare(vault: UnlockedVaultV2) {
        val list = try {
            if (vault.isLocked || !vault.duressEraseDue) return
            // §13: "until duress_spent is set, every unlock by the duress slot does steps 1 and 3 again";
            // an unlock by the decoy's own secret repeats step 5 only (step 6).
            if (vault.openedByDuress && !vault.manifest.duressSpent) vault.continueDuressErase()
            if (vault.manifest.erasePending) vault.eraseList() else null
        } catch (_: Exception) {
            null
        } ?: return
        pending = list
        if (!onScreen) runPending()
    }

    /** Step 5, on the worker, while the app stays off the screen. */
    private fun runPending() {
        val list = pending ?: return
        if (!onScreen) runCatching { onErasing() }
        val done = try {
            list.run(fs, keepGoing = { !onScreen })
        } catch (_: Exception) {
            false // tried again at the next leave, and listed again at the next unlock
        }
        if (done && pending === list) pending = null
    }
}

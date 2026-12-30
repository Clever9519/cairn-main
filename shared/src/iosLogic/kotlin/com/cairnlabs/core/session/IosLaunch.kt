package com.cairnlabs.core.session

import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The order of things at launch on iPhone (P33.5; CLAUDE.md, rules 2, 6 and 7 on iPhone). Every step is given, so the
 * order is tested on the PC; `IosStartup` (iosMain) gives the real ones.
 *
 * [launch] runs from `application(didFinishLaunching)`, on the main thread, before any window:
 * 1. [startLocking]: libsodium, both roots, [Housekeeping], the [LockManager] and the [IosLockDriver] (covered from the
 *    start), the app's lifecycle and the screenshot observer.
 * 2. [finishEraseCutShort], synchronous: an erase the app was killed in is finished, as Android's `finishIfPending`
 *    (`iosVaultEraser`, which deletes every Keychain item of the app).
 * 3. Queued on the vault's [worker]: [sweep] (`Housekeeping.atLaunch`, which also finishes or undoes an upgrade cut
 *    short), then P33.4's place, [forgetOldKeychainItems]: "no vault, delete the app's old Keychain items" (iOS can keep
 *    them after an uninstall). It runs only after the sweep, since the sweep can turn `vault.new/` into `vault/`, and
 *    only when [noVaultForCertain]. An unlock queued later waits behind both: [worker] is the vault's one serial queue.
 * 4. Queued on [lowPriority], a separate queue, so an unlock never waits for it: [keepOutOfSystemBackup], one per root
 *    (rule 7). A file it cannot mark (the phone is locked, the file is gone) is tried again at the next launch. It holds
 *    no background time: if iOS suspends the app, it goes on at the next launch.
 *
 * The locked camera extension (P33.15) seals each capture and empties its own folder in its own container, so the
 * locked camera's files are not swept here.
 *
 * @param files the root that holds `vault/` and `vault.new/`.
 * @param protectedDataAvailable `UIApplication.isProtectedDataAvailable`: false while the phone is locked, when
 * Keychain items and protected files cannot be read, so their absence proves nothing.
 * @param forgetOldKeychainItems "no vault, delete the app's old Keychain items" (P33.4: `KeychainStore.deleteAll`).
 * Null runs nothing.
 */
class IosLaunch(
    private val files: VaultFileSystem,
    private val worker: (() -> Unit) -> Unit,
    private val lowPriority: (() -> Unit) -> Unit,
    private val startLocking: () -> Unit,
    private val sweep: () -> Unit,
    private val protectedDataAvailable: () -> Boolean,
    private val keepOutOfSystemBackup: List<() -> Unit>,
    private val finishEraseCutShort: () -> Unit = {},
    private val forgetOldKeychainItems: (() -> Unit)? = null,
) {
    private var launched = false

    /** Once per process, on the main thread. A second call does nothing. */
    fun launch() {
        if (launched) return
        launched = true
        startLocking()
        finishEraseCutShort()
        worker {
            // On the worker an uncaught exception ends the app at every launch. What a failed sweep left is tried
            // again at the next lock and the next launch; the place below still decides from what is on disk.
            runCatching { sweep() }
            val forget = forgetOldKeychainItems
            if (forget != null && noVaultForCertain()) runCatching { forget() }
        }
        lowPriority {
            for (mark in keepOutOfSystemBackup) runCatching { mark() }
        }
    }

    /**
     * True only when no vault can be here: protected data is available and every folder a vault can be in is certainly
     * absent: `vault/`, `vault.new/`, and the two of an upgrade from v1 a failed sweep may have left ([VaultEraser.FOLDERS]).
     * Any error counts as "a vault exists": deleting the Keychain items of a vault that exists would lose it.
     */
    internal fun noVaultForCertain(): Boolean = runCatching {
        protectedDataAvailable() && VaultEraser.FOLDERS.none { files.exists(it) }
    }.getOrDefault(false)
}

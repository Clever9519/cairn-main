package com.cairnlabs.core.backup.set

/**
 * P12.3c K1: the process-wide answer to "is the sealed bundle behind the open vault?" for the background worker,
 * which is built from a bare context and has no [BackupSets] of its own. The app sets [check] once, at start, to its
 * [BackupSets.bundleIsBehind]; until then, and in a process with no app wiring, it says false (moves on as before).
 * Holds no key and no vault: only the function the app gave it.
 */
object BundleBehind {
    @kotlin.concurrent.Volatile
    var check: () -> Boolean = { false }

    fun now(): Boolean = try {
        check()
    } catch (e: Exception) {
        false
    }
}

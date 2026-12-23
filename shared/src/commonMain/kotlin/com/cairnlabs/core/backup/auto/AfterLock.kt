package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/** How long after the vault locked an upload starts (P35.25): opening and closing the app in a row makes one, not several. */
const val AFTER_LOCK_WAIT_MS = 10_000L

/**
 * P35.26: how the Drive run after a lock begins. Android 12 and later let an app start a foreground service only in the
 * first seconds after it was on screen, so there it starts at once and the wait comes after; the system holds its
 * notification back for about those 10 s. Before Android 12 it may start at any time, so it starts after the wait, and
 * a quick return to the app shows nothing.
 */
data class AfterLockStart(val foregroundFirst: Boolean, val waitMs: Long) {
    companion object {
        private const val ANDROID_12 = 31

        /** [lockedAt] is 0 for a run not queued by a lock: it waits no more. A clock set back never makes it wait longer. */
        fun of(lockedAt: Long, now: Long, sdk: Int) = AfterLockStart(
            foregroundFirst = sdk >= ANDROID_12,
            waitMs = if (lockedAt <= 0) 0 else (lockedAt + AFTER_LOCK_WAIT_MS - now).coerceIn(0, AFTER_LOCK_WAIT_MS),
        )
    }
}

/** Sleeps for [ms] in short steps, and stops early when [over]. Whether it waited to the end. */
fun waitUnless(ms: Long, sleep: (Long) -> Unit, over: () -> Boolean): Boolean {
    var left = ms
    while (!over()) {
        if (left <= 0) return true
        val step = minOf(left, 200L)
        sleep(step)
        left -= step
    }
    return false
}

/**
 * P35.26: waits while [busy], a sync of the vault that was open still sending a file, so that its process stays a foreground
 * service and this run goes right after it. Stops early when [over].
 */
fun waitWhile(busy: () -> Boolean, sleep: (Long) -> Unit, over: () -> Boolean) {
    while (busy() && !over()) sleep(200L)
}

/** A change waits this long for the next one, so that a few in a row are sealed once. */
const val SEAL_AFTER_MS = 3_000L

/** But never longer than this after the first of them: a long import may have no pause in it. */
const val SEAL_AT_LATEST_MS = 15_000L

/** P35.26: how long from [now] until what changed since [firstAt] is sealed, when [asked] is the wanted pause. */
fun sealDelay(firstAt: Long, now: Long, asked: Long = SEAL_AFTER_MS): Long =
    minOf(asked, firstAt + SEAL_AT_LATEST_MS - now).coerceAtLeast(0)

/**
 * P35.26: the Drive run "After changes" may be queued by a lock, by the open vault and by a run that found the vault open
 * and has to look again later. Turning Drive off, an erase and a new lock must win over the last of these: it goes
 * ahead only if nothing [change]d the job since the run began. Never on the main thread where the block reads WorkManager's
 * database; a block never waits for a run.
 */
class JobTurn {
    private val guard = UseGuard()
    private var turn = 0L

    /** Taken when a run begins, before it reads anything. */
    fun now(): Long = guard.exclusive { turn }

    /** The job is queued, replaced or cancelled. */
    fun <R> change(block: () -> R): R = guard.exclusive {
        turn++
        block()
    }

    /** [block], unless the job changed since [seen]; null then. */
    fun <R : Any> ifSame(seen: Long, block: () -> R): R? = guard.exclusive { if (turn == seen) block() else null }
}

/** Drive backup is on, and no copy is being deleted. A state that cannot be read counts as off. */
fun AutoBackupStateStore.driveIsOn(): Boolean =
    runCatching { read().drive?.let { !it.deleting && it.account.isNotEmpty() } == true }.getOrDefault(false)

/**
 * P35.21, on `vaultIo`: keeps what [outbox] sealed ([BackupSets.outboxAtLock], [BackupSets.outboxWhileOpen]), while Drive
 * backup is on. Whether there is something for the job to send.
 */
fun keepForDrive(states: AutoBackupStateStore, outbox: (() -> Boolean)?): Boolean =
    outbox != null && states.driveIsOn() && runCatching(outbox).getOrDefault(false)

/**
 * P35.26, on `vaultIo`: seals what the open [vault] has still to tell its Drive set, as its lock will, in case the app is
 * killed before that. Whether a job has to be there for it.
 */
fun sealWhileOpen(sets: BackupSets, vault: UnlockedVaultV2, states: AutoBackupStateStore): Boolean =
    states.driveIsOn() && keepForDrive(states, sets.outboxWhileOpen(vault))

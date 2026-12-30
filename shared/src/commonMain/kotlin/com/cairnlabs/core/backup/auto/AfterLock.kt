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
 * P36.18: a backup made without keys is not finished, or its last run was cut off by something that may pass: a lock sees to it
 * that a job goes on with it, also when nothing new was sealed. A set that only the open vault can go on with has no such job, nor has one this phone synced with:
 * there the outbox says what is left.
 */
fun AutoBackupStateStore.keylessRunIsOwed(): Boolean = driveIsOn() &&
    runCatching { read().drive?.let { !it.bySyncOnly && !it.synced && (it.lastSuccessAt == 0L || it.lastProblem?.mayPass == true) } == true }.getOrDefault(false)

/**
 * P36.18: a Drive job would find something to do: an outbox, a sealed list it has not been through yet, or a copy to delete.
 * Yes where that cannot be read. Reads the whole sealed list: not on the main thread.
 */
fun driveJobHasWork(states: AutoBackupStateStore, bundles: com.cairnlabs.core.backup.set.BackupSetStore): Boolean = runCatching {
    val state = states.read()
    val drive = state.drive ?: return@runCatching false
    drive.deleting || state.oldDriveSet?.removing == true || bundles.readOutbox()?.sent == false || states.keylessRunIsOwed() || bundles.readNotes()?.waits == true || bundles.hasWanted() ||
        !drive.bySyncOnly && !drive.synced && (bundles.read()?.headGeneration ?: drive.bundleDone) != drive.bundleDone
}.getOrDefault(true)

/** Step 2, part B: at "After changes" a lock has a job look at the set also when nothing was sealed, unless the last look is as young as this. */
const val LOOK_AGAIN_MS = 60 * 60_000L

/**
 * Step 2, part B, on `vaultIo` after a lock that sealed nothing: whether a job should look at the Drive set all the same ([LockedFetch]). Only for a phone that shares its set
 * and has a finished place there, and not within [LOOK_AGAIN_MS] of the last look, a sync's included. A clock set back since counts as long ago.
 */
fun lookIsDue(
    states: AutoBackupStateStore,
    bundles: com.cairnlabs.core.backup.set.BackupSetStore,
    lists: com.cairnlabs.core.backup.set.LockedLists,
    now: Long,
    cloudItems: Boolean = CLOUD_ITEMS,
): Boolean = cloudItems && states.driveIsOn() && runCatching {
    val drive = states.read().drive?.takeIf { it.synced } ?: return@runCatching false
    val notes = bundles.readNotes()?.takeIf { it.shared && it.isOf(it.setId.toByteArray(), drive.account) } ?: return@runCatching false
    now - lists.lookedAt(notes.setId, drive.account) !in 0 until LOOK_AGAIN_MS
}.getOrDefault(false)

/**
 * P35.21, on `vaultIo`: keeps what [outbox] sealed ([BackupSets.outboxAtLock], [BackupSets.outboxWhileOpen]), while Drive
 * backup is on. Whether there is something for the job to send.
 */
fun keepForDrive(states: AutoBackupStateStore, outbox: (() -> Boolean)?): Boolean =
    outbox != null && states.driveIsOn() && runCatching(outbox).getOrDefault(false)

/**
 * P35.26, on `vaultIo`: seals what the open [vault] has still to tell its Drive set, as its lock will, in case the app is
 * killed before that. Whether a job has to be there for it. Step 2: then the next snapshot, now and then, which no lock seals; it goes with any later job.
 */
fun sealWhileOpen(sets: BackupSets, vault: UnlockedVaultV2, states: AutoBackupStateStore): Boolean =
    states.driveIsOn() && keepForDrive(states, sets.outboxWhileOpen(vault)).also { sets.snapWhileOpen(vault) }

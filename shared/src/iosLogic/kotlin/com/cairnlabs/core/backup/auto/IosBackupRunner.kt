package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.session.BackgroundTime

private const val DAY_MS = 86_400_000L

/** How long until iPhone is asked again for a backup that is due and has not finished. */
private const val AGAIN_MS = 15L * 60_000L

/** The same while the last one failed: a folder that is gone does not come back in minutes. */
private const val AGAIN_AFTER_PROBLEM_MS = 60L * 60_000L

/** How long a run may take to let go of its file once its time ran out. iOS ends an app that keeps its time any longer. */
internal const val LET_GO_MS = 2_000L

/**
 * Whether the folder should be brought up to date without being asked (P33.14a). [headHere] is the generation of the
 * sealed set on the phone, null when there is none. "After changes" is due whenever the folder is behind, and once a day
 * besides, as on Android; the others by the time since the last success. Never is never due.
 */
fun folderRunDue(state: AutoBackupState, headHere: Long?, now: Long): Boolean {
    val folder = state.folder ?: return false
    if (headHere == null) return false
    val days = state.interval.scheduledDays ?: return false
    if (state.interval == BackupInterval.AFTER_CHANGES && headHere > folder.headGenerationThere) return true
    val since = now - folder.lastSuccessAt
    // A clock set back must not stop the backup for years.
    return folder.lastSuccessAt == 0L || since < 0 || since >= days * DAY_MS
}

/** When iPhone is next asked for time in the background, or null when nothing runs by itself. */
fun nextFolderRunAt(state: AutoBackupState, headHere: Long?, now: Long): Long? {
    val folder = state.folder ?: return null
    if (headHere == null) return null
    val days = state.interval.scheduledDays ?: return null
    return if (folderRunDue(state, headHere, now)) {
        now + if (folder.lastProblem == null) AGAIN_MS else AGAIN_AFTER_PROBLEM_MS
    } else {
        folder.lastSuccessAt + days * DAY_MS
    }
}

/**
 * Whether Google Drive should be brought up to date without being asked (build 22, P33.14b), as Android's Drive jobs:
 * a copy being deleted, what the open vault left to send ([outboxUnsent]) and an upload broken off go at once; "After
 * changes" at every lock and unlock (the run copies only what Drive lacks, so a run with nothing new is one listing) and
 * once a day; the others by the time since the last success. Never is never due, but a deletion still is.
 */
fun driveRunDue(state: AutoBackupState, outboxUnsent: Boolean, now: Long): Boolean {
    val drive = state.drive ?: return false
    if (drive.deleting || outboxUnsent || drive.pending != null) return true
    val days = state.interval.scheduledDays ?: return false
    if (state.interval == BackupInterval.AFTER_CHANGES) return true
    val since = now - drive.lastSuccessAt
    return drive.lastSuccessAt == 0L || since < 0 || since >= days * DAY_MS
}

/** When iPhone is next asked for background time with a network for Drive, or null when nothing runs by itself. */
fun nextDriveRunAt(state: AutoBackupState, outboxUnsent: Boolean, now: Long): Long? {
    val drive = state.drive ?: return null
    val days = state.interval.scheduledDays ?: (if (drive.deleting) 1 else return null)
    val dueNow = drive.deleting || outboxUnsent || drive.pending != null || drive.lastSuccessAt == 0L ||
        now - drive.lastSuccessAt !in 0L until days * DAY_MS
    return if (dueNow) {
        now + if (drive.lastProblem == null) AGAIN_MS else AGAIN_AFTER_PROBLEM_MS
    } else {
        drive.lastSuccessAt + days * DAY_MS
    }
}

/**
 * When the folder backup runs on iPhone (P33.14a, choice 4), where nothing like Android's WorkManager exists:
 * - after every lock and every unlock, if it is due ([ifDue]);
 * - at once, when the owner asks ([now]);
 * - when iPhone gives time in the background ([inBackground]), at a moment only iPhone picks ([plan]).
 *
 * It holds no key and never needs the vault open: only ciphertext moves ([BackupRun]).
 *
 * **Time.** Each run asks iOS for background time of its own, so it can go on for the few seconds after the app is left.
 * When that ends the run is stopped, also in the middle of a large file ([interrupt]), and goes on at the next lock,
 * unlock or background time: what is already in the folder is not copied again. A run is never left holding a file while the
 * app is suspended, unless the folder itself does not answer within [LET_GO_MS].
 *
 * **One run at a time.** Asked again meanwhile, it runs once more after this one.
 *
 * **Low battery** (Owner 2026-12-24, both phones): at 20% or less and not charging, or in Low Power Mode ([batteryLow]),
 * a run it starts by itself (after a lock or an unlock, or in iPhone's background time) waits; [waitForPower] calls
 * back once the battery is fine, and iPhone is still asked for its next time. "Back up now", and the rest of one that ran
 * out of time, still run.
 *
 * **Another vault** ([BackupTurn], Owner 2026-12-29): no run starts while [mayRun] says no, whoever asks, and [vaultOpened] stops one under way. The owner's
 * vault goes on with it once it is known to be the owner's, also when the stopped one has not ended yet. What the owner asked for by hand is remembered, in
 * memory only.
 *
 * Threads: [cancel], [now], [ifDue] and [planNext] from any thread; everything else is on the main thread ([post]). The
 * copying is on [queue], a serial queue of its own, so neither the vault nor the screen waits for it.
 *
 * @param copy one run. Blocking. Asks its argument whether to stop.
 * @param interrupt makes a run that waits for the folder's owner (a cloud service) come back. Any thread.
 * @param later runs a block on the main thread after some milliseconds.
 * @param plan asks iPhone for background time not before the given time, or, with null, takes the request back.
 */
class IosBackupRunner(
    private val states: AutoBackupStateStore,
    private val headHere: () -> Long?,
    private val copy: (stop: () -> Boolean) -> RunOutcome,
    private val interrupt: () -> Unit,
    private val queue: (() -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val backgroundTime: BackgroundTime,
    private val plan: (Long?) -> Unit,
    private val clock: () -> Long,
    /** Build 22: Drive's runner gives its own rules; the folder's are the default. */
    private val dueNow: (AutoBackupState, Long) -> Boolean = { state, now -> folderRunDue(state, headHere(), now) },
    private val nextAt: (AutoBackupState, Long) -> Long? = { state, now -> nextFolderRunAt(state, headHere(), now) },
    /** The battery is low now ([PowerWait.isLow]). Main thread. */
    private val batteryLow: () -> Boolean = { false },
    /** Runs its argument once the battery is fine again ([PowerWait.until]). Main thread. */
    private val waitForPower: (then: () -> Unit) -> Unit = {},
    /** Whether a run may start now; it gets whether iPhone gave the time for it by itself ([BackupTurn.mayRun]). Main thread. */
    private val mayRun: (inBackgroundTime: Boolean) -> Boolean = { true },
) {
    private class Job(val asked: Boolean, val system: Boolean) {
        @kotlin.concurrent.Volatile
        var stopped = false

        @kotlin.concurrent.Volatile
        var started = false

        /** Turned off or erased: nothing of it goes on later. */
        @kotlin.concurrent.Volatile
        var cancelled = false

        /** Stopped because a vault was opened: the owner's goes on with it at once. */
        var gaveWay = false

        /** Gives iOS its time back; null when none is held. */
        var giveBack: (() -> Unit)? = null
    }

    @kotlin.concurrent.Volatile
    private var job: Job? = null

    /** Asked for again while a run was under way. */
    private var again = false
    private var againAsked = false

    /** "Back up now" ran out of time: the next run goes on with it, also at the interval Never. */
    private var askedLeft = false

    /** iPhone's own background run: told once whether everything is done. */
    private var systemDone: ((Boolean) -> Unit)? = null

    /** "Back up now". */
    fun now() = post { start(asked = true, system = false) }

    /** After a lock or an unlock. */
    fun ifDue() = post { start(asked = false, system = false) }

    /**
     * iPhone gives the app time in the background. [done] is called once, on the main thread. Returns what iPhone calls when
     * the time ends. Main thread.
     */
    fun inBackground(done: (Boolean) -> Unit): () -> Unit {
        systemDone?.invoke(false)
        systemDone = done
        // First of all: the request this came from is used up, and when the time ends the app may be suspended at once.
        planNext()
        start(asked = false, system = true)
        return {
            if (systemDone === done) {
                job?.let(::stop)
                // Answered at once: iPhone ends an app that answers late. The run lets go of its file on its own.
                systemDone = null
                done(false)
            }
        }
    }

    /** Turned off, or erased: the run stops now and nothing is asked of iPhone any more. Never waits. */
    fun cancel() {
        job?.let {
            it.cancelled = true
            stop(it)
        }
        plan(null)
        post {
            again = false
            againAsked = false
            askedLeft = false
        }
    }

    /**
     * A vault was opened, and whose it is, is not known yet: a run under way stops now, and iPhone's own time is over, or the run would begin anew in it at the very
     * moment that vault locks. Never waits. Main thread, before the vault shows anything.
     */
    fun vaultOpened() {
        val running = job ?: return
        running.gaveWay = true
        stop(running)
        systemDone?.let { waiting ->
            systemDone = null
            waiting(false)
        }
    }

    /** Where "Back up now" stands, for the page. */
    fun nowJob(): NowJob {
        val running = job ?: return NowJob.NONE
        return if (running.started) NowJob.RUNNING else NowJob.WAITING
    }

    /** The settings changed: iPhone is asked for the next time that fits them. */
    fun planNext() = planNext {}

    /** [then] runs on the main thread once iPhone has been asked. */
    private fun planNext(then: () -> Unit) = queue {
        // Before the first unlock after a restart the file cannot be read: what was asked of iPhone then stays.
        when (val found = runCatching { states.readIfIntact() }.getOrNull()) {
            is AutoBackupStateStore.Intact.Present -> plan(runCatching { nextAt(found.state, clock()) }.getOrNull())
            AutoBackupStateStore.Intact.Missing -> plan(null)
            AutoBackupStateStore.Intact.Damaged, null -> Unit
        }
        post(then)
    }

    private fun stop(job: Job) {
        job.stopped = true
        interrupt()
    }

    private fun start(asked: Boolean, system: Boolean) {
        if (job != null) {
            // iPhone's own time while another vault is open: it does not wait for the run to end, when that vault may have locked just then.
            if (system && !turnIsHere(true)) return leave(true)
            again = true
            againAsked = againAsked || asked
            return
        }
        if (!turnIsHere(system)) {
            // Another vault. Only the owner's can have asked, just before it locked.
            askedLeft = askedLeft || asked
            return leave(system)
        }
        if (!asked && !askedLeft && runCatching(batteryLow).getOrDefault(false)) {
            // Low battery: what the app starts by itself waits.
            leave(system)
            waitForPower { ifDue() }
            return
        }
        val next = Job(asked = asked || askedLeft, system = system)
        if (!system) {
            next.giveBack = runCatching { backgroundTime.ask { ranOut(next) } }.getOrNull()
            if (next.giveBack == null && !asked) {
                planNext()
                return // No time: the app may be suspended at any moment. The next lock, unlock or background time does it.
            }
        }
        job = next
        queue {
            next.started = true
            val outcome = when {
                next.stopped -> RunOutcome.STOPPED
                next.asked || due() -> runCatching { copy { next.stopped } }.getOrDefault(RunOutcome.FAILED)
                else -> RunOutcome.NOTHING
            }
            post { ended(next, outcome) }
        }
    }

    private fun turnIsHere(system: Boolean) = runCatching { mayRun(system) }.getOrDefault(false)

    /** No run now: iPhone's own time is answered at once, and asked for again. */
    private fun leave(system: Boolean) {
        if (system) systemDone?.let { waiting ->
            systemDone = null
            waiting(false)
        }
        planNext()
    }

    private fun due(): Boolean =
        runCatching { dueNow(states.read(), clock()) }.getOrDefault(false)

    /** iOS takes the time back in a moment. Main thread. */
    private fun ranOut(job: Job) {
        stop(job)
        later(LET_GO_MS) { giveBack(job) }
    }

    private fun giveBack(job: Job) {
        val end = job.giveBack ?: return
        job.giveBack = null
        end()
    }

    private fun ended(ended: Job, outcome: RunOutcome) {
        job = null
        if (ended.asked) askedLeft = outcome == RunOutcome.STOPPED && !ended.cancelled
        val more = again
        val moreAsked = againAsked
        again = false
        againAsked = false
        val waiting = systemDone
        when {
            // iPhone's background time came while another run was ending: it does what that one left.
            waiting != null && !ended.system && outcome == RunOutcome.STOPPED && !ended.cancelled -> {
                start(asked = moreAsked, system = true)
            }
            // A run that was stopped has no time left, so what was asked meanwhile waits for the next one.
            // One that was turned off is followed by what was asked since, another folder's first copy; one that gave way, by the owner's.
            more && (!ended.stopped || ended.cancelled || ended.gaveWay) -> start(asked = moreAsked, system = waiting != null)
            else -> {
                if (more && moreAsked && !ended.cancelled) askedLeft = true
                // Turned off or erased: nothing is asked of iPhone any more.
                systemDone = null
                val settle = {
                    waiting?.invoke(outcome != RunOutcome.STOPPED && outcome != RunOutcome.FAILED)
                    giveBack(ended)
                }
                // iPhone is asked first: once the time is given back the app may be suspended.
                if (ended.cancelled) settle() else planNext(settle)
                return
            }
        }
        // After the next one asked for its own, so that there is no moment without any.
        giveBack(ended)
    }
}

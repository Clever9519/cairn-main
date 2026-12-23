@file:OptIn(ExperimentalAtomicApi::class)

package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.drive.DriveDestination
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetCopier
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.CopyResult
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.sync.SyncStore
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** How one [BackupRun.run] ended. */
enum class RunOutcome {
    /** P35.16: the pieces are on Drive, but not yet a backup: the open vault's sync has to finish the set. */
    PIECES,

    /** No sealed set, or the destination of this run's kind is not set up: nothing to do. */
    NOTHING,

    /** The destination holds the whole set (or, for a Drive state being deleted, the copy on Drive is gone). */
    DONE,

    /** P35.21: what the vault left at its lock is on Drive: its pieces and its change record ([OutboxRun]). */
    SENT,

    /** The job was stopped between pieces; it should be tried again. */
    STOPPED,

    /**
     * P35.26: something waits for Drive, and the vault it is from is open in this process: its own sync sends it, and
     * after the lock a job does. Nothing was sent. An after-changes run looks again later.
     */
    VAULT_OPEN,

    /** P35.21: Drive did not answer while an outbox was on its way; the state says so. An after-lock run tries again. */
    UNREACHED,

    /** The destination could not take the set; the state names why. */
    FAILED,

    /** Another run of the same kind was in progress. This one did nothing. */
    BUSY,

    /**
     * P12.3c K1: pieces were gone because the vault moved past this run's list; the destination kept its last whole
     * restore point. The next lock seals a new list and its run moves on.
     */
    HELD,
}

/** What a job tells WorkManager. */
enum class WorkAnswer {
    SUCCESS, RETRY,

    /** P35.26: a new job, so that this one's tries are not used up by a vault that is open. */
    LOOK_AGAIN,
}

/**
 * How a run's [outcome] becomes the job's answer. A stopped run is tried
 * again. So is a "back up now" job ([startedFromApp]) that found another run
 * in progress: the bundle it just sealed would otherwise wait for the next
 * scheduled run. The periodic job's BUSY is a success, since the other run
 * does the work. [triesLeft]: an after-lock run that has not tried often yet (P35.21), for [RunOutcome.UNREACHED]: new
 * photos do not wait a day for a connection that failed for a moment. [afterChanges]: the run of "After changes", the only
 * one that looks again when the vault is open ([RunOutcome.VAULT_OPEN]). Everything else is a success; the state file says what happened.
 */
fun workResultFor(outcome: RunOutcome, startedFromApp: Boolean, triesLeft: Boolean = false, afterChanges: Boolean = false): WorkAnswer = when (outcome) {
    RunOutcome.VAULT_OPEN -> if (afterChanges) WorkAnswer.LOOK_AGAIN else WorkAnswer.SUCCESS
    RunOutcome.UNREACHED -> if (triesLeft) WorkAnswer.RETRY else WorkAnswer.SUCCESS
    RunOutcome.STOPPED -> WorkAnswer.RETRY
    RunOutcome.BUSY -> if (startedFromApp) WorkAnswer.RETRY else WorkAnswer.SUCCESS
    // HELD: retrying would find the same pieces gone; the lock that ends this session seals and queues the next run.
    RunOutcome.SENT, RunOutcome.NOTHING, RunOutcome.DONE, RunOutcome.FAILED, RunOutcome.HELD, RunOutcome.PIECES -> WorkAnswer.SUCCESS
}

/**
 * "Copying x of y" for the page (P10.7f): the progress of the run in
 * progress, or null when none is copying. One run at a time per kind and per
 * process, so one holder for each kind; the worker and the page share the
 * process. Holds no key.
 */
object RunProgress {
    private val current = DestinationKind.entries.associateWith { AtomicReference<Pair<Int, Int>?>(null) }

    /** (done, total) while a run of [kind] is copying; null otherwise. */
    fun copying(kind: DestinationKind): Pair<Int, Int>? = current.getValue(kind).load()

    internal fun set(kind: DestinationKind, done: Int, total: Int) = current.getValue(kind).store(done to total)

    internal fun clear(kind: DestinationKind) = current.getValue(kind).store(null)
}

/**
 * P35.10: the open vault's sync ([DeviceSync]) and the keyless Drive run write the same folder, and that run deletes
 * what its own list does not name, so they never overlap. The sync goes first: a run in progress is asked to stop
 * (it is tried again later), and one that starts meanwhile answers [RunOutcome.BUSY].
 */
internal object DriveTurn {
    private val guard = UseGuard()
    private val syncing = AtomicBoolean(false)

    /**
     * P35.11: set by the app. Called on the run's thread, once it let go of the turn, when the keyless run put the whole
     * set on Drive: the set has no phones in it yet, so the open vault should sync now and become one. Without this,
     * another phone could neither list this one nor stop it until its next unlock.
     */
    @kotlin.concurrent.Volatile
    var onFirstCopy: (() -> Unit)? = null

    /**
     * P35.26: set by the app: the vault this phone's backup is of is open in this process ([com.cairnlabs.core.backup.set.BackupSets.isOpen]).
     * False in a process just started, where no vault is open.
     */
    @kotlin.concurrent.Volatile
    var openCheck: () -> Boolean = { false }

    val vaultIsOpen: Boolean get() = runCatching { openCheck() }.getOrDefault(false)

    /** P35.26: a keyless run has the turn. The open vault seals nothing new until it has ended, so it knows what went up. */
    @kotlin.concurrent.Volatile
    var running = false
        private set

    /** A sync has or wants the turn. */
    val taken: Boolean get() = syncing.load()

    /** One caller at a time ([DeviceSync] sees to that). Waits for a run in progress to stop. */
    fun <R> forSync(block: () -> R): R {
        syncing.store(true)
        try {
            return guard.exclusive(block)
        } finally {
            syncing.store(false)
        }
    }

    /** Null when a sync has the turn. */
    fun <R : Any> forRun(block: () -> R): R? = if (taken) null else guard.exclusive {
        if (taken) return@exclusive null
        running = true
        try {
            block()
        } finally {
            running = false
        }
    }
}

/**
 * One automatic backup run to one destination, [kind] (P10.7f, P10.8e): the
 * part of the background worker that needs no platform. It copies the sealed
 * set kept in [bundles] with [BackupSetCopier] and records the outcome in
 * [states]. It needs no key and never needs the vault unlocked: only
 * ciphertext moves.
 *
 * - One run at a time per kind and per process (P10.8 decision 2): a second run
 *   of the same kind while one is in progress returns [RunOutcome.BUSY] at
 *   once. A folder run and a Drive run never block each other, since the
 *   copier only needs the runs for one destination serialized.
 * - The outcome is written only if the run still owns what it started with: the
 *   sealed set is still the same one and the state still names the same
 *   destination (the same folder; the same Drive account). A run that raced
 *   "Turn off", a duress forget or "Choose folder again" writes nothing and so
 *   never brings a deleted state back.
 * - Before copying it asks the destination whether it already holds this
 *   bundle's head, byte for byte ([BackupDestination.holdsHead]); if so the
 *   head is not put again. That is the only case where a head generation is
 *   passed as `headGenerationThere` (see [BackupSetCopier.copy]): the worker
 *   has no owner keys, so it never reads one, and never remembers one. An
 *   exception from `holdsHead` counts as "no".
 * - A failure while [run]'s `stop` is true is a stop, not a problem: Drive's
 *   client throws a failure after it saved a half-done upload for the next
 *   run, and a stopped copy is simply tried again ([RunOutcome.STOPPED]).
 * - A Drive state with `deleting` set deletes the set's folder on Drive
 *   instead of copying, and clears the Drive state when that is done. It needs
 *   no sealed set.
 * - The set from before a restore ([AutoBackupState.oldDriveSet], P10.9
 *   decision 9), once the owner chose Remove, is deleted by the next Drive run
 *   **before** its copy, so it makes room on a full Drive. Only on the same
 *   account, and never the set being copied. A failure leaves it marked, and
 *   the next run tries again; the copy goes ahead either way.
 *
 * - P35.16: on a phone that shares its set with others ([AutoBackupState.sharesSet]) a Drive run only adds missing
 *   pieces, and only while the set has no `keys` ([RunOutcome.PIECES]): it puts no head and deletes nothing, since its
 *   list is not the set's, and it records no success. The open vault's sync finds the pieces there and finishes the set.
 *
 * - P35.21: on a set that syncs, the copier has nothing it may do without keys ([CopyResult.Held]). What the vault left
 *   at its lock ([BackupSetStore.readOutbox]) goes first, by [OutboxRun]: the pieces, then the change record.
 * - P35.26: never while that vault is open ([vaultIsOpen]): its sync may be writing the same number. One that is opened
 *   meanwhile stops the run before its next request; either way [RunOutcome.VAULT_OPEN].
 *
 * A piece's local read error is not a [DestinationException], so, as it
 * always was, it is a [Problem.FAILED] without its text.
 *
 * @param open the destination of this run's kind for the state and the set's
 *   id, or null if that kind is not set up. The `stop` it is given is for a
 *   destination that stops between chunks. For a Drive state being deleted,
 *   the set id is the one its `deletingSetHex` spells.
 * @param pieces opens a piece on the phone by its backup-set name, or null if it is gone.
 * @param openVaultIsAhead P12.3c K1: whether the owner's open vault has moved past the local bundle
 *   ([com.cairnlabs.core.backup.set.BundleBehind]). With pieces gone, the run also holds when the bundle on the phone is
 *   newer than the one it read at its start: either way its list is out of date, and moving the head would drop the
 *   version the destination still has.
 */
class BackupRun(
    private val kind: DestinationKind,
    private val bundles: BackupSetStore,
    private val states: AutoBackupStateStore,
    private val open: (AutoBackupState, setId: ByteArray, stop: () -> Boolean) -> BackupDestination?,
    private val pieces: (String) -> FileSource?,
    private val openVaultIsAhead: () -> Boolean = com.cairnlabs.core.backup.set.BundleBehind::now,
    /** P35.21, Drive only: the set's folder as a §26.1 store, for the outbox; null where there is none. */
    private val openSet: (AutoBackupState, setId: ByteArray, stop: () -> Boolean) -> SyncStore? = { _, _, _ -> null },
    private val vaultIsOpen: () -> Boolean = { DriveTurn.vaultIsOpen },
    private val now: () -> Long,
) {

    /**
     * Runs once. [stop] is asked between pieces; true ends the run as
     * [RunOutcome.STOPPED]. [onProgress] gets (done, total) after each piece.
     * [RunProgress] follows the run and is cleared when it ends.
     */
    fun run(stop: () -> Boolean, onProgress: (Int, Int) -> Unit): RunOutcome =
        if (kind != DestinationKind.DRIVE) runAlone(stop, onProgress)
        else (DriveTurn.forRun { runAlone({ stop() || DriveTurn.taken }, onProgress) } ?: RunOutcome.BUSY).let {
            // P35.26: the open vault's sync had the turn, or took it: no try of the job is used up by that.
            if ((it == RunOutcome.BUSY || it == RunOutcome.STOPPED) && !stop() && leftToTheOpenVault()) RunOutcome.VAULT_OPEN else it
        }.also {
            // DONE is only ever a v1 set: once a phone has synced, the run holds (the set has `keys`).
            // PIECES wait for a sync: the vault may be open now.
            if (it == RunOutcome.DONE || it == RunOutcome.PIECES) runCatching { DriveTurn.onFirstCopy?.invoke() }
        }

    private fun leftToTheOpenVault(): Boolean = vaultIsOpen() && states.driveIsOn() && bundles.readOutbox()?.sent == false

    private fun runAlone(stop: () -> Boolean, onProgress: (Int, Int) -> Unit): RunOutcome {
        val lock = running.getValue(kind)
        if (!lock.compareAndSet(expectedValue = false, newValue = true)) return RunOutcome.BUSY
        try {
            val start = states.read()
            val drive = start.drive
            if (kind == DestinationKind.DRIVE && drive != null && drive.deleting) return deleteCopy(start, drive, stop)

            val bundle = bundles.read() ?: return RunOutcome.NOTHING
            val state = states.read()
            val ours = owner(state) ?: return RunOutcome.NOTHING
            if (kind == DestinationKind.DRIVE && state.drive?.account.isNullOrEmpty()) return RunOutcome.NOTHING

            val raw = try {
                val destination = open(state, bundle.setId, stop) ?: return RunOutcome.NOTHING
                if (kind == DestinationKind.DRIVE) removeOldSet(state, destination, bundle.setId)
                if (kind == DestinationKind.DRIVE) sendOutbox(state, bundle.setId, ours, stop, onProgress)?.let { return it }
                val piecesOnly = kind == DestinationKind.DRIVE && state.sharesSet
                // The worker has no owner keys, so it cannot read the destination's head. Only when the
                // destination itself shows that it holds this very head is the bundle's generation passed;
                // otherwise 0 makes the copier put the head before it deletes strays. A remembered value
                // must never be passed here (BackupSetCopier's contract).
                val holds = !piecesOnly && try {
                    destination.holdsHead(bundle.head)
                } catch (e: Exception) {
                    false
                }
                BackupSetCopier(pieces).copy(
                    destination = destination,
                    bundle = bundle,
                    headGenerationThere = if (holds) bundle.headGeneration else 0,
                    stop = stop,
                    onProgress = { done, total ->
                        RunProgress.set(kind, done, total)
                        onProgress(done, total)
                    },
                    bundleIsBehind = {
                        val newer = runCatching { bundles.read() }.getOrNull()
                        (newer != null && newer.headGeneration > bundle.headGeneration) || openVaultIsAhead()
                    },
                    piecesOnly = piecesOnly,
                )
            } catch (e: Exception) {
                // No exception text: it could name a path or a piece.
                CopyResult.Failed(Problem.FAILED, 0)
            }
            // A failure after a stop is the stop's doing (Drive saved the half-done upload): try again.
            val result = if (raw is CopyResult.Failed && stop()) CopyResult.Stopped(raw.copied) else raw

            val at = now()
            val stillOurs = bundles.read()?.setId?.contentEquals(bundle.setId) == true
            if (stillOurs) {
                states.update { current -> if (ours(current)) record(current, result, bundle, at) else current }
            }
            return when (result) {
                is CopyResult.Done -> RunOutcome.DONE
                is CopyResult.Stopped -> RunOutcome.STOPPED
                is CopyResult.Failed -> RunOutcome.FAILED
                is CopyResult.Held -> RunOutcome.HELD
                is CopyResult.PiecesOnly -> RunOutcome.PIECES
            }
        } finally {
            RunProgress.clear(kind)
            lock.store(false)
        }
    }

    /**
     * P35.21: the outbox, if there is one to send, on the phone's turn at Drive. Null when the copier should go on: there
     * is none, or the set is not a v2 set with this phone in it. Never throws.
     */
    private fun sendOutbox(
        state: AutoBackupState,
        setId: ByteArray,
        ours: (AutoBackupState) -> Boolean,
        stopped: () -> Boolean,
        onProgress: (Int, Int) -> Unit,
    ): RunOutcome? {
        val box = bundles.readOutbox()?.takeIf { !it.sent && it.setId.toByteArray().contentEquals(setId) } ?: return null
        if (vaultIsOpen()) return RunOutcome.VAULT_OPEN
        val stop = { stopped() || vaultIsOpen() }
        var problem: Problem? = null
        var changes = -1L
        val isCurrent = {
            val seen = BackupSetStore.outboxChanges
            (seen == changes || bundles.readOutbox()?.isSameAs(box) == true) && ours(states.read()).also { if (it) changes = seen }
        }
        val end = try {
            val store = openSet(state, setId, stop) ?: return null
            OutboxRun(store, pieces, stop = stop, isCurrent = isCurrent)
                .send(box) { done, total ->
                    RunProgress.set(kind, done, total)
                    onProgress(done, total)
                }
        } catch (e: Exception) {
            // No exception text, as in [runAlone].
            problem = (e as? DestinationException)?.problem ?: Problem.FAILED
            null
        }
        if (end == OutboxEnd.NOT_OURS) return null
        if (end == OutboxEnd.SENT) bundles.markSent(box)
        val at = now()
        // A stop's failure is the stop's doing, as for a copy.
        val failed = problem?.takeIf { !stop() }
        states.update { s ->
            val d = s.drive
            if (d == null || !ours(s) || bundles.readOutbox() == null) return@update s
            s.copy(
                drive = when {
                    failed != null -> d.copy(lastAttemptAt = at, lastProblem = failed, problemSince = problemSince(d.lastProblem, d.problemSince, at))
                    end == OutboxEnd.SENT && box.all ->
                        d.copy(itemsThere = box.items, lastSuccessAt = at, lastAttemptAt = at, lastProblem = null, pending = null, problemSince = 0)
                    // Drive took what it was given, so no problem is left; but not everything is there.
                    end == OutboxEnd.SENT -> d.copy(lastAttemptAt = at, lastProblem = null, pending = null, problemSince = 0)
                    else -> d.copy(lastAttemptAt = at)
                },
            )
        }
        return when {
            end == OutboxEnd.SENT -> RunOutcome.SENT
            end == OutboxEnd.WAITS -> RunOutcome.HELD
            end == OutboxEnd.STOPPED || problem != null && failed == null -> RunOutcome.STOPPED
            failed == Problem.UNREACHABLE -> RunOutcome.UNREACHED
            else -> RunOutcome.FAILED
        }
    }

    /** Whether a state still names the destination that [state] names for this kind; null if it names none. */
    private fun owner(state: AutoBackupState): ((AutoBackupState) -> Boolean)? = when (kind) {
        DestinationKind.FOLDER -> state.folder?.treeUri?.let { uri -> { s: AutoBackupState -> s.folder?.treeUri == uri } }
        DestinationKind.DRIVE -> state.drive?.account?.let { account -> { s: AutoBackupState -> s.drive?.account == account } }
    }

    private fun record(current: AutoBackupState, result: CopyResult, bundle: SealedBundle, at: Long): AutoBackupState =
        when (kind) {
            DestinationKind.FOLDER -> current.copy(
                folder = current.folder?.let { f ->
                    when (result) {
                        is CopyResult.Done -> f.copy(
                            headGenerationThere = result.headGeneration,
                            itemsThere = bundle.pieces.size / 2,
                            lastSuccessAt = at,
                            lastAttemptAt = at,
                            lastProblem = null,
                            problemSince = 0,
                        )
                        is CopyResult.Failed -> f.copy(
                            lastAttemptAt = at,
                            lastProblem = result.problem,
                            problemSince = problemSince(f.lastProblem, f.problemSince, at),
                        )
                        is CopyResult.Stopped -> f.copy(lastAttemptAt = at)
                        // K1: not a success, and not a problem: the last whole restore point is still there.
                        is CopyResult.Held, is CopyResult.PiecesOnly -> f.copy(lastAttemptAt = at)
                    }
                },
            )
            DestinationKind.DRIVE -> current.copy(
                drive = current.drive?.let { d ->
                    when (result) {
                        // Everything is there, so an upload a stopped run left is no longer needed.
                        is CopyResult.Done -> d.copy(
                            itemsThere = bundle.pieces.size / 2,
                            lastSuccessAt = at,
                            lastAttemptAt = at,
                            lastProblem = null,
                            pending = null,
                            problemSince = 0,
                        )
                        is CopyResult.Failed -> d.copy(
                            lastAttemptAt = at,
                            lastProblem = result.problem,
                            problemSince = problemSince(d.lastProblem, d.problemSince, at),
                        )
                        is CopyResult.Stopped -> d.copy(lastAttemptAt = at)
                        is CopyResult.Held -> d.copy(lastAttemptAt = at)
                        // Not a success: nothing restores from it yet. But Drive took everything, so no problem is left.
                        is CopyResult.PiecesOnly -> d.copy(lastAttemptAt = at, lastProblem = null, pending = null, problemSince = 0)
                    }
                },
            )
        }

    /**
     * The old set's removal (P10.9 decision 9), before the copy. Does nothing
     * unless the owner chose Remove for a set on this very account. A set of
     * the current set's name is never removed: its mark is cleared instead.
     * Any failure keeps the mark for the next run.
     */
    private fun removeOldSet(state: AutoBackupState, destination: BackupDestination, setId: ByteArray) {
        val old = state.oldDriveSet ?: return
        val drive = state.drive ?: return
        if (!old.removing || drive.deleting) return
        if (old.setHex == BackupSetV1.folderName(setId)) {
            states.update { current -> if (current.oldDriveSet == old) current.copy(oldDriveSet = null) else current }
            return
        }
        if (!old.account.equals(drive.account, ignoreCase = true)) return
        val remover = destination as? DriveDestination ?: return
        try {
            remover.deleteSetNamed(old.setHex)
        } catch (e: Exception) {
            return // still marked: the next run tries again
        }
        states.update { current -> if (current.oldDriveSet?.setHex == old.setHex) current.copy(oldDriveSet = null) else current }
    }

    /**
     * When the problem being recorded began (P10.9 decision 7): [at] if there
     * was none before, otherwise the time already kept, even if the kind of
     * problem changed. A state written before P10.9 holds a problem with no
     * time; it starts counting now.
     */
    private fun problemSince(before: Problem?, since: Long, at: Long): Long =
        if (before == null || since == 0L) at else since

    /**
     * P35.13: the account to give Google's access back for, once this run deleted the copy, itself cleared the state, and
     * no other phone used the set ([DriveDestinationState.revokeAfterDelete]). Null otherwise, so also after an erase.
     */
    @kotlin.concurrent.Volatile
    var accountToRevoke: String? = null
        private set

    /**
     * A Drive state with `deleting` set (P10.8 decision 9): deletes the set's
     * folder on Drive, then clears the Drive state, which is what lets the
     * worker revoke access. A failure keeps the state, still deleting, for the
     * next run.
     */
    private fun deleteCopy(state: AutoBackupState, drive: DriveDestinationState, stop: () -> Boolean): RunOutcome {
        val setId = hexToBytes(drive.deletingSetHex)
        val problem: Problem? = try {
            if (setId == null) {
                Problem.FAILED
            } else {
                val destination = open(state, setId, stop) ?: return RunOutcome.NOTHING
                val deletable = destination as? DriveDestination
                if (deletable == null) {
                    Problem.FAILED
                } else {
                    deletable.deleteSet()
                    null
                }
            }
        } catch (e: DestinationException) {
            e.problem
        } catch (e: Exception) {
            Problem.FAILED
        }
        if (problem == null) {
            // Decided on the state as it is now: an erase, a delete given up or Drive turned on again meanwhile took it over.
            var revoke: String? = null
            states.update { current ->
                val d = current.drive
                if (d != null && d.deleting && d.account == drive.account) {
                    revoke = d.account.takeIf { d.revokeAfterDelete }
                    current.copy(drive = null)
                } else {
                    current
                }
            }
            accountToRevoke = revoke
            return RunOutcome.DONE
        }
        if (stop()) return RunOutcome.STOPPED
        val at = now()
        states.update { current ->
            val d = current.drive
            if (d != null && d.deleting && d.account == drive.account) {
                current.copy(drive = d.copy(lastAttemptAt = at, lastProblem = problem))
            } else {
                current
            }
        }
        return RunOutcome.FAILED
    }

    /** The 16 bytes [hex] spells, or null if it is not exactly 32 lower case hex digits. */
    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length != 32) return null
        val out = ByteArray(16)
        for (i in out.indices) {
            val hi = hexDigit(hex[2 * i])
            val lo = hexDigit(hex[2 * i + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = (hi * 16 + lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    private companion object {
        /** One run at a time per kind for the process: the worker, "Back up now" and the periodic job all come here. */
        val running = DestinationKind.entries.associateWith { AtomicBoolean(false) }
    }
}

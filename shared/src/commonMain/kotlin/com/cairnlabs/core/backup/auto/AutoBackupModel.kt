package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.markTakenOverRead

/** A folder the owner chose in the system's folder picker. */
class PickedFolder(
    /** The folder as the picker gave it, with read/write permission already taken. */
    val treeUri: String,
    /** The folder's name to show. */
    val label: String,
)

/**
 * What the automatic backup page needs from the phone (P10.7). Android
 * implements it; the tests fake it. Holds no key.
 */
interface AutoBackupPlatform {
    /**
     * Opens the folder picker under the file-picker grace and, when a folder
     * is chosen, takes its persisted read/write permission. [onResult] gets
     * null if the owner cancelled.
     */
    fun pickFolder(onResult: (PickedFolder?) -> Unit)

    /** Whether [folder] can create, rename and delete files (plan decision 5). On the worker thread. */
    fun probe(folder: PickedFolder): Boolean

    /** Main thread: runs [then] on the main thread after [delayMs], without holding any thread (P35.16). */
    fun later(delayMs: Long, then: () -> Unit) = then()

    /** Gives up the persisted permission for [treeUri]. */
    fun release(treeUri: String)

    /**
     * Main thread. Asks Google (through Play services, under the 180 s Google
     * account grace) to let the app use the owner's Drive space for its own
     * backup files. With [account] null the owner chooses an account; with an
     * email that account is asked again. Exactly one of the two callbacks is
     * called, once, on the main thread: [onResult] with the account's email, or
     * with null when the owner backed out (cancelled or refused the access);
     * [onFailed] when it could not be done (Play services missing or failing,
     * no sign-in client, the screen would not open). No token reaches the
     * caller (rule 2).
     */
    fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit)

    /**
     * Fire and forget: asks Google to take back the app's access to [account]'s Drive space. Never throws.
     * The grant is the account's, not this phone's: it stops **every** phone on that account. Only with [onlyPhoneInSet].
     */
    fun revokeDrive(account: String)

    /**
     * P35.13, main thread: a sync since this unlock, on [account], saw no other phone in the Drive set. False when one is, and
     * whenever that is not known: leftover access does less harm than another phone's backup stopping.
     */
    fun onlyPhoneInSet(account: String): Boolean = false

    /**
     * Schedules each destination's periodic run from [state]: for every
     * destination that is set up, at the state's interval (Drive on Wi-Fi only
     * unless [AutoBackupState.driveOnMobileData]); for every one that is not,
     * or while the interval is [BackupInterval.NEVER], the periodic run is
     * cancelled, except that a Drive copy being deleted ([DriveDestinationState.deleting])
     * keeps its periodic run (daily when the interval is Never), so a failed
     * deletion is tried again. A changed interval or mobile-data setting takes
     * effect. Never cancels a one-time run.
     */
    fun schedule(state: AutoBackupState)

    /** Starts one run of [kind] now, as a foreground attempt. */
    fun runNow(kind: DestinationKind)

    /** Cancels the runs of [kind], periodic and one-time. */
    fun cancel(kind: DestinationKind)

    /** Cancels every run of every kind, periodic and one-time. */
    fun cancelAll()

    /** P29.3: where the "Back up now" job of [kind] stands. Worker thread. */
    fun nowJob(kind: DestinationKind): NowJob = NowJob.NONE

    /** P29.3: the phone's network and battery now, for the "Waiting for …" lines. Worker thread. */
    fun conditions(): PhoneConditions = PhoneConditions(connected = true, unmetered = true, batteryLow = false)

    /**
     * Asks for permission to show the "Backing up" notification (Android 13+,
     * P10.7j). Since P27.7 it is called only from the page's own "Allow" (never by a run
     * starting). Does nothing when it is granted, not needed, or a prompt is already open. Main thread.
     */
    fun askNotifications()

    /**
     * P27.7 (S17): the phone has not answered the notification question yet (Android 13+, not granted). The Automatic
     * backup page shows "Get a notification if a backup fails?" with Allow and Not now while this holds. False where
     * there is no such question. Main thread.
     */
    fun notificationsNeeded(): Boolean = false

    /** P35.26: Android may stop the app while it is closed: it is not on the phone's list of apps that run freely. Worker thread. */
    fun batteryLimited(): Boolean = false

    /** P35.26: opens the phone's own battery list. The app leaves the screen, so the vault locks (rule 5); no grace. Main thread. */
    fun openBatterySettings() {}

    /** Milliseconds since the epoch. */
    fun now(): Long

    /**
     * P21.32: the backups on [account]'s Google Drive, through the Drive gate (rule 3: only while Drive backup is
     * on). Null where there is no Google Drive.
     */
    fun driveBackups(account: String): com.cairnlabs.core.backup.drive.DriveBackupsAccess? = null

    /**
     * P34.6: the open vault's sync with its Drive set, which "Back up now" runs first, on a thread of its own
     * (P35.10: never the vault's worker). [then] runs on the vault's worker once it ended, however it ended.
     */
    fun syncThen(vault: UnlockedVaultV2, then: () -> Unit) = then()
}

/**
 * The automatic backup page's state machine (P10.7, P10.8; plan decisions 1, 5 and 8, and P10.8 decisions 1, 3, 4 and 9).
 *
 * - **One owner per phone (decision 1).** The state file is shared by every
 *   area on the phone, so the owner's folder and Google account are never read
 *   out to another area. Where the phone's backup is not this area's
 *   ([closedTo]), the page is there and looks as in a vault that never set one
 *   up (P35.16): [state] is the default, the notice and the folder picker open
 *   as usual, and turning either on ends off again with the message a failed
 *   attempt gives. Nothing asks Google, and nothing is stored, sealed,
 *   scheduled or cancelled. A status of NONE shows no folder and no Google
 *   Drive either (a destination is "on" only while this area owns the set),
 *   except a Drive copy being deleted.
 * - **Two destinations, one set (P10.8 decision 1).** The folder and Google
 *   Drive copy the same sealed set. Turning one off keeps the set while the
 *   other is on; the last one off forgets it, and [refresh] forgets a set that
 *   no destination uses and that is not being deleted from Drive.
 * - **Heavy work** (the picker's result handling, the probe, sealing, the
 *   state file) runs on [worker]; results are posted with [main]. Actions are
 *   called on the main thread.
 * - **Nothing here holds a key or a token.** [message] and the state hold no
 *   phrase, no access token and no exception text; a failure is told in plain
 *   words. The model never sends a request: Google's own screens (through the
 *   platform) and the background worker are the only things that reach Google.
 *
 * The caller has run [BackupSets.afterUnlock] for [vault] first, as the app
 * does after every unlock.
 */
class AutoBackupModel(
    private val vault: UnlockedVaultV2,
    private val sets: BackupSets,
    private val store: AutoBackupStateStore,
    private val platform: AutoBackupPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
) {
    /** P36.8: the head last sealed for this vault, for the Backup page to tell whether a place already holds it. */
    internal val sealedGeneration: Long get() = sets.sealedGeneration(vault)

    /** False until this area's standing is known. */
    var visible by mutableStateOf(false)
        private set

    var state by mutableStateOf(AutoBackupState())
        private set

    var busy by mutableStateOf(false)
        private set

    /** A one-off line for the page, such as the refused folder. Null when there is nothing to say. */
    var message by mutableStateOf<String?>(null)
        private set

    /** True while the notice before the first Google sign-in is open (P10.8g). */
    var showingDriveNotice by mutableStateOf(false)
        private set

    /** True from asking Google until it answers, while its account screens are up (P21.8a: the page says it waits). */
    var waitingForGoogle by mutableStateOf(false)
        private set

    private var copyingFolder by mutableStateOf<Pair<Int, Int>?>(null)
    private var copyingDrive by mutableStateOf<Pair<Int, Int>?>(null)

    /** (done, total) while a run to [kind] is copying, from [RunProgress]; null otherwise. Set by [refresh]. */
    fun copying(kind: DestinationKind): Pair<Int, Int>? = when (kind) {
        DestinationKind.FOLDER -> copyingFolder
        DestinationKind.DRIVE -> copyingDrive
    }

    /** P29.3: when "Back up now" was tapped, for each destination it started, until that run has ended. */
    private var requestedAt by mutableStateOf<Map<DestinationKind, Long>>(emptyMap())
    private var nowJobs by mutableStateOf<Map<DestinationKind, NowJob>>(emptyMap())
    private var phone by mutableStateOf(PhoneConditions(connected = true, unmetered = true, batteryLow = false))

    /** P35.26: as the last [refresh] found it; the page asks again while it shows, so also on the way back from the settings. */
    private var batteryLimited by mutableStateOf(false)

    /** P29.3: a "Back up now" run is starting, waiting or running: the button reads "Backing up…" and is off. */
    val backingUp: Boolean get() = requestedAt.isNotEmpty()

    /**
     * P29.3: the line a row shows from "Back up now" until its run copies or ends, or null for the row's usual line.
     * A run that is copying shows its count, and a Drive copy being deleted its own line, as before.
     */
    fun requestedLine(kind: DestinationKind): String? {
        if (kind !in requestedAt || copying(kind) != null) return null
        if (kind == DestinationKind.DRIVE && state.drive?.deleting == true) return null
        return backUpNowLine(kind, nowJobs[kind] ?: NowJob.NONE, phone, state.driveOnMobileData)
    }

    /** P29.3: the page closed; what it was following is forgotten. The runs go on. */
    fun forgetRequests() {
        requestedAt = emptyMap()
        nowJobs = emptyMap()
    }

    /** The set this area's backup uploads now, in hex, read by [refresh] while an old Drive set is kept; null until read. */
    private var currentSetHex by mutableStateOf<String?>(null)

    /**
     * The old-backup row's detail line under the Drive row, or null when the row is hidden (P10.9 decision 9):
     * see [oldBackupRowDetail].
     */
    val oldBackupDetail: String? get() = oldBackupRowDetail(state, currentSetHex)

    /** The old-backup row shows. */
    val showOldBackupRow: Boolean get() = oldBackupDetail != null

    /** True while the row is shown with its Remove button: the owner has not chosen Remove yet. */
    val canRemoveOldBackup: Boolean get() = showOldBackupRow && state.oldDriveSet?.removing == false

    /** True while the Drive row shows "Sign in to Google again." and a tap on it signs in again ([signInAgain]). */
    val driveNeedsSignIn: Boolean
        get() = state.drive?.let { it.lastProblem == Problem.SIGNED_OUT && copyingDrive == null } == true

    /** Forgets [message] once the page has shown it. */
    fun clearMessage() {
        message = null
    }

    /** True while set-up or turn-off work is queued or running on the worker. Main thread only. */
    private var working = false

    /** The phone's backup is not this area's ([closedTo]), as the last worker task found. Main thread only. */
    private var closed = false

    /** On the worker, first in every task: a set that is this area's, or its decoy's, is settled before anything asks. */
    private fun closedNow(): Boolean = closedTo(vault, sets.settle(vault))

    init {
        refresh()
    }

    /** Chooses a folder and turns the automatic backup on for it. */
    fun turnFolderOn() = chooseFolder()

    /** Chooses another folder: it replaces the old one and starts its counters again. */
    fun chooseFolderAgain() = chooseFolder()

    private fun chooseFolder() {
        if (!visible || busy) return
        busy = true
        message = null
        try {
            platform.pickFolder { picked ->
                if (picked == null) {
                    main { busy = false }
                } else {
                    working = true
                    worker { setUpFolder(picked) }
                }
            }
        } catch (e: Exception) {
            // No exception text. The picker did not open, so nothing was taken.
            busy = false
            message = COULD_NOT_SET_UP
        }
    }

    /** On the worker. */
    private fun setUpFolder(picked: PickedFolder) {
        // Once the state is saved the folder is in use: a later failure must not release it.
        var committed: AutoBackupState? = null
        try {
            if (closedNow()) {
                releaseUnlessOwners(picked)
                finish(message = REFUSED_FOLDER, closed = true)
                return
            }
            if (!platform.probe(picked)) {
                // Also when it is the folder in use, picked again while it can't be reached: its permission stays.
                releaseUnlessOwners(picked)
                finish(message = REFUSED_FOLDER)
                return
            }
            val status = sets.status(vault)
            val now = store.read()
            // P34.7, P35.14, P35.16: its set id is, or would be, the other phones' too, and two phones that share one
            // folder would each delete the other's pieces as strays. With nothing on and no bundle the mark is stale.
            val shares = now.sharesSet && (now.anyOn || status == SetStatus.OWNED)
            if (shares || (status == SetStatus.NONE && vault.activeSync != null)) {
                releaseUnlessOwners(picked)
                finish(message = FOLDER_AFTER_JOIN)
                return
            }
            when (status) {
                SetStatus.NONE, SetStatus.ELSEWHERE -> sets.startSet(vault) // ELSEWHERE is refused there
                SetStatus.OWNED -> sets.sealNow(vault) // null (nothing new) is fine
            }
            var oldUri: String? = null
            val next = store.update { current ->
                oldUri = current.folder?.treeUri
                current.copy(interval = firstInterval(current), folder = FolderDestinationState(picked.treeUri, picked.label), sharesSet = false)
            }
            committed = next
            oldUri?.takeIf { it != picked.treeUri }?.let { platform.release(it) }
            platform.schedule(next)
            platform.runNow(DestinationKind.FOLDER)
            finish(next = next)
        } catch (e: Exception) {
            // No exception text: it could name a path or a piece.
            if (committed != null) {
                finish(next = committed, message = COULD_NOT_SET_UP)
            } else {
                releaseUnlessOwners(picked)
                finish(message = COULD_NOT_SET_UP)
            }
        }
    }

    /**
     * On the worker: gives back what the picker just took, unless it is the folder the phone's backup uses (the
     * permission is the app's, one for every area). Kept too when the state cannot be read: it may name that folder.
     */
    private fun releaseUnlessOwners(picked: PickedFolder) {
        val inUse = when (val found = store.readIfIntact()) {
            AutoBackupStateStore.Intact.Missing -> false
            AutoBackupStateStore.Intact.Damaged -> true
            is AutoBackupStateStore.Intact.Present -> found.state.folder?.treeUri == picked.treeUri
        }
        if (!inUse) runCatching { platform.release(picked.treeUri) }
    }

    /**
     * Stops the automatic backup to the folder and forgets the folder. The files already there stay
     * (decision 8). The set is kept while Google Drive still uses it, and forgotten when nothing does (P10.8 decision 1).
     */
    fun turnFolderOff() {
        if (!visible || busy || closed) return
        busy = true
        working = true
        message = null
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true)
                    return@worker
                }
                val uri = store.read().folder?.treeUri
                val next = store.update { it.copy(folder = null) }
                if (!next.anyOn) {
                    sets.forget() // deletes the sealed bundle and the state file beside it
                    store.delete()
                }
                platform.cancel(DestinationKind.FOLDER)
                uri?.let { platform.release(it) }
                finish(next = if (next.anyOn) next else AutoBackupState())
            } catch (e: Exception) {
                finish(message = COULD_NOT_TURN_OFF)
            }
        }
    }

    /** Opens the notice that comes before the first Google sign-in. Nothing is asked of Google yet. */
    fun turnDriveOn() {
        if (!visible || busy || state.drive != null) return
        message = null
        showingDriveNotice = true
    }

    /** Closes the notice without signing in. */
    fun dismissDriveNotice() {
        showingDriveNotice = false
    }

    /**
     * The notice's Continue: Google's account chooser opens. With no account
     * back (cancelled), nothing changes and nothing is said. Otherwise the set
     * is started (or sealed now if this area already owns one), the account is
     * saved as the Drive destination, the Drive job is scheduled and one run
     * starts now.
     */
    fun confirmDriveNotice() {
        if (!showingDriveNotice) return
        showingDriveNotice = false
        if (!visible || busy || state.drive != null) return
        if (closed) return endsOff()
        authorize(account = null) { email ->
            working = true
            worker { setUpDrive(email) }
        }
    }

    /**
     * P35.16: the notice's Continue where the phone's backup is not this area's ([closed]). It looks like a sign-in
     * that did not work: the page waits a moment, then says so. Google is not asked and nothing is stored.
     */
    private fun endsOff() {
        busy = true
        working = true // so a refresh meanwhile leaves the page busy
        waitingForGoogle = true
        message = null
        platform.later(CONNECT_WAIT_MS) {
            waitingForGoogle = false
            busy = false
            working = false
            message = COULD_NOT_CONNECT
        }
    }

    /** Asks Google again for the saved account, after "Sign in to Google again." A different account replaces the Drive destination. */
    fun signInAgain() {
        if (!visible || busy) return
        val account = state.drive?.account ?: return
        authorize(account = account.ifEmpty { null }) { email ->
            working = true
            val alone = platform.onlyPhoneInSet(account)
            worker { signedInAgain(account, email, alone) }
        }
    }

    /**
     * Main thread. Opens Google's account screens for [account] (null: the owner chooses) and calls [onAccount] on
     * the main thread with the email. A cancel leaves nothing changed and says nothing. A sign-in that cannot start
     * or fails says so ([COULD_NOT_CONNECT]) and changes nothing else.
     */
    private fun authorize(account: String?, onAccount: (String) -> Unit) {
        busy = true
        waitingForGoogle = true
        message = null
        try {
            platform.authorizeDrive(
                account,
                onFailed = {
                    main {
                        waitingForGoogle = false
                        busy = false
                        message = COULD_NOT_CONNECT
                    }
                },
            ) { email ->
                main { waitingForGoogle = false }
                if (email == null) main { busy = false } else onAccount(email)
            }
        } catch (e: Exception) {
            // No exception text: it could name a screen or an account.
            waitingForGoogle = false
            busy = false
            message = COULD_NOT_CONNECT
        }
    }

    /** On the worker. */
    private fun setUpDrive(email: String) {
        var committed: AutoBackupState? = null
        try {
            if (closedNow()) {
                // P35.13: the access stays. Another phone, or the area that owns the set, may be using it.
                finish(message = COULD_NOT_CONNECT, closed = true)
                return
            }
            val status = sets.status(vault)
            // P35.16: the set starts under the id this vault already syncs with, which is other phones' too.
            val shares = status == SetStatus.NONE && vault.activeSync != null
            when (status) {
                SetStatus.NONE, SetStatus.ELSEWHERE -> sets.startSet(vault) // ELSEWHERE is refused there
                SetStatus.OWNED -> sets.sealNow(vault) // null (nothing new) is fine
            }
            vault.markTakenOverRead() // turned on again by the owner: a notice still waiting must not stop it
            val next = store.update {
                it.copy(interval = firstInterval(it), drive = DriveDestinationState(email), sharesSet = shares || (it.sharesSet && status == SetStatus.OWNED))
            }
            committed = next
            platform.schedule(next)
            if (vault.activeSync == null) {
                platform.runNow(DestinationKind.DRIVE)
                finish(next = next)
            } else {
                // P35.14: a vault that syncs goes up by its sync. The run comes after it and finds `keys` there, so it
                // never copies, nor deletes as strays the pieces another phone is putting into the same set.
                finish(next = next)
                syncFirst {
                    if (store.read().drive != null) platform.runNow(DestinationKind.DRIVE)
                    finish(next = store.read(), keepBusy = true)
                }
            }
        } catch (e: Exception) {
            // No exception text: it could name an account or a piece.
            if (committed != null) {
                finish(next = committed, message = COULD_NOT_SET_UP)
            } else {
                finish(message = COULD_NOT_SET_UP) // P35.13: the access stays, another phone may be using it
            }
        }
    }

    /** On the worker. [old] is the account the page asked about; [email] the one Google answered with; [alone] as [AutoBackupPlatform.onlyPhoneInSet]. */
    private fun signedInAgain(old: String, email: String, alone: Boolean) {
        try {
            if (closedNow()) {
                finish(closed = true)
                return
            }
            val same = email.equals(old, ignoreCase = true)
            val next = store.update { current ->
                val d = current.drive
                when {
                    d == null || d.account != old -> current // turned off or replaced while Google's screen was open
                    same -> current.copy(drive = d.copy(lastProblem = null))
                    // A copy being deleted can only be deleted by the account that holds it.
                    d.deleting -> current
                    else -> current.copy(drive = DriveDestinationState(email))
                }
            }
            val d = next.drive
            val run = d != null && (if (same) d.account == old else d.account == email)
            if (!run) {
                // P35.13: another account's access stays, another phone may be using it.
                finish(next = next)
                return
            }
            if (!same && alone && old.isNotEmpty()) runCatching { platform.revokeDrive(old) }
            platform.schedule(next)
            if (vault.activeSync == null) {
                platform.runNow(DestinationKind.DRIVE)
                finish(next = next)
            } else {
                // As [setUpDrive]: a vault that syncs goes up by its sync, at once and not only at the next unlock.
                finish(next = next)
                syncFirst {
                    if (store.read().drive != null) platform.runNow(DestinationKind.DRIVE)
                    finish(next = store.read(), keepBusy = true)
                }
            }
        } catch (e: Exception) {
            finish(message = COULD_NOT_SET_UP)
        }
    }

    /**
     * Turns Google Drive backup off (P10.8 decision 9). The app gives its access back only when no other phone uses
     * the set ([AutoBackupPlatform.onlyPhoneInSet], P35.13). Without [deleteFromDrive] it does so at once,
     * cancels the Drive jobs and forgets the Drive destination; the copy already on Drive stays. With it the state
     * is marked as deleting and a Drive run deletes the copy, then gives access back and clears the state; until
     * then the row says so. Either way the set is kept while the folder still uses it, and forgotten when nothing does.
     *
     * While a delete is under way, turning it off without [deleteFromDrive] gives the delete up: if the account is
     * gone or Drive keeps failing, that is the only way out of "Deleting…". The copy on Drive stays.
     */
    fun turnDriveOff(deleteFromDrive: Boolean) {
        if (!visible || busy) return
        val drive = state.drive ?: return
        // Asking to delete again does nothing; turning it off without deleting gives the delete up (below).
        if (drive.deleting && deleteFromDrive) return
        busy = true
        working = true
        message = null
        val alone = platform.onlyPhoneInSet(drive.account)
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true)
                    return@worker
                }
                // P35.16: no account to delete from until the owner chose it again.
                if (deleteFromDrive && drive.account.isEmpty()) finish(message = COULD_NOT_CONNECT)
                else if (deleteFromDrive) markDeleting(alone) else dropDrive(alone)
            } catch (e: Exception) {
                finish(message = COULD_NOT_TURN_OFF)
            }
        }
    }

    /**
     * On the worker: the set this vault has on Drive (P35.14). The one it syncs with comes first: a phone that joined
     * by its 12 words has no bundle, and its own set must never be listed as another backup or left out of a delete.
     */
    private fun driveSetHex(): String? = vault.activeSync?.setId?.toHex() ?: sets.setIdHex()

    /** On the worker. */
    private fun markDeleting(alone: Boolean) {
        // Without the set's id there is no folder on Drive that the app can name.
        val hex = driveSetHex()
        if (hex == null) {
            finish(message = COULD_NOT_TURN_OFF)
            return
        }
        // P35.14: a joined phone may have no bundle yet ([holdJoinedSet]). Without one a decoy opened meanwhile could not
        // tell that the delete is another area's, and would show it with the account.
        val bundled = sets.status(vault) != SetStatus.NONE
        val shares = !bundled && vault.activeSync != null
        if (!bundled) sets.startSet(vault)
        val next = store.update { current ->
            val d = current.drive
            // Drive is being turned off: the set from before a restore is never removed after that (P10.9).
            if (d == null) current else current.copy(drive = d.copy(deleting = true, deletingSetHex = hex, revokeAfterDelete = alone, lastProblem = null), oldDriveSet = null, sharesSet = current.sharesSet || shares)
        }
        if (next.drive?.deleting != true) {
            finish(next = next)
            return
        }
        sets.forgetOutbox()
        // The periodic Drive job stays scheduled, so a deletion that fails is tried again.
        platform.schedule(next)
        platform.runNow(DestinationKind.DRIVE)
        finish(next = next)
    }

    /** On the worker. */
    private fun dropDrive(alone: Boolean) {
        val account = store.read().drive?.account
        // The set from before a restore goes with Drive: it is never removed once Drive is off (P10.9).
        val next = store.update { it.copy(drive = null, oldDriveSet = null) }
        try {
            if (!next.anyOn) {
                sets.forget()
                store.delete()
            } else {
                sets.forgetOutbox()
            }
        } finally {
            // Whatever the forgetting did, the state no longer names Drive: stop its job and, alone, give the access back.
            try {
                platform.cancel(DestinationKind.DRIVE)
            } finally {
                // Last, and best effort.
                if (alone) account?.takeIf { it.isNotEmpty() }?.let { runCatching { platform.revokeDrive(it) } }
            }
        }
        finish(next = if (next.anyOn) next else AutoBackupState())
    }

    /**
     * The old-backup dialog's Remove (P10.9 decision 9): marks the set from before the restore for removal and
     * starts a Drive run now, which deletes it before its copy. Only while the row shows, only on the same
     * account, and never the current set (checked again on the worker, and in the run).
     */
    fun removeOldBackup() {
        if (!visible || busy || !canRemoveOldBackup) return
        busy = true
        working = true
        message = null
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true)
                    return@worker
                }
                if (sets.status(vault) != SetStatus.OWNED) {
                    finish(next = shownWithoutSet(store.read()))
                    return@worker
                }
                val currentHex = driveSetHex()
                val next = store.update { current ->
                    val old = current.oldDriveSet
                    val d = current.drive
                    if (old == null || d == null || d.deleting || !old.account.equals(d.account, ignoreCase = true) || old.setHex == currentHex) {
                        current
                    } else {
                        current.copy(oldDriveSet = old.copy(removing = true))
                    }
                }
                main { currentSetHex = currentHex }
                if (next.oldDriveSet?.removing == true) {
                    platform.runNow(DestinationKind.DRIVE)
                }
                finish(next = next)
            } catch (e: Exception) {
                finish(message = COULD_NOT_SAVE)
            }
        }
    }

    /** Saves [interval], then schedules it for every destination that is on. [BackupInterval.NEVER] cancels the periodic runs and keeps the destinations. */
    fun setInterval(interval: BackupInterval) {
        if (!visible || closed) return
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true, keepBusy = true)
                    return@worker
                }
                val next = store.update { it.copy(interval = interval) }
                if (next.anyOn) platform.schedule(next)
                finish(next = next, keepBusy = true)
            } catch (e: Exception) {
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }

    /** Saves whether Drive backup may use mobile data, then schedules the Drive job with that rule (it waits for Wi-Fi when off). */
    fun setDriveOnMobileData(on: Boolean) {
        if (!visible || state.drive == null) return
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true, keepBusy = true)
                    return@worker
                }
                val next = store.update { it.copy(driveOnMobileData = on) }
                if (next.anyOn) platform.schedule(next)
                finish(next = next, keepBusy = true)
            } catch (e: Exception) {
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }


    /**
     * P21.32: the model of the "Backups on Google Drive" page, while Drive backup is on for this area; null
     * otherwise. It never deletes this vault's set or one being deleted by turning Drive off, and a deleted set that
     * was the one from before a restore is forgotten as such, so its row here goes too.
     */
    fun driveBackups(): com.cairnlabs.core.backup.drive.DriveBackupsModel? {
        if (!visible) return null
        val account = state.drive?.account?.takeIf { it.isNotEmpty() } ?: return null
        val access = platform.driveBackups(account) ?: return null
        return com.cairnlabs.core.backup.drive.DriveBackupsModel(
            access = access,
            ownSets = {
                com.cairnlabs.core.backup.drive.OwnDriveSets(
                    current = driveSetHex(),
                    beingDeleted = store.read().drive?.takeIf { it.deleting }?.deletingSetHex?.takeIf { it.isNotEmpty() },
                )
            },
            beforeRestoreHex = { store.read().oldDriveSet?.setHex },
            worker = worker,
            main = main,
            onDeleted = { hex -> store.update { s -> if (s.oldDriveSet?.setHex == hex) s.copy(oldDriveSet = null) else s } },
        )
    }
    /** A sync "Back up now" started is still running (P35.10): its row says so, however long it takes. */
    @kotlin.concurrent.Volatile
    private var syncing = false

    /** The Drive sync, then [then] on the worker; a failure in [then] shows as any other of "Back up now"'s. */
    private fun syncFirst(then: () -> Unit) {
        syncing = true
        platform.syncThen(vault) {
            syncing = false
            try {
                then()
            } catch (e: Exception) {
                main { forgetRequests() }
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }

    /** Seals what changed (nothing to seal is fine) once, then starts a run now for every destination that is on. */
    fun backUpNow() {
        if (!visible || !state.anyOn) return
        // P29.3: the rows change at once; refresh follows each run until it ends.
        val at = platform.now()
        requestedAt = buildMap {
            if (state.folder != null) put(DestinationKind.FOLDER, at)
            if (state.drive != null && !state.drive!!.deleting) put(DestinationKind.DRIVE, at)
        }
        worker {
            try {
                if (closedNow()) {
                    main { forgetRequests() }
                    finish(closed = true, keepBusy = true)
                    return@worker
                }
                if (sets.status(vault) != SetStatus.OWNED) {
                    val ended = {
                        main { forgetRequests() }
                        // The set is gone: the page shows no destination, but it stays visible.
                        finish(next = shownWithoutSet(store.read()), keepBusy = true)
                    }
                    // P34.7: a joined phone syncs, also with no bundle of its own to seal.
                    if (vault.activeSync != null && store.read().drive != null) syncFirst(ended) else ended()
                    return@worker
                }
                // The folder does not wait for Drive.
                sets.sealNow(vault)
                val current = store.read()
                if (current.folder != null) platform.runNow(DestinationKind.FOLDER)
                finish(next = current, keepBusy = true)
                // P34.6: Sync now. A v2 set is written by this sync; the Drive run after it then has nothing to copy.
                if (current.drive != null) {
                    syncFirst {
                        if (store.read().drive != null) platform.runNow(DestinationKind.DRIVE)
                        finish(next = store.read(), keepBusy = true)
                    }
                }
            } catch (e: Exception) {
                main { forgetRequests() }
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }

    /**
     * P29.3, on the worker: where each run "Back up now" started stands, and whether it has ended. A run has ended
     * when its job is gone and either it recorded an attempt since the tap, or [SETTLE_MS] passed (a run with
     * nothing to copy records nothing, and a job just queued may not be listed yet).
     */
    private fun followRequests() {
        val asked = requestedAt
        if (asked.isEmpty()) return
        val jobs = asked.keys.associateWith { if (it == DestinationKind.DRIVE && syncing) NowJob.RUNNING else platform.nowJob(it) }
        val conditions = platform.conditions()
        val saved = runCatching { store.read() }.getOrNull()
        val at = platform.now()
        val ended = asked.filter { (kind, tapped) ->
            jobs[kind] == NowJob.NONE && (lastAttemptOf(saved, kind) >= tapped || at - tapped >= SETTLE_MS)
        }.keys
        main {
            // Only the requests read above: a new tap meanwhile keeps its own.
            if (requestedAt === asked || requestedAt == asked) {
                nowJobs = jobs
                phone = conditions
                requestedAt = asked - ended
            }
        }
    }

    private fun lastAttemptOf(saved: AutoBackupState?, kind: DestinationKind): Long = when (kind) {
        DestinationKind.FOLDER -> saved?.folder?.lastAttemptAt ?: 0L
        DestinationKind.DRIVE -> saved?.drive?.lastAttemptAt ?: 0L
    }

    /** P27.7 (S17): whether the page shows "Get a notification if a backup fails?": a destination is on and the phone still asks. */
    fun showsNotificationAsk(): Boolean = !notificationAsked && state.anyOn && platform.notificationsNeeded()

    /**
     * P27.8: Allow was tapped since the app started. After two refusals Android no longer shows its question and Allow
     * would do nothing, so the notice stays hidden until the next launch. Memory only; nothing is stored.
     */
    private var notificationAsked = false

    /**
     * P35.26: the line about the phone's battery setting shows: uploads after closing are on, and Android still limits the
     * app. It cannot wait for an upload that was held up: a phone that froze one looks like one that waited for Wi-Fi.
     */
    val showsBatteryLine: Boolean
        get() = batteryLimited && state.interval == BackupInterval.AFTER_CHANGES && state.drive?.let { !it.deleting && it.account.isNotEmpty() } == true

    /** "Battery settings". */
    fun openBatterySettings() = platform.openBatterySettings()

    /** "Allow": the phone's own question, the only place the app asks for it. */
    fun allowNotifications() {
        notificationAsked = true
        platform.askNotifications()
    }

    /**
     * Reads the state again. The page calls it on resume and every 2 s while shown, to show progress. It also
     * forgets a set that no destination uses (a Drive copy being deleted still uses it), such as after the
     * last Drive run cleared its destination (P10.8 decision 9).
     */
    fun refresh() {
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true, refreshing = true)
                    return@worker
                }
                val status = sets.status(vault)
                // The run in progress is the owner's: any other area sees no progress.
                val owned = status == SetStatus.OWNED
                val folderProgress = if (owned) RunProgress.copying(DestinationKind.FOLDER) else null
                val driveProgress = if (owned) RunProgress.copying(DestinationKind.DRIVE) else null
                // Only while an old Drive set is kept, and once: the row must never offer to remove the current set.
                // The set changes only when the last destination goes, which also clears the old set.
                val known = currentSetHex
                val setHex = if (!owned) null else known ?: if (store.read().oldDriveSet != null) driveSetHex() else null
                val limited = runCatching { platform.batteryLimited() }.getOrDefault(false)
                main {
                    batteryLimited = limited
                    copyingFolder = folderProgress
                    copyingDrive = driveProgress
                    currentSetHex = setHex
                }
                if (owned) followRequests()
                // A Drive copy that was being deleted and is gone from the state: its job has nothing left to do.
                val wasDeleting = state.drive?.deleting == true
                when (status) {
                    SetStatus.NONE, SetStatus.ELSEWHERE -> {
                        val next = shownWithoutSet(store.read())
                        if (wasDeleting && next.drive == null) cancelDriveJob()
                        finish(next = next, refreshing = true)
                    }
                    SetStatus.OWNED -> when (val found = store.readIfIntact()) {
                        // A damaged file may still hold a destination in use: forget nothing, keep what the page shows.
                        AutoBackupStateStore.Intact.Damaged -> finish(refreshing = true)
                        AutoBackupStateStore.Intact.Missing -> forgetUnusedSet(wasDeleting)
                        is AutoBackupStateStore.Intact.Present -> {
                            val current = found.state
                            if (!current.anyOn) {
                                forgetUnusedSet(wasDeleting)
                            } else {
                                if (wasDeleting && current.drive == null) cancelDriveJob()
                                finish(next = current, refreshing = true)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // Keep what the page shows; the next refresh tries again.
            }
        }
    }

    /** Best effort: the state is already right; a failure here must not stop the page from showing it. */
    private fun cancelDriveJob() {
        runCatching { platform.cancel(DestinationKind.DRIVE) }
    }

    /** On the worker. No destination uses the owned set: forget it and the state file. */
    private fun forgetUnusedSet(wasDeleting: Boolean) {
        sets.forget()
        store.delete()
        if (wasDeleting) cancelDriveJob()
        finish(next = AutoBackupState(), refreshing = true)
    }

    /** With no set there is no destination in use to show, except a Drive copy being deleted. */
    // P34.7: a phone that joined a set by its 12 words may have no bundle yet; its Drive row stays while it syncs.
    private fun shownWithoutSet(saved: AutoBackupState) =
        saved.copy(folder = null, drive = saved.drive?.takeIf { it.deleting || vault.activeSync != null })

    /**
     * Posts the result to the main thread. [closed] shows the page as in a vault
     * that never set a backup up ([closedTo]); [next] replaces the state; [message] is the one-off line.
     * [keepBusy] leaves [busy] as it is, for actions that never set it.
     * [refreshing] clears a [busy] no worker job is behind, and otherwise leaves it.
     */
    private fun finish(next: AutoBackupState? = null, message: String? = null, closed: Boolean? = null, keepBusy: Boolean = false, refreshing: Boolean = false) {
        main {
            visible = true
            // A failure that says neither keeps what was known.
            if (closed != null || next != null) this.closed = closed == true
            if (this.closed) {
                // Only what this area could have set itself: nothing of the owner's is left on the page.
                state = AutoBackupState()
                copyingFolder = null
                copyingDrive = null
                currentSetHex = null
            } else if (next != null) {
                state = next
            }
            if (message != null) this.message = message
            if (refreshing) {
                // Clears a busy that nothing is working on, such as a picker that never answered.
                if (!working) busy = false
            } else if (!keepBusy) {
                busy = false
                working = false
            }
        }
    }

    internal companion object {
        const val REFUSED_FOLDER = "This folder can't be used for backups. Choose a folder on the phone or an SD card."
        const val COULD_NOT_SET_UP = "The backup could not be set up. Try again."
        const val COULD_NOT_TURN_OFF = "The backup could not be turned off. Try again."
        const val COULD_NOT_SAVE = "That could not be saved. Try again."
        const val COULD_NOT_CONNECT = "Couldn't connect to your Google account. Try again."

        /** P35.16: about what a sign-in that fails takes. */
        const val CONNECT_WAIT_MS = 1_500L

        /** P29.3: a job gone this long after the tap has ended, whether or not it recorded an attempt. */
        const val SETTLE_MS = 10_000L
    }
}

/**
 * P29.3: a row's line from "Back up now" until its run copies or ends. A waiting job says what it waits for: only
 * Drive's job has conditions (a connection, Wi-Fi unless [driveOnMobileData], battery not low).
 */
fun backUpNowLine(kind: DestinationKind, job: NowJob, phone: PhoneConditions, driveOnMobileData: Boolean): String = when (job) {
    NowJob.RUNNING -> "Checking what's new…"
    NowJob.WAITING -> when {
        kind != DestinationKind.DRIVE -> "Starting…"
        !phone.connected -> "Waiting for a connection"
        !driveOnMobileData && !phone.unmetered -> "Waiting for Wi-Fi"
        phone.batteryLow -> "Waiting: battery low"
        else -> "Starting…"
    }
    NowJob.NONE -> "Starting…"
}

/** P29.3: the last success as a row shows it; "Backed up just now" for the first minute, so a finished run is seen. */
internal fun lastSuccessLine(at: Long, now: Long, items: Int): String =
    (if (now - at in 0 until 60_000L) "Backed up just now" else BackupReminder.lastBackupText(at, now)) +
        " · ${if (items == 1) "1 item" else "$items items"}"

/** P29.2: the first destination turned on starts at After changes; one added later keeps the chosen interval. */
internal fun firstInterval(current: AutoBackupState): BackupInterval =
    if (current.anyOn) current.interval else BackupInterval.AFTER_CHANGES

/** P29.3: where a "Back up now" job stands. */
enum class NowJob { NONE, WAITING, RUNNING }

/** P29.3: the phone's state that a waiting job may be waiting for. */
data class PhoneConditions(val connected: Boolean, val unmetered: Boolean, val batteryLow: Boolean)

/**
 * The line under the folder row (P10.7). [copying] is (done, total) while a
 * run is copying; a problem outranks the last success.
 */
fun folderStatusLine(f: FolderDestinationState, now: Long, copying: Pair<Int, Int>?): String = when {
    copying != null -> "Copying ${progressOf(copying)}"
    f.lastProblem == Problem.UNREACHABLE -> "The backup folder can't be reached. Choose it again."
    f.lastProblem == Problem.FULL -> "The backup folder is full."
    f.lastProblem == Problem.FAILED || f.lastProblem == Problem.SIGNED_OUT -> "The last backup didn't finish. It will try again."
    f.lastSuccessAt == 0L -> "Not backed up yet"
    else -> lastSuccessLine(f.lastSuccessAt, now, f.itemsThere)
}

/** P29.4: "1 of 1 item", "2 of 5 items": the run counts items, a photo or video with its thumbnail. */
internal fun progressOf(copying: Pair<Int, Int>): String =
    "${copying.first} of ${copying.second} ${if (copying.second == 1) "item" else "items"}"

/**
 * The line under the Google Drive row (P10.8g). A copy being deleted outranks everything;
 * then [copying] (done, total) while a run is uploading; then a problem; then the last success.
 */
fun driveStatusLine(d: DriveDestinationState, now: Long, copying: Pair<Int, Int>?): String = when {
    d.deleting -> "Deleting the backup from Google Drive…"
    copying != null -> "Uploading ${progressOf(copying)}"
    d.lastProblem == Problem.SIGNED_OUT -> "Sign in to Google again."
    d.lastProblem == Problem.FULL -> "Your Google Drive is full."
    d.lastProblem == Problem.UNREACHABLE -> "Google Drive can't be reached. It will try again."
    d.lastProblem == Problem.FAILED -> "The last backup didn't finish. It will try again."
    d.lastSuccessAt == 0L -> "Not backed up yet"
    else -> lastSuccessLine(d.lastSuccessAt, now, d.itemsThere)
}

/**
 * The old-backup row's detail (P10.9 decision 9), or null when the row is hidden. It shows only when all hold:
 * Drive backup is on with the same account as the set from before the restore (ignoring case), the Drive copy
 * is not being deleted, the old set is not the current one ([currentSetHex]), and either the owner already chose
 * Remove, or the new copy has succeeded with no problem since, or Drive is full.
 */
fun oldBackupRowDetail(state: AutoBackupState, currentSetHex: String?): String? {
    val old = state.oldDriveSet ?: return null
    val d = state.drive ?: return null
    if (d.deleting || !old.account.equals(d.account, ignoreCase = true) || old.setHex == currentSetHex) return null
    return when {
        old.removing -> "Removing the old backup…"
        d.lastProblem == Problem.FULL -> "Removing it makes room for the new backup."
        d.lastProblem == null && d.lastSuccessAt > 0 -> "The new backup is complete, so the old one can go."
        else -> null
    }
}

/**
 * The Google account as the page shows it (P10.8 decision 12): the first character, three dots, then the
 * `@` and the domain (`n•••@gmail.com`). With no `@` in it, the first character and the dots.
 */
fun maskAccount(email: String): String {
    if (email.isEmpty()) return DOTS
    // A first character outside the basic plane is two chars.
    val firstLength = if (email[0].isHighSurrogate() && email.length > 1 && email[1].isLowSurrogate()) 2 else 1
    val first = email.substring(0, firstLength)
    val at = email.indexOf('@', startIndex = firstLength)
    return if (at < 0) first + DOTS else first + DOTS + email.substring(at)
}

private const val DOTS = "•••"

/** The interval as the row shows it. */
fun intervalLabel(i: BackupInterval): String = when (i) {
    BackupInterval.DAILY -> "Daily"
    BackupInterval.WEEKLY -> "Weekly"
    BackupInterval.MONTHLY -> "Monthly"
    BackupInterval.NEVER -> "Never"
    BackupInterval.AFTER_CHANGES -> "After changes"
}

/** The interval as the "How often" choice shows it. */
fun intervalChoiceLabel(i: BackupInterval): String =
    if (i == BackupInterval.NEVER) "Never (only when you tap Back up now)" else intervalLabel(i)

/**
 * The detail under the Settings row (P10.7g, P10.8g): where it copies to, how often, and one status line.
 * The line is Drive's when Drive is on and is deleting, has a problem or is uploading; otherwise the
 * folder's, or Drive's if only Drive is on. [copying] gives (done, total) for a destination whose run is copying.
 */
fun autoBackupRowDetail(state: AutoBackupState, now: Long, copying: (DestinationKind) -> Pair<Int, Int>?): String {
    if (!state.anyOn) return "Off. Copies new items to Google Drive or a folder, soon after changes or on a schedule."
    val drive = state.drive
    val folder = state.folder
    val places = when {
        drive != null && folder != null -> "Google Drive and folder"
        drive != null -> "Google Drive"
        else -> "Folder"
    }
    val driveCopying = copying(DestinationKind.DRIVE)
    val line = when {
        drive != null && (drive.deleting || drive.lastProblem != null || driveCopying != null) -> driveStatusLine(drive, now, driveCopying)
        folder != null -> folderStatusLine(folder, now, copying(DestinationKind.FOLDER))
        else -> driveStatusLine(drive!!, now, driveCopying)
    }
    return "$places · ${intervalLabel(state.interval)} · $line"
}

/** P34.7, P35.16: folder backup on a phone that uses the same set id as other phones ([AutoBackupState.sharesSet]; not built yet). */
internal const val FOLDER_AFTER_JOIN =
    "Folder backup isn't available yet on a phone that shares its Google Drive backup with other phones."

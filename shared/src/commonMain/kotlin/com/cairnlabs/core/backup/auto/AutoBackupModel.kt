package com.cairnlabs.core.backup.auto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.DriveCount
import com.cairnlabs.core.engine.v2.PhotosForDrive
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.driveCount
import com.cairnlabs.core.engine.v2.forgetWhatDriveHolds
import com.cairnlabs.core.engine.v2.hasMoreForDrive
import com.cairnlabs.core.engine.v2.heldOnlyInFolder
import com.cairnlabs.core.engine.v2.itemsLost
import com.cairnlabs.core.engine.v2.markTakenOverRead
import com.cairnlabs.core.engine.v2.mayUseDriveSync
import com.cairnlabs.core.engine.v2.onlyOnDrive
import com.cairnlabs.core.engine.v2.photosForDrive
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.quality.PhotoQuality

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
     * Step 2, on the vault's worker, while the owner turns Drive backup off: as [onlyPhoneInSet], which said [known], but Drive is asked when that
     * may only be out of date ([DeviceSync.askOnlyPhone]). [then] runs on the vault's worker, once.
     */
    fun askOnlyPhoneInSet(vault: UnlockedVaultV2, account: String, known: Boolean, then: (Boolean) -> Unit) = then(known)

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

    /**
     * §26.14, before "turn off and delete": [DeviceSync.beforeDelete], on the thread of the Drive sync, with [FolderHolds.stillThere]
     * and [mark] run there once nothing needs the set. [then] runs on the vault's worker with the answer, however it went. Where nothing can ask,
     * nothing is deleted.
     */
    fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) = then(DriveDeleteAnswer.Unreached)

    /** §26.14, on the vault's worker, before the folder is let go of: [FolderHolds.alsoOnDrive]. Where nothing can look, nothing is there. */
    fun alsoOnDrive(vault: UnlockedVaultV2): Set<com.cairnlabs.core.format.ObjectId> = emptySet()

    /**
     * Step 1c: [FolderHolds.filesThere], on a thread of its own: a folder with many files takes seconds to list. [then] runs there
     * with the answer, null when it cannot be told.
     */
    fun filesInFolder(vault: UnlockedVaultV2, setId: com.cairnlabs.core.format.ObjectId, then: (Set<com.cairnlabs.core.format.ObjectId>?) -> Unit) = then(null)

    /** The pattern or PIN, before a backup is deleted from Google Drive ([AutoBackupModel.deleteAsk]); null where it cannot be asked for. Main thread. */
    fun newSecretCheck(vault: UnlockedVaultV2): com.cairnlabs.core.unlock.SecretCheck? = null

    /** Step 4: [DeviceSync.removedHere]. Null: not known, as when no sync has looked there yet. Where nothing syncs, there is nobody. */
    fun removedHere(vault: UnlockedVaultV2, account: String): RemovedHere? = RemovedHere(account, emptyList(), waits = false)

    /** Step 4: [DeviceSync.lookForRemoved], on the thread of the Drive sync. [then] runs on the vault's worker. */
    fun lookForRemoved(vault: UnlockedVaultV2, account: String, then: (RemovedLook) -> Unit) = then(RemovedLook.UNREACHED)

    /** Step 4: [DeviceSync.answerRemoved] and the sync after it, on the thread of the Drive sync. [then] runs on the vault's worker; false: nothing is answered. */
    fun answerRemoved(vault: UnlockedVaultV2, account: String, target: com.cairnlabs.core.format.ObjectId, share: Boolean, then: (Boolean) -> Unit) = then(false)

    /** Step 4: [DeviceSync.leaveRemoved], as [answerRemoved]. False: what is left of a "Keep it removed" that failed could not be taken back. */
    fun leaveRemoved(vault: UnlockedVaultV2, account: String, target: com.cairnlabs.core.format.ObjectId, then: (Boolean) -> Unit) = then(true)

    /**
     * Step 7a: [then] runs on a thread of its own, never the vault's worker, with the numbers of [account]'s Google storage behind the Drive gate; null where there is no
     * Google Drive. [goOn] is asked before every request: false sends nothing more. Used also on mobile data, as [driveBackups] is: the answers are small, and the page asks.
     */
    fun askDriveStorage(account: String, goOn: () -> Boolean, then: (com.cairnlabs.core.backup.drive.DriveStorageAccess?) -> Unit) = then(null)

    /** Step 2, main thread: everything that only the backup on Google Drive has comes to this phone, what is in Recently deleted too ([DownloadQueue.everything]). */
    fun downloadAll(vault: UnlockedVaultV2) {}
}

/**
 * docs/DESIGN_CLOUD_2.md, "What the screens must be able to show", 5: a question that comes before the owner lets go of files that are only in the backup on
 * Google Drive. [items]: how many of this vault; [bytes]: how large they are there; [fits]: whether they fit on this phone, with a tenth of it left free.
 * One function of [AutoBackupModel] for each answer: [AutoBackupModel.downloadFirst], [AutoBackupModel.goOnWithout], [AutoBackupModel.leaveQuestion].
 */
sealed interface CloudQuestion {
    val items: Int
    val bytes: Long
    val fits: Boolean

    /** Drive backup is to be turned off, and the backup stays: these cannot be opened until it is on again. */
    data class TurningOff(override val items: Int, override val bytes: Long, override val fits: Boolean) : CloudQuestion

    /** Off, and the backup deleted: not while these are only there, so there is no [AutoBackupModel.goOnWithout]. */
    data class Deleting(override val items: Int, override val bytes: Long, override val fits: Boolean) : CloudQuestion

    /** Drive backup goes to another account than [old], which has these; or [rejoins], to the same one, but not to the backup that has them. */
    data class OtherAccount(override val items: Int, override val bytes: Long, override val fits: Boolean, val old: String, val rejoins: Boolean) : CloudQuestion
}

/**
 * Step 4, §26.7: a phone that the owner removed on another Google account backs up on [account] too. [name]: how it calls itself there, null when that cannot be read.
 * [waits]: this phone's Drive backup is paused: it neither sends nor takes in anything there before the answer.
 * One function of [AutoBackupModel] for each answer: [AutoBackupModel.shareWithRemoved], [AutoBackupModel.keepRemoved], [AutoBackupModel.leaveRemoved].
 */
data class RemovedPhoneQuestion(val phone: com.cairnlabs.core.format.ObjectId, val name: String?, val account: String, val waits: Boolean)

/** Step 4: where a tap on "Answer" stands while the question is not there yet; the card says it. */
enum class AnswerLook { CHECKING, NO_INTERNET, NOT_ANSWERING }

/**
 * §26.14: why a backup could not be turned off, deleted or replaced: files that are not on a phone are only there. The page
 * still says only that it did not work; its own words come with "Free up space".
 */
sealed interface BackupNeeded {
    /** [items] of this vault are only in the folder that is on now. */
    class ByFolderItems(val items: Int) : BackupNeeded

    /** What this phone's list, or the other phones, say against deleting the set on Drive. */
    class OnDrive(val because: List<com.cairnlabs.core.sync.InTheWay>) : BackupNeeded

    /** Drive did not answer, so what needs the set is not known. */
    object NotKnown : BackupNeeded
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
    /** Step 2: the owner is asked before files that are only on Google Drive are let go of ([cloudQuestion]). */
    private val cloudItems: Boolean = CLOUD_ITEMS,
) {
    /** P36.8: the head last sealed for this vault, for the Backup page to tell whether a place already holds it. */
    internal val sealedGeneration: Long get() = sets.sealedGeneration(vault)

    /** Step 1c: the photos and videos in the grid that are still to be backed up. */
    val uploads = PendingUploads(vault, sets, store, platform, worker, main)

    /** docs/PLAN_CLOUD_3.md, job 1: which items are only in the backup, for the lists. Nothing while the switch is off. */
    val whereabouts = Whereabouts(vault, sets, store, worker, main, on = cloudItems)

    /**
     * Owner 2026-12-27: deleting a backup from Google Drive asks for the pattern or PIN, last, once nothing else is left to ask. The page shows the pad while
     * [com.cairnlabs.core.unlock.SecretGate.ask] is there. Only with the switch on.
     */
    val deleteAsk = com.cairnlabs.core.unlock.SecretGate(cloudItems) { platform.newSecretCheck(vault) }

    /** Step 7a: how full the owner's Google storage is, and how much of it this backup uses. Nothing asks for it yet. */
    val storageBar = StorageBar(vault, sets, store, platform, worker, main) { if (visible) state.drive?.takeIf { !it.deleting }?.account else null }

    /** Inside the lock itself: what the lists and the page were told about the backup goes. */
    fun locked() {
        deleteAsk.cancel()
        uploads.locked()
        whereabouts.locked()
        storageBar.locked()
        asking = null
    }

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

    /** §26.14: why the last "turn off" or "choose another folder" was refused, beside [message]; null when it was not. */
    var backupNeeded by mutableStateOf<BackupNeeded?>(null)
        private set

    /** Step 2: a question that waits for the owner; what they had asked for has not begun. Null: none, always without the switch, and for an area whose backup this is not. */
    var cloudQuestion by mutableStateOf<CloudQuestion?>(null)
        private set

    /** What the owner's answers to [cloudQuestion] do. Main thread only. */
    private class Answers(val downloadFirst: () -> Unit, val goOn: (() -> Unit)?)

    private var answers: Answers? = null

    /** The files come first: nothing else changes, and the owner asks again once they are here. */
    fun downloadFirst() = answered { it.downloadFirst }

    /** All the same. Not for [CloudQuestion.Deleting]. */
    fun goOnWithout() = answered { it.goOn }

    /** Nothing happens. */
    fun leaveQuestion() = answered { {} }

    private fun answered(which: (Answers) -> (() -> Unit)?) {
        val now = answers ?: return
        val does = which(now) ?: return
        answers = null
        cloudQuestion = null
        does()
    }

    /**
     * On the worker: asks [question] of what [which] of the Drive holds alone have, and this action is over for now; false when there is nothing to ask. A set that Drive
     * backup goes on with, or a folder that is on, has the rest.
     */
    private fun asks(which: (BackupHold) -> Boolean, question: (items: Int, bytes: Long, fits: Boolean) -> CloudQuestion, answers: Answers): Boolean {
        if (!cloudItems || !vault.mayUseDriveSync) return false
        val only = vault.onlyOnDrive(store.read().folder?.treeUri, which = which)
        if (only.items == 0) return false
        val phone = vault.fsForSync
        val asked = question(only.items, only.bytes, com.cairnlabs.core.backup.PhoneRoom.fits(phone.usableSpace() + (vault.viewCopies.cache?.used() ?: 0), phone.totalSpace(), only.bytes))
        main {
            this.answers = answers
            cloudQuestion = asked
        }
        finish()
        return true
    }

    /** Step 4: the question about a phone that was removed on another account; one at a time. Set by [refresh] and after a sync. Null: none, and for an area whose backup this is not. */
    var removedPhone by mutableStateOf<RemovedPhoneQuestion?>(null)
        private set

    /** What the last look at the set said, less the phones answered about since; null: no look since this unlock. The app goes on asking about the rest by it, also offline. */
    @kotlin.concurrent.Volatile
    private var asking: RemovedHere? = null

    /** Everybody that the last look named is answered about, but no look has said so yet, so the state file still says that the backup waits. */
    private var allAnswered by mutableStateOf(false)

    /**
     * Step 4, §26.7: Drive backup is paused until the owner's answer about a removed phone. Known at once after an unlock, without the internet: the state file keeps it.
     * Always false for an area whose backup this is not ([state] is empty there).
     */
    val paused: Boolean get() = state.asksAboutPhone && state.removed.phones.isNotEmpty() && !allAnswered

    /** With a folder that is on as well, and whose backups work: they go on ([paused]). With a folder that is full or gone, new photos stay on this phone only. */
    val folderGoesOn: Boolean get() = state.folder?.let { it.lastProblem == null } == true

    /** The owner tapped "Answer" and the question is still open, or being looked for: it may come over a page that it would not open over by itself. */
    var wantsToAnswer by mutableStateOf(false)
        private set

    /** What the card says after "Answer", until the question is there; null: nothing. */
    var answerLook by mutableStateOf<AnswerLook?>(null)
        private set

    /** The last answer to [removedPhone] could not be saved; the question is still there. */
    var answerFailed by mutableStateOf(false)
        private set

    /** "Turn off and delete the backup" waits for the answer about a removed phone: nothing was turned off or asked of Drive. */
    var deleteWaits by mutableStateOf(false)
        private set

    /** "Answer first". */
    fun answerFirst() {
        deleteWaits = false
        answer()
    }

    /** "Turn off without deleting": the backup stays on Google Drive. */
    fun turnOffWithoutDeleting() {
        deleteWaits = false
        turnDriveOff(deleteFromDrive = false)
    }

    fun leaveDeleteWaits() {
        deleteWaits = false
    }

    /**
     * "Answer", on every card that says the backup is paused: the question comes, at once if a look since this unlock says who it is about, else after a look at Drive
     * ([DeviceSync.lookForRemoved]); signed out, after Google's own screens. It never answers. With nobody left to ask about, the backup goes on by itself.
     */
    fun answer() = answer(mayAskGoogle = true)

    private fun answer(mayAskGoogle: Boolean) {
        if (!visible || busy || !paused) return
        val account = state.drive?.account ?: return
        wantsToAnswer = true
        if (removedPhone != null) return
        left = emptySet()
        goOn {
            answerFor(account, mayAskGoogle)
        }
    }

    /** On the worker. */
    private fun answerFor(account: String, mayAskGoogle: Boolean) {
        try {
            if (closedNow()) return finish(closed = true)
            askAboutRemoved()
            // As the main thread has it by now, or will: the question is there.
            if (asking?.phones?.isNotEmpty() == true) return finish(next = store.read())
            if (mayAskGoogle && store.read().drive?.lastProblem == Problem.SIGNED_OUT) return signInToAnswer()
            main { answerLook = AnswerLook.CHECKING }
            platform.lookForRemoved(vault, account) { look ->
                try {
                    if (closedNow()) return@lookForRemoved finish(closed = true)
                    askAboutRemoved()
                    main {
                        answerLook = when (look) {
                            RemovedLook.LOOKED -> null
                            RemovedLook.NO_INTERNET -> AnswerLook.NO_INTERNET
                            RemovedLook.UNREACHED, RemovedLook.SIGNED_OUT -> AnswerLook.NOT_ANSWERING
                        }
                        if (look != RemovedLook.LOOKED) wantsToAnswer = false
                    }
                    if (look == RemovedLook.SIGNED_OUT && mayAskGoogle) return@lookForRemoved signInToAnswer()
                    finish(next = store.read())
                    if (look == RemovedLook.LOOKED && asking?.phones?.isEmpty() == true) goesOnAfterAnswer()
                } catch (e: Exception) {
                    main {
                        answerLook = AnswerLook.NOT_ANSWERING
                        wantsToAnswer = false
                    }
                    finish()
                }
            }
        } catch (e: Exception) {
            main {
                answerLook = null
                wantsToAnswer = false
            }
            finish(message = COULD_NOT_SAVE)
        }
    }

    /** On the worker: Google's screens first. The sync after them asks; where it could not run, a look does. */
    private fun signInToAnswer() {
        finish(next = store.read())
        main {
            answerLook = null
            wantsToAnswer = false
            signInAgain { answer(mayAskGoogle = false) }
        }
    }

    /** On the worker, once an answer is saved: the backup starts again by itself. */
    private fun goesOnAfterAnswer() = syncFirst {
        // It waits, for Wi-Fi say, so nothing says yet that nobody else is asked about. A look is small and goes anyway.
        val account = store.read().drive?.account
        if (account != null && platform.removedHere(vault, account) == null) {
            platform.lookForRemoved(vault, account) {
                runCatching {
                    askAboutRemoved()
                    runDriveJob()
                    finish(next = store.read(), keepBusy = true)
                }
            }
        } else {
            runDriveJob()
            finish(next = store.read(), keepBusy = true)
        }
    }

    /** Drive backup just went [to] this account and has not joined the backup there: [from], where it was, null for off. [givesBack]: Google's access to that account goes then. */
    private class Switched(val from: DriveDestinationState?, val to: String, val givesBack: Boolean)

    @kotlin.concurrent.Volatile
    private var switched: Switched? = null

    /** Those that the owner left without an answer: not asked about again before the next unlock, or "Back up now". */
    @kotlin.concurrent.Volatile
    private var left: Set<com.cairnlabs.core.format.ObjectId> = emptySet()

    /** "Share this backup with it": both phones show the same, and a delete on one deletes on both. [about]: the phone on the screen; nothing is answered about another one. */
    fun shareWithRemoved(about: com.cairnlabs.core.format.ObjectId? = removedPhone?.phone) = answerRemoved(share = true, about)

    /** "Keep it removed": it stops backing up here too. Nothing on it is deleted. */
    fun keepRemoved(about: com.cairnlabs.core.format.ObjectId? = removedPhone?.phone) = answerRemoved(share = false, about)

    private fun answerRemoved(share: Boolean, about: com.cairnlabs.core.format.ObjectId?) {
        val asked = removedPhone?.takeIf { it.phone == about } ?: return
        goOn {
            platform.answerRemoved(vault, asked.account, asked.phone, share) { ok ->
                try {
                    if (ok) asking = asking?.let { h -> RemovedHere(h.account, h.phones.filter { it.id != asked.phone }, h.waits) }
                    askAboutRemoved()
                    main { answerFailed = !ok }
                    finish(next = store.read(), message = if (ok) null else COULD_NOT_SAVE)
                    // As [setUpDrive]: the page is free again while the first backup runs.
                    if (ok) goesOnAfterAnswer()
                } catch (e: Exception) {
                    main { answerFailed = true }
                    finish(message = COULD_NOT_SAVE)
                }
            }
        }
    }

    /**
     * Cancel. Nothing is answered. Where Drive backup just went to this account and waits for the answer, it goes back to where it was, or off again; nothing was sent
     * meanwhile. Else the backup stays paused and the owner is asked again after the next unlock, or at "Back up now".
     */
    fun leaveRemoved() {
        val asked = removedPhone ?: return
        if (busy) return
        removedPhone = null
        wantsToAnswer = false
        left = left + asked.phone
        val was = switched?.takeIf { asked.waits && it.to == asked.account }
        goOn {
            platform.leaveRemoved(vault, asked.account, asked.phone) { ok ->
                try {
                    if (!ok) {
                        // "Keep it removed" may stand there still, so Cancel cannot count yet.
                        left = left - asked.phone
                        askAboutRemoved()
                        main { answerFailed = true }
                        finish(next = store.read(), message = COULD_NOT_SAVE)
                    } else if (closedNow()) finish(closed = true)
                    else if (was != null) goBack(was)
                    else finish(next = store.read())
                } catch (e: Exception) {
                    finish(message = COULD_NOT_SAVE)
                }
            }
        }
    }

    /** On the worker, after a sync: a job without keys, but not while the owner's answer is awaited, since nothing may be sent then. */
    private fun runDriveJob() {
        val account = store.read().drive?.account ?: return
        if (platform.removedHere(vault, account)?.waits != true) platform.runNow(DestinationKind.DRIVE)
    }

    /** On the worker. */
    private fun goBack(was: Switched) {
        // A sync got through meanwhile: this phone is in the backup there, and the old account's access may be gone.
        if (switched !== was) return finish(next = store.read())
        switched = null
        if (store.read().drive?.let { it.account == was.to && !it.deleting } != true) return finish(next = store.read())
        // The access stays: the phone that backs up there may be using it.
        if (was.from == null) return dropDrive(alone = false)
        val next = store.update { s -> if (s.drive?.account == was.to) s.copy(drive = was.from) else s }
        vault.forgetWhatDriveHolds()
        sets.forgetOutbox()
        platform.schedule(next)
        finish(next = next)
        syncFirst {
            runDriveJob()
            finish(next = store.read(), keepBusy = true)
        }
    }

    /** Whether the owner may be asked on another account: only where this vault knows of a phone that they removed. */
    private fun mayBeAsked(): Boolean = vault.activeSync?.let { s -> s.revoked.any { it.deviceId != s.deviceId } } == true

    /** On the worker: what the last look at the set says of phones to ask about. Once it says that this phone may go on there, a change of account is through. */
    private fun askAboutRemoved() {
        val account = store.read().drive?.takeIf { !it.deleting && it.account.isNotEmpty() }?.account
        val here = account?.let { platform.removedHere(vault, it) }
        switched?.let { s ->
            if (account != s.to) switched = null
            else if (here?.waits == false) {
                switched = null
                if (s.givesBack) s.from?.account?.takeIf { it != s.to }?.let { old -> runCatching { platform.revokeDrive(old) } }
            }
        }
        asking = here ?: asking?.takeIf { account != null && it.account.equals(account, ignoreCase = true) }
        val known = asking
        val asked = known?.phones?.firstOrNull { it.id !in left }?.let { RemovedPhoneQuestion(it.id, it.info?.name?.takeIf(String::isNotBlank), known.account, known.waits) }
        main {
            if (removedPhone?.phone != asked?.phone) answerFailed = false
            removedPhone = asked
            allAnswered = known?.phones?.isEmpty() == true
            // Drive was reached since "Answer" said that it was not.
            if (asked != null) answerLook = null
            if (allAnswered) wantsToAnswer = false
        }
    }

    /** True while the notice before the first Google sign-in is open (P10.8g). */
    var showingDriveNotice by mutableStateOf(false)
        private set

    /** P36.18: the page "Photo quality on Drive" is open because something waits for the choice; null while it is not. */
    var askingQuality by mutableStateOf<QualityQuestion?>(null)
        private set

    /** P36.18: how photos go to Drive now, as the owner last chose it or another phone of the set did. Set by [refresh]. */
    var driveQuality by mutableStateOf(PhotoQuality.ORIGINAL)
        private set

    /** P36.18: how many photos are ready for Drive and how many wait, and whether for want of space. Set by [refresh]. */
    var drivePhotos by mutableStateOf(PhotosForDrive(0, 0, phoneFull = false))
        private set

    /** P36.18: how much of this vault is on Drive. Set by [refresh]. */
    var driveCount by mutableStateOf(DriveCount(0, 0))
        private set

    private var driveLost by mutableStateOf(0)

    /** P36.18: a change waits for Drive that can go up, whether or not it is a new item. Set by [refresh]. */
    private var driveOwed by mutableStateOf(false)
    private var gettingReady by mutableStateOf(false)

    /** P36.18: where Drive stands, for the page, the rows and the Vault card alike. */
    val driveStanding: DriveStanding
        get() {
            val d = state.drive ?: return DriveStanding()
            val stuck = d.lastProblem?.mayPass == false
            val ready = drivePhotos.takeIf { gettingReady && it.waiting > 0 && copyingDrive == null && !stuck && !d.deleting }
            val running = copyingDrive != null || ready != null
            return DriveStanding(
                driveCount, ready,
                reason = if (running || d.deleting || !(driveOwed || driveCount.left > driveLost)) null
                else driveReason(d.lastProblem, drivePhotos, phone, state.driveOnMobileData),
                lost = driveLost,
            )
        }

    /** Step 2: what is only in the backup ([CloudStanding]); null for any other area, and while the switch is off. */
    internal fun cloudStanding(sync: DriveSyncView?): CloudStanding? = cloudStanding(vault, state, sync, owns = visible)

    /** The Settings row's detail ([autoBackupRowDetail]). */
    fun rowDetail(now: Long): String = autoBackupRowDetail(state, now, driveStanding, ::copying)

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
        if (kind == DestinationKind.DRIVE && (state.drive?.deleting == true || driveStanding.ready != null)) return null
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
        answerFailed = false
        backupNeeded = null
    }

    /** True while set-up or turn-off work is queued or running on the worker. Main thread only. */
    private var working = false

    /** The phone's backup is not this area's ([closedTo]), as the last worker task found. Main thread only. */
    internal var closed by mutableStateOf(false)
        private set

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
        clearMessage()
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
                SetStatus.NONE, SetStatus.ELSEWHERE -> sets.startSet(vault, picked.treeUri) // ELSEWHERE is refused there
                SetStatus.OWNED -> sets.sealNow(vault) // null (nothing new) is fine
            }
            var oldUri: String? = null
            val next = unlessFolderNeeded(picked.treeUri) {
                store.update { current ->
                    oldUri = current.folder?.treeUri
                    current.copy(interval = firstInterval(current), folder = FolderDestinationState(picked.treeUri, picked.label), sharesSet = false)
                }
            }
            if (next == null) {
                releaseUnlessOwners(picked)
                finish(message = COULD_NOT_SET_UP)
                return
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
     * §26.14, on the worker: [change], which lets go of the folder in use, unless items of this vault are only there; then null,
     * and [backupNeeded] says how many. [to] is the folder it goes to, null for none; the same one again is no change. Under
     * the vault's change lock, as the save that puts an item on the list is, so none can come in between.
     */
    private fun <R : Any> unlessFolderNeeded(to: String?, change: () -> R): R? {
        // Before the lock: it may read files of the folder.
        val proven = store.read().folder?.takeIf { it.treeUri != to }?.let { platform.alsoOnDrive(vault) }.orEmpty()
        return vault.change {
            val state = store.read()
            val from = state.folder?.treeUri
            val needed = if (from == null || from == to) 0 else vault.heldOnlyInFolder(from, accountInUse(state), proven).size
            if (needed > 0) {
                main { backupNeeded = BackupNeeded.ByFolderItems(needed) }
                null
            } else {
                change()
            }
        }
    }

    private fun accountInUse(state: AutoBackupState): String? = state.drive?.takeIf { !it.deleting }?.account?.takeIf { it.isNotEmpty() }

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
     * Refused while items are only there ([unlessFolderNeeded]).
     */
    fun turnFolderOff() {
        if (!visible || busy || closed) return
        busy = true
        working = true
        clearMessage()
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true)
                    return@worker
                }
                val uri = store.read().folder?.treeUri
                val next = unlessFolderNeeded(to = null) { store.update { it.copy(folder = null) } }
                if (next == null) {
                    finish(message = COULD_NOT_TURN_OFF)
                    return@worker
                }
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
     * The notice's Continue: the owner chooses how photos go to Drive first (P36.18, [askingQuality]). Nothing is stored or
     * asked of Google yet, and an area whose backup this is not sees the same. Not asked where the set has a quality
     * already, or where other phones share it ([usesSetsQuality]).
     */
    fun confirmDriveNotice() {
        if (!showingDriveNotice) return
        showingDriveNotice = false
        if (!visible || busy || state.drive != null) return
        if (usesSetsQuality()) turnDriveOnWith(null) else askingQuality = QualityQuestion.TURN_ON
    }

    /**
     * P36.18: the main button of "Photo quality on Drive" while [askingQuality].
     *
     * Turning Drive on: Google's account chooser opens. With no account
     * back (cancelled), nothing changes and nothing is said. Otherwise the set
     * is started (or sealed now if this area already owns one), the account is
     * saved as the Drive destination, with [quality] in the same write, the Drive job is scheduled and the backup
     * starts now. Before "Back up now": the choice is saved, then the backup starts.
     */
    fun chooseQuality(quality: PhotoQuality) {
        val asked = askingQuality ?: return
        askingQuality = null
        when (asked) {
            QualityQuestion.TURN_ON -> turnDriveOnWith(quality)
            QualityQuestion.BACK_UP_NOW -> if (visible && state.anyOn) startBackUp(quality)
        }
    }

    /** [quality] null: the one of the set this vault syncs with. */
    private fun turnDriveOnWith(quality: PhotoQuality?) {
        if (!visible || busy || state.drive != null) return
        if (closed) return endsOff()
        signInAndSetUp(quality)
    }

    /** Google's account screens, and Drive backup starts on the account that the owner chooses there, unless something has to be asked first. */
    private fun signInAndSetUp(quality: PhotoQuality?) = authorize(account = null) { email ->
        working = true
        worker {
            if (!runCatching { !closedNow() && asksBeforeSetUp(email, quality) }.getOrDefault(false)) setUpDrive(email, quality)
        }
    }

    /**
     * On the worker. The items that only a backup has which Drive backup on [email] does not go on with: on another account, or in a set that this phone was removed from.
     * Nobody there waits for this phone any more, so the others may delete them.
     */
    private fun asksBeforeSetUp(email: String, quality: PhotoQuality?): Boolean {
        val live = vault.activeSync?.setId
        val left = { h: BackupHold -> !h.place.equals(email, ignoreCase = true) || h.setId != live }
        val old = vault.manifest.backupOnly.firstOrNull { it.kind == BackupHold.DRIVE && left(it) && !it.place.isNullOrEmpty() }?.place ?: return false
        val rejoins = old.equals(email, ignoreCase = true)
        return asks(
            left,
            { items, bytes, fits -> CloudQuestion.OtherAccount(items, bytes, fits, old, rejoins) },
            Answers(
                // The files are on [old], and only with Drive backup on may the app ask it for them.
                downloadFirst = if (rejoins) ({ goOn { setUpDrive(email, quality); main { platform.downloadAll(vault) } } }) else ({ if (visible && !busy) signInToFetch(old, quality) }),
                goOn = { goOn { setUpDrive(email, quality) } },
            ),
        )
    }

    /** Drive backup is off, and the owner wants what [account] has first: it is on there again, if that is the account they sign in with. */
    private fun signInToFetch(account: String, quality: PhotoQuality?) = authorize(account) { email ->
        working = true
        worker {
            if (!email.equals(account, ignoreCase = true)) return@worker finish(message = COULD_NOT_CONNECT)
            setUpDrive(email, quality)
            main { platform.downloadAll(vault) }
        }
    }

    /** Main thread: goes on with what a question had held up, on the worker, unless something else began meanwhile. */
    private fun goOn(what: () -> Unit) {
        if (!visible || busy) return
        busy = true
        working = true
        clearMessage()
        worker(what)
    }

    /** P36.18: the page closed with no choice. Drive stays off, or nothing is backed up and the next "Back up now" asks again. */
    fun leaveQuality() {
        askingQuality = null
    }

    /**
     * P36.18: [quality] from now on, for the photos that are not on Drive yet; what is there stays. Saved first, then the open
     * vault syncs. Nothing while Drive is off.
     */
    fun changeQuality(quality: PhotoQuality) {
        if (!visible || closed || busy || state.drive?.deleting != false) return
        driveQuality = quality
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true, keepBusy = true)
                    return@worker
                }
                saveQuality(quality)
                finish(next = store.read(), keepBusy = true)
                if (vault.activeSync != null) syncFirst { finish(next = store.read(), keepBusy = true) }
            } catch (e: Exception) {
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }

    /** On the worker. In the state file first, so that a run without keys knows, then in the vault's index. */
    private fun saveQuality(quality: PhotoQuality) {
        store.update { s -> s.drive?.let { s.copy(drive = it.withQuality(quality)) } ?: s }
        applyDriveChoice(vault, sets, store, platform::now)
    }

    /** Once smaller copies were on their way, the list of originals never is again: a sync knows what is there in which form. */
    private fun DriveDestinationState.withQuality(quality: PhotoQuality) =
        copy(qualityAsked = true, qualityToApply = quality.level, bySyncOnly = bySyncOnly || quality != PhotoQuality.ORIGINAL)

    /** This vault is in a set still, from before Drive was turned off, and someone chose for it or another phone is in it. */
    private fun usesSetsQuality(): Boolean {
        val set = vault.activeSync ?: return false
        return set.meta.backupQualityClock > 0L || state.sharesSet || set.seen.any { set.revokedAfter(it.deviceId) == null }
    }

    private fun setQuality() = PhotoQuality.of(vault.activeSync?.meta?.quality ?: 0)

    /** The owner was never asked, and no phone of the set has chosen either. A phone that joined a set uses the set's. */
    private fun asksQuality(): Boolean {
        val s = state
        val drive = s.drive ?: return false
        return !drive.deleting && drive.account.isNotEmpty() && !drive.qualityAsked && !s.sharesSet &&
            (vault.activeSync?.meta?.backupQualityClock ?: 0L) == 0L
    }

    /**
     * P35.16: the choice's Continue where the phone's backup is not this area's ([closed]). It looks like a sign-in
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
    fun signInAgain() = signInAgain(then = {})

    /** [then], on the main thread: after the sync that follows, whatever came of it. */
    private fun signInAgain(then: () -> Unit) {
        if (!visible || busy) return
        val account = state.drive?.account ?: return
        authorize(account = account.ifEmpty { null }) { email ->
            working = true
            val alone = platform.onlyPhoneInSet(account)
            worker {
                val other = account.isNotEmpty() && !email.equals(account, ignoreCase = true)
                val asked = other && runCatching {
                    !closedNow() && store.read().drive?.let { it.account == account && !it.deleting } == true && asks(
                        which = { !it.place.equals(email, ignoreCase = true) },
                        question = { items, bytes, fits -> CloudQuestion.OtherAccount(items, bytes, fits, old = account, rejoins = false) },
                        Answers({ platform.downloadAll(vault) }, goOn = { goOn { signedInAgain(account, email, alone) } }),
                    )
                }.getOrDefault(false)
                if (!asked) signedInAgain(account, email, alone, then)
            }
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
    private fun setUpDrive(email: String, quality: PhotoQuality?) {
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
            vault.forgetWhatDriveHolds()
            vault.markTakenOverRead() // turned on again by the owner: a notice still waiting must not stop it
            val fresh = DriveDestinationState(email, qualityAsked = true, bySyncOnly = setQuality() != PhotoQuality.ORIGINAL)
            var next = store.update {
                it.copy(interval = firstInterval(it), drive = if (quality == null) fresh else fresh.withQuality(quality), sharesSet = shares || (it.sharesSet && status == SetStatus.OWNED))
            }
            committed = next
            switched = if (mayBeAsked()) Switched(from = null, to = email, givesBack = false) else null
            left = emptySet()
            // P36.18: before any run: at High or Saver this vault joins its set here, and its own sync makes the first backup.
            applyDriveChoice(vault, sets, store, platform::now)
            next = store.read()
            platform.schedule(next)
            if (vault.activeSync == null) {
                platform.runNow(DestinationKind.DRIVE)
                finish(next = next)
            } else {
                // P35.14: a vault that syncs goes up by its sync. The run comes after it and finds `keys` there, so it
                // never copies, nor deletes as strays the pieces another phone is putting into the same set.
                finish(next = next)
                syncFirst {
                    runDriveJob()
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
    private fun signedInAgain(old: String, email: String, alone: Boolean, then: () -> Unit = {}) {
        try {
            if (closedNow()) {
                finish(closed = true)
                return
            }
            val same = email.equals(old, ignoreCase = true)
            var before: DriveDestinationState? = null
            var next = store.update { current ->
                val d = current.drive
                before = d
                when {
                    d == null || d.account != old -> current // turned off or replaced while Google's screen was open
                    same -> current.copy(drive = d.copy(lastProblem = null))
                    // A copy being deleted can only be deleted by the account that holds it.
                    d.deleting -> current
                    // P36.18: the choice is about the photos, not the account.
                    else -> current.copy(drive = DriveDestinationState(email, qualityAsked = d.qualityAsked, qualityToApply = d.qualityToApply, bySyncOnly = d.bySyncOnly))
                }
            }
            val d = next.drive
            val run = d != null && (if (same) d.account == old else d.account == email)
            if (!run) {
                // P35.13: another account's access stays, another phone may be using it.
                finish(next = next)
                return
            }
            if (!same) {
                vault.forgetWhatDriveHolds()
                sets.forgetOutbox() // it goes on from what the old account holds
            }
            val givesBack = !same && alone && old.isNotEmpty()
            // Step 4: if a phone that was removed is there, this one may have to go back ([leaveRemoved]). So the old account's access goes once a sync may go on there.
            // One that waits already on [old] was never there: then back is where it came from.
            val waited = switched?.takeIf { it.to == old }
            if (!same) {
                left = emptySet()
                switched = when {
                    old.isEmpty() || !mayBeAsked() -> null
                    waited == null -> Switched(before, email, givesBack)
                    waited.from?.account.equals(email, ignoreCase = true) -> null // back where it was
                    else -> Switched(waited.from, email, waited.givesBack)
                }
            }
            if (givesBack && switched == null) runCatching { platform.revokeDrive(old) }
            applyDriveChoice(vault, sets, store, platform::now)
            next = store.read()
            platform.schedule(next)
            if (vault.activeSync == null) {
                platform.runNow(DestinationKind.DRIVE)
                finish(next = next)
            } else {
                // As [setUpDrive]: a vault that syncs goes up by its sync, at once and not only at the next unlock.
                finish(next = next)
                syncFirst {
                    runDriveJob()
                    finish(next = store.read(), keepBusy = true)
                    main(then)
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
     *
     * §26.14: with [deleteFromDrive] Drive is asked first whether anything needs the set, this phone or another, and it stays,
     * with Drive backup on, if so or if Drive does not answer. Without it nothing on Drive is lost, so it is never refused.
     *
     * Step 2: with items that are only there the owner is asked first ([cloudQuestion]). A delete then asks for the pattern or PIN ([deleteAsk]).
     */
    fun turnDriveOff(deleteFromDrive: Boolean) = turnDriveOff(deleteFromDrive, asked = false)

    /** [asked]: the owner answered [CloudQuestion.TurningOff]. [proven]: the pattern or PIN was right; everything is looked at again all the same. */
    private fun turnDriveOff(deleteFromDrive: Boolean, asked: Boolean, proven: Boolean = false) {
        if (!visible || busy) return
        val drive = state.drive ?: return
        // Asking to delete again does nothing; turning it off without deleting gives the delete up (below).
        if (drive.deleting && deleteFromDrive) return
        // Step 4: the photos of the phone that is asked about would go with it. Before anything else is asked.
        if (deleteFromDrive && paused) {
            clearMessage()
            deleteWaits = true
            return
        }
        busy = true
        working = true
        clearMessage()
        val alone = platform.onlyPhoneInSet(drive.account)
        worker {
            try {
                if (closedNow()) {
                    finish(closed = true)
                    return@worker
                }
                // P35.16: no account to delete from until the owner chose it again.
                if (deleteFromDrive && drive.account.isEmpty()) return@worker finish(message = COULD_NOT_CONNECT)
                if (!asked && !drive.deleting && asks(
                        which = { it.place.equals(drive.account, ignoreCase = true) },
                        question = if (deleteFromDrive) CloudQuestion::Deleting else CloudQuestion::TurningOff,
                        Answers({ platform.downloadAll(vault) }, goOn = if (deleteFromDrive) null else ({ turnDriveOff(deleteFromDrive = false, asked = true) })),
                    )
                ) return@worker
                if (deleteFromDrive && deleteAsk.isOn && !proven) {
                    // Not for a delete that could not begin ([markDeleting]).
                    if (driveSetHex() == null) return@worker finish(message = COULD_NOT_TURN_OFF)
                    main {
                        val can = !vault.isLocked && deleteAsk.before { turnDriveOff(deleteFromDrive = true, asked = false, proven = true) }
                        if (!can) message = COULD_NOT_TURN_OFF
                    }
                    return@worker finish()
                }
                platform.askOnlyPhoneInSet(vault, drive.account, alone) { sure ->
                    try {
                        if (deleteFromDrive) markDeleting(sure) else dropDrive(sure)
                    } catch (e: Exception) {
                        finish(message = COULD_NOT_TURN_OFF)
                    }
                }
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
        // First, as in [holdJoinedSet]: the bundle stays if the delete is refused, and then the mark must be there.
        if (shares) store.update { s -> if (s.drive != null && s.folder == null) s.copy(sharesSet = true) else s }
        if (!bundled) sets.startSet(vault)
        val account = store.read().drive?.account
        platform.beforeDriveDelete(
            vault,
            mark = {
                store.update { current ->
                    val d = current.drive
                    // Drive is being turned off: the set from before a restore is never removed after that (P10.9).
                    if (d == null || d.account != account) current
                    else current.copy(drive = d.copy(deleting = true, deletingSetHex = hex, revokeAfterDelete = alone, lastProblem = null), oldDriveSet = null, sharesSet = current.sharesSet || shares)
                }
            },
        ) { answer ->
            try {
                // Step 2: it heard of items just now that nobody else may have.
                if (answer is DriveDeleteAnswer.No && account != null && asks(
                        which = { it.place.equals(account, ignoreCase = true) }, question = CloudQuestion::Deleting, Answers({ platform.downloadAll(vault) }, goOn = null),
                    )
                ) return@beforeDriveDelete
                // Step 4: this very look found a phone that the owner has to be asked about.
                if (answer is DriveDeleteAnswer.No && store.read().asksAboutPhone) {
                    askAboutRemoved()
                    // Everybody is answered about, and only the state file does not say so yet: then it was refused for another reason, said below.
                    if (asking?.phones?.isEmpty() != true) {
                        finish(next = store.read())
                        main { if (paused) deleteWaits = true }
                        return@beforeDriveDelete
                    }
                }
                if (answer != DriveDeleteAnswer.Marked) {
                    main { backupNeeded = if (answer is DriveDeleteAnswer.No) BackupNeeded.OnDrive(answer.because) else BackupNeeded.NotKnown }
                    finish(message = COULD_NOT_TURN_OFF)
                } else {
                    markedDeleting()
                }
            } catch (e: Exception) {
                finish(message = COULD_NOT_TURN_OFF)
            }
        }
    }

    /** On the worker, once the state says that the set on Drive is being deleted. */
    private fun markedDeleting() {
        val next = store.read()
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
        // Step 2: first, or a stop right after the next line would read as a restore that was cut short ([holdJoinedSet]).
        if (cloudItems) sets.forgetWanted()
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
     * account, and never the current set (checked again on the worker, and in the run). Never one that alone has items, and like
     * every delete on Drive it asks for the pattern or PIN first ([deleteAsk]).
     */
    fun removeOldBackup() = removeOldBackup(proven = false)

    private fun removeOldBackup(proven: Boolean) {
        if (!visible || busy || !canRemoveOldBackup) return
        if (deleteAsk.isOn) {
            if (vault.isLocked) return
            val old = state.oldDriveSet?.setHex
            if (vault.manifest.backupOnly.any { it.kind == BackupHold.DRIVE && it.setId.toHex() == old }) {
                message = OLD_HAS_ITEMS
                return
            }
            if (!proven) {
                if (!deleteAsk.before { removeOldBackup(proven = true) }) message = COULD_NOT_SAVE
                return
            }
        }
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
                    held = vault.manifest.backupOnly.filter { it.kind == BackupHold.DRIVE }.mapTo(HashSet()) { it.setId.toHex() },
                )
            },
            beforeRestoreHex = { store.read().oldDriveSet?.setHex },
            worker = worker,
            main = main,
            onDeleted = { hex -> store.update { s -> if (s.oldDriveSet?.setHex == hex) s.copy(oldDriveSet = null) else s } },
            deleteAsk = com.cairnlabs.core.unlock.SecretGate(cloudItems) { platform.newSecretCheck(vault) },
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
            runCatching { askAboutRemoved() }
            try {
                then()
            } catch (e: Exception) {
                main { forgetRequests() }
                finish(message = COULD_NOT_SAVE, keepBusy = true)
            }
        }
    }

    /**
     * Seals what changed (nothing to seal is fine) once, then starts a run now for every destination that is on. P36.18: with
     * Drive on and the owner never asked how photos go there, that is asked first, and nothing runs before the answer.
     */
    fun backUpNow() {
        if (!visible || !state.anyOn) return
        left = emptySet()
        if (asksQuality()) askingQuality = QualityQuestion.BACK_UP_NOW else startBackUp(quality = null)
    }

    private fun startBackUp(quality: PhotoQuality?) {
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
                quality?.let(::saveQuality)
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
                        runDriveJob()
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
                askAboutRemoved()
                // Only while an old Drive set is kept, and once: the row must never offer to remove the current set.
                // The set changes only when the last destination goes, which also clears the old set.
                val known = currentSetHex
                val setHex = if (!owned) null else known ?: if (store.read().oldDriveSet != null) driveSetHex() else null
                val limited = runCatching { platform.batteryLimited() }.getOrDefault(false)
                val drive = store.read().drive
                val toApply = drive?.qualityToApply ?: 0
                val quality = if (toApply != 0) PhotoQuality.of(toApply) else setQuality()
                val photos = vault.photosForDrive()
                val count = drive?.takeIf { owned }?.let { vault.driveCount(it.itemsThere, it.originalsThere) } ?: DriveCount(0, 0)
                val lost = if (owned && drive != null) vault.itemsLost() else 0
                val owed = owned && vault.hasMoreForDrive()
                val making = owned && RunProgress.gettingReady
                val conditions = if (owned && drive != null) platform.conditions() else null
                main {
                    driveQuality = quality
                    drivePhotos = photos
                    driveCount = count
                    driveOwed = owed
                    driveLost = lost
                    gettingReady = making
                    conditions?.let { phone = it }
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
                answers = null
                cloudQuestion = null
                deleteAsk.cancel()
                removedPhone = null
                asking = null
                allAnswered = false
                answerLook = null
                wantsToAnswer = false
                answerFailed = false
                deleteWaits = false
                // Only what this area could have set itself: nothing of the owner's is left on the page.
                state = AutoBackupState()
                copyingFolder = null
                copyingDrive = null
                currentSetHex = null
                driveQuality = PhotoQuality.ORIGINAL
                drivePhotos = PhotosForDrive(0, 0, phoneFull = false)
                driveCount = DriveCount(0, 0)
                driveOwed = false
                driveLost = 0
                gettingReady = false
            } else if (next != null) {
                state = next
                // What a card said of the pause goes with it.
                if (!paused) {
                    if (answerLook != AnswerLook.CHECKING) answerLook = null
                    deleteWaits = false
                }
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
        const val OLD_HAS_ITEMS = "Some items are only in the old backup, so it can't be removed yet."
        const val COULD_NOT_SAVE = "That could not be saved. Try again."
        const val COULD_NOT_CONNECT = "Couldn't connect to your Google account. Try again."

        /** P35.16: about what a sign-in that fails takes. */
        const val CONNECT_WAIT_MS = 1_500L

        /** P29.3: a job gone this long after the tap has ended, whether or not it recorded an attempt. */
        const val SETTLE_MS = 10_000L
    }
}

/** P36.18: what waits for the choice on "Photo quality on Drive". */
enum class QualityQuestion {
    /** Drive backup is being turned on: the button is "Continue". */
    TURN_ON,

    /** Drive was on before the choice existed: the button is "Back up now". */
    BACK_UP_NOW,
}

/**
 * P29.3: a row's line from "Back up now" until its run copies or ends. A waiting job says what it waits for: only
 * Drive's job has conditions (a connection, Wi-Fi unless [driveOnMobileData], battery not low).
 */
fun backUpNowLine(kind: DestinationKind, job: NowJob, phone: PhoneConditions, driveOnMobileData: Boolean): String = when (job) {
    NowJob.RUNNING -> "Checking what's new…"
    NowJob.WAITING -> when {
        kind != DestinationKind.DRIVE -> "Starting…"
        phone.batteryLow -> WAITING_FOR_CHARGER
        else -> waitingForNetwork(phone, driveOnMobileData)
    }
    NowJob.NONE -> null
} ?: "Starting…"

/** P36.18: at a low battery a job sends only on the charger ([WorkRules.waitsForCharger]); the open vault's sync goes anyway. */
internal const val WAITING_FOR_CHARGER = "Waiting: the battery is low. Plug in the phone or open Cairn."

internal const val PHONE_FULL = "This phone's storage is full. Free some space, then open Cairn."

private fun waitingForNetwork(phone: PhoneConditions, driveOnMobileData: Boolean): String? = when {
    !phone.connected -> "Waiting for a connection"
    !driveOnMobileData && !phone.unmetered -> "Waiting for Wi-Fi"
    else -> null
}

/**
 * P36.18: why what is left for Drive is not moving: the one thing to say, the first that holds. The phone's battery setting
 * has a card of its own on the page.
 */
internal fun driveReason(problem: Problem?, photos: PhotosForDrive, phone: PhoneConditions, driveOnMobileData: Boolean): String? = when {
    problem != null && !problem.mayPass -> driveProblemLine(problem)
    photos.phoneFull -> PHONE_FULL
    phone.batteryLow -> WAITING_FOR_CHARGER
    else -> waitingForNetwork(phone, driveOnMobileData)
        ?: problem?.let(::driveProblemLine)
        ?: if (photos.waiting > 0) "Open Cairn to get more photos ready" else null
}

private fun driveProblemLine(problem: Problem): String = when (problem) {
    Problem.SIGNED_OUT -> "Sign in to Google again."
    Problem.FULL -> "Your Google Drive is full."
    Problem.UNREACHABLE -> "Google Drive can't be reached. It will try again."
    Problem.FAILED -> "The last backup didn't finish. It will try again."
}

/**
 * P36.18: how Drive stands with the open vault. [ready]: its photos, while copies of them are being made and nothing goes up.
 * [reason]: why nothing moves although something is left ([driveReason]). [lost]: how many of what is left can never go up,
 * since their file is gone from this phone.
 */
data class DriveStanding(val count: DriveCount = DriveCount(0, 0), val ready: PhotosForDrive? = null, val reason: String? = null, val lost: Int = 0)

/**
 * P36.19: [lost] items cannot be backed up, since their file is gone from this phone. Wording approved by Owner 2026-12-24.
 * Shown under the count in the Drive row when there is no other reason to give. Null for none.
 */
internal fun lostFilesLine(lost: Int): String? = when {
    lost <= 0 -> null
    lost == 1 -> "1 item's file is missing on this phone, so it isn't backed up."
    else -> "${grouped(lost)} items' files are missing on this phone, so they aren't backed up."
}

/** 3000 as "3,000". */
internal fun grouped(n: Int): String = n.toString().reversed().chunked(3).joinToString(",").reversed()

/** "312 of 1,240 items on Drive", and with [toGo] " 928 to go." after it, less those that are [lost] and never go. */
internal fun driveCountLine(count: DriveCount, toGo: Boolean, lost: Int = 0): String =
    "${grouped(count.onDrive)} of ${grouped(count.total)} ${if (count.total == 1) "item" else "items"} on Drive" +
        if (toGo && count.left > lost) ". ${grouped(count.left - lost)} to go." else ""

/** While copies are made and nothing goes up. */
internal fun gettingReadyLine(photos: PhotosForDrive): String = "Getting photos ready: ${grouped(photos.ready)} of ${grouped(photos.total)}"

/** P29.3: the last success as a row shows it; "Backed up just now" for the first minute, so a finished run is seen. */
internal fun lastSuccessLine(at: Long, now: Long, items: Int): String =
    (if (now - at in 0 until 60_000L) "Backed up just now" else BackupReminder.lastBackupText(at, now)) +
        " · ${if (items == 1) "1 item" else "${grouped(items)} items"}"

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
 * The line under the Google Drive row (P10.8g). A copy being deleted outranks everything; then a run, by how much is there
 * ([copying]: items on Drive, of all) or how many photos are ready. P36.18: with something left it says how much, and under
 * that why it is not moving; never as if it were done. With nothing left, a problem, then the last success.
 */
fun driveStatusLine(d: DriveDestinationState, now: Long, copying: Pair<Int, Int>?, standing: DriveStanding = DriveStanding()): String {
    val count = standing.count
    val line = when {
        d.deleting -> return "Deleting the backup from Google Drive…"
        copying != null -> return driveCountLine(DriveCount(copying.first, copying.second), toGo = false)
        standing.ready != null -> return gettingReadyLine(standing.ready)
        count.onDrive > 0 && (count.left > 0 || d.lastSuccessAt == 0L) -> driveCountLine(count, toGo = true, standing.lost)
        count.left > 0 -> NOT_YET
        d.lastProblem != null -> return driveProblemLine(d.lastProblem)
        d.lastSuccessAt == 0L -> NOT_YET
        else -> lastSuccessLine(d.lastSuccessAt, now, d.itemsThere)
    }
    return listOfNotNull(line, standing.reason ?: d.lastProblem?.let(::driveProblemLine) ?: lostFilesLine(standing.lost)).joinToString("\n")
}

private const val NOT_YET = "Not backed up yet"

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
 * The line is Drive's when Drive is on and is deleting, has a problem, is running or has something left ([standing]); otherwise the
 * folder's, or Drive's if only Drive is on. [copying] gives (done, total) for a destination whose run is copying.
 */
fun autoBackupRowDetail(state: AutoBackupState, now: Long, copying: (DestinationKind) -> Pair<Int, Int>?): String =
    autoBackupRowDetail(state, now, DriveStanding(), copying)

fun autoBackupRowDetail(state: AutoBackupState, now: Long, standing: DriveStanding, copying: (DestinationKind) -> Pair<Int, Int>?): String {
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
        drive != null && (folder == null || drive.deleting || drive.lastProblem != null || driveCopying != null || standing.ready != null || standing.count.left > 0) ->
            driveStatusLine(drive, now, driveCopying, standing).replace(".\n", ". ").replace("\n", ". ")
        else -> folderStatusLine(folder!!, now, copying(DestinationKind.FOLDER))
    }
    return "$places · ${intervalLabel(state.interval)} · $line"
}

/** P34.7, P35.16: folder backup on a phone that uses the same set id as other phones ([AutoBackupState.sharesSet]; not built yet). */
internal const val FOLDER_AFTER_JOIN =
    "Folder backup isn't available yet on a phone that shares its Google Drive backup with other phones."

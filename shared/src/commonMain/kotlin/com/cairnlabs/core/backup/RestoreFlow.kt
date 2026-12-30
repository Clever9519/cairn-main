package com.cairnlabs.core.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.drive.DriveSetSummary
import com.cairnlabs.core.backup.drive.DriveSets
import com.cairnlabs.core.backup.drive.NetworkPermit
import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.Argon2idCalibrationException
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.InvalidRecoveryPhraseException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.IncompleteBackupException
import com.cairnlabs.core.engine.InsufficientSpaceException
import com.cairnlabs.core.engine.upgrade.RestoreResultV2
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.v2.SetIsBeingDeletedException
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.filesToFetch
import com.cairnlabs.core.engine.v2.joinFromSet
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.sweepTemporaryDirectory
import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.setup.SetupPlatform
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.SecretChoice
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore

/** Where a restore is (P10.2). In order. */
enum class RestoreStep {
    /** What is needed, and the button that opens the file picker. */
    START,

    /** No screen lock on the phone: no vault without one, as in setup (P5.2 decision 1). */
    NEEDS_SCREEN_LOCK,

    /** The picked file is being opened and its header read; or, from Drive, the backups on the account are being found. */
    OPENING,

    /** The Google account holds several backups: the owner picks one (P10.9). */
    CHOOSE_SET,

    /** The provider streams the file through a pipe: offer to copy it onto the phone first. */
    OFFER_COPY,
    COPYING,

    /** From Google Drive: is another phone still using this backup? No default: it must be answered (P35.20). */
    OTHER_PHONES,
    PHRASE,

    /**
     * From Google Drive, after the words: what comes to this phone, nothing for now, only the newest or everything ([RestoreFlow.whatToFetch]); [RestoreFlow.chosen]
     * goes on. Only with the switch for cloud items on ([com.cairnlabs.core.backup.auto.CLOUD_ITEMS]), so no page shows it yet.
     */
    CHOOSE_WHAT,
    CHOOSE_KIND,
    ENTER,
    WARNINGS,
    CONFIRM,
    RESTORING,

    /** The backup is incomplete or damaged: ask before restoring only what can be read. */
    CONSENT,
    FAILED,
}

enum class RestoreError {
    /** The picked file is not a vault backup, or its header is damaged. */
    NOT_A_BACKUP,

    /** A newer version of the app wrote it. */
    NEWER_FORMAT,

    /** The picked file could not be opened or read at all. */
    CANNOT_READ,

    /** Not enough free space to copy the backup onto the phone and restore from it. */
    NO_SPACE_FOR_COPY,
    COPY_FAILED,

    /** The picked folder holds no backup set, or it could not be opened. */
    NO_BACKUP_IN_FOLDER,

    /** The words are not a valid phrase (unknown word or bad checksum): a copying mistake. */
    INVALID_PHRASE,

    /** The words are a valid phrase, but not this backup's. */
    WRONG_PHRASE,
    KEYSTORE_BUSY,
    NOT_ENOUGH_MEMORY,

    /** Not enough free space for the restored vault; [RestoreFlow.neededBytes] and [RestoreFlow.availableBytes] say how much. */
    NO_SPACE,

    /** The backup is damaged in a way no partial restore gets past. */
    DAMAGED,
    FAILED,

    /** The Google account holds no backup set (P10.9). */
    NO_BACKUP_ON_DRIVE,

    /** Google Drive could not be reached, before or during the restore (P10.9). */
    DRIVE_UNREACHABLE,

    /** Signing in to Google failed, or the account needs signing in again (P10.9). */
    DRIVE_SIGN_IN,
}

/** How signing in to Google for a restore from Drive ended (P10.9). */
sealed interface DriveSignIn {
    /** The owner backed out of Google's screens, or did not grant access. */
    data object Cancelled : DriveSignIn

    /** It could not be done (Play services missing or failing, or a grant that names no account). */
    data object Failed : DriveSignIn

    /** Signed in as [account]; [sets] reads the backups on that account through the gate. */
    class Connected(val account: String, val sets: DriveSets) : DriveSignIn
}

/**
 * Restore from a backup on first run (P10.2; docs/OVERNIGHT_PLAN.md decisions
 * 5 to 7), as a state machine the JVM tests drive end to end. The engine does
 * the work ([VaultStoreV2.restoreFromBackup], spec §10).
 *
 * Order: the screen-lock check → pick the file (first, because the picker
 * sends the app to the background, which wipes typed secrets) → its header
 * is read, so a file that is not a backup is refused at once → the twelve
 * words → a new pattern or PIN, either kind, with warnings and a second entry
 * → the restore.
 *
 * **A provider that streams through a pipe** cannot be read with random
 * access. The flow stops at [RestoreStep.OFFER_COPY]; if the owner agrees,
 * the backup is copied into `restore/` under [temp] (`noBackupFilesDir`),
 * with free space checked first, and restored from the copy. The copy is the
 * encrypted backup, never plaintext (rule 6 is not involved). It is deleted
 * when the restore succeeds and when this flow is disposed, and swept at
 * every launch.
 *
 * **An incomplete or damaged backup** stops at [RestoreStep.CONSENT] with
 * nothing written; [agreeToPartial] restores what can be read.
 *
 * Secrets: the [RecoveryPhrase] and the new pattern or PIN, until the restore
 * finishes. Leaving the app before it starts wipes both and returns to the
 * phrase step; the picked file is kept. Restoring over an existing vault is
 * never offered: the engine refuses, and [onAlreadyExists] is told.
 *
 * **From Google Drive** (P10.9): "Restore from Google Drive" opens the
 * restore's [permit] (CLAUDE.md rule 3: the network while the owner restores
 * from Drive on the first-run screen), signs in through [connectDrive] and
 * lists the sets on the account; with several, the owner picks one at
 * [RestoreStep.CHOOSE_SET]. The permit is open only while a Drive request may
 * be made: from the sign-in to the end of the listing, while a chosen set is
 * opened, and during the restore itself. Every way out closes it: success,
 * each failure, Back, "Start over", [dispose]. A piece is downloaded into
 * `restore/drive-piece` (ciphertext; one at a time) and deleted with the rest
 * of `restore/`. A network failure mid-restore stops it as
 * [RestoreError.DRIVE_UNREACHABLE], never as an item left out.
 *
 * **Step 2 of cloud storage** (docs/DESIGN_CLOUD_2.md, part C), with [cloudItems] and from Google Drive only: once the words are right the set's lists are
 * read, and the owner chooses what comes to this phone ([RestoreStep.CHOOSE_WHAT]) before the new PIN. The vault then opens with no file in it yet; what is
 * wanted is written down before there is a vault ([com.cairnlabs.core.backup.set.Wanted]), so whatever stops the rest goes on without the words.
 *
 * Every public call is on the main thread; the file and the restore are
 * touched only through [worker], one task at a time and in order.
 */
class RestoreFlow(
    private val store: VaultStoreV2,
    private val kindStore: UnlockKindStore,
    private val platform: SetupPlatform,
    /** Holds `restore/`, the copy of a backup that could not be read in place. */
    private val temp: VaultFileSystem,
    /** Opens the system file picker; null when the owner cancelled. */
    private val pickFile: (onResult: (PickedBackup?) -> Unit) -> Unit,
    /** Opens the system folder picker (a backup set kept in a folder); null when the owner cancelled. Reads once, keeps no permission. */
    private val pickFolder: ((PickedSet?) -> Unit) -> Unit = { it(null) },
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val calibrate: () -> Argon2idCalibration,
    private val onRestored: (RestoreResultV2) -> Unit,
    private val onAlreadyExists: () -> Unit,
    /** The process's one restore permit (P10.9 decision 1); only this flow opens it. */
    private val permit: NetworkPermit = NetworkPermit(),
    /** Signs in to Google for a restore, then answers on the main thread; no grace, since there is no vault (P10.9). */
    private val connectDrive: ((DriveSignIn) -> Unit) -> Unit = { it(DriveSignIn.Cancelled) },
    /** A restore from Drive succeeded, from [setHex] on [account]; on the worker, before the temp piece is deleted. */
    private val onRestoredFromDrive: (account: String, setHex: String) -> Unit = { _, _ -> },
    /** The platform can sign in to Google: the start screen offers "Restore from Google Drive" (P10.9). */
    val canRestoreFromDrive: Boolean = false,
    /**
     * P34.5: a restore from Drive joined the set [setHex] on [account] (§26.12): the vault keeps backing up into
     * that same set, so it is not "the old backup" [onRestoredFromDrive] marks. [items] is how many the vault now holds,
     * all of them in the set (P35.19). On the worker, after the join.
     */
    private val onJoinedDriveSet: (account: String, setHex: String, items: Int) -> Unit = { _, _, _ -> },
    /** P34.5: this phone's name on the set's Devices page, such as its model. */
    private val deviceName: () -> String = { "Android phone" },
    /**
     * Worker thread: a restore made a vault on this phone, so the Pro trial starts if it never has (P11.1b, plan
     * §3.3). Its argument is the earliest `addedAt` in the restored vault, or null for an empty one: the trial counts
     * from then, not from the restore (P28.1). The restore itself is never held back by Pro. Anything it throws is
     * ignored.
     */
    private val startTrial: (anchorWall: Long?) -> Unit = {},
    /**
     * Worker thread: the wall clock, for the restore's passed timers (P12.3c case 1.6: moved a day ahead inside the
     * restore, so they are on disk with it). 0, as in tests by default, moves none.
     */
    private val now: () -> Long = { 0L },
    /** P12.2 (Owner 2026-12-08): "Capture while locked", turned on once the vault is restored; null (tests) none. */
    private val shortcutControl: com.cairnlabs.core.protection.CameraWhileLockedControl? = null,
    /** Main thread, just before [onRestored]: the owner chose what comes to this phone, so files may still be only in the backup. */
    private val onChoseFiles: () -> Unit = {},
    private val cloudItems: Boolean = com.cairnlabs.core.backup.auto.CLOUD_ITEMS,
) : ChoosesNewSecret {

    var step by mutableStateOf(RestoreStep.START)
        private set

    override val choice = SecretChoice()

    var error by mutableStateOf<RestoreError?>(null)
        private set

    /** 0..1 while [RestoreStep.COPYING]; -1 when the provider did not say how large the file is. */
    var copyProgress by mutableFloatStateOf(0f)
        private set

    /** Items restored so far and in all, while [RestoreStep.RESTORING]; both 0 until the first one. */
    var restoredItems by mutableIntStateOf(0)
        private set
    var totalItems by mutableIntStateOf(0)
        private set

    /** At [RestoreStep.CONSENT]: how many items cannot be restored, and how many would lose only their thumbnail. */
    var unreadableItems by mutableIntStateOf(0)
        private set
    var missingThumbnails by mutableIntStateOf(0)
        private set

    /** True when the picked folder held several backups and the newest was chosen (P10.7h): the screen says so above the phrase. */
    var newestOfSeveral by mutableStateOf(false)
        private set

    /** True while the restore reads from Google Drive (P10.9): OPENING then says it is looking on Drive. */
    var fromDrive by mutableStateOf(false)
        private set

    /** At [RestoreStep.CHOOSE_SET]: the backups on the Google account, newest first. */
    var driveSets by mutableStateOf<List<DriveSetSummary>>(emptyList())
        private set

    /** The Drive backup being restored, from the phrase step on; null on the file and folder paths. */
    var chosenSet by mutableStateOf<DriveSetSummary?>(null)
        private set

    /**
     * P34.5, from Drive only: true for "Replace" (every other phone on the set stops writing to it), false for "Keep
     * both" (this phone joins beside them). Null until the owner answers at [RestoreStep.OTHER_PHONES] (P35.20), and
     * again when another backup is chosen.
     */
    var replaceOthers by mutableStateOf<Boolean?>(null)
        private set

    /** After a join: how many other phones still share the set (0 after Replace). */
    var otherPhones by mutableIntStateOf(0)
        private set

    /** At [RestoreStep.CONSENT]: false if the file itself failed its check (cut off, or bytes changed). */
    var fileVerified by mutableStateOf(true)
        private set

    /** With [RestoreError.NO_SPACE]. */
    var neededBytes by mutableLongStateOf(0L)
        private set
    var availableBytes by mutableLongStateOf(0L)
        private set

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    /** At [RestoreStep.CHOOSE_WHAT]: sizes, dates and what fits, and the choice so far. Null at every other step before it. */
    var whatToFetch by mutableStateOf<NewPhoneChoice?>(null)
        private set

    /** True while [checking] also reads the set's lists for [RestoreStep.CHOOSE_WHAT]: no total is known yet. */
    var readingLists by mutableStateOf(false)
        private set

    /** What [chosen] took; null: everything comes before the vault opens, as without the switch. */
    private var files: ChosenFiles? = null

    /** What is wanted is kept beside the sealed bundle, in the same `noBackupFilesDir` as [temp]. */
    private val bundles = com.cairnlabs.core.backup.set.BackupSetStore(temp)

    private var phrase: RecoveryPhrase? = null
    private var candidate: SecretBytes? = null
    private var picked: PickedBackup? = null
    private var allowPartial = false
    private var hasBackup = false
    private var wantsFolder = false
    private var wantsDrive = false

    /** The Google account a Drive restore signed in with; main thread. */
    private var driveAccount: String? = null

    @kotlin.concurrent.Volatile
    private var disposed = false

    // Worker thread only.
    private var calibration: Argon2idCalibration? = null
    private var calibrationFailed = false
    private var backup: FileSource? = null
    private var setSource: BackupSetSource? = null
    private var drive: DriveSets? = null

    /** Starts Argon2id calibration in the background, so the restore does not stall at the end. */
    fun start() {
        worker {
            try {
                calibration = calibrate()
            } catch (_: Argon2idCalibrationException) {
                calibrationFailed = true
            }
        }
    }

    /** From [RestoreStep.START]: the screen-lock check, then the file picker. */
    fun chooseFile() {
        check(step == RestoreStep.START || step == RestoreStep.NEEDS_SCREEN_LOCK)
        wantsFolder = false
        wantsDrive = false
        if (!platform.isScreenLockSet()) {
            step = RestoreStep.NEEDS_SCREEN_LOCK
            return
        }
        step = RestoreStep.START
        pickFile { file -> if (file != null && !disposed && step == RestoreStep.START) open(file) }
    }

    /** From [RestoreStep.START]: the screen-lock check, then the folder picker (P10.7h). */
    fun chooseFolder() {
        check(step == RestoreStep.START || step == RestoreStep.NEEDS_SCREEN_LOCK)
        wantsFolder = true
        wantsDrive = false
        if (!platform.isScreenLockSet()) {
            step = RestoreStep.NEEDS_SCREEN_LOCK
            return
        }
        step = RestoreStep.START
        pickFolder { folder -> if (folder != null && !disposed && step == RestoreStep.START) openSet(folder) }
    }

    /**
     * From [RestoreStep.START]: the screen-lock check, then the permit opens
     * and Google's sign-in runs (P10.9). A cancel goes back to the start with
     * no message; a failure says so.
     */
    fun chooseDrive() {
        check(step == RestoreStep.START || step == RestoreStep.NEEDS_SCREEN_LOCK)
        wantsFolder = false
        wantsDrive = true
        if (!platform.isScreenLockSet()) {
            step = RestoreStep.NEEDS_SCREEN_LOCK
            return
        }
        step = RestoreStep.START
        error = null
        permit.open()
        connectDrive(::signedIn)
    }

    /** From [RestoreStep.NEEDS_SCREEN_LOCK]: opens what the owner first asked for, a file, a folder or Google Drive. */
    fun chooseAgain() = when {
        wantsDrive -> chooseDrive()
        wantsFolder -> chooseFolder()
        else -> chooseFile()
    }

    /** Main thread: where [chooseDrive]'s sign-in came to. */
    private fun signedIn(result: DriveSignIn) {
        if (result !is DriveSignIn.Connected) {
            permit.close()
            if (result is DriveSignIn.Failed && !disposed && step == RestoreStep.START) refuse(RestoreError.DRIVE_SIGN_IN)
            return
        }
        if (disposed || step != RestoreStep.START) {
            permit.close()
            worker { runCatching { result.sets.close() } }
            return
        }
        error = null
        hasBackup = false
        newestOfSeveral = false
        driveAccount = result.account
        fromDrive = true
        chosenSet = null
        replaceOthers = null
        driveSets = emptyList()
        step = RestoreStep.OPENING
        worker {
            closeBackup()
            drive = result.sets
            val outcome: () -> Unit = try {
                val found = result.sets.list()
                when (found.size) {
                    0 -> {
                        closeBackup()
                        ({ leaveDrive(); refuse(RestoreError.NO_BACKUP_ON_DRIVE) })
                    }
                    1 -> {
                        setSource = result.sets.open(found[0])
                        ({ chosenSet = found[0]; ready() })
                    }
                    else -> ({ choose(found) })
                }
            } catch (e: Exception) {
                closeBackup()
                val problem = driveProblem(e, RestoreError.DRIVE_UNREACHABLE)
                ({ leaveDrive(); refuse(problem) })
            } finally {
                permit.close()
            }
            main(outcome)
        }
    }

    /** Main thread: several sets on the account; the owner picks one. */
    private fun choose(found: List<DriveSetSummary>) {
        if (disposed) {
            worker { cleanUp() }
            return
        }
        driveSets = found
        step = RestoreStep.CHOOSE_SET
    }

    /** At [RestoreStep.CHOOSE_SET]: restore [s]. */
    fun chooseSet(s: DriveSetSummary) {
        check(step == RestoreStep.CHOOSE_SET)
        chosenSet = s
        replaceOthers = null
        step = RestoreStep.OPENING
        permit.open()
        worker {
            val outcome: () -> Unit = try {
                setSource = checkNotNull(drive).open(s)
                ({ ready() })
            } catch (e: Exception) {
                closeBackup()
                val problem = driveProblem(e, RestoreError.DRIVE_UNREACHABLE)
                ({ leaveDrive(); refuse(problem) })
            } finally {
                permit.close()
            }
            main(outcome)
        }
    }

    /** At [RestoreStep.CHOOSE_SET], or [RestoreStep.OTHER_PHONES] with one set: Back. The sets are let go of and the permit closes. */
    fun backToStart() {
        check(step == RestoreStep.CHOOSE_SET || step == RestoreStep.OTHER_PHONES)
        hasBackup = false
        permit.close()
        leaveDrive()
        error = null
        step = RestoreStep.START
        worker { closeBackup() }
    }

    /** Main thread: forgets what the Drive path chose. */
    private fun leaveDrive() {
        fromDrive = false
        driveSets = emptyList()
        chosenSet = null
        driveAccount = null
    }

    /** Which error a Drive failure is: the network, the sign-in, or [otherwise]. */
    private fun driveProblem(e: Exception, otherwise: RestoreError): RestoreError = when ((e as? DestinationException)?.problem) {
        Problem.UNREACHABLE -> RestoreError.DRIVE_UNREACHABLE
        Problem.SIGNED_OUT -> RestoreError.DRIVE_SIGN_IN
        else -> otherwise
    }

    /** Where [chooseFolder] came to: the set is read from the folder, never a file. */
    private fun openSet(folder: PickedSet) {
        error = null
        hasBackup = false
        newestOfSeveral = false
        step = RestoreStep.OPENING
        worker {
            closeBackup()
            val outcome: () -> Unit = try {
                val source = folder.openSource()
                if (source != null && hasHead(source)) {
                    setSource = source
                    val newest = folder.newestOfSeveral
                    ({ newestOfSeveral = newest; ready() })
                } else {
                    ({ refuse(RestoreError.NO_BACKUP_IN_FOLDER) })
                }
            } catch (_: Exception) {
                ({ refuse(RestoreError.NO_BACKUP_IN_FOLDER) })
            }
            main(outcome)
        }
    }

    /** Worker thread. Whether [source] has a head to try; every head opened is closed again. */
    private fun hasHead(source: BackupSetSource): Boolean {
        val heads = source.heads()
        var any = false
        for (head in heads) {
            any = true
            runCatching { (head as? AutoCloseable)?.close() }
        }
        return any
    }

    fun openScreenLockSettings() = platform.openScreenLockSettings()

    private fun open(file: PickedBackup) {
        error = null
        hasBackup = false
        newestOfSeveral = false
        step = RestoreStep.OPENING
        worker {
            closeBackup()
            val outcome: () -> Unit = try {
                val source = file.openRandomAccess()
                if (source == null) {
                    ({ picked = file; step = RestoreStep.OFFER_COPY })
                } else {
                    adopt(source)
                    ({ ready() })
                }
            } catch (e: Exception) {
                val problem = headerProblem(e) ?: RestoreError.CANNOT_READ
                ({ refuse(problem) })
            }
            main(outcome)
        }
    }

    /** At [RestoreStep.OFFER_COPY]: copy the backup onto the phone and go on from the copy. */
    fun copyToPhone() {
        check(step == RestoreStep.OFFER_COPY)
        val file = picked ?: return
        error = null
        copyProgress = if (file.size >= 0) 0f else -1f
        step = RestoreStep.COPYING
        worker {
            val outcome: () -> Unit = try {
                copy(file)
                adopt(temp.openRead(COPY_PATH))
                ({ ready() })
            } catch (e: Exception) {
                closeBackup()
                deleteCopy()
                val problem = when (e) {
                    is NoSpaceForCopy -> RestoreError.NO_SPACE_FOR_COPY
                    else -> headerProblem(e) ?: RestoreError.COPY_FAILED
                }
                ({ refuse(problem) })
            }
            main(outcome)
        }
    }

    /** At [RestoreStep.OFFER_COPY]: no. Back to the start, to pick another file. */
    fun declineCopy() {
        check(step == RestoreStep.OFFER_COPY)
        picked = null
        step = RestoreStep.START
    }

    /** Worker thread. Space first: the copy, and the vault restored from it, must both fit. */
    private fun copy(file: PickedBackup) {
        deleteCopy()
        val size = file.size
        if (size >= 0 && temp.usableSpace() < 2 * size + COPY_MARGIN) throw NoSpaceForCopy()
        temp.createDirectories(VaultPaths.RESTORE)
        var written = 0L
        var lastPercent = -1
        var sinceSpaceCheck = 0L
        file.openStream().use { stream ->
            temp.openWrite(COPY_PATH).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (disposed) throw CopyStopped()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                    sinceSpaceCheck += n
                    if (sinceSpaceCheck >= SPACE_CHECK_EVERY) {
                        sinceSpaceCheck = 0
                        if (temp.usableSpace() < COPY_MARGIN) throw NoSpaceForCopy()
                    }
                    if (size > 0) {
                        val percent = (written * 100 / size).coerceAtMost(100).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            main { if (step == RestoreStep.COPYING) copyProgress = percent / 100f }
                        }
                    }
                }
                out.sync()
            }
        }
        // A provider that did not give a size: the restored vault must still fit beside the copy.
        if (size < 0 && temp.usableSpace() < written + COPY_MARGIN) throw NoSpaceForCopy()
    }

    /** Worker thread. Takes [source] as the backup if its header reads; closes it and throws if not. */
    private fun adopt(source: FileSource) {
        try {
            com.cairnlabs.core.engine.upgrade.AnyBackup.checkHeader(source)
        } catch (e: Exception) {
            runCatching { source.close() }
            throw e
        }
        backup = source
    }

    private fun headerProblem(e: Exception): RestoreError? = when (e) {
        is UnsupportedFormatVersionException -> RestoreError.NEWER_FORMAT
        is VaultTamperedException -> RestoreError.NOT_A_BACKUP
        else -> null
    }

    private fun ready() {
        picked = null
        if (disposed) {
            worker { cleanUp() }
            return
        }
        hasBackup = true
        error = null
        step = if (chosenSet != null) RestoreStep.OTHER_PHONES else RestoreStep.PHRASE
    }

    private fun refuse(problem: RestoreError) {
        picked = null
        hasBackup = false
        newestOfSeveral = false
        error = problem
        step = RestoreStep.START
    }

    /**
     * True while the words are checked against the backup (P21.30): the step stays [RestoreStep.PHRASE], the entry
     * shows "Checking…" and takes no input.
     */
    var checking by mutableStateOf(false)
        private set

    /** Bumped on the main thread by whatever drops a check under way, so its late result is ignored. */
    @kotlin.concurrent.Volatile
    private var checkRun = 0

    /**
     * The twelve words from the keypad, as wordlist strings. Checked first against the phrase's own checksum, then
     * on the worker against the backup (P21.30): words that certainly do not open it stop at this step, before a new
     * pattern or PIN is asked for. Anything the check cannot be sure of goes on, and the restore decides as before.
     * From Google Drive, the set's `keys`, or an older app's head, are downloaded for the check, with the permit open only meanwhile.
     */
    fun phraseEntered(words: List<String>) {
        if (checking) return
        check(step == RestoreStep.PHRASE)
        val parsed = try {
            RecoveryPhrase.fromWords(words)
        } catch (_: InvalidRecoveryPhraseException) {
            error = RestoreError.INVALID_PHRASE
            return
        }
        error = null
        checking = true
        val run = ++checkRun
        val viaDrive = fromDrive
        val chosen = chosenSet
        val account = driveAccount?.takeIf { cloudItems && viaDrive }
        readingLists = account != null
        worker {
            // The worker owns [parsed] until the result is back on the main thread.
            val checked = try {
                val set = setSource
                val source = backup
                when {
                    run != checkRun || disposed -> Checked(wrong = false)
                    set != null -> {
                        val sets = drive
                        if (viaDrive) permit.open()
                        if (viaDrive && sets != null && chosen != null) {
                            if (account != null) readLists(sets.syncStore(chosen), set, chosen, account, parsed)
                            else Checked(com.cairnlabs.core.engine.v2.drivePhraseIsWrong(sets.syncStore(chosen), set, setIdOf(chosen), parsed))
                        } else {
                            Checked(com.cairnlabs.core.engine.v2.backupSetPhraseIsWrong(set, parsed))
                        }
                    }
                    source != null -> Checked(com.cairnlabs.core.engine.upgrade.AnyBackup.phraseIsWrong(source, parsed))
                    else -> Checked(wrong = false)
                }
            } catch (_: Exception) {
                Checked(wrong = false) // not certain: the restore decides
            } finally {
                if (viaDrive) permit.close()
            }
            main { phraseChecked(run, parsed, checked) }
        }
    }

    /** What a look at the words said. [there]: what the set holds, where that was read too; [problem]: it could not be, though the words may be right. */
    private class Checked(val wrong: Boolean, val there: BackupContents? = null, val problem: RestoreError? = null)

    /** Worker thread, the permit open. Opens the set with [words] once, for both questions: whether they are its words, and what it holds. */
    private fun readLists(store: com.cairnlabs.core.sync.SyncStore, set: BackupSetSource, chosen: DriveSetSummary, account: String, words: RecoveryPhrase): Checked = try {
        com.cairnlabs.core.engine.v2.joinSourceFor(store, set, setIdOf(chosen), words).use { source ->
            Checked(wrong = false, there = com.cairnlabs.core.engine.v2.whatTheSetHolds(store, source, account, now))
        }
    } catch (_: SetIsBeingDeletedException) {
        // Another phone is about to delete it, so nothing may be left for later: no choice, and every file comes before the vault opens.
        Checked(wrong = false)
    } catch (_: WrongCredentialException) {
        Checked(wrong = true)
    } catch (e: DestinationException) {
        Checked(wrong = false, problem = driveProblem(e, RestoreError.FAILED))
    } catch (_: UnsupportedFormatVersionException) {
        Checked(wrong = false, problem = RestoreError.NEWER_FORMAT)
    } catch (_: VaultTamperedException) {
        Checked(wrong = false, problem = RestoreError.DAMAGED)
    } catch (_: Exception) {
        Checked(wrong = false, problem = RestoreError.FAILED)
    }

    private fun phraseChecked(run: Int, parsed: RecoveryPhrase, checked: Checked) {
        if (run != checkRun || disposed) {
            parsed.close() // cancelled, left or backgrounded meanwhile
            return
        }
        checking = false
        readingLists = false
        if (checked.wrong) {
            parsed.close()
            error = RestoreError.WRONG_PHRASE
            return
        }
        if (checked.problem != null) {
            parsed.close()
            fail(checked.problem)
            return
        }
        phrase?.close()
        phrase = parsed
        if (checked.there != null) return askWhat(checked.there)
        // P27.2 (S13): the PIN pad first, as in setup; "Use a pattern instead" switches. CHOOSE_KIND is never entered.
        choice.kind = UnlockKind.PIN
        step = RestoreStep.ENTER
    }

    private fun askWhat(there: BackupContents) {
        val phone = store.fsForRepair
        val ask = NewPhoneChoice(there, free = phone.usableSpace(), total = phone.totalSpace(), now = now())
        if (!ask.previewsFit) {
            wipe()
            neededBytes = ask.neededForAnything
            availableBytes = ask.free
            fail(RestoreError.NO_SPACE)
            return
        }
        files = null
        whatToFetch = ask
        step = RestoreStep.CHOOSE_WHAT
    }

    /** At [RestoreStep.CHOOSE_WHAT]: what [whatToFetch] says now, then the new PIN or pattern. Nothing while that does not fit. */
    fun chosen() {
        check(step == RestoreStep.CHOOSE_WHAT)
        val ask = whatToFetch ?: return
        if (ask.state == WhatState.DOES_NOT_FIT) return
        files = ask.chosen()
        choice.kind = UnlockKind.PIN
        step = RestoreStep.ENTER
    }

    private fun setIdOf(set: DriveSetSummary) = ObjectId.of(ByteArray(16) { i -> set.hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })

    /** Drops a check under way: its result, when it comes, is ignored and its words closed. */
    private fun dropCheck() {
        if (!checking) return
        checkRun++
        checking = false
        readingLists = false
        // A Drive download for the check then fails at its next request; the restore would open the permit again.
        if (fromDrive) permit.close()
    }

    override fun choose(kind: UnlockKind) {
        check(step == RestoreStep.CHOOSE_KIND || step == RestoreStep.ENTER)
        choice.kind = kind
        step = RestoreStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != RestoreStep.ENTER) {
            secret.close()
            return
        }
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = RestoreStep.WARNINGS
            SecretChoice.Entered.CONFIRM -> step = RestoreStep.CONFIRM
        }
    }

    override val warned: Boolean get() = step == RestoreStep.WARNINGS

    override fun useAnyway() {
        check(step == RestoreStep.WARNINGS)
        step = RestoreStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == RestoreStep.WARNINGS)
        choice.drop()
        step = RestoreStep.ENTER
    }

    override fun confirmed(secret: SecretBytes) {
        if (step != RestoreStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        restore(partial = false)
    }

    override fun startOver() {
        // Nothing reaches Drive between the steps; the permit is closed here all the same (P10.9).
        permit.close()
        choice.drop()
        choice.kind = UnlockKind.PIN
        step = RestoreStep.ENTER
    }

    /** At [RestoreStep.OTHER_PHONES]: Replace or Keep both, then the twelve words. */
    fun chooseReplaceOthers(replace: Boolean) {
        check(step == RestoreStep.OTHER_PHONES)
        replaceOthers = replace
        step = RestoreStep.PHRASE
    }

    /** At [RestoreStep.CONSENT]: restore what can be read and leave the rest out. */
    fun agreeToPartial() {
        check(step == RestoreStep.CONSENT)
        restore(partial = true)
    }

    /**
     * After a failure that can be retried. A restore from Drive cut off by the
     * network or the sign-in starts over from the twelve words, with the same
     * set chosen (P10.9 decision 5).
     */
    fun retry() {
        check(step == RestoreStep.FAILED && canRetry)
        if (error == RestoreError.DRIVE_UNREACHABLE || error == RestoreError.DRIVE_SIGN_IN) {
            wipe()
            error = null
            step = RestoreStep.PHRASE
            return
        }
        restore(allowPartial)
    }

    /** True at [RestoreStep.FAILED] when trying again could work without picking another file. */
    val canRetry: Boolean
        get() = when (error) {
            RestoreError.DRIVE_UNREACHABLE, RestoreError.DRIVE_SIGN_IN -> hasBackup && fromDrive
            else -> error != RestoreError.DAMAGED && error != RestoreError.NEWER_FORMAT && candidate != null && phrase != null
        }

    /**
     * The system Back (F22): the on-screen Back, "Choose another file", "Start over" or "Try another" of this step,
     * else the step before. False where Back leaves the restore (the screen's Back or Cancel); the caller then does
     * what that does. Nothing while a backup is opened, copied or restored.
     */
    fun back(): Boolean {
        when (step) {
            RestoreStep.PHRASE -> {
                dropCheck()
                if (chosenSet == null) return false
                error = null
                step = RestoreStep.OTHER_PHONES
            }
            RestoreStep.OTHER_PHONES -> if (driveSets.size > 1) {
                // Still signed in: another backup can be picked.
                hasBackup = false
                chosenSet = null
                step = RestoreStep.CHOOSE_SET
            } else {
                backToStart()
            }
            RestoreStep.START, RestoreStep.NEEDS_SCREEN_LOCK, RestoreStep.CONSENT, RestoreStep.FAILED -> return false
            RestoreStep.CHOOSE_SET -> backToStart()
            RestoreStep.OFFER_COPY -> declineCopy()
            RestoreStep.CHOOSE_WHAT, RestoreStep.CHOOSE_KIND, RestoreStep.ENTER -> {
                // The typed words left with their screen: they are typed again.
                wipe()
                error = null
                step = RestoreStep.PHRASE
            }
            RestoreStep.CONFIRM -> startOver()
            RestoreStep.WARNINGS -> tryAnother()
            RestoreStep.OPENING, RestoreStep.COPYING, RestoreStep.RESTORING -> Unit
        }
        return true
    }

    fun onBackground() {
        if (step == RestoreStep.RESTORING || step == RestoreStep.COPYING || step == RestoreStep.OPENING) return
        if (checking) {
            dropCheck()
            error = null
            return
        }
        if (phrase == null && candidate == null && !choice.hasFirst) return
        wipe()
        error = null
        step = if (hasBackup) RestoreStep.PHRASE else RestoreStep.START
    }

    /** The screen is leaving: wipe the secrets, close the file and delete the copy. */
    fun dispose() {
        disposed = true
        dropCheck()
        // A restore from Drive still running then fails at its next request, and cleans up.
        permit.close()
        if (step == RestoreStep.RESTORING) return // the restore finishes and cleans up itself
        wipe()
        worker { cleanUp() }
    }

    private fun restore(partial: Boolean) {
        val secret = candidate ?: return
        val p = phrase ?: return
        allowPartial = partial
        error = null
        restoredItems = 0
        totalItems = 0
        step = RestoreStep.RESTORING
        val kind = choice.kind
        val viaDrive = fromDrive
        val account = driveAccount
        val chosen = chosenSet
        val setHex = chosen?.hex
        // Always answered by now; unanswered would stop no other phone.
        val replace = replaceOthers ?: false
        val wanted = files
        if (viaDrive) permit.open()
        worker {
            val outcome: () -> Unit = try {
                val parameters = calibration?.parameters
                val source = backup
                val set = setSource
                if (parameters == null) {
                    val e = if (calibrationFailed) RestoreError.NOT_ENOUGH_MEMORY else RestoreError.FAILED
                    ({ fail(e) })
                } else if (source == null && set == null) {
                    ({ fail(RestoreError.CANNOT_READ) })
                } else {
                    val hardware = platform.hardwareSecret()
                    val progress: (Int, Int) -> Unit = { done, total ->
                        main {
                            restoredItems = done
                            totalItems = total
                        }
                    }
                    val postponeAt = now().takeIf { it > 0L }
                    val sets = drive
                    var joined = false
                    fun beside(vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2) {
                        runCatching { kindStore.write(kind) }
                        runCatching { startTrial(vault.items.minOfOrNull { it.addedAt }?.takeIf { it > 0 }) }
                    }
                    val result = secret.use {
                        if (set != null && viaDrive && sets != null && chosen != null) {
                            // P34.5, §26.12: a Drive set is joined, not copied into a new vault and set.
                            val syncStore = sets.syncStore(chosen)
                            val setId = setIdOf(chosen)
                            val made = com.cairnlabs.core.engine.v2.joinSourceFor(syncStore, set, setId, p).use { source ->
                                val at = now()
                                store.joinFromSet(
                                    syncStore, source, p, it, hardware, parameters,
                                    SyncDevice(deviceName().take(DEVICE_NAME_MAX), SyncDevice.ANDROID, at, at),
                                    replace = replace, now = now,
                                    asList = if (wanted == null || account == null) null else com.cairnlabs.core.engine.v2.JoinAsList(account) { index ->
                                        val names = index.filesToFetch(setId, account, chosen = wanted::has)
                                        bundles.writeWanted(com.cairnlabs.core.backup.set.Wanted(setId, com.cairnlabs.core.backup.set.LockedLists.tagOf(account), names))
                                    },
                                    // Before the other phones are removed, which needs the network: closed there, the app finds all of this at its next start and goes on.
                                    inPlace = { vault ->
                                        beside(vault)
                                        if (account != null && setHex != null) runCatching { onJoinedDriveSet(account, setHex, vault.manifest.items.size) }
                                    },
                                )
                            }
                            joined = true
                            val others = made.second.devices.count { d -> !d.revoked && !d.isThisPhone }
                            main { otherPhones = others }
                            RestoreResultV2(made.first, made.second.leftOutIds, emptyList(), notAllRead = !made.second.allRead).also { r -> r.otherPhoneStays = made.second.notRemoved }
                        } else if (set != null) {
                            // A set never asks for consent: a piece it lacks is left out and reported (§24.7).
                            val made = store.restoreFromSet(set, p, it, hardware, parameters, progress, postponeTimersAt = postponeAt)
                            RestoreResultV2(
                                made.vault, made.leftOutIds, emptyList(),
                                postponedTimers = made.postponedTimers, backupCreatedAt = made.backupCreatedAt,
                            )
                        } else {
                            com.cairnlabs.core.engine.upgrade.AnyBackup.restore(
                                store, source!!, p, it, hardware, parameters, partial, onProgress = progress,
                                postponeTimersAt = postponeAt,
                            )
                        }
                    }
                    if (!joined) {
                        beside(result.vault)
                        if (viaDrive && account != null && setHex != null) runCatching { onRestoredFromDrive(account, setHex) }
                    }
                    cleanUp()
                    ({ succeed(result) })
                }
            } catch (_: WrongCredentialException) {
                ({ wrongPhrase() })
            } catch (e: IncompleteBackupException) {
                val items = e.missingItems.size + e.damagedItems.size
                val thumbnails = e.missingThumbnails.size
                val verified = e.trailerVerified
                ({ needsConsent(items, thumbnails, verified) })
            } catch (e: InsufficientSpaceException) {
                val needed = e.neededBytes
                val available = e.availableBytes
                ({ neededBytes = needed; availableBytes = available; fail(RestoreError.NO_SPACE) })
            } catch (_: VaultAlreadyExistsException) {
                cleanUp()
                ({ wipe(); com.cairnlabs.core.protection.captureWhileLockedOnByDefault(shortcutControl); onAlreadyExists() })
            } catch (_: UnsupportedFormatVersionException) {
                ({ fail(RestoreError.NEWER_FORMAT) })
            } catch (_: VaultTamperedException) {
                ({ fail(RestoreError.DAMAGED) })
            } catch (_: HardwareSecretTemporarilyUnavailableException) {
                ({ fail(RestoreError.KEYSTORE_BUSY) })
            } catch (e: DestinationException) {
                // Drive could not give a piece: the restore stops; the item is not left out (P10.9).
                val problem = driveProblem(e, RestoreError.FAILED)
                ({ fail(problem) })
            } catch (_: SetIsBeingDeletedException) {
                // Since the choice another phone began to delete the set. "Try again" brings every file first ([readLists]).
                ({ files = null; fail(RestoreError.FAILED) })
            } catch (_: Exception) {
                ({ fail(RestoreError.FAILED) })
            } finally {
                if (viaDrive) permit.close()
                // No vault came of it, so nothing is wanted.
                if (wanted != null && !store.exists()) runCatching { bundles.dropWanted() }
            }
            main(outcome)
        }
    }

    private fun succeed(result: RestoreResultV2) {
        val chose = files != null
        wipe()
        if (chose) onChoseFiles()
        com.cairnlabs.core.protection.captureWhileLockedOnByDefault(shortcutControl)
        onRestored(result)
    }

    private fun wrongPhrase() {
        wipe()
        if (disposed) return worker { cleanUp() }
        error = RestoreError.WRONG_PHRASE
        step = RestoreStep.PHRASE
    }

    private fun needsConsent(items: Int, thumbnails: Int, verified: Boolean) {
        unreadableItems = items
        missingThumbnails = thumbnails
        fileVerified = verified
        step = RestoreStep.CONSENT
        if (disposed) leave()
    }

    private fun fail(e: RestoreError) {
        error = e
        step = RestoreStep.FAILED
        if (disposed) leave()
    }

    /** The screen left while the restore ran, and it did not succeed: nothing more will be asked. */
    private fun leave() {
        wipe()
        worker { cleanUp() }
    }

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
        phrase?.close()
        phrase = null
        whatToFetch = null
        files = null
    }

    /** Worker thread. */
    private fun closeBackup() {
        runCatching { backup?.close() }
        runCatching { drive?.close() }
        setSource = null
        backup = null
        drive = null
    }

    /** Worker thread. */
    private fun deleteCopy() {
        runCatching { sweepTemporaryDirectory(temp, VaultPaths.RESTORE) }
    }

    /** Worker thread: the file is closed and the copy, if one was made, deleted. */
    private fun cleanUp() {
        permit.close()
        closeBackup()
        deleteCopy()
    }

    private class NoSpaceForCopy : Exception("no space for the copy")
    private class CopyStopped : Exception("stopped")

    companion object {
        /** The copy of a backup that could not be read where it was picked. */
        const val COPY_PATH = "${VaultPaths.RESTORE}/backup.vault"

        /** Free space left alone when a backup is copied onto the phone. */
        const val COPY_MARGIN = 64L * 1024 * 1024

        private const val SPACE_CHECK_EVERY = 8L * 1024 * 1024
    }
}

/** P34.5: the longest device name a join writes, in characters. */
private const val DEVICE_NAME_MAX = 40

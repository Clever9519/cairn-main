package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.BundleBehind
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.session.BackgroundTime
import kotlinx.cinterop.ExperimentalForeignApi
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_time
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

/**
 * Automatic backup to a folder on iPhone (P33.14a), made once at launch by `IosStartup`: the sealed set ([sets]), its
 * state, and the runs ([runner], and Drive's [driveRunner] since build 22). As Android's `App`, without iCloud.
 *
 * - [beforeLock]: the set is sealed with the keys still open (rule 5: it never waits and never fails the lock), written on
 *   the vault's worker, and then the run is asked for.
 * - A run copies ciphertext on a queue of its own and needs no key.
 * - An erase (duress, auto-wipe, or one finished at launch) calls `sets.forget()`, which stops the run and deletes the
 *   set, the state and with it the folder's saved permission.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
internal class IosBackups(
    files: VaultFileSystem,
    noBackup: VaultFileSystem,
    backgroundTime: BackgroundTime,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** The phone is locked: another app's folder may refuse for that reason alone. Any thread. */
    private val phoneLocked: () -> Boolean,
    keychain: com.cairnlabs.core.crypto.KeychainStore,
) {
    val states = AutoBackupStateStore(noBackup)
    private val bundles = BackupSetStore(noBackup)
    private val pieces = LocalPieces(files)
    private val queue = dispatch_queue_create("backup", null)

    /** The folder the run under way writes to. */
    @kotlin.concurrent.Volatile
    private var writing: IosFolderDestination? = null

    /**
     * Low battery (Owner 2026-12-24, both phones): the runs and the open vault's sync that the app starts by itself wait
     * here, and go once the phone is charging or the battery is fine again. Main thread.
     */
    val power: PowerWait = IosPowerMonitor.powerWait(main)

    val runner: IosBackupRunner = IosBackupRunner(
        states = states,
        headHere = { bundles.read()?.headGeneration },
        copy = ::copy,
        interrupt = { writing?.interrupt() },
        queue = { block -> dispatch_async(queue, block) },
        post = main,
        later = { ms, block -> dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block) },
        backgroundTime = backgroundTime,
        plan = ::askIphone,
        clock = ::now,
        batteryLow = power::isLow,
        waitForPower = { then -> power.until(WAIT_FOLDER, then) },
        mayRun = { inBackgroundTime -> turn.mayRun(inBackgroundTime) },
    )

    // ---- Google Drive (build 22, P33.14b) ----

    /** Drive's own queue: a slow upload never holds up the folder's copy or the vault. */
    private val driveQueue = dispatch_queue_create("drive", null)

    /** Rule 5: Google's screens under the 180 s grace; the host sets it. Returns the release. */
    @kotlin.concurrent.Volatile
    var grace: () -> (() -> Unit) = { {} }

    val auth = com.cairnlabs.core.backup.drive.IosDriveAuth(
        keychain = keychain,
        worker = { block -> dispatch_async(driveQueue, block) },
        main = main,
        grace = { grace() },
    )

    val network = com.cairnlabs.core.backup.drive.net.IosNetworkWatch()

    /** Rule 3: the only way out, and only while Drive backup is on, to Google's Drive address. */
    private val driveHttp = com.cairnlabs.core.backup.drive.DriveHttp(com.cairnlabs.core.backup.drive.net.IosDriveTransport()) {
        runCatching { states.read().drive != null }.getOrDefault(false)
    }

    private fun outboxUnsent(): Boolean = runCatching { bundles.readOutbox()?.sent == false }.getOrDefault(false)

    val driveRunner: IosBackupRunner = IosBackupRunner(
        states = states,
        headHere = { bundles.read()?.headGeneration },
        copy = ::copyToDrive,
        interrupt = {},
        queue = { block -> dispatch_async(driveQueue, block) },
        post = main,
        later = { ms, block -> dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block) },
        backgroundTime = backgroundTime,
        plan = ::askIphoneForDrive,
        clock = ::now,
        dueNow = { state, at -> driveRunDue(state, outboxUnsent(), at) },
        nextAt = { state, at -> nextDriveRunAt(state, outboxUnsent(), at) },
        batteryLow = power::isLow,
        waitForPower = { then -> power.until(WAIT_DRIVE, then) },
    )

    fun driveClient(account: String): com.cairnlabs.core.backup.drive.DriveClient =
        com.cairnlabs.core.backup.drive.DriveClient(driveHttp, auth.tokens(account), sleep = { ms -> platform.posix.usleep((ms * 1000).toUInt()) }, random = { kotlin.random.Random.nextDouble() })

    private fun pendingOf(account: String): PendingUpload? = runCatching { states.read().drive?.takeIf { it.account == account }?.pending }.getOrNull()

    /** Through the store's update, never a stale snapshot, as on Android. */
    private fun keepPending(account: String, pending: PendingUpload?) {
        states.update { current ->
            val drive = current.drive
            if (drive != null && drive.account == account) current.copy(drive = drive.copy(pending = pending)) else current
        }
    }

    /**
     * A restore's view of [account]'s sets (P10.9 on iPhone), through the restore's gate: a request goes out only while
     * Drive backup is on or the restore's [permit] is open (rule 3). Pieces wait in [temp] at [dir], one at a time.
     */
    fun restoreSets(account: String, permit: com.cairnlabs.core.backup.drive.NetworkPermit, temp: VaultFileSystem, dir: String): com.cairnlabs.core.backup.drive.DriveSets {
        val gate = com.cairnlabs.core.backup.drive.restoreGate(
            com.cairnlabs.core.backup.drive.net.IosDriveTransport(),
            driveBackupOn = { runCatching { states.read().drive != null }.getOrDefault(false) },
            permit = permit,
        )
        val sleep: (Long) -> Unit = { ms -> platform.posix.usleep((ms * 1000).toUInt()) }
        val client = com.cairnlabs.core.backup.drive.DriveClient(gate, auth.tokens(account), sleep, random = { kotlin.random.Random.nextDouble() })
        return com.cairnlabs.core.backup.drive.DriveSets(client, temp, dir, sleep)
    }

    fun driveStore(account: String, setHex: String, stop: () -> Boolean): com.cairnlabs.core.backup.drive.DriveSyncStore =
        com.cairnlabs.core.backup.drive.DriveSyncStore(driveClient(account), setHex, resume = { pendingOf(account) }, saveResume = { keepPending(account, it) }, stop = stop)

    /** One Drive run, on [driveQueue]: as Android's worker, with no key. Wi-Fi only unless the owner allowed mobile data. */
    private fun copyToDrive(stop: () -> Boolean): RunOutcome {
        val state = states.read()
        val drive = state.drive ?: return RunOutcome.NOTHING
        val net = network.conditions()
        if (!net.connected || (!state.driveOnMobileData && !net.unmetered && !drive.deleting)) return RunOutcome.NOTHING
        val run = BackupRun(
            kind = DestinationKind.DRIVE,
            bundles = bundles,
            states = states,
            open = { now, setId, halt ->
                now.drive?.account?.takeIf { it.isNotEmpty() }?.let { account ->
                    com.cairnlabs.core.backup.drive.DriveDestination(
                        client = driveClient(account),
                        setHex = BackupSetV1.folderName(setId),
                        resume = { pendingOf(account) },
                        saveResume = { keepPending(account, it) },
                        stop = halt,
                    )
                }
            },
            pieces = pieces::open,
            openSet = { now, setId, halt -> now.drive?.account?.takeIf { it.isNotEmpty() }?.let { driveStore(it, BackupSetV1.folderName(setId), halt) } },
            now = ::now,
        )
        val outcome = run.run(stop) { _, _ -> }
        if (outcome == RunOutcome.DONE && drive.deleting) {
            run.accountToRevoke?.let { auth.revoke(it) }
            if (runCatching { states.read().drive == null }.getOrDefault(false)) driveRunner.cancel()
        }
        return outcome
    }

    val sets: BackupSets = iphoneBackupSets(
        store = bundles,
        states = states,
        clock = ::now,
        beforeForget = {
            runner.cancel()
            driveRunner.cancel()
            // A run ending just now may write its state back after the forget: looked at again once it has ended. A state with
            // Google Drive in it is kept for the vault itself (keepJoinedDrive).
            dispatch_async(queue) {
                runCatching { if (bundles.read() == null && states.read().drive == null) bundles.forget() }
            }
        },
    )

    init {
        BundleBehind.check = sets::bundleIsBehind
    }

    private fun copy(stop: () -> Boolean): RunOutcome {
        var gaveUp = false
        val stopped = { gaveUp || stop() }
        try {
            return BackupRun(
                kind = DestinationKind.FOLDER,
                bundles = bundles,
                states = states,
                open = { state, setId, _ ->
                    state.folder?.let { f ->
                        IosFolderDestination(f.treeUri, BackupSetV1.folderName(setId), stopped, phoneLocked) { gaveUp = true }.also { writing = it }
                    }
                },
                pieces = pieces::open,
                now = ::now,
            ).run(stopped) { _, _ -> }
        } finally {
            writing?.close()
            writing = null
        }
    }

    // ---- The lock (LockManager's hooks) ----

    /** The vault that is open now; the host sets it. Main thread. */
    var openNow: () -> UnlockedVaultV2? = { null }

    /**
     * The folder's copy never goes while another vault is open, nor right after it locked. Google Drive cannot be on here; where it can (claude/ios-sync), a run
     * needs the open vault's own pass (`DriveDoor`), which is the same rule and stricter, so [driveRunner] does not get this one too.
     */
    private val turn = BackupTurn(openNow = { openNow() }, owns = { sets.owns(it) })

    /** Main thread, as a vault opens, before the lock manager has it and so before anything of it shows: the folder's copy under way stops. */
    fun folderMakesWay() = runner.vaultOpened()

    /** Main thread, keys still open. */
    fun beforeLock(vault: UnlockedVaultV2) {
        turn.locking(vault)
        val write = sets.sealAtLock(vault)
        worker {
            if (write != null) runCatching(write)
            runCatching { sets.locked(vault) }
            // Before the lock's own time is given back, so there is no moment without any.
            runner.ifDue()
            driveRunner.ifDue()
        }
    }

    /** Worker thread. */
    fun afterUnlock(vault: UnlockedVaultV2) {
        runCatching { sets.afterUnlock(vault) }
        readStanding(vault)
        runner.ifDue()
        driveRunner.ifDue()
    }

    // ---- What the cards may say (Android's SetStanding) ----

    /** An area's standing with the set. Weakly held: no locked vault is kept from here. */
    private class Standing(vault: UnlockedVaultV2, val status: SetStatus) {
        private val ref = WeakReference(vault)
        fun isFor(vault: UnlockedVaultV2) = ref.get() === vault
    }

    @kotlin.concurrent.Volatile
    private var standing: Standing? = null

    /** The grid reads its card again when the answer is known. Main thread. */
    var onStanding: (() -> Unit)? = null

    /** Worker thread: it verifies the set. After an unlock, and after the folder was turned on or off. */
    fun readStanding(vault: UnlockedVaultV2) {
        val status = runCatching { sets.status(vault) }.getOrNull() ?: return
        if (vault.isLocked) return
        standing = Standing(vault, status)
        main { onStanding?.invoke() }
    }

    private fun statusOf(vault: UnlockedVaultV2): SetStatus? = standing?.takeIf { it.isFor(vault) }?.status

    /** 0 unless the set is this area's, so a decoy says nothing of another vault's backup (T5). A few-byte file. */
    fun lastSuccessAt(vault: UnlockedVaultV2): Long =
        if (statusOf(vault) != SetStatus.OWNED) 0L else runCatching { states.read().lastSuccessAt }.getOrDefault(0L)

    /** P33.22, for Get Started: automatic backup to a folder is on, and it is this area's. False for any other. */
    fun folderOn(vault: UnlockedVaultV2): Boolean =
        statusOf(vault) == SetStatus.OWNED && runCatching { states.read().folder != null }.getOrDefault(false)

    fun trouble(vault: UnlockedVaultV2): BackupTrouble? =
        runCatching { autoBackupTroubleFor(statusOf(vault), { states.read() }, now()) }.getOrNull()

    // ---- iPhone's own background time ----

    /** The name Info.plist allows. Read from there: signing for a test phone changes the app's own id, not this. */
    private val taskName: String? = (NSBundle.mainBundle.objectForInfoDictionaryKey("BGTaskSchedulerPermittedIdentifiers") as? List<*>)
        ?.filterIsInstance<String>()?.firstOrNull { it.endsWith(".backup") }

    /** Drive's background time (build 22): its own name, since it needs a network and the folder's does not. */
    private val driveTaskName: String? = (NSBundle.mainBundle.objectForInfoDictionaryKey("BGTaskSchedulerPermittedIdentifiers") as? List<*>)
        ?.filterIsInstance<String>()?.firstOrNull { it.endsWith(".drive") }

    /** Before `didFinishLaunching` returns, once: iOS ends an app that registers later, or under a name it does not allow. */
    fun register() {
        taskName?.let { name ->
            BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(name, usingQueue = dispatch_get_main_queue()) { task ->
                if (task != null) {
                    val expired = runner.inBackground { done -> task.setTaskCompletedWithSuccess(done) }
                    task.expirationHandler = { main(expired) }
                }
            }
        }
        driveTaskName?.let { name ->
            BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(name, usingQueue = dispatch_get_main_queue()) { task ->
                if (task != null) {
                    val expired = driveRunner.inBackground { done -> task.setTaskCompletedWithSuccess(done) }
                    task.expirationHandler = { main(expired) }
                }
            }
        }
    }

    /** As [askIphone], with a network required: Wi-Fi or mobile data is then decided by the run itself. */
    private fun askIphoneForDrive(at: Long?) {
        val name = driveTaskName ?: return
        if (at == null) {
            BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(name)
            return
        }
        val request = BGProcessingTaskRequest(identifier = name)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSince1970(at / 1000.0)
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
    }

    /** Any thread. No network, and no charger asked for: iPhone picks the moment. A refusal is not an error. */
    private fun askIphone(at: Long?) {
        val name = taskName ?: return
        if (at == null) {
            BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(name)
            return
        }
        val request = BGProcessingTaskRequest(identifier = name)
        request.requiresNetworkConnectivity = false
        request.requiresExternalPower = false
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSince1970(at / 1000.0)
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
    }

    companion object {
        /** [power]'s names for what waits. */
        const val WAIT_FOLDER = "folder"
        const val WAIT_DRIVE = "drive"
        const val WAIT_SYNC = "sync"

        fun now(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
    }
}

/**
 * [AutoBackupPlatform] on iPhone: Apple's folder picker, the folder's bookmark and [IosBackups.runner]; Google Drive
 * (build 22, P33.14b) through [IosBackups.auth] and [IosBackups.driveRunner].
 *
 * @param pick opens the folder picker on top of the app, so it needs no grace (rule 5 on iPhone); null when nothing was
 * picked or the vault locked meanwhile. Main thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosAutoBackup(
    private val backups: IosBackups,
    private val pick: (onPicked: (NSURL?) -> Unit) -> Unit,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val isLocked: () -> Boolean,
) : AutoBackupPlatform {

    /** Build 23 (parked): the next choice is the app's iCloud Drive folder, with no picker. Main thread. */
    var iCloudNext = false

    override fun pickFolder(onResult: (PickedFolder?) -> Unit) {
        if (iCloudNext) {
            iCloudNext = false
            if (IosICloud.available()) {
                onResult(PickedFolder(IosICloud.MARK, IosICloud.LABEL))
                return
            }
        }
        pickInFiles(onResult)
    }

    private fun pickInFiles(onResult: (PickedFolder?) -> Unit) = pick { url ->
        if (url == null) {
            onResult(null)
        } else {
            val given = url.startAccessingSecurityScopedResource()
            worker {
                // Without a bookmark [probe] refuses it, and the page says so.
                val mark = runCatching { IosFolderMark.of(url) }.getOrDefault("")
                val label = url.path?.let { platform.Foundation.NSFileManager.defaultManager.displayNameAtPath(it) }.orEmpty()
                if (given) url.stopAccessingSecurityScopedResource()
                main { onResult(PickedFolder(mark, label)) }
            }
        }
    }

    /** The folder being tried now. It is tried on the vault's worker, so a lock must not wait for it. */
    @kotlin.concurrent.Volatile
    private var trying: IosFolderDestination? = null

    override fun probe(folder: PickedFolder): Boolean {
        val there = IosFolderDestination(folder.treeUri, setName = "", stop = isLocked)
        trying = there
        return try {
            there.probe()
        } finally {
            trying = null
            there.close()
        }
    }

    /** The app is leaving, or the vault locked: a folder that does not answer is not waited for. Any thread. */
    fun interrupt() {
        trying?.interrupt()
    }

    /** The permission is the bookmark itself, which goes with the state that held it. */
    override fun release(treeUri: String) = Unit

    override fun schedule(state: AutoBackupState) {
        backups.runner.planNext()
        backups.driveRunner.planNext()
    }

    override fun runNow(kind: DestinationKind) = when (kind) {
        DestinationKind.FOLDER -> backups.runner.now()
        DestinationKind.DRIVE -> backups.driveRunner.now()
    }

    override fun cancel(kind: DestinationKind) = when (kind) {
        DestinationKind.FOLDER -> backups.runner.cancel()
        DestinationKind.DRIVE -> backups.driveRunner.cancel()
    }

    override fun cancelAll() {
        backups.runner.cancel()
        backups.driveRunner.cancel()
    }

    override fun nowJob(kind: DestinationKind): NowJob = when (kind) {
        DestinationKind.FOLDER -> backups.runner.nowJob()
        DestinationKind.DRIVE -> backups.driveRunner.nowJob()
    }

    override fun conditions(): PhoneConditions = backups.network.conditions()

    override fun askNotifications() = Unit

    override fun now(): Long = IosBackups.now()

    /** Build 22 (P33.14b): Google's page in Apple's sheet, once; then the Keychain's renewal key ([IosDriveAuth]). */
    override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) =
        backups.auth.authorize(account, onFailed, onResult)

    override fun revokeDrive(account: String) = backups.auth.revoke(account)
}

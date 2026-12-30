package com.cairnlabs.core.backup.auto

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Handler
import android.provider.DocumentsContract
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.cairnlabs.core.backup.drive.AndroidDriveAuth
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.GraceToken
import java.util.concurrent.TimeUnit

/**
 * [AutoBackupPlatform] on Android (P10.7f, P10.8f): the system folder picker,
 * the persisted folder permission, Google sign-in for Drive, and WorkManager.
 * Holds no key.
 *
 * The picker is started by `Main` through [launchOpenTree] and its
 * result comes back to [onTreePicked], both on the main thread, as the other
 * pickers in `AndroidAppHost` do. While it is open the vault stays unlocked
 * under the file-picker grace (CLAUDE.md rule 5).
 *
 * Google's account screen is started by `Main` through
 * [launchIntentSender] and answers to [onIntentSenderResult], also on the main
 * thread; it holds the [GraceKind.GOOGLE_ACCOUNT] grace (180 s, rule 5) from
 * just before it opens until it answers.
 *
 * @param beginGrace begins the grace of the given kind; the token is released when the screen answers.
 * @param isUnlocked whether the vault is still unlocked when the picker answers.
 * @param worker runs the permission and name lookups off the main thread.
 * @param main posts to the main thread.
 * @param askNotifications shows the system prompt for POST_NOTIFICATIONS when it is needed (P10.7j).
 */
class AndroidAutoBackup(
    context: Context,
    private val beginGrace: (GraceKind) -> GraceToken,
    private val isUnlocked: () -> Boolean,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val askNotifications: () -> Unit,
) : AutoBackupPlatform {

    private val context = context.applicationContext
    private val resolver = this.context.contentResolver

    /** Set by `Main` while it exists: starts the folder picker with this intent. */
    var launchOpenTree: ((Intent) -> Unit)? = null

    private var pending: ((PickedFolder?) -> Unit)? = null
    private var grace: GraceToken? = null

    /**
     * Google sign-in through Play services; the worker makes its own. The
     * account's email is asked of Google once after a grant that names none
     * (P10.10), on [worker], through the one transport behind the Drive gate,
     * opened by a permit for that one request (CLAUDE.md rule 3: "while the
     * owner turns Drive backup on").
     */
    val auth = AndroidDriveAuth(this.context) { token, onEmail ->
        worker {
            val permit = com.cairnlabs.core.backup.drive.NetworkPermit()
            permit.open()
            val email = try {
                com.cairnlabs.core.backup.drive.fetchAccountEmail(
                    com.cairnlabs.core.backup.drive.DriveHttp(com.cairnlabs.core.backup.drive.net.UrlConnectionTransport()) { permit.isOpen },
                    token,
                )
            } finally {
                permit.close()
            }
            main { onEmail(email) }
        }
    }

    /** Set by `Main` while it exists: starts Google's account screen for this intent sender. */
    var launchIntentSender: ((IntentSender) -> Unit)? = null

    private var pendingGoogle: ((Int, Intent?) -> Unit)? = null
    private var googleGrace: GraceToken? = null

    /** The pending Google screen was opened for a restore on the first-run screen, where there is no vault (P10.9). */
    private var pendingForRestore = false

    /**
     * Main thread. Signs in for a restore from Drive on the first-run screen
     * (P10.9 decision 2): the account chooser shows, and the answer is as
     * [authorizeDrive]'s. No grace is taken: there is no vault to lock (rule
     * 5, as for the folder picker on that screen).
     */
    fun authorizeForRestore(onFailed: () -> Unit, onResult: (String?) -> Unit) {
        auth.authorize(
            account = null,
            launch = { sender, resultTo ->
                val start = launchIntentSender
                if (start == null || pendingGoogle != null) throw IllegalStateException("no screen")
                pendingGoogle = resultTo
                pendingForRestore = true
                try {
                    start(sender)
                } catch (e: Exception) {
                    pendingGoogle = null
                    pendingForRestore = false
                    throw e
                }
            },
            onFailed = onFailed,
            onResult = onResult,
        )
    }

    /**
     * Main thread. Authorizes Drive's app-data scope for [account], or for an
     * account the owner chooses when null, and gives [onResult] the account's
     * email, or null if the owner backed out; [onFailed] is called instead when
     * it could not be done. Google's own screens open under the 180 s
     * [GraceKind.GOOGLE_ACCOUNT] grace, released on every path. No token
     * reaches the caller.
     */
    override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) {
        auth.authorize(
            account = account,
            launch = { sender, resultTo ->
                val start = launchIntentSender
                if (start == null || pendingGoogle != null) throw IllegalStateException("no screen")
                // Rule 5: begun just before the screen opens, released when it answers.
                googleGrace = beginGrace(GraceKind.GOOGLE_ACCOUNT)
                pendingGoogle = resultTo
                try {
                    start(sender)
                } catch (e: Exception) {
                    // The screen did not open: a failure, not a cancel. Give the grace back, then say so.
                    googleGrace?.release()
                    googleGrace = null
                    pendingGoogle = null
                    throw e
                }
            },
            onFailed = onFailed,
            onResult = onResult,
        )
    }

    /** Fire and forget: Play services takes back the app's access to [account]'s Drive space. Never throws. */
    override fun revokeDrive(account: String) = auth.revoke(account)

    /**
     * `Main`'s result from Google's account screen: its result code and its `Intent`, whatever the code
     * (P29.1: Google's error status comes in an intent). Main thread.
     */
    fun onIntentSenderResult(resultCode: Int, data: Intent?) {
        googleGrace?.release()
        googleGrace = null
        val callback = pendingGoogle ?: return
        pendingGoogle = null
        val forRestore = pendingForRestore
        pendingForRestore = false
        // Locked while Google's screen was open: nothing is kept, as a back-out. A restore has no vault to be locked.
        if (forRestore || isUnlocked()) {
            callback(resultCode, data)
        } else {
            callback(com.cairnlabs.core.backup.drive.SCREEN_RESULT_CANCELED, null)
        }
    }

    /** Main thread. */
    override fun pickFolder(onResult: (PickedFolder?) -> Unit) {
        val launch = launchOpenTree
        if (launch == null || pending != null) {
            main { onResult(null) }
            return
        }
        grace = beginGrace(GraceKind.FILE_PICKER)
        pending = onResult
        try {
            launch(treeIntent())
        } catch (e: Exception) {
            onTreePicked(null)
        }
    }

    /** `Main`'s result from the folder picker: the folder, or null if cancelled. Main thread. */
    fun onTreePicked(uri: Uri?) {
        grace?.release()
        grace = null
        val callback = pending ?: return
        pending = null
        if (uri == null || !isUnlocked()) {
            // Cancelled, or the vault locked while the picker was open: nothing is kept.
            main { callback(null) }
            return
        }
        worker {
            val picked = try {
                resolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                PickedFolder(uri.toString(), labelOf(uri))
            } catch (e: Exception) {
                null
            }
            main { callback(picked) }
        }
    }

    /**
     * The folder picker: the system's own, which lists a mounted SD card among
     * its roots (API 26+), so it can still be chosen. A volume-specific intent
     * would make the SD card the default.
     */
    private fun treeIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
    }

    private fun labelOf(tree: Uri): String = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
        }
    }.getOrNull().orEmpty()

    /** On the worker thread. */
    override fun probe(folder: PickedFolder): Boolean = probeFolder(context, Uri.parse(folder.treeUri))

    override fun later(delayMs: Long, then: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(then, delayMs)
    }

    /** Does nothing for a folder the app holds no permission for. */
    override fun release(treeUri: String) {
        runCatching {
            resolver.releasePersistableUriPermission(
                Uri.parse(treeUri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    override fun schedule(state: AutoBackupState) = scheduleFor(context, state)

    override fun runNow(kind: DestinationKind) {
        val mobile = runCatching { AutoBackupStateStore(noBackup()).read().driveOnMobileData }.getOrDefault(false)
        WorkManager.getInstance(context).enqueueUniqueWork(nowName(kind), ExistingWorkPolicy.REPLACE, oneTime(kind, mobile))
    }

    override fun cancel(kind: DestinationKind) {
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(periodicName(kind))
        work.cancelUniqueWork(nowName(kind))
        // The turn is the Drive run's alone: the folder going off must not stop that one from coming back.
        if (kind == DestinationKind.DRIVE) afterJob.change { work.cancelUniqueWork(afterName(kind)); work.cancelUniqueWork(DRIVE_LOW_BATTERY) } else work.cancelUniqueWork(AFTER)
    }

    override fun cancelAll() {
        DestinationKind.entries.forEach(::cancel)
    }

    /** P29.3: where the "Back up now" job of [kind] stands, from WorkManager. Worker thread; never throws. */
    override fun nowJob(kind: DestinationKind): NowJob = runCatching {
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(nowName(kind)).get()
        when {
            infos.any { it.state == WorkInfo.State.RUNNING } -> NowJob.RUNNING
            infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } -> NowJob.WAITING
            else -> NowJob.NONE
        }
    }.getOrDefault(NowJob.NONE)

    /** P29.3: what the phone has now, for the page's "Waiting for …" line. Worker thread; never throws. */
    override fun conditions(): PhoneConditions = phoneConditions(context)

    private fun noBackup() = JavaVaultFileSystem(context.noBackupFilesDir, OsDirectorySync)

    override fun askNotifications() = askNotifications.invoke()

    override fun batteryLimited(): Boolean = runCatching {
        !context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    /** Android's own list; needs no permission. The app's page in the phone's settings where there is none. */
    override fun openBatterySettings() {
        fun open(intent: Intent) = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!open(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
            open(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
    }

    /** Android 13 and later, while POST_NOTIFICATIONS is not granted (P27.7). "Don't ask again" cannot be told apart from here. */
    override fun notificationsNeeded(): Boolean =
        android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED

    override fun now(): Long = System.currentTimeMillis()

    companion object {
        /** The folder's work names, unchanged since P10.7 so an updated phone keeps its schedule. */
        const val PERIODIC = "backup-periodic"
        const val NOW = "backup-now"
        const val DRIVE_PERIODIC = "drive-periodic"
        const val DRIVE_NOW = "drive-now"

        /** P29.2: the one background run a lock that sealed new items queues, per destination, at "After changes". */
        const val AFTER = "backup-after-changes"
        const val DRIVE_AFTER = "drive-after-changes"

        /** P36.18: the one Drive run that looks again later, for any that found the battery low ([waitForCharger]). */
        const val DRIVE_LOW_BATTERY = "drive-low-battery"

        /**
         * P35.26: a job for what the open vault has not sent yet waits this long. Should the app be killed, it starts a
         * process of its own then; while the vault is open it finds that out and looks again after as long.
         */
        private const val OPEN_DELAY_MS = 60_000L

        /** P36.18: a look costs next to nothing: it reads the battery and ends. */
        private const val LOW_BATTERY_WAIT_MS = 15 * 60_000L

        /** P35.26: the Drive run "After changes", changed by one thread at a time ([JobTurn]). */
        internal val afterJob = JobTurn()

        private fun noBackupOf(context: Context) = JavaVaultFileSystem(context.noBackupFilesDir, OsDirectorySync)

        /**
         * [AutoBackupPlatform.schedule] on Android: each destination's periodic run from [state]. The interval's
         * `scheduledDays` (After changes keeps a daily run, Never none); a Drive copy being deleted keeps a daily
         * run under Never, so a failed deletion is tried again. Leaving After changes cancels a waiting
         * after-lock run. Never cancels a "Back up now" run. [seen]: [afterJob]'s turn from before [state] was read.
         */
        fun scheduleFor(context: Context, state: AutoBackupState, seen: Long = afterJob.now()) {
            val app = context.applicationContext
            val work = WorkManager.getInstance(app)
            val days = state.interval.scheduledDays
            val folderOn = state.folder != null && days != null
            val driveDeleting = state.drive?.deleting == true
            val driveOn = state.drive != null && (days != null || driveDeleting)
            val driveDays = days ?: BackupInterval.DAILY.days
            if (folderOn) {
                val request = PeriodicWorkRequestBuilder<BackupWorker>(days!!.toLong(), TimeUnit.DAYS)
                    .setInputData(workDataOf(BackupWorker.KEY_DESTINATION to BackupWorker.DESTINATION_FOLDER))
                    .setConstraints(constraints(DestinationKind.FOLDER, periodic = true, driveOnMobileData = state.driveOnMobileData))
                    .build()
                work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                work.cancelUniqueWork(PERIODIC)
            }
            if (driveOn) {
                val request = PeriodicWorkRequestBuilder<BackupWorker>(driveDays.toLong(), TimeUnit.DAYS)
                    .setInputData(workDataOf(BackupWorker.KEY_DESTINATION to BackupWorker.DESTINATION_DRIVE))
                    .setConstraints(constraints(DestinationKind.DRIVE, periodic = true, driveOnMobileData = state.driveOnMobileData))
                    .build()
                // UPDATE: a changed interval or "use mobile data" takes effect without a second job.
                work.enqueueUniquePeriodicWork(DRIVE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
                requeueWaitingDriveNow(work, state.driveOnMobileData, seen)
            } else {
                work.cancelUniqueWork(DRIVE_PERIODIC)
            }
            if (state.interval != BackupInterval.AFTER_CHANGES || state.folder == null) work.cancelUniqueWork(AFTER)
            if (state.interval != BackupInterval.AFTER_CHANGES || state.drive == null || driveDeleting) afterJob.change { work.cancelUniqueWork(DRIVE_AFTER) }
            if (state.drive == null) afterJob.change { work.cancelUniqueWork(DRIVE_LOW_BATTERY) }
        }

        /**
         * P29.2: after a lock that sealed new or changed items (vault-io, after the bundle is written), one
         * background run per destination that is on, at "After changes" only. A run still waiting is kept: it
         * reads the newest bundle when it starts, so a burst of locks makes one run. A run already copying is
         * left alone and one more is queued behind it (APPEND_OR_REPLACE), so an upload is never cut short. The
         * destination's usual rules apply ([WorkRules]). It
         * starts 10 seconds after the lock (P35.25), so opening and closing the app in a row makes one run; Android may
         * start it later. [BackupWorker] shows "Backing up" while it sends. Needs no key. Never throws.
         *
         * P35.26: with an outbox to send ([toSend]), the Drive run starts at once and waits those 10 seconds itself, counted from
         * [lockedAt]: only now may it become a foreground service ([AfterLockStart]). It replaces whatever was there: a job
         * from while the vault was open, or one waiting to try again. An upload is not cut short by that: the unlock
         * before this lock had stopped it, and it goes on where it was. After [BackupSets.locked][com.cairnlabs.core.backup.set.BackupSets.locked], or it
         * would find the vault still open. [driveOnly] (P36.18): nothing new was sealed, so the folder has nothing to get.
         * Step 2: so it is too for a lock that sealed nothing and whose set has not been looked at for an hour ([lookIsDue]).
         */
        fun queueAfterChanges(context: Context, toSend: Boolean, lockedAt: Long, driveOnly: Boolean = false) {
            runCatching {
                val app = context.applicationContext
                val state = AutoBackupStateStore(noBackupOf(app)).read()
                if (state.interval != BackupInterval.AFTER_CHANGES) return
                val work = WorkManager.getInstance(app)
                if (state.folder != null && !driveOnly) queueUnlessWaiting(work, DestinationKind.FOLDER, state.driveOnMobileData, AFTER_LOCK_WAIT_MS)
                if (state.drive == null || state.drive.deleting) return
                if (toSend) {
                    val run = afterRun(DestinationKind.DRIVE, state.driveOnMobileData, delayMs = 0, lockedAt = lockedAt)
                    afterJob.change { work.enqueueUniqueWork(DRIVE_AFTER, ExistingWorkPolicy.REPLACE, run) }
                } else {
                    afterJob.change { queueUnlessWaiting(work, DestinationKind.DRIVE, state.driveOnMobileData, AFTER_LOCK_WAIT_MS) }
                }
            }
        }

        /**
         * Step 2, part C (vault-io, after [queueAfterChanges]): files of the backup are still wanted on this phone ([downloadsWait]). The owner asked for them, so one Drive run
         * follows a lock at every interval but "Never", by the same Wi-Fi rule, and as after a lock with an outbox: only now may it become a foreground service, which
         * is what gives it hours. In place of the one that the lock just queued, which does no more. Never throws.
         */
        fun queueDownloads(context: Context, lockedAt: Long) {
            runCatching {
                val app = context.applicationContext
                val state = AutoBackupStateStore(noBackupOf(app)).read()
                if (state.interval == BackupInterval.NEVER || state.drive == null || state.drive.deleting) return
                val run = afterRun(DestinationKind.DRIVE, state.driveOnMobileData, delayMs = 0, lockedAt = lockedAt)
                afterJob.change { WorkManager.getInstance(app).enqueueUniqueWork(DRIVE_AFTER, ExistingWorkPolicy.REPLACE, run) }
            }
        }

        /**
         * P35.26, on `vault-io`, where Drive off and an erase run too: the open vault's outbox was just sealed. Sees to it that a Drive run is pending,
         * at "After changes" only. It sends nothing while the vault is open ([RunOutcome.VAULT_OPEN]). Never throws.
         */
        fun queueWhileOpen(context: Context) {
            runCatching {
                val app = context.applicationContext
                val state = AutoBackupStateStore(noBackupOf(app)).read()
                if (state.interval != BackupInterval.AFTER_CHANGES || state.drive == null || state.drive.deleting) return
                afterJob.change { queueUnlessWaiting(WorkManager.getInstance(app), DestinationKind.DRIVE, state.driveOnMobileData, OPEN_DELAY_MS) }
            }
        }

        /**
         * P35.26, on the run's own thread: it found the vault open, so one like it comes later, with all its tries. Waits until that is
         * written down: killed before, this run itself is started again. Not if the job was cancelled or replaced since
         * [seen], which the run took at its start.
         */
        internal fun lookAgain(context: Context, seen: Long) {
            runCatching {
                val app = context.applicationContext
                val mobile = AutoBackupStateStore(noBackupOf(app)).read().driveOnMobileData
                val run = afterRun(DestinationKind.DRIVE, mobile, OPEN_DELAY_MS)
                // P36.18: another run found the same and has queued it already.
                val infos = WorkManager.getInstance(app).getWorkInfosForUniqueWork(DRIVE_AFTER).get()
                if (infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
                afterJob.ifSame(seen) {
                    WorkManager.getInstance(app).enqueueUniqueWork(DRIVE_AFTER, ExistingWorkPolicy.APPEND_OR_REPLACE, run)
                }?.result?.get()
            }
        }

        /**
         * P36.18, on the run's own thread: the battery is low and the phone not charging. Every Drive run that finds that ends,
         * and one like it, of which there is never a second waiting, looks again every [LOW_BATTERY_WAIT_MS] while
         * there is something to send ([driveJobHasWork]). Not
         * WorkManager's "charging": Android counts a phone as charging for a job only once its battery is no longer low
         * (JobScheduler's BatteryController), so at 7 % on a cable that one would not start either. As [lookAgain], not if the
         * Drive jobs were cancelled or a lock queued a new one since [seen]: that one finds the same.
         */
        internal fun waitForCharger(context: Context, seen: Long) {
            runCatching {
                val app = context.applicationContext
                val states = AutoBackupStateStore(noBackupOf(app))
                if (!driveJobHasWork(states, com.cairnlabs.core.backup.set.BackupSetStore(noBackupOf(app)))) return
                val mobile = states.read().driveOnMobileData
                val work = WorkManager.getInstance(app)
                // One waiting already keeps its time: a phone locked again and again must not push it on for ever.
                val infos = work.getWorkInfosForUniqueWork(DRIVE_LOW_BATTERY).get()
                if (infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
                // Behind this run, if it is that one itself.
                afterJob.ifSame(seen) {
                    work.enqueueUniqueWork(DRIVE_LOW_BATTERY, ExistingWorkPolicy.APPEND_OR_REPLACE, afterRun(DestinationKind.DRIVE, mobile, LOW_BATTERY_WAIT_MS))
                }?.result?.get()
            }
        }

        private fun queueUnlessWaiting(work: WorkManager, kind: DestinationKind, mobile: Boolean, delayMs: Long) {
            val infos = work.getWorkInfosForUniqueWork(afterName(kind)).get()
            if (infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
            val running = infos.any { it.state == WorkInfo.State.RUNNING }
            val policy = if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
            work.enqueueUniqueWork(afterName(kind), policy, afterRun(kind, mobile, delayMs))
        }

        /**
         * P29.2: after an unlock of the area that owns the set (vault-io): a destination the state names whose
         * periodic run is gone (cleared app data of WorkManager, a job the system dropped) is scheduled again.
         * Only when one is missing or has an old rule, so the timing of a waiting run is kept. Never throws.
         */
        fun ensureScheduled(context: Context) {
            // P29 review: once per process, and off vault-io, so an unlock never waits on WorkManager's database.
            if (!ensureChecked.compareAndSet(false, true)) return
            kotlin.concurrent.thread(name = "backup-schedule-check", isDaemon = true) { checkScheduled(context) }
        }

        private val ensureChecked = java.util.concurrent.atomic.AtomicBoolean(false)

        private fun checkScheduled(context: Context) {
            runCatching {
                val app = context.applicationContext
                // Before the state is read: Drive turned off or an erase meanwhile must win.
                val seen = afterJob.now()
                val state = (AutoBackupStateStore(noBackupOf(app)).readIfIntact() as? AutoBackupStateStore.Intact.Present)?.state ?: return
                val days = state.interval.scheduledDays
                val needFolder = state.folder != null && days != null
                val needDrive = state.drive != null && (days != null || state.drive.deleting)
                if (!needFolder && !needDrive) return
                val work = WorkManager.getInstance(app)
                fun missing(name: String) = work.getWorkInfosForUniqueWork(name).get().none { !it.state.isFinished }
                // P36.18: a job an older version queued waits for "battery not low", which a phone at 7 % on its charger never gets.
                fun old(name: String) = work.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.ENQUEUED && it.constraints.requiresBatteryNotLow() }
                val oldAfter = needDrive && old(DRIVE_AFTER)
                if ((needFolder && missing(PERIODIC)) || (needDrive && (missing(DRIVE_PERIODIC) || old(DRIVE_PERIODIC) || old(DRIVE_NOW) || oldAfter))) scheduleFor(app, state, seen)
                if (oldAfter && state.interval == BackupInterval.AFTER_CHANGES && !state.drive!!.deleting) {
                    afterJob.ifSame(seen) { work.enqueueUniqueWork(DRIVE_AFTER, ExistingWorkPolicy.REPLACE, afterRun(DestinationKind.DRIVE, state.driveOnMobileData, OPEN_DELAY_MS)) }
                }
            }
        }

        private fun afterRun(kind: DestinationKind, driveOnMobileData: Boolean, delayMs: Long, lockedAt: Long = 0) = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(
                workDataOf(
                    BackupWorker.KEY_DESTINATION to destinationName(kind),
                    BackupWorker.KEY_AFTER_CHANGES to true,
                    BackupWorker.KEY_LOCKED_AT to lockedAt,
                ),
            )
            .setConstraints(constraints(kind, periodic = true, driveOnMobileData = driveOnMobileData))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        internal fun oneTime(kind: DestinationKind, driveOnMobileData: Boolean) = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(
                workDataOf(
                    BackupWorker.KEY_FOREGROUND to true,
                    BackupWorker.KEY_DESTINATION to destinationName(kind),
                ),
            )
            .setConstraints(constraints(kind, periodic = false, driveOnMobileData = driveOnMobileData))
            .build()

        /**
         * A queued "back up now" Drive job keeps the network rule it was made with, so a change of "Use mobile
         * data" would not reach it. A job still waiting (not started) is queued again with the new rule; one that
         * is running is left alone, so an upload is never cancelled for this. Worker thread; never throws.
         */
        private fun requeueWaitingDriveNow(work: WorkManager, driveOnMobileData: Boolean, seen: Long) {
            runCatching {
                val waiting = work.getWorkInfosForUniqueWork(DRIVE_NOW).get().any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                }
                if (waiting) {
                    work.enqueueUniqueWork(DRIVE_NOW, ExistingWorkPolicy.REPLACE, oneTime(DestinationKind.DRIVE, driveOnMobileData))
                }
                if (work.getWorkInfosForUniqueWork(DRIVE_LOW_BATTERY).get().any { it.state == WorkInfo.State.ENQUEUED }) {
                    afterJob.ifSame(seen) { work.enqueueUniqueWork(DRIVE_LOW_BATTERY, ExistingWorkPolicy.REPLACE, afterRun(DestinationKind.DRIVE, driveOnMobileData, LOW_BATTERY_WAIT_MS)) }
                }
            }
        }

        /** [WorkRules] (which the JVM tests pin) as WorkManager's constraints. */
        private fun constraints(kind: DestinationKind, periodic: Boolean, driveOnMobileData: Boolean): Constraints =
            constraints(WorkRules.of(kind, periodic, driveOnMobileData))

        private fun constraints(rules: WorkRules): Constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(rules.batteryNotLow)
            .setRequiredNetworkType(
                when (rules.network) {
                    RequiredNetwork.NONE -> NetworkType.NOT_REQUIRED
                    RequiredNetwork.CONNECTED -> NetworkType.CONNECTED
                    RequiredNetwork.UNMETERED -> NetworkType.UNMETERED
                },
            )
            .build()

        /** P29.3, for the page: [readPhoneConditions], or as if all were well when that fails. Never throws. */
        fun phoneConditions(context: Context): PhoneConditions = runCatching { readPhoneConditions(context) }
            .getOrDefault(PhoneConditions(connected = true, unmetered = true, batteryLow = false))

        /** The network and battery now. No connection is opened; the system's own state is read. Throws if it can't be. */
        fun readPhoneConditions(context: Context): PhoneConditions {
            val app = context.applicationContext
            val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val connected = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val unmetered = connected && caps!!.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            // Low as the system says it (API 28+), or the usual 15 %; never on the charger (P36.18), also a slow one.
            val sticky = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val plugged = (sticky?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val level = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
            val low = (android.os.Build.VERSION.SDK_INT >= 28 && sticky?.getBooleanExtra(android.os.BatteryManager.EXTRA_BATTERY_LOW, false) == true) ||
                (level >= 0 && scale > 0 && level * 100 / scale <= 15)
            return PhoneConditions(connected = connected, unmetered = unmetered, batteryLow = low && !plugged)
        }

        /**
         * [com.cairnlabs.core.backup.set.BackupSets]'s `beforeForget` hook on Android (P10.8h): a duress unlock, an
         * auto-wipe, a finished wipe or a decoy's set let go of stops this phone's backup jobs, the folder's too
         * (P35.16); the forget then deletes the account's name. The
         * copy on Drive stays, and so does Google's access (P35.13, approved by Owner 2026-12-19): Google's grant is
         * the account's, so giving it back stopped the backup of the owner's every other phone, and asking for that
         * over the network marked the moment of a duress unlock. Opens nothing, holds no key, never throws.
         */
        fun cancelAllJobs(context: Context) {
            runCatching {
                val work = WorkManager.getInstance(context.applicationContext)
                afterJob.change {
                    for (kind in DestinationKind.entries) for (name in listOf(periodicName(kind), nowName(kind), afterName(kind))) work.cancelUniqueWork(name)
                    work.cancelUniqueWork(DRIVE_LOW_BATTERY)
                }
            }
        }

        /** P35.16: schedules what the state still names, after [cancelAllJobs]; off the caller's thread. Never throws. */
        fun scheduleAgain(context: Context) {
            kotlin.concurrent.thread(name = "backup-schedule-again", isDaemon = true) {
                runCatching { scheduleFor(context, AutoBackupStateStore(noBackupOf(context.applicationContext)).read()) }
            }
        }

        /** Cancels the Drive jobs, periodic and one-time. Never throws. */
        fun cancelDriveJobs(context: Context) {
            runCatching {
                val work = WorkManager.getInstance(context.applicationContext)
                work.cancelUniqueWork(DRIVE_PERIODIC)
                work.cancelUniqueWork(DRIVE_NOW)
                afterJob.change { work.cancelUniqueWork(DRIVE_AFTER); work.cancelUniqueWork(DRIVE_LOW_BATTERY) }
            }
        }

        internal fun periodicName(kind: DestinationKind) = if (kind == DestinationKind.DRIVE) DRIVE_PERIODIC else PERIODIC

        internal fun nowName(kind: DestinationKind) = if (kind == DestinationKind.DRIVE) DRIVE_NOW else NOW

        internal fun afterName(kind: DestinationKind) = if (kind == DestinationKind.DRIVE) DRIVE_AFTER else AFTER

        internal fun destinationName(kind: DestinationKind) =
            if (kind == DestinationKind.DRIVE) BackupWorker.DESTINATION_DRIVE else BackupWorker.DESTINATION_FOLDER
    }
}

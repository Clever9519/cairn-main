package com.cairnlabs.core.backup.auto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.cairnlabs.core.backup.drive.AndroidDriveAuth
import com.cairnlabs.core.backup.drive.DriveClient
import com.cairnlabs.core.backup.drive.DriveDestination
import com.cairnlabs.core.backup.drive.DriveHttp
import com.cairnlabs.core.backup.drive.DriveSyncStore
import com.cairnlabs.core.backup.auto.PendingUpload
import com.cairnlabs.core.backup.drive.net.UrlConnectionTransport
import com.cairnlabs.core.backup.set.ArrivingFiles
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

/**
 * The automatic backup as a background job (P10.7f, plan decisions 3 and 4).
 * It copies the sealed set to the chosen folder, ciphertext only, and needs
 * the vault neither unlocked nor any key: everything it reads is the sealed
 * bundle in `noBackupFilesDir/backupset` and the pieces in the vault folder.
 *
 * The job's input says which destination it copies to ([KEY_DESTINATION]):
 * [DESTINATION_FOLDER] or [DESTINATION_DRIVE]. A missing value means the
 * folder, so work P10.7 queued still runs. A Drive run (P10.8) gets its access
 * token from Google Play services for this one run, in memory; the token is
 * never put in the job's input, a log or a message (rule 2). After a Drive run
 * that deleted the copy on Drive is done, the app's access is revoked.
 *
 * A job the app started ([KEY_FOREGROUND]) shows a "Backing up" notification
 * so the system lets it run in the foreground. A run after a lock ([KEY_AFTER_CHANGES]) shows the same words while it
 * sends something (Owner, 2026-12-20). P35.26: with an outbox to send to Drive it is a foreground service too, where
 * Android allows one: so soon after the app was on screen ([AfterLockStart]), or before Android 12. Refused, or with nothing
 * to send, or to a folder, it is a plain background job, with a plain notification once something goes. The periodic job
 * shows nothing. While the vault is open the run after a lock sends nothing and comes again later
 * ([AndroidAutoBackup.lookAgain]). [Result.retry] when WorkManager stopped it between
 * pieces, or when a "back up now" job found another run going ([workResultFor]);
 * every other end is a success as far as WorkManager goes, since the state
 * file already says what happened.
 *
 * Step 2 (docs/DESIGN_CLOUD_2.md, part B): a Drive run then looks at the set ([LockedFetch]). That shows nothing of its own: a run with nothing to send is a plain
 * background job. With files of the backup still to be fetched ([LockedQueue]) it is a foreground service as with an outbox: they can take hours.
 */
class BackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val context = applicationContext
        val jobTurn = AndroidAutoBackup.afterJob.now() // before anything is read
        // Step 6: on a phone that is short of space the cache gives way, also while the app is not opened for days, and only while nobody looks at it.
        runCatching { com.cairnlabs.core.backup.set.OpenedFiles(JavaVaultFileSystem(context.filesDir, OsDirectorySync)).trimOffScreen() }
        val startedFromApp = inputData.getBoolean(KEY_FOREGROUND, false)
        val afterChanges = inputData.getBoolean(KEY_AFTER_CHANGES, false)
        val kind = if (inputData.getString(KEY_DESTINATION) == DESTINATION_DRIVE) DestinationKind.DRIVE else DestinationKind.FOLDER
        // P36.18: at a low battery off the charger nothing goes: this run ends, and one like it looks again later.
        val deletes = kind == DestinationKind.DRIVE && runCatching { AutoBackupStateStore(noBackupFiles(context)).read().drive?.deleting }.getOrNull() == true
        val mustWait = { !deletes && WorkRules.waitsForCharger(kind, AndroidAutoBackup.phoneConditions(context)) }
        if (mustWait()) {
            AndroidAutoBackup.waitForCharger(context, jobTurn)
            return Result.success()
        }
        val notificationId = if (afterChanges) afterLockId(kind) else NOTIFICATION_ID
        var foreground = false
        var shown = false
        try {
            if (startedFromApp) {
                foreground = goForeground(context, notificationId, quiet = false)
            } else if (afterChanges && kind == DestinationKind.DRIVE && !DriveTurn.vaultIsOpen && hasOutbox(context)) {
                val start = AfterLockStart.of(inputData.getLong(KEY_LOCKED_AT, 0), System.currentTimeMillis(), android.os.Build.VERSION.SDK_INT)
                if (start.foregroundFirst) foreground = goForeground(context, notificationId, quiet = true)
                // Opened again within the wait: nothing goes now, and the run below finds the vault open.
                val waited = waitUnless(start.waitMs, sleep = { Thread.sleep(it) }, over = { isStopped || DriveTurn.vaultIsOpen })
                if (waited && !start.foregroundFirst) foreground = goForeground(context, notificationId, quiet = true)
                // The sync of the vault that just locked may still send a file: this service keeps it going, and is not given up for it.
                if (waited && foreground) waitWhile({ DriveTurn.taken }, sleep = { Thread.sleep(it) }, over = { isStopped || DriveTurn.vaultIsOpen })
            }
        } catch (e: InterruptedException) {
            // Stopped while waiting: keep the flag, run nothing, try again later.
            Thread.currentThread().interrupt()
            return Result.retry()
        } catch (e: CancellationException) {
            return Result.retry()
        }
        if (isStopped) return Result.retry()
        var wentLow = false
        val outcome = try {
            var lastShown = 0L
            var asked = android.os.SystemClock.elapsedRealtime()
            // A Drive run that deletes the copy on Drive ends by cancelling the Drive jobs and, when no other phone used
            // the set (P35.13: the grant is shared by every phone on the account), revoking access to that account.
            val deleting = if (kind == DestinationKind.DRIVE) {
                AutoBackupStateStore(noBackupFiles(context)).read().drive?.takeIf { it.deleting }
            } else {
                null
            }
            val auth = if (kind == DestinationKind.DRIVE) AndroidDriveAuth(context) else null
            val run = makeRun(context, kind, auth)
            // Asked at every file and part of one, the battery only now and then. Once low, this run is over.
            val stop = {
                val at = android.os.SystemClock.elapsedRealtime()
                if (!wentLow && at - asked >= 10_000L) {
                    asked = at
                    wentLow = mustWait()
                }
                isStopped || wentLow
            }
            run.run(stop, onProgress = { done, total ->
                // Only a run the app or a lock started has a notification; at most once a second, and the last one.
                if (foreground || afterChanges) {
                    val at = android.os.SystemClock.elapsedRealtime()
                    if (done >= total || at - lastShown >= 1000L) {
                        lastShown = at
                        shown = true
                        runCatching { notify(context, done, total, notificationId, timeoutMs = if (foreground) 0 else AFTER_LOCK_TIMEOUT_MS) }
                    }
                }
            }).also { done ->
                if (done == RunOutcome.DONE && deleting != null) {
                    run.accountToRevoke?.let { auth?.revoke(it) }
                    // The state no longer names Drive: its jobs have nothing left to do, whether or not the
                    // page is open to notice (it also cancels them when it sees the state change). Not if
                    // Drive was turned on again meanwhile: those jobs are the new ones.
                    if (AutoBackupStateStore(noBackupFiles(context)).read().drive == null) {
                        AndroidAutoBackup.cancelDriveJobs(context)
                    }
                }
            }
        } catch (e: Exception) {
            // Nothing in the message: it could name a path. The next run tries again.
            RunOutcome.FAILED
        } finally {
            if (shown && !foreground) runCatching { context.getSystemService(NotificationManager::class.java).cancel(afterLockId(kind)) }
        }
        if (outcome == RunOutcome.STOPPED && !isStopped && wentLow) {
            AndroidAutoBackup.waitForCharger(context, jobTurn)
            return Result.success()
        }
        // P29.2 review: an after-lock run that found another run going tries again, as "Back up now" does: the
        // other run copies only the bundle it read at its start, so the new items would wait for the daily run.
        return when (workResultFor(outcome, startedFromApp || afterChanges, triesLeft = afterChanges && runAttemptCount < 5, afterChanges = afterChanges)) {
            WorkAnswer.RETRY -> Result.retry()
            WorkAnswer.SUCCESS -> Result.success()
            WorkAnswer.LOOK_AGAIN -> {
                AndroidAutoBackup.lookAgain(context, jobTurn)
                Result.success()
            }
        }
    }

    /**
     * Whether this run is a foreground service now. False when the system will not allow one: the run goes on without it.
     * Throws [InterruptedException] or [CancellationException] when the run was stopped meanwhile.
     */
    private fun goForeground(context: Context, id: Int, quiet: Boolean): Boolean = try {
        setForegroundAsync(ForegroundInfo(id, notification(context, null, quiet = quiet), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()
        true
    } catch (e: ExecutionException) {
        false // The system refused the foreground service (also IllegalStateException, below).
    } catch (e: CancellationException) {
        throw e // An IllegalStateException too, but this one is a stop.
    } catch (e: IllegalStateException) {
        false // ForegroundServiceStartNotAllowedException on API 31+ is one of these.
    }

    companion object {
        const val KEY_FOREGROUND = "foreground"

        /** Input (P29.2): the run an "After changes" lock queued. A BUSY outcome is tried again. */
        const val KEY_AFTER_CHANGES = "after_changes"

        /** Input (P35.26): when the vault locked, as a wall clock time; 0 for a run no lock queued. */
        const val KEY_LOCKED_AT = "locked_at"

        /** Input: which destination this job copies to. A missing value means [DESTINATION_FOLDER]. */
        const val KEY_DESTINATION = "destination"
        const val DESTINATION_FOLDER = "folder"
        const val DESTINATION_DRIVE = "drive"
        const val CHANNEL_ID = "backup"
        const val CHANNEL_NAME = "Background work"
        const val NOTIFICATION_TEXT = "Backing up"
        private const val NOTIFICATION_ID = 1076

        /** Its own for each destination, so one run's end never takes another's away. */
        private fun afterLockId(kind: DestinationKind) = if (kind == DestinationKind.DRIVE) 1077 else 1078

        /** No background job runs longer than this: if the app is killed on the way, the notification goes by itself. */
        private const val AFTER_LOCK_TIMEOUT_MS = 10 * 60_000L

        private fun noBackupFiles(context: Context) = JavaVaultFileSystem(context.noBackupFilesDir, OsDirectorySync)

        /** Or, step 2, files to fetch: nothing writes that they are wanted while the switch for cloud items is off. */
        private fun hasOutbox(context: Context): Boolean =
            runCatching { BackupSetStore(noBackupFiles(context)).let { it.readOutbox()?.sent == false || it.hasWanted() } }.getOrDefault(false)

        private fun makeRun(context: Context, kind: DestinationKind, auth: AndroidDriveAuth?): BackupRun {
            val files = JavaVaultFileSystem(context.filesDir, OsDirectorySync)
            val noBackup = noBackupFiles(context)
            val pieces = LocalPieces(files)
            val states = AutoBackupStateStore(noBackup)
            // Rule 3: the only transport, behind the gate that refuses unless Drive backup is on.
            val http = DriveHttp(UrlConnectionTransport(), driveOn = { states.read().drive != null })
            return BackupRun(
                kind = kind,
                bundles = BackupSetStore(noBackup),
                states = states,
                open = { state, setId, stop ->
                    when (kind) {
                        DestinationKind.FOLDER ->
                            state.folder?.let { SafFolderDestination(context, Uri.parse(it.treeUri), setId) }
                        DestinationKind.DRIVE -> {
                            val account = state.drive?.account
                            if (account == null || auth == null) {
                                null
                            } else {
                                DriveDestination(
                                    client = client(http, auth, account),
                                    setHex = BackupSetV1.folderName(setId),
                                    // Read at each call, so a finished upload's cleared mark is seen.
                                    resume = { pendingOf(states, account) },
                                    saveResume = { pending -> keepPending(states, account, pending) },
                                    stop = stop,
                                )
                            }
                        }
                    }
                },
                pieces = pieces::open,
                // P35.21: the same folder, for what the vault left at its lock. No key here either.
                openSet = { state, setId, stop ->
                    state.drive?.account?.takeIf { it.isNotEmpty() && auth != null }?.let { account ->
                        DriveSyncStore(
                            client(http, auth!!, account), BackupSetV1.folderName(setId),
                            resume = { pendingOf(states, account) },
                            saveResume = { pending -> keepPending(states, account, pending) },
                            stop = stop,
                        )
                    }
                },
                // Step 2, part B: what the next opening merges, and the previews and small files of others, while the phone has room for them.
                lists = LockedLists(noBackup),
                hasRoom = { files.usableSpace() > ROOM_LEFT },
                // Part C: and the files that the owner wants on this phone, into the vault's own folder, still sealed.
                queue = LockedQueue(BackupSetStore(noBackup), ArrivingFiles(files), free = files::usableSpace, total = files::totalSpace),
                now = System::currentTimeMillis,
            )
        }

        /** As copies made ahead leave it ([DeviceSync.prepareCopies]). */
        private const val ROOM_LEFT = 1024L * 1024 * 1024

        private fun client(http: DriveHttp, auth: AndroidDriveAuth, account: String) =
            DriveClient(http = http, tokens = auth.tokens(account), sleep = { ms -> Thread.sleep(ms) }, random = { Math.random() })

        private fun pendingOf(states: AutoBackupStateStore, account: String): PendingUpload? =
            states.read().drive?.takeIf { it.account == account }?.pending

        /**
         * Through the store's update, never a stale snapshot: the run's own final write must not clobber it, nor it the
         * run's.
         */
        private fun keepPending(states: AutoBackupStateStore, account: String, pending: PendingUpload?) {
            states.update { current ->
                val drive = current.drive
                if (drive != null && drive.account == account) current.copy(drive = drive.copy(pending = pending)) else current
            }
        }

        /**
         * The same notification with a progress bar at [done] of [total]. Not
         * posted on Android 13+ while POST_NOTIFICATIONS is refused (P10.7j);
         * the run itself is unaffected.
         */
        private fun notify(context: Context, done: Int, total: Int, id: Int, timeoutMs: Long) {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return
            context.getSystemService(NotificationManager::class.java)
                .notify(id, notification(context, done to total, timeoutMs))
        }

        /**
         * The channel "backup" named "Background work" (P15.4: neutral, it names no vault), low importance; the system keeps one
         * if it exists. [quiet] (P35.26): Android 12 and later show it only once the service has run for about 10 s.
         */
        private fun notification(context: Context, progress: Pair<Int, Int>?, timeoutMs: Long = 0, quiet: Boolean = false): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW),
            )
            // No app name, no "vault", no content intent: nothing here says what the app is.
            val builder = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentText(NOTIFICATION_TEXT)
                .setOngoing(true)
            // A moving bar until the first item is there: one long video would leave an empty one for minutes.
            if (progress != null) builder.setProgress(progress.second, progress.first, progress.first == 0)
            if (timeoutMs > 0) builder.setTimeoutAfter(timeoutMs)
            if (quiet && android.os.Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            return builder.build()
        }
    }
}

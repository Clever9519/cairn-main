package app.fl

import android.app.Application
import android.content.Intent
import android.os.SystemClock
import android.provider.DocumentsContract
import com.cairnlabs.core.AndroidAppHost
import com.cairnlabs.core.androidVaultEraser
import com.cairnlabs.core.backup.auto.AndroidAutoBackup
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.downloadsWait
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.keepForDrive
import com.cairnlabs.core.backup.auto.keylessRunIsOwed
import com.cairnlabs.core.backup.auto.lookIsDue
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.session.AndroidLockDriver
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.session.LockManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Loads libsodium before anything can ask for crypto, runs the launch sweeps,
 * and owns the lock manager (P4.5).
 *
 * libsodium is loaded synchronously on the main thread on purpose: a native
 * library load plus `sodium_init()` is a few milliseconds even on a slow
 * phone. The expensive part of unlocking is Argon2id, and P3.2 calibrates that
 * and runs it off the main thread.
 *
 * Note what this class can and cannot reach. `shared` depends on libsodium with
 * `implementation`, so the libsodium classes are not on this module's compile
 * classpath at all — only [VaultCrypto] is. That is deliberate: it makes
 * CLAUDE.md's "libsodium only inside VaultCrypto" rule a compile-time property of
 * `androidApp` rather than a convention anyone has to remember.
 */
class App : Application() {

    /**
     * Every disk operation on the vault runs here, one at a time and in order,
     * so the launch sweep always finishes before an unlock (P5.3) touches the
     * vault, and the orphan sweep after an unlock never races a lock.
     */
    val vaultIo: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "vault-io") }

    /** P23.4: the launch sweep (the first task on [vaultIo]) has run, so a file opened in `vault/tmp/` now is not swept. */
    @Volatile
    var launchSwept = false
        private set

    lateinit var files: JavaVaultFileSystem
        private set

    /** When the vault locks (CLAUDE.md rule 5). Main thread only. */
    lateinit var lock: AndroidLockDriver
        private set

    /** What the shared UI talks to (P5.2). Main thread only. */
    lateinit var host: AndroidAppHost
        private set

    override fun onCreate() {
        super.onCreate()
        // Sandboxed decoding (private gallery): the isolated `:img` process runs only ImageWork. It may not register
        // receivers or touch files, so none of the app's own start-up runs there.
        if (isIsolatedProcess()) return
        // Before any window: every activity runs in this process.
        com.cairnlabs.core.ui.SelectedText.keepInTheApp()
        VaultCrypto.initialize()
        // P13.1: false in release (hard-coded); true only in a debug build made with -Pvault.allowScreenshots=true.
        if (com.cairnlabs.core.BuildConfig.ALLOW_SCREENSHOTS) com.cairnlabs.core.ScreenCapturePolicy.allowCapture()

        files = JavaVaultFileSystem(filesDir, OsDirectorySync)
        val noBackupFs = JavaVaultFileSystem(noBackupFilesDir, OsDirectorySync)
        // P10.6: the owner's sealed backup set head, in noBackupFilesDir/backupset/ (never swept).
        // P10.8h, plan decision 10: every forget (a duress unlock, an auto-wipe, a finished wipe) first stops the
        // backup jobs; the copy on Drive and Google's access stay (P35.13). Built when called, so nothing here waits on WorkManager.
        val backupSets = BackupSets(
            BackupSetStore(noBackupFs),
            System::currentTimeMillis,
            beforeForget = { AndroidAutoBackup.cancelAllJobs(this) },
            keepJoinedDrive = { setHex ->
                AutoBackupStateStore(noBackupFs).keepJoinedDrive(setHex).also { kept -> if (kept) AndroidAutoBackup.scheduleAgain(this) }
            },
            onlyForDrive = { startsShared -> AutoBackupStateStore(noBackupFs).read().bundleIsForDriveAlone(startsShared) },
            folderNow = { AutoBackupStateStore(noBackupFs).read().folder?.treeUri },
            driveNow = { AutoBackupStateStore(noBackupFs).read().drive?.deleting == false },
            accountNow = { AutoBackupStateStore(noBackupFs).read().drive?.takeIf { !it.deleting }?.account },
            // Step 2: what is on its way into the vault's folder goes wherever the outbox does.
            arriving = com.cairnlabs.core.backup.set.ArrivingFiles(files),
            asksNow = { AutoBackupStateStore(noBackupFs).read().mayHaveToAsk(it) },
        )
        // P12.3c K1: a run that finds pieces gone while the open vault has moved past its list keeps the last restore point.
        com.cairnlabs.core.backup.set.BundleBehind.check = backupSets::bundleIsBehind
        // Step 6: the opened photos and videos that stay on the phone go with the backup that they came from.
        AutoBackupStateStore.placeGone = { runCatching { com.cairnlabs.core.backup.set.OpenedFiles(files).setAside() }.getOrDefault {} }
        com.cairnlabs.core.backup.set.OpenedFiles.askedFor = { BackupSetStore(noBackupFs).readWanted()?.names.orEmpty().toHashSet() }
        // A wipe cut short is finished before anything reads the vault or the
        // settings (P5.4c). Synchronous: one file check, and rare work after it.
        // A wipe finished here forgets the sealed set too, as the erase itself does (plan decision 8).
        // No backup job that the system starts with the app writes into the vault's folder meanwhile.
        if (com.cairnlabs.core.backup.set.ArrivingFiles(files).closedWhile { androidVaultEraser(this, files).finishIfPending() }) runCatching { backupSets.forget() }
        // P17.2: the sweeps leave the locked camera's recordings being made or sealed at that moment.
        val housekeeping = Housekeeping(files, noBackupFs, lockedCameraFiles = { com.cairnlabs.core.camera.LockedRecordings.process.inUse() })
        vaultIo.execute {
            try {
                housekeeping.atLaunch()
            } finally {
                launchSwept = true
            }
        }
        // P10.7f, plan decision 8: a folder permission the state no longer names (a duress forget, an
        // auto-wipe, "Choose folder again" cut short) is given back. Queued behind the launch sweep.
        // A state file that is there but cannot be read releases nothing: it may still name a real folder.
        vaultIo.execute {
            runCatching {
                when (val found = AutoBackupStateStore(noBackupFs).readIfIntact()) {
                    AutoBackupStateStore.Intact.Missing -> releaseStaleFolderPermissions(null)
                    AutoBackupStateStore.Intact.Damaged -> {}
                    is AutoBackupStateStore.Intact.Present -> releaseStaleFolderPermissions(found.state.folder?.treeUri)
                }
            }
        }

        lock = AndroidLockDriver(
            LockManager(
                clock = SystemClock::elapsedRealtime,
                background = { task -> vaultIo.execute(task) },
                onLocked = { vaultIo.execute { housekeeping.onLock() } },
                // P8.7: uptimeMillis stops while the phone sleeps and elapsedRealtime does not,
                // so their difference is the time spent asleep, which needs the screen off.
                asleepMs = { SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() },
                // P10.6, rule 5: sealing never blocks or fails the lock. The seal is taken on the
                // main thread without the change lock; the bundle is written on vault-io, where a
                // throw is caught, since an uncaught one there would end the app. Then BackupSets
                // lets go of the locked vault, so its decrypted index is not kept reachable.
                beforeLock = { v ->
                    val lockedAt = System.currentTimeMillis()
                    val task = backupSets.sealAtLock(v)
                    // P35.21: and what this vault has still to tell its Drive set, for the same run.
                    val outbox = backupSets.outboxAtLock(v)
                    // P36.18: only the area whose backup it is; no other one's lock starts anything.
                    val owners = backupSets.isOpen
                    vaultIo.execute {
                        val sealed = task != null && runCatching { task() }.isSuccess
                        // After the bundle, which may have moved to the live set.
                        val waiting = keepForDrive(AutoBackupStateStore(noBackupFs), outbox)
                        // P35.26: first, since the run sends nothing while the vault counts as open.
                        runCatching { backupSets.locked(v) }
                        // P29.2: a lock that sealed new items starts "After changes" runs once the files are written.
                        // P36.18: or while a backup made without keys is not finished.
                        val owed = owners && AutoBackupStateStore(noBackupFs).keylessRunIsOwed()
                        if (sealed || waiting || owed) AndroidAutoBackup.queueAfterChanges(this, toSend = waiting, lockedAt = lockedAt, driveOnly = !sealed && !waiting)
                        // Step 2: nothing to send, but other phones may have written: the next opening asks nobody any more.
                        else if (owners && lookIsDue(AutoBackupStateStore(noBackupFs), BackupSetStore(noBackupFs), LockedLists(noBackupFs), lockedAt)) {
                            AndroidAutoBackup.queueAfterChanges(this, toSend = false, lockedAt = lockedAt, driveOnly = true)
                        }
                        // Step 2, part C: and files that the owner wants on this phone go on coming, whatever was sealed.
                        if (owners && downloadsWait(AutoBackupStateStore(noBackupFs), BackupSetStore(noBackupFs))) AndroidAutoBackup.queueDownloads(this, lockedAt)
                    }
                },
                afterUnlock = { v ->
                    backupSets.afterUnlock(v)
                    // P35.16: a phone that joined a Drive set gets a bundle of its own; tried again at each unlock.
                    runCatching { backupSets.holdJoinedSet(v, AutoBackupStateStore(noBackupFs)) }
                    // P29.2: only the area that owns the set; a periodic run that went missing is scheduled again.
                    if (runCatching { backupSets.status(v) }.getOrNull() == com.cairnlabs.core.backup.set.SetStatus.OWNED) {
                        AndroidAutoBackup.ensureScheduled(this)
                    }
                },
            ),
        )
        registerActivityLifecycleCallbacks(lock)
        // P8.7: the screen turning off ends the phone-camera video's grace.
        lock.watchScreen(this)
        host = AndroidAppHost(
            this, files, vaultIo, lock, backupSets,
            phoneCameraCutShort = housekeeping::takePhoneCameraCutShort,
            billingLink = billingLinkFactory(this), // P11.4: null (Google Play) in a release
        )
        // P15.4 (review m3): a launcher look left with two icons by a switch cut short is settled at any process start.
        host.androidDisguise.repairIfNeeded()
    }

    /**
     * Gives back every persisted folder (tree) permission except [keep]. Only tree URIs: the app
     * persists no other kind. On `vault-io`.
     */
    private fun releaseStaleFolderPermissions(keep: String?) {
        for (permission in contentResolver.persistedUriPermissions) {
            if (!DocumentsContract.isTreeUri(permission.uri) || permission.uri.toString() == keep) continue
            val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { contentResolver.releasePersistableUriPermission(permission.uri, flags) }
        }
    }

    /** Under memory pressure, the gallery drops the thumbnails that are not on screen (P6.1). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW && ::host.isInitialized) host.trimMemory()
    }

    /** True in the isolated decoding process: API 28+ says so; before that, isolated uids are 99000 to 99999 of each user. */
    private fun isIsolatedProcess(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 28) android.os.Process.isIsolated()
        else (android.os.Process.myUid() % 100_000) in 99_000..99_999
}

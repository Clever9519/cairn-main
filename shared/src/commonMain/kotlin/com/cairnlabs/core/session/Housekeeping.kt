package com.cairnlabs.core.session

import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.sweepTemporaryDirectory
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The temp-file sweeps the app runs outside the engine's own operations
 * (spec §1 and §9; CLAUDE.md rule 6).
 *
 * @param files rooted at `filesDir`, which holds `vault/`, `vault.new/`, `share/` and `capture/`.
 * @param noBackup rooted at `noBackupFilesDir`, which holds `rec/` and `restore/`.
 */
class Housekeeping(
    private val files: VaultFileSystem,
    private val noBackup: VaultFileSystem,
    /**
     * The locked camera's recordings being made or sealed right now (P17.2, review I1), by path relative to
     * `rec/` ("locked/<name>.mp4"). Each is registered before the file exists. Those exact files are left by the
     * sweeps; everything else in [VaultPaths.REC_LOCKED] goes, as all of `rec/` does. The locked camera holds no
     * vault, so a lock of the open vault (up to rule 5's grace after the locked camera opened) is not its end; it
     * deletes each file itself once sealed. A new process has none registered, so its launch sweep takes all.
     * **Rule 6's wording for this is waiting for Owner's yes** (DECISIONS "P17.2" 19).
     */
    private val lockedCameraFiles: () -> Set<String> = { emptySet() },
) {

    /** Set by [atLaunch] when it found a phone-camera photo or video this run's process never got back (F7). Memory only. */
    @kotlin.concurrent.Volatile
    private var phoneCameraCutShort = false

    /** True once, after a launch sweep that found a phone-camera file cut short; false after that and otherwise. */
    fun takePhoneCameraCutShort(): Boolean = phoneCameraCutShort.also { phoneCameraCutShort = false }

    /**
     * At every launch, before any unlock: the launch half of the §9 sweep
     * (`vault/tmp/`, any `vault.new/`), and the `share/`, `capture/` and `rec/`
     * temp files, which hold plaintext and must not outlive the process that
     * made them. A phone-camera photo (P8.6) written while the app was killed
     * goes here.
     */
    fun atLaunch() {
        each(
            // P14.7: an upgrade a crash cut short is finished or undone first, then the sweep of whichever vault is here.
            { com.cairnlabs.core.engine.upgrade.UpgradeV1.launchSweep(files) },
            { sweepTemporaryDirectory(files, VaultPaths.SHARE) },
            // P21 phone check F7: a file left in capture/ means the app was closed while the phone's camera was
            // open (Android ends it after a minute when camera access is "Only this time"). Only that fact is kept.
            {
                if (files.list(VaultPaths.CAPTURE).isNotEmpty()) phoneCameraCutShort = true
                sweepTemporaryDirectory(files, VaultPaths.CAPTURE)
            },
            // P17.2: in a new process nothing is registered, so all of rec/locked/ goes; a recording the locked
            // camera started in this process before the sweep ran (a cold start from the tile) is left.
            { sweepRecordings() },
            // P10.2: the copy of a backup a restore was reading when the app was killed. Encrypted, but large.
            { sweepTemporaryDirectory(noBackup, VaultPaths.RESTORE) },
        )
    }

    /**
     * On every lock: `share/`, `capture/` and `rec/` (spec §1). A recording
     * still being saved when the vault locks cannot be saved any more (P7.3),
     * and neither can a phone-camera photo (P8.6), so their plaintext temp
     * files go now rather than at the next launch.
     */
    fun onLock() {
        each(
            { sweepTemporaryDirectory(files, VaultPaths.SHARE) },
            { sweepTemporaryDirectory(files, VaultPaths.CAPTURE) },
            { sweepRecordings() },
        )
    }

    /** `rec/`, at launch and on every lock; in `rec/locked/`, the locked camera's files in use are left (P17.2). */
    private fun sweepRecordings() {
        val locked = VaultPaths.REC_LOCKED.substringAfterLast('/')
        for (name in noBackup.list(VaultPaths.REC)) {
            if (name == locked && noBackup.isDirectory(VaultPaths.REC_LOCKED)) {
                sweepLockedRecordings(noBackup, lockedCameraFiles)
            } else {
                noBackup.deleteRecursively("${VaultPaths.REC}/$name")
            }
        }
    }

    /**
     * Runs every sweep, whatever the others do (P8.8). One that fails must not
     * leave the plaintext folders after it unswept (rule 6), and must not
     * escape: these run on the vault's worker thread, where an uncaught
     * exception ends the app, at every launch. What a failed sweep left is
     * tried again at the next lock and the next launch.
     */
    private fun each(vararg sweeps: () -> Unit) {
        for (sweep in sweeps) runCatching { sweep() }
    }
}

/**
 * `rec/locked/` (P17.2): every file but those [inUse] names (paths relative to `rec/`) at the moment it is looked at.
 * The folder itself stays. Called by the sweeps at launch and lock, and by the locked camera when its last recording
 * in flight is done. A file registered before it was created is always in [inUse] when it can be found here.
 */
fun sweepLockedRecordings(noBackup: VaultFileSystem, inUse: () -> Set<String>) {
    val folder = VaultPaths.REC_LOCKED
    val prefix = folder.removePrefix("${VaultPaths.REC}/")
    for (name in noBackup.list(folder)) {
        if ("$prefix/$name" in runCatching { inUse() }.getOrDefault(emptySet())) continue
        noBackup.deleteRecursively("$folder/$name")
    }
}

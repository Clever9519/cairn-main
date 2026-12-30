package com.cairnlabs.core.show

import android.app.Application
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.AndroidAppHost
import com.cairnlabs.core.ScreenCapturePolicy
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.session.AndroidLockDriver
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.ui.ember.ThemeMode
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.test.Test
import org.junit.Assume.assumeTrue

/**
 * Not a check: shows the whole app with a throwaway vault of made-up content, to look at and photograph screens.
 * Run by `tools/show.sh`; skipped unless the `show` argument is given. Arguments: `stay=<seconds>`, `fresh=true`,
 * `theme=light|dark`, `decoy=true`, `empty=true`, `font=<scale>`, `backup=true` (the Backup page alone, [ShowBackup]),
 * `scan=true` (the scan editor alone, [ShowScan]), `pro=<state>` (the trial and Pro, with a pretend store: [ShowPro]),
 * `locked=true` (every page seen without an open vault, [ShowLocked]; `at=<n>` starts at the nth).
 *
 * Only for an emulator: it deletes the test package's own vault, never the app's.
 */
class ScreenShowDeviceTest {

    @Test
    fun show() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("only through tools/show.sh", args.getString("show") == "true")
        fun flag(name: String) = args.getString(name) == "true"

        val app = instrumentation.targetContext.applicationContext as Application
        VaultCrypto.initialize()
        ScreenCapturePolicy.allowCapture()
        val files = JavaVaultFileSystem(app.filesDir, OsDirectorySync)
        val noBackup = JavaVaultFileSystem(app.noBackupFilesDir, OsDirectorySync)
        clear(app)

        val pin = ByteArray(4) { ('0' + SecureRandom().nextInt(10)).code.toByte() }
        var otherPin: ByteArray
        do otherPin = ByteArray(4) { ('0' + SecureRandom().nextInt(10)).code.toByte() } while (otherPin.contentEquals(pin))
        val hardware = FakeHardwareSecret()
        val fresh = flag("fresh") || flag("locked")
        val decoy = flag("decoy")

        // The content first, so the host reads a finished vault.
        var open: ByteArray? = null
        if (!fresh) {
            val store = VaultStoreV2(files)
            RecoveryPhrase.generate().use { words ->
                store.create(pin, words, hardware, TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS).use { vault ->
                    // As the app's own setup does, and as a decoy has it from the start: else only the decoy reminds.
                    BackupReminder.turnOnByDefault(vault)
                    if (!flag("empty")) ShowContent(vault, app.cacheDir).fill(less = false)
                    if (decoy) RecoveryPhrase.generate().use { other -> vault.setUpDecoy(otherPin, other, hardware) }
                }
            }
            if (decoy && !flag("empty")) store.unlock(otherPin, hardware).use { ShowContent(it, app.cacheDir).fill(less = true) }
            UnlockKindStore(files).write(UnlockKind.PIN)
            open = if (decoy) otherPin else pin
        }
        val pro = args.getString("pro")?.let { ShowPro(it) }
        pro?.prepare(app, noBackup)

        val vaultIo = Executors.newSingleThreadExecutor { Thread(it, "vault-io") }
        instrumentation.runOnMainSync {
            val backupSets = BackupSets(BackupSetStore(noBackup), System::currentTimeMillis)
            val housekeeping = Housekeeping(files, noBackup)
            vaultIo.execute { housekeeping.atLaunch() }
            val lock = AndroidLockDriver(
                LockManager(
                    clock = SystemClock::elapsedRealtime,
                    background = { task -> vaultIo.execute(task) },
                    onLocked = { vaultIo.execute { housekeeping.onLock() } },
                    asleepMs = { SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() },
                    afterUnlock = { v -> backupSets.afterUnlock(v) },
                ),
            )
            app.registerActivityLifecycleCallbacks(lock)
            lock.watchScreen(app)
            val real = if (pro == null) AndroidAppHost(app, files, vaultIo, lock, backupSets)
            else AndroidAppHost(app, files, vaultIo, lock, backupSets, billingLink = { _, _ -> pro })
            // So that looking at a screen for a while does not lock it.
            lock.setIdleTimeout(60 * 60_000L)
            args.getString("theme")?.let { real.setThemeMode(if (it == "dark") ThemeMode.DARK else ThemeMode.LIGHT) }
            ShowSession.real = real
            ShowSession.lock = lock
            ShowSession.fontScale = args.getString("font")?.toFloatOrNull()
            ShowSession.host = ShowHost(app, real, files, vaultIo)
            ShowLocked.on = flag("locked")
            ShowLocked.at = args.getString("at")?.toIntOrNull() ?: 0
        }
        // A new vault starts its trial at setup; without it the pages would look as after Pro ended.
        if (!fresh && pro == null) ShowSession.real!!.pro.startTrial()

        val activity = instrumentation.startActivitySync(
            Intent(app, ShowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        // What the trial says is said at an unlock, so for `pro` the app's own unlock screen is used, with the PIN put in here.
        val typed = if (pro != null) open?.copyOf() else null
        val vault = if (typed == null) open?.let { VaultStoreV2(files).unlock(it, hardware) } else null
        pin.fill(0)
        otherPin.fill(0)
        if (vault != null && flag("scan")) ShowScan.fill(ShowSession.host!!, vault)
        instrumentation.runOnMainSync {
            if (vault != null && flag("backup")) ShowSession.backupOf = vault else if (vault != null) ShowSession.real!!.vaultReady(vault)
            ShowSession.ready = true
        }
        if (typed != null) {
            Thread.sleep(2_000)
            instrumentation.runOnMainSync { (ShowSession.host as ShowHost).unlock?.submit(SecretBytes.adopt(typed)) }
        }
        Thread.sleep(2_500)
        Log.i("VaultShow", "READY ${activity.javaClass.simpleName}")

        Thread.sleep((args.getString("stay")?.toLongOrNull() ?: 600L) * 1000)
        instrumentation.runOnMainSync {
            ShowSession.lock?.lockNow()
            activity.finishAndRemoveTask()
        }
        Thread.sleep(500)
        clear(app)
        Log.i("VaultShow", "ENDED")
    }

    /** Everything this show writes, in the test package's own folders. WorkManager's database is left alone. */
    private fun clear(app: Application) {
        for (dir in listOf(app.filesDir, app.noBackupFilesDir)) {
            dir.listFiles().orEmpty().filterNot { it.name.startsWith("androidx.work") }.forEach(File::deleteRecursively)
        }
    }
}

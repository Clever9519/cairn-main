package app.fl

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import com.cairnlabs.core.camera.AndroidLockedCamera
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.LockedSession
import com.cairnlabs.core.camera.SecureCameraPreview
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.scan.AndroidScanPlatform
import com.cairnlabs.core.scan.InboxScanStore
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.ScanOutput
import com.cairnlabs.core.scan.ScanShareCopy
import com.cairnlabs.core.scan.ScanShareFiles
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.share.AndroidShareLauncher
import com.cairnlabs.core.ui.LockedCameraScreen
import com.cairnlabs.core.ui.LockedCameraStart
import com.cairnlabs.core.ui.LockedViewerState
import com.cairnlabs.core.ui.ember.EmberRoot
import com.cairnlabs.core.ui.ember.rememberAppearance
import com.cairnlabs.core.ui.theme.VaultTheme
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The locked camera (P17.2, "Capture while locked"): opened by the Capture tile or the Camera shortcut, with the vault
 * locked. It offers **Photo, Video and Scan** (P23.9: one shortcut for all three). Everything is sealed into the locked
 * inbox; nothing in the vault can be seen from here. What every locked window shares (FLAG_SECURE, over the lock
 * screen, the gate, the session ending on leaving) is [LockedWindow]'s.
 *
 * Leaving ends the session: a recording stops and is still sealed into the inbox, every preview and scan page is wiped,
 * and the activity finishes. Opening it again starts an empty session.
 *
 * **Scan mode (P23.3, the locked scanner)** has the vault's own scanner pages over the camera (Pages, Edit, Save,
 * Saved). A scan is sealed as a PDF or as photos ([InboxScanStore], VAULT_FORMAT §14.2) and folds into the vault at the
 * next unlock.
 *
 * - **Pages are plaintext in memory only**, wiped when the session ends ([ScanModel.end]): leaving mid-scan writes
 *   nothing. Back and Close with pages held ask "Discard?" first; Home, recents and the screen turning off do not.
 * - **Share** (plan §3, Owner's item 5): only the scan just made, from memory, through the share sheet. Its copy is
 *   written into a folder of its own in the private share folder ([ScanShareFiles], CLAUDE.md rule 6: "a scan shared
 *   from the locked scanner"), deleted when the share sheet returns or the session ends, and swept with `share/` at
 *   the next launch and on every lock. While the share sheet (or an app it opened) is in front, the session waits at
 *   most [LockedWindow.LEAVE_GRACE_MS]; the screen turning off ends it at once. Over the phone's lock screen the
 *   share sheet cannot show, so the phone (not the vault) is unlocked first.
 *
 * [ScanCapture] is this same window, opened already in Scan mode.
 */
open class Capture : LockedWindow() {

    private val session = LockedSession()
    private val viewer = LockedViewerState()
    private var camera: AndroidLockedCamera? = null
    private var model: CameraModel? = null

    private var pendingPermission: ((Boolean) -> Unit)? = null
    private val permissionPrompt = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val callback = pendingPermission
        pendingPermission = null
        callback?.invoke(granted)
    }

    /** The scanner's own thread: decoding, clean-up and the PDF, as in the vault (P18.6). */
    private var scanIo: ExecutorService? = null
    private var scan: ScanModel? = null

    private val shareFiles by lazy { ScanShareFiles(app.files) }

    /** The share sheet's copy now on disk, deleted when the share returns or the session ends. */
    private var shareCopy: ScanShareCopy? = null

    /** The share sheet, or the phone's unlock before it, is in front: leaving waits (at most a minute). */
    private var shareOut = false

    /**
     * The share in progress's answer to the scanner, called once ([answer]). If the session ends first (the phone's
     * unlock never answered, say), [endSession] answers it, so the files lent to the share are wiped then.
     */
    private var pendingDone: ((String?) -> Unit)? = null

    private val shareSheet = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { shareReturned() }

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (viewer.isOpen) {
                viewer.openAt = null
            } else if (!viewer.panels.closeQuick() && !backInScan()) {
                leave()
            }
        }
    }

    final override fun open() {
        val locked = AndroidLockedCamera(
            context = this,
            files = app.files,
            worker = app.vaultIo,
            session = session,
            askPermission = { name, onResult ->
                if (pendingPermission == null) {
                    pendingPermission = onResult
                    permissionPrompt.launch(name)
                }
            },
            phoneLocked = { phoneLocked() },
            keepScreenOn = { on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            },
            fullBrightness = { on ->
                window.attributes = window.attributes.apply {
                    screenBrightness = if (on) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            },
            // Review M5: no inbox.pub any more: the camera stops (a recording in progress is stopped and given up).
            onCannotSave = { model?.release() },
        )
        camera = locked
        val start = locked.start(proEnded)
        val m = if (start == LockedCameraStart.READY) locked.newModel(newScan()) else null
        model = m
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        onBackPressedDispatcher.addCallback(this, back)
        opened(m)
        setContent {
            // Ember (Android): the flag and Reduce motion for the camera; the camera itself is always dark.
            EmberRoot(rememberAppearance(app.host)) {
            VaultTheme(dark = true) {
                LockedCameraScreen(
                    start = start,
                    model = m,
                    session = session,
                    viewer = viewer,
                    preview = { cameraModel, modifier -> SecureCameraPreview(cameraModel, modifier) },
                    image = locked::image,
                    cannotSave = locked.cannotSave,
                    // Close waits for a photo being taken, as in the vault's camera (P8.8).
                    onClose = ::leave,
                    scan = scan,
                    onScanClose = ::leave,
                    onOpenApp = ::openAppForPro,
                    disguised = app.host.disguiseControl.current() != com.cairnlabs.core.protection.Disguise.DEFAULT,
                )
            }
            }
        }
    }

    /** The camera is made (null if there is none to open); [ScanCapture] puts it in Scan mode here. */
    protected open fun opened(model: CameraModel?) {}

    private fun phoneLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** The scan Scan mode adds pages to, sealed into the locked inbox (P23.3). */
    private fun newScan(): ScanModel {
        val io = Executors.newSingleThreadExecutor { task -> Thread(task, "locked-scanner").apply { isDaemon = true } }
        scanIo = io
        val made = ScanModel(
            store = InboxScanStore(InboxWriterV2(app.files)),
            // P34.3: the same engine as the vault's scanner, corner model included; it reads nothing of the vault.
            platform = AndroidScanPlatform(applicationContext),
            // Sealing on vault-io, as the locked camera's saves, so a locked save and an unlock's fold-in never overlap.
            worker = { task -> app.vaultIo.execute(task) },
            main = { task -> main.post(task) },
            now = System::currentTimeMillis,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
            scanWorker = { task -> runCatching { io.execute(task) } },
            // Saving while locked is never counted against the free limits (P11.3a): no allowance.
            sharer = { outputs, done -> share(outputs, done) },
        )
        // P36.9: this window uses the new look, so its scanner has the one-window editor too.
        made.oneWindow = app.host.emberUi
        scan = made
        return made
    }

    /** Back is the scanner's first (one step back); true if it took it. */
    private fun backInScan(): Boolean {
        val s = scan ?: return false
        if (s.step == ScanStep.SAVED) {
            leave()
            return true
        }
        return s.back()
    }

    /**
     * Back or Close (the camera's or the scanner's), and Done on the Saved page: pages not saved are asked about first
     * (P18.6), and a photo being taken is waited for (P8.8).
     */
    private fun leave() {
        val s = scan
        if (s != null && s.pageCount > 0) viewer.discardAsked = { close() } else close()
    }

    private fun close() {
        val m = model
        if (m == null) endAndFinish() else m.close { endAndFinish() }
    }

    override fun waitsOnLeave(): Boolean = shareOut

    override fun endSession() {
        shareOut = false
        answer(ScanModel.SHARE_FAILED)
        scan?.end()
        shareCopy?.let(::deleteCopy)
        shareCopy = null
        // The camera is released (a recording stops; its file is still sealed into the inbox when it finishes), and
        // every preview byte is wiped.
        viewer.openAt = null
        model?.release()
        camera?.end()
        scanIo?.shutdown()
    }

    // ---- Share ----------------------------------------------------------------------

    private fun share(outputs: List<ScanOutput>, reply: (String?) -> Unit) {
        if (ended) return reply(ScanModel.SHARE_FAILED)
        pendingDone = reply
        val done: (String?) -> Unit = ::answer
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !phoneLocked()) return copyAndShare(outputs, done)
        // Over the phone's lock screen the share sheet would wait behind it: the phone is unlocked first, not the vault.
        shareOut = true
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    shareOut = false
                    if (ended) done(ScanModel.SHARE_FAILED) else copyAndShare(outputs, done)
                }

                override fun onDismissCancelled() {
                    shareOut = false
                    done(UNLOCK_PHONE)
                }

                override fun onDismissError() {
                    shareOut = false
                    done(UNLOCK_PHONE)
                }
            },
        )
    }

    /** The copy is written on vault-io (behind the launch sweep and any lock's sweep), then the share sheet opens. */
    private fun copyAndShare(outputs: List<ScanOutput>, done: (String?) -> Unit) {
        app.vaultIo.execute {
            val copy = if (ended) null else shareFiles.write(outputs)
            main.post {
                if (copy == null) return@post done(ScanModel.SHARE_FAILED)
                if (ended) {
                    deleteCopy(copy)
                    return@post done(ScanModel.SHARE_FAILED)
                }
                shareCopy?.let(::deleteCopy)
                shareCopy = copy
                val opened = runCatching {
                    val uris = copy.files.map {
                        FileProvider.getUriForFile(this, AndroidShareLauncher.authority(this), File(filesDir, it.path))
                    }
                    val chooser = chooserFor(AndroidShareLauncher.intentFor(uris, copy.files.map { it.mimeType }))
                    shareOut = true
                    shareSheet.launch(chooser)
                }.isSuccess
                if (opened) {
                    done(null)
                } else {
                    shareOut = false
                    shareCopy = null
                    deleteCopy(copy)
                    done(ScanModel.SHARE_FAILED)
                }
            }
        }
    }

    /** Answers the scanner once: the first answer counts, a late one (after the session ended) is dropped. */
    private fun answer(failed: String?) {
        val done = pendingDone ?: return
        pendingDone = null
        done(failed)
    }

    /** The system chooser, without this app itself (its aliases take shares, P9.2). */
    private fun chooserFor(intent: Intent): Intent {
        val chooser = Intent.createChooser(intent, null)
        val own = runCatching {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName == packageName }
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        }.getOrDefault(emptyList())
        if (own.isNotEmpty()) chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.toTypedArray())
        return chooser
    }

    /** The share sheet is over: its copy goes now. */
    private fun shareReturned() {
        shareOut = false
        shareCopy?.let(::deleteCopy)
        shareCopy = null
    }

    private fun deleteCopy(copy: ScanShareCopy) {
        runCatching { revokeUriPermission(AndroidShareLauncher.folderUri(this), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        app.vaultIo.execute { shareFiles.delete(copy) }
    }

    private companion object {
        const val UNLOCK_PHONE = "Unlock your phone to share the scan. Your vault stays locked."
    }
}

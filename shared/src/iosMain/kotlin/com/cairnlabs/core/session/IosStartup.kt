package com.cairnlabs.core.session

import com.cairnlabs.core.backup.auto.IosBackups
import com.cairnlabs.core.crypto.AesGcmShim
import com.cairnlabs.core.crypto.EnclaveShim
import com.cairnlabs.core.crypto.IosKeychain
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.IosClock
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.io.IosFolders
import com.cairnlabs.core.io.IosVaultFileSystem
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSThread
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIApplication
import platform.UIKit.UITextFieldTextDidChangeNotification
import platform.UIKit.UITextViewTextDidChangeNotification
import platform.UIKit.UIViewController
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationProtectedDataWillBecomeUnavailable
import platform.UIKit.UIWindowScene
import platform.posix.QOS_CLASS_UTILITY
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

/**
 * The iPhone app's start (P33.5, P33.4). The Xcode app calls only [launch] (with the two Swift key shims), [attach]
 * and [detach]; everything else stays inside.
 * The order is [IosLaunch]'s, tested on the PC; this gives it the real objects.
 *
 * **Main thread only.** The vault's work runs on [worker], its one serial queue; the "do not back up" walk on a
 * separate low-priority queue, so an unlock never waits for it.
 */
object IosStartup {
    /** The vault's one serial queue: the launch sweep, the sweep after each lock, and the unlocked vault's work. */
    private val workerQueue = dispatch_queue_create("worker", null)

    /** Set once [launch] has run. */
    private var started: Started? = null

    /** The cover window and the capture watch of the scene attached last. */
    private var coverWindow: IosCoverWindow? = null
    private var captureWatch: IosCaptureWatch? = null

    /** `UIApplication.isProtectedDataAvailable`, kept here so the worker can read it: UIKit is main thread only. */
    @kotlin.concurrent.Volatile
    private var protectedData = false

    /** The running app's lock and screenshot notice. Null before [launch]. */
    internal val lock: IosLockDriver? get() = started?.driver
    internal val screenshotNotice: ScreenshotNotice? get() = started?.notice

    /** The Keychain, the Enclave key, the Face ID slot, unlock, setup and the eraser (P33.4). Null before [launch]. */
    internal var keys: IosKeys? = null
        private set

    private class Started(val driver: IosLockDriver, val notice: ScreenshotNotice)

    /** The two roots, kept for the app host (P33.6). Set by [launch]. */
    private var files: IosVaultFileSystem? = null
    private var noBackup: IosVaultFileSystem? = null

    /** P33.14a: automatic backup to a folder. Set by [launch]; it needs no screen, so iPhone can run it in the background. */
    private var backups: IosBackups? = null

    /** The app host behind the Compose screens (P33.6), made by the first [contentController]. */
    private var host: IosAppHost? = null

    /** The Compose screens' view controller, to present Apple's pickers from. */
    private var content: UIViewController? = null

    /**
     * From `application(didFinishLaunchingWithOptions:)`, before any window. Once per process; a second call does
     * nothing.
     *
     * @param enclave the Secure Enclave key agreement (Swift, `iosApp/CairnKeys/`), VAULT_FORMAT §25.1 and §25.2.
     * @param aes AES-256-GCM from CryptoKit, for the Face ID slot only (§25.3).
     */
    fun launch(enclave: EnclaveShim, aes: AesGcmShim) {
        check(NSThread.isMainThread) { "main thread only" }
        if (started != null) return
        // 1. libsodium, both roots, the sweeps (no locked-camera files on iPhone: P33.15's extension empties its own).
        VaultCrypto.initialize()
        val files = IosFolders.files()
        val noBackup = IosFolders.noBackup()
        this.files = files
        this.noBackup = noBackup
        val housekeeping = Housekeeping(files, noBackup)
        val keychain = IosKeychain()
        val madeKeys = IosKeys(files, keychain, enclave, aes, worker = ::onWorker)
        keys = madeKeys
        watchProtectedData()
        val madeBackups = IosBackups(
            files = files, noBackup = noBackup, backgroundTime = AppBackgroundTime(),
            worker = ::onWorker, main = ::onMain, phoneLocked = { !protectedData },
            keychain = keychain,
        )
        backups = madeBackups
        madeKeys.forgetBackups = { madeBackups.sets.forget() }
        // Must be before this returns to iOS (didFinishLaunching).
        madeBackups.register()
        IosLaunch(
            files = files,
            worker = ::onWorker,
            lowPriority = ::onLowPriority,
            // 2 and 3: the lock, covered from the start, then the app's lifecycle and the screenshot observer.
            startLocking = { startLocking(housekeeping, madeBackups) },
            sweep = {
                housekeeping.atLaunch()
                com.cairnlabs.core.share.IosShareInbox.collect(files)
                com.cairnlabs.core.share.IosShareInbox.mirror(files)
            },
            protectedDataAvailable = { protectedData },
            keepOutOfSystemBackup = listOf({ files.keepOutOfSystemBackup() }, { noBackup.keepOutOfSystemBackup() }, { com.cairnlabs.core.smart.IosModelDisk().keepOutOfBackup(); Unit }),
            // 4. An erase the app was killed in is finished, every Keychain item with it (as Android's finishIfPending).
            // A failure must not end the app at every launch: the slot table went first, so nothing opens either way.
            // The backup set on the phone and the folder's saved permission go with it.
            finishEraseCutShort = {
                val erased = runCatching { madeKeys.eraser.finishIfPending() }.getOrDefault(false)
                if (erased) runCatching { madeBackups.sets.forget() }
            },
            // 5. No vault for certain (IosLaunch decides): the app's old Keychain items go, since iOS can keep them
            // after an uninstall (CLAUDE.md, rule 2 on iPhone).
            forgetOldKeychainItems = { keychain.deleteAll() },
        ).launch()
    }

    /**
     * From `scene(_:willConnectTo:options:)`, before the content window is shown: the cover window, up from its first
     * frame, then the capture watch with its first reading. A scene that replaces an earlier one gets its own.
     * **iPhone only**: one scene at a time; an iPad's several windows would need one cover per scene.
     */
    fun attach(scene: UIWindowScene) {
        check(NSThread.isMainThread) { "main thread only" }
        val driver = checkNotNull(started) { "launch first" }.driver
        captureWatch?.stop()
        val earlier = coverWindow
        coverWindow = IosCoverWindow(scene, driver.cover)
        earlier?.remove() // after the new one is up
        // Test builds: the screen may be recorded, so bugs can be shown (Owner, Dec 23). See COVER_WHILE_RECORDING.
        if (COVER_WHILE_RECORDING) captureWatch = IosCaptureWatch(scene) { driver.captureChanged(it) }.also { it.start() }
    }

    /**
     * From `sceneDidDisconnect(_:)`: stops the capture watch and removes the cover window, only if they belong to
     * [scene]. The driver keeps its state; the next [attach] makes a new cover from it and reads the capture state again.
     */
    fun detach(scene: UIWindowScene) {
        check(NSThread.isMainThread) { "main thread only" }
        captureWatch?.takeIf { it.scene === scene }?.let {
            it.stop()
            captureWatch = null
        }
        coverWindow?.takeIf { it.scene === scene }?.let {
            it.remove()
            coverWindow = null
        }
    }

    /**
     * P33.6, **Debug builds only** (`SceneDelegate`): today's Compose screens, for testing on the iPhone before the
     * SwiftUI screens exist. One per process; a second call returns the same one. Main thread, after [launch].
     */
    fun contentController(): UIViewController {
        check(NSThread.isMainThread) { "main thread only" }
        content?.let { return it }
        val started = checkNotNull(started) { "launch first" }
        val madeKeys = checkNotNull(keys)
        val made = IosAppHost(
            files = checkNotNull(files),
            noBackup = checkNotNull(noBackup),
            lock = started.driver,
            keys = madeKeys,
            backups = checkNotNull(backups),
            worker = madeKeys.worker,
            main = ::onMain,
            root = { content },
            screenshotNotice = started.notice,
        )
        host = made
        // Rule 7 and the older models at every launch, not only once a Smart feature is used. Nothing is fetched.
        onWorker { made.checkModelFiles() }
        val controller = ComposeUIViewController { made.Content() }
        content = controller
        return controller
    }

    /**
     * P33.9, **Debug builds only** (as [contentController]): the first-run screens' models for the SwiftUI layer
     * (`iosApp/Cairn/Screens`). Main thread, after [contentController].
     */
    fun firstRun(): IosFirstRun {
        check(NSThread.isMainThread) { "main thread only" }
        val made = checkNotNull(host) { "contentController first" }
        return IosFirstRun(made.nav, made.firstRun)
    }

    /**
     * P33.10, **Debug builds only** (as [contentController]): the SwiftUI Photos tab's models (`iosApp/Cairn/Photos`).
     * Main thread, after [contentController].
     */
    fun gallery(): IosGallery {
        check(NSThread.isMainThread) { "main thread only" }
        return IosGallery(checkNotNull(host) { "contentController first" })
    }

    /**
     * A touch anywhere in the app's window (`SceneDelegate`'s window, before it is handled): the idle lock counts from
     * now, as Android's `dispatchTouchEvent` does. Main thread.
     */
    fun userInteraction() {
        started?.driver?.userInteraction()
    }

    /**
     * Text changed in a field of the app: the owner is typing on the phone's keyboard, which is another window, so
     * [userInteraction] does not hear it. It moves the idle lock only, as Android's. What was typed is never read here.
     */
    private fun watchTyping(driver: IosLockDriver) {
        for (name in listOf(UITextFieldTextDidChangeNotification, UITextViewTextDidChangeNotification)) {
            NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) { driver.used(OwnerUse.ACTIVE) }
        }
    }

    private fun startLocking(housekeeping: Housekeeping, backups: IosBackups) {
        val manager = LockManager(
            clock = IosClock::sinceBootMs,
            background = ::onWorker,
            // Rule 6: the share and recording copies go at every lock, on the worker.
            onLocked = {
                onWorker {
                    housekeeping.onLock()
                    // Build 23 (parked until App Groups): the shared folder keeps the current header and inbox key.
                    files?.let { com.cairnlabs.core.share.IosShareInbox.mirror(it) }
                }
            },
            asleepMs = IosClock::asleepMs,
            // P33.14a: the backup set is sealed while the keys are still there; the copy to the folder needs none.
            // Build 15 (Owner: "locking while typing does lose" the note): every lock, the Lock button and the idle
            // lock included, saves the open note first, while the keys are still there.
            beforeLock = { vault ->
                runCatching { host?.saveOpenNote() }
                backups.beforeLock(vault)
            },
            afterUnlock = { vault ->
                backups.afterUnlock(vault)
                files?.let { f -> onWorker { com.cairnlabs.core.share.IosShareInbox.mirror(f) } }
            },
        )
        val driver = IosLockDriver(
            manager = manager,
            clock = IosClock::sinceBootMs,
            timer = MainTimer(),
            backgroundTime = AppBackgroundTime(),
            post = ::onMain,
            afterWork = { block -> onWorker { onMain(block) } },
            onCover = { coverWindow?.show(it) },
        )
        val notice = ScreenshotNotice(manager) { driver.covered }
        started = Started(driver, notice)
        watchTyping(driver)
        IosLifecycle(
            driver, onScreenshot = { notice.onScreenshot() }, readCapture = { captureWatch?.read() },
            // On the serial worker, so it runs before the unlock's own work, which folds the inbox in.
            onForeground = { files?.let { f -> onWorker { com.cairnlabs.core.share.IosShareInbox.collect(f) } } },
        ).start()
    }

    private fun watchProtectedData() {
        protectedData = UIApplication.sharedApplication.protectedDataAvailable
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationProtectedDataDidBecomeAvailable, null, null) { protectedData = true }
        center.addObserverForName(UIApplicationProtectedDataWillBecomeUnavailable, null, null) { protectedData = false }
    }

    private fun onWorker(block: () -> Unit) = dispatch_async(workerQueue, block)

    private fun onLowPriority(block: () -> Unit) =
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u), block)

    private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)
}

/**
 * Rule 4 on iPhone: the cover hides the app while the screen is recorded, mirrored or shared. **Off in test builds**
 * (Owner, Dec 23: he records the screen to show bugs, and takes screenshots). The release build turns it back on:
 * docs/IOS_HANDOFF.md lists it among the release steps.
 */
internal const val COVER_WHILE_RECORDING = false

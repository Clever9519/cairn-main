package app.fl

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import com.cairnlabs.core.BackEdge
import androidx.activity.compose.setContent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cairnlabs.core.VaultApp
import com.cairnlabs.core.session.touchUse

/**
 * The only Activity. It hosts [VaultApp] from commonMain and nothing else, so the
 * UI stays shareable with a future iOS target.
 */
class Main : ComponentActivity() {

    /**
     * The system photo picker (P6.2): no storage permission, photos and videos
     * only. Registered before the Activity starts, as the result API requires.
     */
    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        (application as App).host.onPicked(uris)
    }

    /**
     * P32.3: the system photo picker for the scanner's "+": photos only, numbered in the order they are tapped
     * (ordered selection, where the phone's picker has it), at most as many as the scan still has room for.
     */
    private val scanPicker = registerForActivityResult(ScanPhotos()) { uris ->
        (application as App).host.onScanPicked(uris)
    }

    private val launchScanPicker: (Int) -> Unit = { max -> scanPicker.launch(max) }

    /** One runtime permission's prompt: CAMERA (P7.1) when the camera opens, RECORD_AUDIO (P7.3) for Video. */
    private val permissionPrompt = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        (application as App).host.onPermissionResult(granted)
    }

    private val askPermission: (String) -> Unit = { name -> permissionPrompt.launch(name) }

    /**
     * The phone's own camera app (P8.6). Its result also arrives after the
     * process was killed and restarted while the camera app was open; the host
     * then empties the temp folder and says so at the next unlock (F7).
     */
    private val phoneCamera = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        (application as App).host.onPhoneCameraResult(result.resultCode == RESULT_OK)
    }

    /** It fades in over the black cover, in place of the phone's own way of opening an app (P36.20). */
    private val launchPhoneCamera: (android.content.Intent) -> Unit = { intent ->
        phoneCamera.launch(
            intent,
            androidx.core.app.ActivityOptionsCompat.makeCustomAnimation(this, com.cairnlabs.core.R.anim.phone_camera_in, com.cairnlabs.core.R.anim.phone_camera_hold),
        )
    }

    /**
     * The share sheet, with the clean copies of shared items (P9.1), or another
     * app opening a file from the vault (P16.5). Its result means that came
     * back, whatever the chosen app did: the host then revokes the grants and
     * deletes the copies.
     */
    private val share = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        (application as App).host.onShareResult()
    }

    private val launchShare: (android.content.Intent) -> Unit = { intent -> share.launch(intent) }

    /** The system file picker, to choose a backup to restore from on first run (P10.2). */
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        (application as App).host.onBackupPicked(uri)
    }

    private val launchOpenBackup: () -> Unit = { openBackup.launch(arrayOf("*/*")) }

    /** The system file picker, to choose files of any type to add to the vault (P16.5). */
    private val openFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        (application as App).host.onFilesPicked(uris)
    }

    private val launchOpenFiles: (Array<String>) -> Unit = { types -> openFiles.launch(types) }

    /** The system folder picker, to choose where the automatic backup goes (P10.7f). */
    private val openTree = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        (application as App).host.onFolderPicked(if (result.resultCode == RESULT_OK) result.data?.data else null)
    }

    private val launchOpenTree: (android.content.Intent) -> Unit = { intent -> openTree.launch(intent) }

    /**
     * Google's account screens, for signing in to Drive backup (P10.8f). Play
     * services hands over an IntentSender, and the answer goes to the host.
     */
    private val googleAccount = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        // P29.1: the intent goes on whatever the code, since Google's refusal comes in one.
        (application as App).host.onIntentSenderResult(result.resultCode, result.data)
    }

    private val launchIntentSender: (android.content.IntentSender) -> Unit = { sender ->
        googleAccount.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
    }

    /**
     * The system "save as" picker, to choose where one file is exported
     * (P16.5). Built at each launch, because `CreateDocument` fixes its type
     * when it is registered and a file keeps its own.
     */
    private val createFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        (application as App).host.onExportDocumentCreated(if (result.resultCode == RESULT_OK) result.data?.data else null)
    }

    private val launchCreateFile: (String, String) -> Unit = { name, mimeType ->
        createFile.launch(
            android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType(mimeType)
                .putExtra(android.content.Intent.EXTRA_TITLE, name),
        )
    }

    private val launch: () -> Unit = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }

    /**
     * Back closes the viewer while it is open (P6.3); otherwise the default, leaving the app. On Android 14 and
     * later the gesture's progress goes to the owner's preview, if it set one (P22.4 the viewer, P36.4 pages).
     */
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = (application as App).host.onBack()

        override fun handleOnBackStarted(backEvent: BackEventCompat) = (application as App).host.onBackStarted(
            when (backEvent.swipeEdge) {
                BackEventCompat.EDGE_LEFT -> BackEdge.LEFT
                BackEventCompat.EDGE_RIGHT -> BackEdge.RIGHT
                else -> BackEdge.NONE
            },
        )

        override fun handleOnBackProgressed(backEvent: BackEventCompat) = (application as App).host.onBackProgressed(backEvent.progress)

        override fun handleOnBackCancelled() = (application as App).host.onBackCancelled()
    }

    private val backEnabled: (Boolean) -> Unit = { back.isEnabled = it }

    /** The viewer hides the status and navigation bars on a tap (P6.3); a swipe from the edge shows them briefly. */
    private val systemBars: (Boolean) -> Unit = { hidden ->
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** Dark bar icons over light screens, light icons over dark ones (P8.2). */
    private val lightSystemBars: (Boolean) -> Unit = { light ->
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = light
        controller.isAppearanceLightNavigationBars = light
    }

    /** While a video plays (P6.4), through the window rather than a wake lock. */
    /** P36.13: sideways on tablets and open foldables only. */
    private val turning = com.cairnlabs.core.ScreenTurning(this)
    private val keepUpright: (Boolean) -> Unit = { on -> turning.keepUpright = on }

    /** A fold, a turn, a resize or another display: the window stays; only whether it may turn is asked again. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        turning.changed()
    }

    private val keepScreenOn: (Boolean) -> Unit = { on ->
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** The front camera's screen flash (P8.4): full brightness while the screen is white, then the phone's own. */
    private val fullBrightness: (Boolean) -> Unit = { on ->
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /**
     * P15.4: the recent-apps card carries the current launcher look's name and icon, at each start and after a
     * switch in Settings (the task was started through whichever alias was on then).
     */
    private val refreshRecents: () -> Unit = {
        (application as App).host.androidDisguise.applyTaskDescription(this)
    }

    /**
     * After a disguise switch (P15.4 review I2): lock, then end this task and every other task of the app, so no recent-apps
     * card started through the alias that is now off is left (a tap on it, after the process died, could not start anything).
     * The vault is locked first, as a lock on leaving the app would.
     */
    private val closeForSwitch: () -> Unit = {
        (application as App).host.lockNow()
        runCatching { getSystemService(android.app.ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() } }
        finishAndRemoveTask()
    }

    /**
     * P17.3: after a share saved while locked (or cancelled), back to the app that shared: the vault's task goes
     * behind it. The activity stays, so the share's read grants last until the save is done.
     */
    private val leaveShare: () -> Unit = {
        if (!moveTaskToBack(true)) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // FLAG_SECURE is set before any content exists, so there is no frame in
        // which vault content could reach a screenshot or the recents thumbnail
        // (CLAUDE.md security rule 4). Every later window that shows vault
        // content — the camera in Phase 7 included — must do the same. The
        // phone's own camera app (P8.6) is another app's window, which this
        // flag cannot cover (rule 4).
        //
        // P13.1: the debug screenshot build (-Pvault.allowScreenshots=true) is the only
        // thing allowed to leave this off, and never for release.
        if (!com.cairnlabs.core.ScreenCapturePolicy.allowed) window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        // P32.15: Android never takes the recents picture of this window, in any build. Reopening the app shows that
        // picture until the first new frame, and in the screenshot build (no FLAG_SECURE) it was the gallery, seen for
        // a moment before the unlock pad. With FLAG_SECURE (every other build) it was already blank; this keeps it so.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)

        super.onCreate(savedInstanceState)
        drawBehindSystemBars()
        val host = (application as App).host
        host.launchPicker = launch
        host.launchScanPicker = launchScanPicker
        host.systemBars = systemBars
        host.lightSystemBars = lightSystemBars
        host.keepScreenOn = keepScreenOn
        host.keepUpright = keepUpright
        turning.apply()
        host.fullBrightness = fullBrightness
        host.requestPermission = askPermission
        host.launchPhoneCamera = launchPhoneCamera
        host.launchShare = launchShare
        host.launchOpenBackup = launchOpenBackup
        host.launchOpenFiles = launchOpenFiles
        host.launchCreateFile = launchCreateFile
        host.launchOpenTree = launchOpenTree
        host.launchIntentSender = launchIntentSender
        host.backEnabled = backEnabled
        host.refreshTaskDescription = refreshRecents
        host.closeForDisguise = closeForSwitch
        host.leaveShare = leaveShare
        // P17.4: the intruder photo's camera binds to this Activity's lifecycle (the unlock screen's).
        host.lifecycleOwner = this
        // A new window, not a recreation: any close a switch asked for has happened (the system may have ended the old task
        // itself), so it must not fire later, for example when the phone camera app covers this one (P15.4 #12).
        if (savedInstanceState == null) host.androidDisguise.onTaskStarted()
        host.androidDisguise.repairIfNeeded()
        // P17.2: the Capture shortcut follows the switch, and the launcher entry that is on now.
        host.androidCameraWhileLocked.repair()
        refreshRecents()
        onBackPressedDispatcher.addCallback(this, back)
        back.isEnabled = host.handlesBack
        setContent {
            VaultApp(host)
        }
        // P9.2: started by another app's share. Not again when the Activity is recreated.
        if (savedInstanceState == null) noteOpening(intent)
        if (savedInstanceState == null) takeShare(intent)
        if (savedInstanceState == null) takeScanAfterUnlock(intent)
        if (savedInstanceState == null) takeRecordAfterUnlock(intent)
        if (savedInstanceState == null) takeProAfterUnlock(intent)
    }

    /** The owner goes to another app or Home. Not called for a call or an alarm that covers this one (rule 5, a video being saved). */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        (application as App).lock.ownerLeaves()
    }

    /** singleTask (P9.2): a share while the vault's task exists arrives here. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        noteOpening(intent)
        takeShare(intent)
        takeScanAfterUnlock(intent)
        takeRecordAfterUnlock(intent)
        takeProAfterUnlock(intent)
    }

    /** Rule 5, a video being saved: only the app's own icon, and the recent apps, which bring no intent, count as the owner opening it again. */
    private fun noteOpening(intent: android.content.Intent?) {
        if (intent?.action == android.content.Intent.ACTION_MAIN && intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)) return
        (application as App).lock.openedFromOutside()
    }

    /**
     * P23.3: the Scan shortcut, refused while locked (the switch off; Pro ended asks for Pro instead, P24.5), opens
     * the unlock screen with this, and the vault's own scanner opens after the unlock. Only the scanner the owner then
     * sees: nothing is saved or shown.
     */
    private fun takeScanAfterUnlock(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(EXTRA_SCAN_AFTER_UNLOCK, false) != true) return
        (application as App).host.scanAfterUnlock = true
        intent.removeExtra(EXTRA_SCAN_AFTER_UNLOCK)
    }

    /** P23.4: as [takeScanAfterUnlock], for the refused Record shortcut ([RecordCapture]) and the vault's own recorder. */
    private fun takeRecordAfterUnlock(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(EXTRA_RECORD_AFTER_UNLOCK, false) != true) return
        (application as App).host.recordAfterUnlock = true
        intent.removeExtra(EXTRA_RECORD_AFTER_UNLOCK)
    }

    /**
     * P24.5: Open the app, from a home-screen shortcut opened after Pro ended ([LockedWindow.openAppForPro]): the Pro
     * sheet for "Capture while locked" after the unlock. Only a sheet: nothing is bought or checked from the shortcut.
     */
    private fun takeProAfterUnlock(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(EXTRA_PRO_AFTER_UNLOCK, false) != true) return
        (application as App).host.proAfterUnlock = true
        intent.removeExtra(EXTRA_PRO_AFTER_UNLOCK)
    }

    private fun takeShare(intent: android.content.Intent?) {
        if (intent == null) return
        if (intent.action != android.content.Intent.ACTION_SEND && intent.action != android.content.Intent.ACTION_SEND_MULTIPLE) return
        (application as App).host.onSharedIn(intent)
        // Handled once: a later recreation must not bring it back.
        setIntent(android.content.Intent(this, Main::class.java))
    }

    /**
     * A switch was made and the app leaves the screen before OK was tapped (Home, the lock screen): the same close, so the old
     * card does not stay (P15.4 review I2). Not while finishing, and not for a rotation (configChanges keeps this Activity).
     */
    override fun onStop() {
        super.onStop()
        val disguise = (application as App).host.androidDisguise
        if (disguise.closePending && !isFinishing) disguise.closeApp()
        // P23.3: left without unlocking: the scanner is not opened at some later unlock.
        if (!isChangingConfigurations && !(application as App).host.isUnlocked()) (application as App).host.scanAfterUnlock = false
        if (!isChangingConfigurations && !(application as App).host.isUnlocked()) (application as App).host.recordAfterUnlock = false
        if (!isChangingConfigurations && !(application as App).host.isUnlocked()) (application as App).host.proAfterUnlock = false
    }

    override fun onDestroy() {
        val host = (application as App).host
        // Finishing for good: a prompt or camera request it started can never be answered now (P15.4 #9, #12).
        if (isFinishing) host.onActivityFinishing()
        if (host.launchPicker === launch) host.launchPicker = null
        if (host.launchScanPicker === launchScanPicker) host.launchScanPicker = null
        if (host.systemBars === systemBars) host.systemBars = null
        if (host.lightSystemBars === lightSystemBars) host.lightSystemBars = null
        if (host.keepScreenOn === keepScreenOn) host.keepScreenOn = null
        if (host.keepUpright === keepUpright) host.keepUpright = null
        if (host.fullBrightness === fullBrightness) host.fullBrightness = null
        if (host.requestPermission === askPermission) host.requestPermission = null
        if (host.launchPhoneCamera === launchPhoneCamera) host.launchPhoneCamera = null
        if (host.launchShare === launchShare) host.launchShare = null
        if (host.launchOpenBackup === launchOpenBackup) host.launchOpenBackup = null
        if (host.launchOpenFiles === launchOpenFiles) host.launchOpenFiles = null
        if (host.launchCreateFile === launchCreateFile) host.launchCreateFile = null
        if (host.launchOpenTree === launchOpenTree) host.launchOpenTree = null
        if (host.launchIntentSender === launchIntentSender) host.launchIntentSender = null
        if (host.backEnabled === backEnabled) host.backEnabled = null
        if (host.refreshTaskDescription === refreshRecents) host.refreshTaskDescription = null
        if (host.closeForDisguise === closeForSwitch) host.closeForDisguise = null
        if (host.leaveShare === leaveShare) host.leaveShare = null
        if (host.lifecycleOwner === this) host.lifecycleOwner = null
        super.onDestroy()
    }

    /**
     * Every touch or key press in the app resets the idle lock (P4.5), and tells
     * the lock the owner is back from a system screen drawn over the app (P10.10).
     *
     * Not `onUserInteraction()`: Android also calls that when this Activity starts
     * another one, such as the share sheet or the photo picker, just after the
     * grace token is taken. The lock then took the owner to be back, and a sheet
     * left open never locked the vault (phone check P9.1, 2026-11-19).
     *
     * A finger still moving or lifting counts too, for the idle lock only ([touchUse]). This sees the app's main
     * window and no other: a dialog, a sheet, a menu and the keyboard are windows of their own, and report through
     * `ui/OwnerUse.kt`.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        touchUse(ev.actionMasked)?.let((application as App).lock::used)
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            // P17.3 review M1: a tap on Save to vault that another app's window covers is dropped (tapjacking), and
            // only there, so a screen dimmer or a chat bubble still lets every other tap through.
            if ((application as App).host.lockedShare.dropsObscuredTap(ev.x, ev.y, obscured(ev))) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun obscured(ev: android.view.MotionEvent): Boolean {
        val partly = if (android.os.Build.VERSION.SDK_INT >= 29) android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED else 0
        return ev.flags and (android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED or partly) != 0
    }

    // ComponentActivity marks its own override restricted; an app overriding the platform method is fine.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) (application as App).lock.userInteraction()
        return super.dispatchKeyEvent(event)
    }

    companion object {
        /** P23.3: from the refused Scan shortcut ([ScanCapture]): the vault's scanner after the unlock. */
        const val EXTRA_SCAN_AFTER_UNLOCK = "app.fl.SCAN_AFTER_UNLOCK"

        /** P23.4: from the refused Record shortcut ([RecordCapture]): the vault's recorder after the unlock. */
        const val EXTRA_RECORD_AFTER_UNLOCK = "app.fl.RECORD_AFTER_UNLOCK"

        /** P24.5: from Open the app on a shortcut opened without Pro: the Pro sheet after the unlock. */
        const val EXTRA_PRO_AFTER_UNLOCK = "app.fl.PRO_AFTER_UNLOCK"
    }
}

/**
 * P32.3: the scanner's picker. One photo of room is the single picker (the multiple one needs room for two); more is
 * the multiple picker capped at the room. Both ask for ordered selection; the URIs come back in the picker's order.
 * Either answer is read the same way (the multiple contract reads the single one's URI too), so nothing has to be
 * remembered between the two calls.
 */
private class ScanPhotos : ActivityResultContract<Int, List<Uri>>() {
    override fun createIntent(context: Context, input: Int): Intent {
        val request = PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
            .setOrderedSelection(true)
            .build()
        return if (input <= 1) {
            ActivityResultContracts.PickVisualMedia().createIntent(context, request)
        } else {
            ActivityResultContracts.PickMultipleVisualMedia(input.coerceAtMost(MAX)).createIntent(context, request)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> =
        ActivityResultContracts.PickMultipleVisualMedia(MAX).parseResult(resultCode, intent)

    private companion object {
        /** A scan's page limit; the system picker's own limit is higher. */
        const val MAX = 30
    }
}

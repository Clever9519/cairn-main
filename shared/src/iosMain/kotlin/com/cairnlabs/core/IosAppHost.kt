package com.cairnlabs.core

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.cairnlabs.core.camera.iosSchedule
import com.cairnlabs.core.backup.IosPickedBackup
import com.cairnlabs.core.backup.IosPickedSet
import com.cairnlabs.core.backup.IosPickedUrl
import com.cairnlabs.core.crypto.Argon2idCalibrator
import com.cairnlabs.core.crypto.LibsodiumArgon2idProbe
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.addToCategory
import com.cairnlabs.core.engine.v2.addToNewCategory
import com.cairnlabs.core.engine.v2.addToPerson
import com.cairnlabs.core.engine.v2.chooseCategoryThumb
import com.cairnlabs.core.engine.v2.choosePersonThumb
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.engine.v2.corrected
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.deleteSmartResults
import com.cairnlabs.core.engine.v2.editSmartPeople
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.holdsADecoysAreas
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.session.isSurelyMain
import com.cairnlabs.core.engine.v2.knowSmartModels
import com.cairnlabs.core.engine.v2.nameOrAsk
import com.cairnlabs.core.engine.v2.notThisPerson
import com.cairnlabs.core.engine.v2.recordShardSizes
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.engine.v2.removeFromCategory
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.setColoursOn
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.engine.v2.setSmartPlace
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.shownItems
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartEntries
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.engine.v2.smartSaved
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.engine.v2.undoCorrection
import com.cairnlabs.core.smart.kind
import com.cairnlabs.core.smart.smartFile
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.IosDocumentPicker
import com.cairnlabs.core.imports.IosMediaImporter
import com.cairnlabs.core.imports.IosPhotoPicker
import com.cairnlabs.core.imports.PickResult
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.media.IosMissingThumbnails
import com.cairnlabs.core.media.IosPhotos
import com.cairnlabs.core.media.IosThumbnailSource
import com.cairnlabs.core.session.DuressErase
import com.cairnlabs.core.session.IosKeys
import com.cairnlabs.core.session.IosLockDriver
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.settings.SettingsSaver
import com.cairnlabs.core.settings.readProtectionInfo
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.ui.BackgroundSignal
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlin.concurrent.AtomicReference
import kotlin.native.ref.WeakReference
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.Foundation.NSProcessInfoThermalStateDidChangeNotification
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.lowPowerModeEnabled
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.valueForKey
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryLevelDidChangeNotification
import platform.UIKit.UIDeviceBatteryStateDidChangeNotification
import platform.UIKit.UIScreen
import platform.UIKit.UIViewController
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_attr_make_with_qos_class
import platform.darwin.dispatch_queue_create
import platform.posix.QOS_CLASS_USER_INITIATED
import platform.posix.QOS_CLASS_UTILITY

/**
 * [AppHost] on iPhone (P33.6): today's Compose screens over the iPhone's own pieces, **for testing only**. It is shown
 * only in Debug builds (`SceneDelegate`), never shipped: SwiftUI screens replace it from P33.7 (plan §3.1, option A as
 * a step).
 *
 * What works: setup, unlock (PIN, pattern, Face ID), repair, lock, restore from a backup file or a backup set in a
 * folder picked in the Files app, photos added from Apple's picker, the grid and the photo viewer, and every setting
 * that is shared code (decoy, duress, change of secret, recovery words, storage, unlock history).
 *
 * P33.11: the camera and the scanner work (Apple's camera, Vision for page corners), drawn by the SwiftUI camera.
 *
 * P33.12: sound recordings, files, notes and the journal, drawn in SwiftUI.
 *
 * What is off, until its own step: automatic backup, Drive, sync and Pro (P33.14, P33.16; every Pro feature is allowed meanwhile, as `ItemAllowance.none`).
 * Smart features: colours, photo search and Categories, faces and the People page, speech to text (all on Core ML with
 * Android's model ids, 2026-12-25), pausing for heat and a low battery, and Read now; text reading is off until Owner
 * chooses how iPhone reads text (docs/IOS_SMART_PORTING.md).
 *
 * Threads: [worker] is the vault's one serial queue (as Android's `vault-io`), [main] the main queue. Main thread
 * unless a member says otherwise.
 */
@OptIn(ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)
internal class IosAppHost(
    private val files: VaultFileSystem,
    /** `restore/`, the copy of a backup that could not be read in place (RestoreFlow's `temp`). */
    private val noBackup: VaultFileSystem,
    private val lock: IosLockDriver,
    private val keys: IosKeys,
    /** P33.14a: automatic backup to a folder. */
    private val backups: com.cairnlabs.core.backup.auto.IosBackups,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** The Compose view controller, to present Apple's pickers from. */
    private val root: () -> UIViewController?,
    /** The note after a screenshot (rule 4 on iPhone). */
    private val screenshotNotice: com.cairnlabs.core.session.ScreenshotNotice? = null,
) : AppHost {

    private val settingsStore = AppSettingsStore(files)

    /** Read once at start; every change goes through [updateSettings]. */
    @kotlin.concurrent.Volatile
    private var currentSettings: AppSettings = runCatching { settingsStore.read() }.getOrDefault(AppSettings())

    /** Items whose thumbnail could not be made since the last unlock (P8.8, as on Android). Main thread and worker. */
    private val noThumbnail: MutableSet<ObjectId> = ConcurrentSet()

    /** The gallery's sort and filter while the vault is open (P16.4); replaced at every lock. Main thread. */
    private var galleryView = com.cairnlabs.core.gallery.GalleryView()

    /** The grid's thumbnails, one cache per open vault (P22 B2); the vault wipes and closes it at the lock. */
    private val gridThumbnails = com.cairnlabs.core.gallery.KeptThumbnails<UnlockedVaultV2, androidx.compose.ui.graphics.ImageBitmap> {
        IosThumbnailSource(it)
    }

    private val photoPicker = IosPhotoPicker(root)

    /** P33.10b: the copies a share or Save to Device writes (`share/`, complete protection). */
    private val plainFiles: com.cairnlabs.core.io.IosVaultFileSystem? = files as? com.cairnlabs.core.io.IosVaultFileSystem

    /** P33.10b: Apple's share sheet, under rule 5's share-sheet grace. */
    private val shareSheet: com.cairnlabs.core.share.IosShareSheet? = plainFiles?.let { plain ->
        com.cairnlabs.core.share.IosShareSheet(plain, root) { viewing ->
            if (viewing) {
                lock.beginGrace(com.cairnlabs.core.session.GraceKind.OPEN_IN_APP)
            } else {
                lock.beginGrace(com.cairnlabs.core.session.GraceKind.SHARE_SHEET)
            }
        }
    }

    /** P33.10b: Save to Device's picker. */
    private val exportPicker = com.cairnlabs.core.share.IosExportPicker(root)
    private val documentPicker = IosDocumentPicker(root)

    /** P33.12: files and sounds to add. */
    private val filesPicker = IosDocumentPicker(root)

    /** P33.13: the folder the recovery words file goes into. */
    private val wordsPicker = IosDocumentPicker(root)

    /** P33.14a: the backup folder, where a backup file is saved, and a backup to check. Closed at a lock. */
    private val backupPicker = IosDocumentPicker(root)

    /** The file or folder the restore is reading, held until the restore ends or another is picked. */
    private var pickedForRestore: IosPickedUrl? = null

    /**
     * P33.9: the app's one navigation, shared by the Compose screens (still drawn for everything after unlock) and
     * the SwiftUI first-run screens, so both open the same page and clear the same things at a lock.
     */
    val nav: com.cairnlabs.core.AppNav by lazy { com.cairnlabs.core.AppNav(com.cairnlabs.core.AppNavHost.forHost(this)) }

    /** P33.9: the first-run flows for the SwiftUI screens. */
    val firstRun: com.cairnlabs.core.firstrun.FirstRunSessions by lazy { com.cairnlabs.core.firstrun.FirstRunSessions(this, nav) }

    /** The open vault's auto-delete timers: one for the shared screens and the SwiftUI ones. */
    private val openTimers = com.cairnlabs.core.session.OpenTimers(
        worker = worker,
        main = main,
        now = ::nowMillis,
        zoneOffsetMs = ::zoneOffsetMs,
        alsoHeld = { cameraNow != null || cameraPhotoNow != null },
    )

    override fun newTimerActions(vault: UnlockedVaultV2) = openTimers.of(vault)

    /** P18.9: on the vault's worker, behind the timer changes that wait there. */
    override fun sweepTimers(vault: UnlockedVaultV2, timers: com.cairnlabs.core.gallery.TimerActions?, minute: Boolean, onDone: (Int?) -> Unit) =
        openTimers.sweep(vault, timers, minute, onDone)

    /** An item of [vault] is open on a SwiftUI screen: the once-a-minute sweep waits until the returned function runs. */
    internal fun holdTimers(vault: UnlockedVaultV2): () -> Unit = openTimers.hold(vault)

    /** What Back does now (the screens set it; Android's system Back). Read by [Content]'s back gesture. */
    private var backHandler by mutableStateOf<(() -> Unit)?>(null)

    init {
        // The screens say "Face ID" or "Touch ID", as this iPhone has, never "fingerprint".
        com.cairnlabs.core.unlock.BiometricWords.now = biometricWords()
        lock.setIdleTimeout(currentSettings.idleTimeoutMs)
        lock.manager.addLockListener {
            noThumbnail.clear()
            // P22 B2: the vault has wiped and closed the grid's cache; the next vault gets its own.
            gridThumbnails.forget()
            openTimers.forget()
            openNotes.locked()
            openDetails.locked()
            main {
                galleryView = com.cairnlabs.core.gallery.GalleryView()
                screenHolds.releaseAll()
                // A picker still open can no longer add to a vault that is locked.
                photoPicker.close()
                filesPicker.close()
                wordsPicker.close()
                backupPicker.close()
                stopBackupWork()
                // No locked vault stays reachable from here.
                backupSaving = null
                backupDocument = null
                folderPlatform = null
                backups.onStanding = null
                // P33.10b: a share sheet or Save to Device still open goes too; Housekeeping sweeps share/ and capture/.
                shareSheet?.close()
                exportPicker.close()
                incoming.drop()
                importTrouble = null
                cameraAskNow = null
                filesShowNow = null
                firstActionNow = null
                imports.clear()
                audioRecorder = null
                refreshPanicSensor()
                // Build 22: what the last Drive sync saw is this vault's alone; another area may open next.
                syncView = null
                syncChanged = null
                sealAsked++
                // A sync that waited for the battery was this vault's.
                backups.power.drop(com.cairnlabs.core.backup.auto.IosBackups.WAIT_SYNC)
            }
        }
        backups.openNow = { lock.manager.vault }
        // Build 22 (P33.14b): Google's screens under rule 5's 180 s grace.
        backups.grace = {
            val token = lock.beginGrace(com.cairnlabs.core.session.GraceKind.GOOGLE_ACCOUNT)
            val release: () -> Unit = { token.release() }
            release
        }
        // P35.26 on iPhone: while the owner's vault is open, the keyless run leaves what waits to the open vault's sync.
        com.cairnlabs.core.backup.auto.DriveTurn.openCheck = { backups.sets.isOpen }
        // P35.11: Drive's first upload ended: this phone joins the set's phones now, not at the next unlock.
        com.cairnlabs.core.backup.auto.DriveTurn.onFirstCopy = {
            main {
                val vault = lock.manager.vault
                if (vault != null && !vault.isLocked) autoSync(vault)
            }
        }
        // P35.18: a sync owed for want of Wi-Fi goes when the network changes.
        backups.network.onChange = { main { syncIfOwed() } }
    }

    // ---- Google Drive: the open vault's sync with its set (build 22, P33.14b; Android's P34.6 to P35.26) ----

    /** Drive syncs only, beside the vault's worker and the keyless run, so a slow upload holds up nothing else. */
    private val driveSyncQueue = platform.darwin.dispatch_queue_create("drive-sync", null)

    private fun onDriveSync(block: () -> Unit) = platform.darwin.dispatch_async(driveSyncQueue, block)

    /** The Drive gate (rule 3) is the backups' own: a request goes out only while Drive backup is on, to Google's Drive address. */
    private val deviceSync by lazy {
        com.cairnlabs.core.backup.auto.DeviceSync(
            sets = backups.sets,
            states = backups.states,
            openStore = { account, setHex, goOn -> backups.driveStore(account, setHex) { !goOn() } },
            device = {
                val at = nowMillis()
                val model = platform.UIKit.UIDevice.currentDevice.model.trim().take(40)
                com.cairnlabs.core.format.v2.SyncDevice(model.ifEmpty { "iPhone" }, com.cairnlabs.core.format.v2.SyncDevice.IPHONE, at, at)
            },
            now = ::nowMillis,
            onView = { vault, view -> main { if (!vault.isLocked) syncView = view } },
            network = { backups.network.conditions() },
            letNetworkSettle = { platform.posix.sleep(2u) },
        )
    }

    /** What the last Drive sync saw, for the Backup page; gone at a lock. Main thread only. */
    private var syncView by mutableStateOf<com.cairnlabs.core.backup.auto.DriveSyncView?>(null)

    override val driveSyncView: com.cairnlabs.core.backup.auto.DriveSyncView? get() = syncView

    /** Makes the open vault's screens read the index again after a sync brought something. Main thread only; gone at a lock. */
    private var syncChanged: (() -> Unit)? = null

    /** One sync on the Drive queue; then the screens read the index again if another phone's changes came in. Never throws. */
    private fun syncNow(vault: UnlockedVaultV2, sync: () -> com.cairnlabs.core.engine.v2.VaultSyncOutcome? = { deviceSync.run(vault) }) {
        // §27.7: the first sync of an unlock can come before the reading loop is made (as Android).
        runCatching { vault.knowSmartModels(smartModels.associate { it.kind to it.modelId }) }
        val before = runCatching { vault.manifest.generation }.getOrNull()
        val outcome = runCatching(sync).getOrNull()
        val changed = when (outcome) {
            is com.cairnlabs.core.engine.v2.VaultSyncOutcome.Synced -> outcome.changed || outcome.received > 0
            null -> runCatching { vault.manifest.generation }.getOrNull() != before
            else -> false
        }
        main {
            if (changed && !vault.isLocked) syncChanged?.invoke()
            sealSoon()
        }
    }

    /**
     * A sync the app starts by itself (Owner 2026-12-24, both phones, as Android's `syncNow(automatic = true)`): at 20% or
     * less and not charging, or in Low Power Mode, it waits, and runs once the phone is charging or the battery is fine
     * again, while [vault] stays open. One that the owner's own step asks for runs at once. Main thread.
     */
    private fun autoSync(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        if (backups.power.isLow()) {
            backups.power.until(com.cairnlabs.core.backup.auto.IosBackups.WAIT_SYNC) {
                if (lock.manager.vault === vault && !vault.isLocked) autoSync(vault)
            }
            return
        }
        onDriveSync { syncNow(vault) }
    }

    private var owedQueued = false

    /** A sync left out or stopped for want of Wi-Fi, when the network allows it now. Main thread. */
    private fun syncIfOwed() {
        val vault = lock.manager.vault
        if (vault == null || vault.isLocked || owedQueued) return
        // Low battery: it waits, and the sync it then runs also sends what was owed.
        if (backups.power.isLow()) return autoSync(vault)
        owedQueued = true
        onDriveSync {
            main { owedQueued = false }
            if (deviceSync.waiting) syncNow(vault) { deviceSync.catchUp(vault) }
        }
    }

    /** Each change asks again; only the last ask seals. Main thread only. */
    private var sealAsked = 0

    /**
     * P35.26: a few seconds after the last change, what waits for Drive is sealed and the keyless run asked, as the lock
     * will, in case iOS ends the app before that. On iPhone no smaller copies are made first: photos go as they are.
     */
    private fun sealSoon() {
        val mine = ++sealAsked
        platform.darwin.dispatch_after(
            platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, com.cairnlabs.core.backup.auto.SEAL_AFTER_MS * platform.darwin.NSEC_PER_MSEC.toLong()),
            platform.darwin.dispatch_get_main_queue(),
        ) {
            if (mine != sealAsked) return@dispatch_after
            val vault = lock.manager.vault?.takeIf { !it.isLocked } ?: return@dispatch_after
            worker {
                if (vault.isLocked || vault.manifest.sync == null || com.cairnlabs.core.backup.auto.DriveTurn.running) return@worker
                val waiting = runCatching { com.cairnlabs.core.backup.auto.sealWhileOpen(backups.sets, vault, backups.states) }.getOrDefault(false)
                if (waiting) backups.driveRunner.ifDue()
            }
        }
    }

    override fun syncDrive(vault: UnlockedVaultV2, onChanged: () -> Unit) {
        syncChanged = onChanged
        // Called under the vault's change lock: it only posts.
        vault.onChangeToSend = { main { sealSoon() } }
        sealSoon()
        worker {
            val waiting = runCatching { deviceSync.viewAtUnlock(vault) }.getOrNull()
            if (waiting != null) main { if (!vault.isLocked && syncView == null) syncView = waiting }
            main { autoSync(vault) }
        }
    }

    override fun removeSyncDevice(vault: UnlockedVaultV2, device: com.cairnlabs.core.sync.DeviceView, onDone: (Boolean) -> Unit) {
        onDriveSync {
            val ok = runCatching { deviceSync.removeDevice(vault, device.id, device.merged) }.isSuccess
            main {
                if (ok && !vault.isLocked) syncView = syncView?.withRemoved(device.id)
                onDone(ok)
            }
        }
    }

    /** The owner's answer on as many as the Backup page shows now. */
    internal fun decideHeldDeletes(vault: UnlockedVaultV2, keep: Boolean, onDone: (Boolean) -> Unit) =
        decideHeldDeletes(vault, keep, syncView?.heldDeletes ?: 0, onDone)

    override fun decideHeldDeletes(vault: UnlockedVaultV2, keep: Boolean, asked: Int, onDone: (Boolean) -> Unit) {
        worker {
            val left = runCatching { deviceSync.decideHeld(vault, keep, asked) }.getOrNull()
            val ok = left != null
            main {
                // P35.18: more came in since the page counted: it asks again, with the new number.
                if (left != null && !vault.isLocked) syncView = syncView?.withHeld(left)
                onDone(ok)
            }
            if (ok) onDriveSync { syncNow(vault) }
        }
    }

    override fun countHeldDeletes(vault: UnlockedVaultV2, onDone: (com.cairnlabs.core.sync.HeldDeletes) -> Unit) {
        worker {
            val now = runCatching { deviceSync.heldNow(vault) }.getOrNull()
            main {
                if (now != null && !vault.isLocked) syncView = syncView?.withHeld(now.counts)
                onDone(now ?: com.cairnlabs.core.sync.HeldDeletes.NONE)
            }
        }
    }

    override fun deleteHeld(vault: UnlockedVaultV2, seen: com.cairnlabs.core.sync.HeldDeletes, onDone: (com.cairnlabs.core.sync.HeldDeletes?) -> Unit) {
        worker {
            val end = runCatching { deviceSync.deleteHeld(vault, seen) }
            main {
                if (end.isSuccess && !vault.isLocked) syncView = syncView?.withHeld(end.getOrNull()?.counts ?: com.cairnlabs.core.sync.HeldCounts())
                onDone(end.getOrNull())
            }
            if (end.isSuccess && end.getOrNull() == null) onDriveSync { syncNow(vault) }
        }
    }

    override fun dismissRevokedNotice(vault: UnlockedVaultV2) {
        syncView = syncView?.copy(revoked = false)
        worker { runCatching { deviceSync.dismissTakenOver(vault) } }
    }

    // ---- P33.11: the camera, drawn in SwiftUI (iosApp/Cairn/Camera) through session/IosCamera.kt ----

    override val cameraElsewhere: Boolean get() = true

    private var cameraAskNow by mutableStateOf<com.cairnlabs.core.camera.CameraAsk?>(null)
    override val cameraAsk: com.cairnlabs.core.camera.CameraAsk? get() = cameraAskNow

    override fun cameraAskTaken() {
        cameraAskNow = null
    }

    /**
     * P33.22: Get Started's ticks, in `guide` beside `settings` (kept out of the system's backup as every file here). For
     * the whole install, as on Android: it holds only what was read or opened, never what a vault holds.
     */
    override val guide: com.cairnlabs.core.guide.GuideModel by lazy {
        com.cairnlabs.core.guide.GuideModel(com.cairnlabs.core.guide.GuideStore(files), io = worker, tasks = com.cairnlabs.core.guide.IphoneGuideWords.TASKS)
    }

    /** The SwiftUI Camera button, inside [album] if one is open. Main thread. */
    internal fun askForCamera(album: ObjectId?) = askForCamera(com.cairnlabs.core.camera.CameraAsk(album))

    internal fun askForCamera(ask: com.cairnlabs.core.camera.CameraAsk) {
        if (lock.manager.isUnlocked) cameraAskNow = ask
    }

    // ---- P33.12: Audio, Files, Notes and Journal, drawn in SwiftUI (iosApp/Cairn/{Audio,Files,Notes}) ----

    /** [work] on the vault's worker, then [done] with its result on the main thread. */
    internal fun <T> onWorker(work: () -> T, done: (Result<T>) -> Unit) {
        worker {
            val result = runCatching(work)
            main { done(result) }
        }
    }

    /** "Start here" and the shortcuts, for the tabs SwiftUI draws: taken once by the tab it is for. */
    internal var firstActionNow by mutableStateOf<com.cairnlabs.core.ui.FirstAction?>(null)
        private set

    /** P33.22: the proof after the first shot is SwiftUI's (`Screens/ProofPage.swift`), through [com.cairnlabs.core.session.IosProof]. */
    override val startPagesElsewhere: Boolean get() = true

    override fun firstActionElsewhere(action: com.cairnlabs.core.ui.FirstAction): Boolean {
        // The scan whose Open was tapped waits in [filesShowNow] for the SwiftUI Files tab.
        if (action == com.cairnlabs.core.ui.FirstAction.OPEN_SCAN) return true
        val here = action == com.cairnlabs.core.ui.FirstAction.IMPORT || action == com.cairnlabs.core.ui.FirstAction.NOTE ||
            action == com.cairnlabs.core.ui.FirstAction.RECORD
        if (here) firstActionNow = action
        return here
    }

    internal fun firstActionTaken() {
        firstActionNow = null
    }

    /** Where the Files tab goes after a scan: its folder and the file to open. Taken once by the SwiftUI Files tab. */
    internal class FilesShow(val folder: ObjectId?, val open: ItemV2?)

    internal var filesShowNow by mutableStateOf<FilesShow?>(null)
        private set

    override fun scanFinished(folder: ObjectId?, open: ItemV2?): Boolean {
        filesShowNow = FilesShow(folder, open)
        return true
    }

    internal fun filesShowTaken() {
        filesShowNow = null
    }

    private val originalsChoice = com.cairnlabs.core.files.OriginalsChoice(files)

    /** Build 21 (Owner: the grid forgot its size): `<filesDir>/grid`, the step alone, outside the vault. */
    private val gridSize = com.cairnlabs.core.settings.GridSizeStore(files)

    /** The Photos grid's last step, read once at launch; null for the screen's default. Main thread. */
    internal val savedGridStep: Int? by lazy { gridSize.read() }

    /** Keeps [step] for the next launch, on the worker: a four-byte write, nothing about the vault's items. */
    internal fun keepGridStep(step: Int) {
        if (step !in 0..com.cairnlabs.core.settings.GridSizeStore.LAST) return
        worker { runCatching { gridSize.write(step) } }
    }
    private var offersNow by mutableStateOf(runCatching { originalsChoice.offers() }.getOrDefault(true))

    /** "Offer to Delete Originals" (Vault tab, Storage): off keeps them without asking, it never deletes one. Main thread. */
    internal val offersOriginals: Boolean get() = offersNow

    override fun asksAboutOriginals(): Boolean? = offersNow

    override fun changeAsksAboutOriginals(on: Boolean) {
        setOffersOriginals(on)
    }

    /** False if it could not be kept; then the choice stays as it was. */
    internal fun setOffersOriginals(on: Boolean): Boolean {
        val kept = runCatching { originalsChoice.write(on) }.isSuccess
        if (kept) offersNow = on
        return kept
    }

    /** The SwiftUI tabs' imports, so that one runs at a time ([canAdd]). Main thread. */
    private val imports = ArrayList<com.cairnlabs.core.imports.ImportModel>()

    internal fun importsOpen(model: com.cairnlabs.core.imports.ImportModel) {
        imports += model
    }

    internal fun importsClosed(model: com.cairnlabs.core.imports.ImportModel) {
        imports -= model
    }

    internal fun canAdd(): Boolean = imports.none { it.running }

    /** Files and sounds are picked where they are ([com.cairnlabs.core.imports.IosPickedOriginal]); the picker opens on top of the app, so no grace. */
    override fun pickFiles(onResult: (PickResult) -> Unit) = pickOriginals(sounds = false, onResult)

    override fun pickAudioFiles(onResult: (PickResult) -> Unit) = pickOriginals(sounds = true, onResult)

    private fun pickOriginals(sounds: Boolean, onResult: (PickResult) -> Unit) {
        val idle = holdIdle()
        val opened = filesPicker.openFiles(sounds) { urls ->
            idle()
            onResult(
                when {
                    !lock.manager.isUnlocked -> PickResult.Locked
                    urls.isEmpty() -> PickResult.Cancelled
                    else -> PickResult.Picked(urls.map { com.cairnlabs.core.imports.IosPickedOriginal(it) })
                },
            )
        }
        if (!opened) {
            idle()
            onResult(PickResult.Cancelled)
        }
    }

    override fun newFileImport(vault: UnlockedVaultV2, onAdded: () -> Unit, source: Long): com.cairnlabs.core.imports.ImportModel {
        val allowance = itemAllowance(vault)
        return com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            importOne = { v, handle ->
                allowance.importing { allowed -> com.cairnlabs.core.imports.IosFileImporter.importOne(v, handle, ::nowMillis, source, allowed) }
            },
            worker = worker,
            main = main,
            holdIdle = ::holdIdle,
            onAdded = onAdded,
            fromOtherApp = source == ItemV2.SOURCE_SHARE_IN,
        )
    }

    override fun newAudioImport(vault: UnlockedVaultV2, onAdded: () -> Unit) = com.cairnlabs.core.imports.ImportModel(
        vault = vault,
        importOne = { v, handle -> com.cairnlabs.core.imports.IosFileImporter.importSound(v, handle, ::nowMillis) },
        worker = worker,
        main = main,
        holdIdle = ::holdIdle,
        onAdded = onAdded,
        soundFiles = true,
    )

    /** Only ever called after the owner tapped Delete. */
    override fun deleteOriginals(handles: List<Any>, onResult: (com.cairnlabs.core.files.OriginalsResult) -> Unit) {
        val originals = handles.filterIsInstance<com.cairnlabs.core.imports.IosPickedOriginal>()
        // Not on the vault's worker: a cloud service may take long to let a file go, and the vault must not wait for it.
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_global_queue(platform.posix.QOS_CLASS_USER_INITIATED.toLong(), 0u)) {
            val result = com.cairnlabs.core.imports.IosOriginals.delete(originals)
            main { onResult(result) }
        }
    }

    override fun openPdf(vault: UnlockedVaultV2, item: ItemV2) = com.cairnlabs.core.files.IosPdf.open(vault, item)

    override fun newFilesLibrary(vault: UnlockedVaultV2) =
        com.cairnlabs.core.files.FilesLibrary(vault, now = ::nowMillis, zoneOffsetMs = ::zoneOffsetMs)

    /** [openPdf] is the caller's: the SwiftUI tab keeps the document for Apple's viewer. */
    internal fun newSwiftFiles(
        vault: UnlockedVaultV2,
        library: com.cairnlabs.core.files.FilesLibrary,
        import: com.cairnlabs.core.imports.ImportModel,
        openPdf: (ItemV2) -> com.cairnlabs.core.files.PdfOpen,
    ) = com.cairnlabs.core.files.FilesTabModel(
        vault = vault,
        library = library,
        import = import,
        openPdf = openPdf,
        deleteOriginals = ::deleteOriginals,
        worker = worker,
        main = main,
        now = ::nowMillis,
    )

    override fun newScanTools(
        vault: UnlockedVaultV2,
        allowance: com.cairnlabs.core.limits.ItemAllowance,
        onChanged: (List<ItemV2>) -> Unit,
    ) = com.cairnlabs.core.scan.ScanToolsModel(
        vault = vault,
        worker = worker,
        main = main,
        now = ::nowMillis,
        zoneOffsetMs = ::zoneOffsetMs,
        allowance = allowance,
        onChanged = onChanged,
    )

    override fun newAudioLibrary(vault: UnlockedVaultV2) = com.cairnlabs.core.audio.AudioLibrary(
        vault = vault,
        now = ::nowMillis,
        zoneOffsetMs = ::zoneOffsetMs,
        worker = worker,
        main = main,
    )

    override fun newJournalLibrary(vault: UnlockedVaultV2) =
        com.cairnlabs.core.notes.JournalLibrary(vault = vault, now = ::nowMillis, zoneOffsetMs = ::zoneOffsetMs)

    /** One recording's sound for the SwiftUI player, from memory. */
    internal fun newSwiftSound(vault: UnlockedVaultV2, item: ItemV2) =
        com.cairnlabs.core.session.IosSound(vault, item, worker, main, ::holdIdle, holdTimers(vault))

    /** The sound recording and the notes open now: leaving the app saves them, then the vault locks ([saveBeforeLock]). Main thread. */
    private var audioRecorder: com.cairnlabs.core.audio.AudioRecorderModel? = null
    internal val openNotes = com.cairnlabs.core.session.OpenNotes(worker) { area, text -> nav.sayLate(area, text) }

    /** What is typed in an item's Details or a photo's Info: saved with the open notes, then dropped. Main thread. */
    internal val openDetails = com.cairnlabs.core.session.OpenDetails(worker, main) { area, text -> nav.sayLate(area, text) }

    override fun newAudioRecorder(vault: UnlockedVaultV2, onSaved: (ItemV2) -> Unit, onLost: () -> Unit) =
        com.cairnlabs.core.audio.AudioRecorderModel(
            newCapture = { com.cairnlabs.core.audio.IosAudioCapture() },
            beginDraft = { com.cairnlabs.core.audio.RecordingDraft.inVault(vault.beginItem()) },
            makeThumbnail = com.cairnlabs.core.media.IosImages::waveformJpeg,
            markFavourite = { id -> vault.setFavourite(id, true) },
            main = main,
            clock = ::nowMillis,
            holdIdle = ::holdIdle,
            keepScreenOn = ::setKeepScreenOn,
            onSaved = onSaved,
            onLost = onLost,
            microphone = com.cairnlabs.core.camera.IosCameraPermission.microphone,
            freeSpace = { files.usableSpace() },
            indexSize = { files.size(vault.paths.index) },
        ).also { audioRecorder = it }

    override fun newNoteEditor(
        vault: UnlockedVaultV2,
        item: ItemV2?,
        kind: Long,
        onSaved: () -> Unit,
        onLost: () -> Unit,
    ) = com.cairnlabs.core.notes.NoteEditorModel(
        vault = vault,
        existing = item,
        newKind = kind,
        worker = worker,
        main = main,
        clock = ::nowMillis,
        onSaved = onSaved,
        onLost = onLost,
        zoneOffsetMs = ::zoneOffsetMs,
    ).also { openNotes.add(vault, it) }

    /** An empty note that is never saved, for an editor whose own went at the lock. */
    internal fun blankNote(vault: UnlockedVaultV2, kind: Long) =
        com.cairnlabs.core.notes.NoteEditorModel(vault, null, kind, worker = worker, main = main, clock = ::nowMillis)

    /** A note for the SwiftUI editor: [item] to edit, or a new one of [kind]. */
    internal fun newSwiftNote(vault: UnlockedVaultV2, item: ItemV2?, kind: Long): com.cairnlabs.core.session.OpenNotes.Note {
        val area = vault.area
        var note: com.cairnlabs.core.session.OpenNotes.Note? = null
        val model = newNoteEditor(
            vault, item, kind,
            onSaved = { note?.onSaved?.invoke() },
            onLost = { nav.sayLate(area, com.cairnlabs.core.ui.noteProblemText(com.cairnlabs.core.notes.NoteProblem.LOCKED)) },
        )
        return openNotes.add(vault, model).also { note = it }
    }

    /**
     * Build 15: the vault is about to lock (any lock: the Lock button, the idle lock, leaving the app), the keys still
     * open. The notes being written, and what is typed in Details, are saved first, holding the main thread for at most [SAVE_WAIT_MS], or for what
     * leaving the app has left of it ([noteWait]); a save does not need the main thread. Nothing changed, nothing is saved.
     */
    internal fun saveOpenNote() {
        val settled = platform.darwin.dispatch_semaphore_create(0)
        val notes: (() -> Unit) -> Boolean = { done -> openNotes.saveAtLock { done() } }
        if (openDetails.saveAtLock(notes) { platform.darwin.dispatch_semaphore_signal(settled) }) {
            platform.darwin.dispatch_semaphore_wait(
                settled,
                platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, noteWait.locking() * platform.darwin.NSEC_PER_MSEC.toLong()),
            )
        }
    }

    private val noteWait = com.cairnlabs.core.session.NoteWait(SAVE_WAIT_MS, com.cairnlabs.core.format.IosClock::sinceBootMs, main)

    /**
     * Rule 5: the app is leaving. A sound recording is sealed and a note being written is saved, as on Android, and only
     * then does the vault lock: this holds the main thread for at most [SAVE_WAIT_MS] each, within the time iOS gives an
     * app that leaves. Neither needs the main thread to finish.
     */
    private fun saveBeforeLock(remainingMs: () -> Long = { SAVE_WAIT_MS }) {
        // First: what is saved below waits behind it.
        stopBackupWork()
        fun wait(forMs: () -> Long, start: (() -> Unit) -> Boolean): Boolean {
            val settled = platform.darwin.dispatch_semaphore_create(0)
            if (!start { platform.darwin.dispatch_semaphore_signal(settled) }) return false
            platform.darwin.dispatch_semaphore_wait(
                settled,
                platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, forMs() * platform.darwin.NSEC_PER_MSEC.toLong()),
            )
            return true
        }
        audioRecorder?.let { recorder -> wait(remainingMs, recorder::finish) }
        val forNotes = noteWait.leaving(remainingMs())
        // Ahead of the notes on the same worker: one wait is for both.
        val details = openDetails.saveNow()
        if (!wait({ forNotes }, openNotes::saveNow) && details) wait({ forNotes }, openDetails::behind)
    }

    // ---- P33.13: "Lock by Shaking" (P15.6) ----

    /** A shake or a face-down phone: the sound recording and the open note are saved within 1 s in all, then the vault locks. */
    private val panicResponder = com.cairnlabs.core.session.PanicResponder(
        lockNow = { lock.panicNow() },
        saveFirst = { budget -> saveBeforeLock(budget::remainingMs) },
        clock = com.cairnlabs.core.format.IosClock::sinceBootMs,
    )

    private val panicSensor by lazy {
        com.cairnlabs.core.session.IosPanicSensor(
            onPanic = panicResponder::onPanic,
            shakeAllowed = { recordingsInFlight == 0 && audioRecorder?.active != true },
        )
    }
    private var panicListening = false

    /** Listens to the sensor only while the vault is open and the switch is on; called at every change of either. */
    private fun refreshPanicSensor() {
        val run = lock.manager.isUnlocked && currentSettings.panicLock
        // The sensor is not even made on a phone that never turns this on.
        if (run == panicListening) return
        panicListening = run
        panicSensor.update(run)
    }

    /** The open camera, or null. Read by the SwiftUI root. */
    internal var cameraNow by mutableStateOf<com.cairnlabs.core.camera.CameraHandoff?>(null)
        private set

    override fun cameraShown(handoff: com.cairnlabs.core.camera.CameraHandoff?) {
        cameraNow = handoff
    }

    /** The photo opened from the camera's corner, or null. */
    internal var cameraPhotoNow by mutableStateOf<com.cairnlabs.core.camera.CameraPhoto?>(null)
        private set

    override fun cameraPhotoShown(photo: com.cairnlabs.core.camera.CameraPhoto?) {
        cameraPhotoNow = photo
    }

    /** P33.6 test builds: why the first photo of an import was not added, shown once in a note. Main thread. */
    private var importTrouble by mutableStateOf<String?>(null)

    /** True while the screenshot note is due or on screen ([com.cairnlabs.core.session.ScreenshotNotice]). */
    private var screenshotShowing by mutableStateOf(false)

    init {
        screenshotNotice?.onChange = { screenshotShowing = it }
    }

    /** The app's whole screen: today's Compose app, the iPhone's edge swipe as Back, and the screenshot note. */
    @Composable
    fun Content() {
        Box(Modifier) {
            // P33.9: the first-run screens are SwiftUI (iosApp/Cairn/Screens), drawn above this layer.
            // P33.10, P33.12: so are the Photos, Audio, Files and Notes tabs; Compose draws the Vault tab and its pages.
            VaultApp(this@IosAppHost, nav, com.cairnlabs.core.firstrun.SWIFTUI_SCREENS, tabsElsewhere = SWIFTUI_TABS)
        }
        IosBackGesture(enabled = backHandler != null) { backHandler?.invoke() }
        importTrouble?.let { why ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { importTrouble = null },
                title = { androidx.compose.material3.Text("A photo was not added") },
                text = { androidx.compose.material3.Text("Test build. Please send this: $why") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { importTrouble = null }) { androidx.compose.material3.Text("OK") }
                },
            )
        }
        // Checked again as it is drawn: a lock in between drops it (ScreenshotNotice).
        if (screenshotShowing && screenshotNotice?.showing == true) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { screenshotNotice.dismissed() },
                text = { androidx.compose.material3.Text(com.cairnlabs.core.session.ScreenshotNotice.TEXT) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { screenshotNotice.dismissed() }) {
                        androidx.compose.material3.Text("OK")
                    }
                },
            )
        }
    }

    // ---- The vault and the lock ----------------------------------------------------------

    override val background: BackgroundSignal = lock.manager::addBackgroundListener

    // Either format (P14.7): a v1 vault is shown the unlock screen, then upgraded.
    override fun vaultExists(): Boolean = com.cairnlabs.core.engine.VaultFolder.detect(files) != com.cairnlabs.core.engine.VaultFolder.NONE

    override fun isUnlocked(): Boolean = lock.manager.isUnlocked

    override fun lockNow() = lock.lockNow()

    override fun ownerUsed(use: com.cairnlabs.core.session.OwnerUse) = lock.used(use)

    override fun addLockListener(listener: () -> Unit): () -> Unit = lock.manager.addLockListener { listener() }

    override fun vaultReady(vault: UnlockedVaultV2) {
        // First: a copy to the folder under way stops, whatever the lock manager makes of this vault.
        backups.folderMakesWay()
        // First on the worker, before the unlock's sweep and backups: whose area this is ([isSurelyMain]), a few
        // milliseconds. Until then the pages say of the phone's downloads what a decoy may know; then they read again.
        worker {
            runCatching { vault.settleAreasHeld() }
            main { modelTick++ }
        }
        ownDownloads.opened(vault.area)
        lock.unlocked(vault)
        refreshPanicSensor()
        // A successful unlock re-arms an auto-wipe a damaged counter disarmed (spec §8 rule 2).
        if (currentSettings.wipeDisarmed) updateSettings(currentSettings.copy(wipeDisarmed = false))
    }

    override fun openVault(): UnlockedVaultV2? = lock.manager.vault

    /** P15.2: the duress erase's session half, as on Android. */
    private val duressErase = DuressErase(fs = files, worker = worker).also { it.attach(lock.manager) }

    override fun galleryShown(vault: UnlockedVaultV2) = duressErase.galleryShown(vault)

    /** The auto-wipe: the full erase, every Keychain item of the app with it (P33.4 decision 3). */
    private val autoWipe = object : com.cairnlabs.core.unlock.AutoWipe {
        override fun isArmed(): Boolean = settingsStore.read().let { it.autoWipe && !it.wipeDisarmed }

        override fun erase(): Boolean {
            // A copy under way must not see the files go: it would take them for deleted ones in the owner's backup too.
            backups.runner.cancel()
            backups.driveRunner.cancel()
            val erased = keys.eraser.erase()
            if (erased) {
                // P10.6 decision 8: the phone's own backup set goes with the vault, and the folder's saved permission.
                runCatching { backups.sets.forget() }
                duressErase.forget()
                main {
                    applyDefaults()
                    guide.forget()
                }
            }
            return erased
        }
    }

    /** Worker thread: `vault.attempts` was damaged, so the auto-wipe stands down until the next unlock. */
    private fun disarmWipe() {
        val s = settingsStore.read()
        if (!s.wipeDisarmed) runCatching { settingsStore.write(s.copy(wipeDisarmed = true)) }
        main { currentSettings = currentSettings.copy(wipeDisarmed = true) }
    }

    private fun applyDefaults() {
        currentSettings = AppSettings()
        lock.setIdleTimeout(currentSettings.idleTimeoutMs)
    }

    private fun calibrate() = Argon2idCalibrator.calibrate(LibsodiumArgon2idProbe())

    private fun biometricWords(): com.cairnlabs.core.unlock.BiometricWords.Words {
        val context = platform.LocalAuthentication.LAContext()
        val touch = try {
            context.canEvaluatePolicy(platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)
            context.biometryType == platform.LocalAuthentication.LABiometryTypeTouchID
        } finally {
            context.invalidate()
        }
        return if (touch) {
            com.cairnlabs.core.unlock.BiometricWords.Words.iphone("Touch ID", "the iPhone's fingerprints or passcode")
        } else {
            com.cairnlabs.core.unlock.BiometricWords.Words.iphone("Face ID", "the iPhone's Face ID or passcode")
        }
    }

    private fun holdIdle(): () -> Unit {
        val hold = lock.holdIdle()
        return { hold.release() }
    }

    // ---- Setup, unlock, repair, upgrade --------------------------------------------------

    override fun newSetupFlow(onCreated: (UnlockedVaultV2) -> Unit, onAlreadyExists: () -> Unit): SetupFlow =
        SetupFlow(
            // P15.2 M5: a duress list left from a vault no longer here must not touch the new one.
            store = VaultStoreV2(files).also { duressErase.forget() },
            kindStore = UnlockKindStore(files),
            platform = keys.setupPlatform,
            now = { com.cairnlabs.core.format.IosClock.sinceBootMs() },
            worker = worker,
            main = main,
            calibrate = ::calibrate,
            onCreated = onCreated,
            onAlreadyExists = onAlreadyExists,
            starterFoldersAt = ::nowMillis,
            // Build 15: "Save as a File" on setup's words page, written into the folder picked, as on the Vault tab.
            saveWords = ::saveRecoveryWords,
        )

    override fun newUnlockFlow(
        onUnlocked: (UnlockedVaultV2, Boolean) -> Unit,
        onErased: () -> Unit,
        onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): UnlockFlow =
        UnlockFlow(
            store = VaultStoreV2(files),
            legacy = com.cairnlabs.core.engine.VaultStore(files),
            onUpgrade = onUpgrade,
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            onUnlocked = onUnlocked,
            onDamaged = ::disarmWipe,
            fingerprint = fingerprint,
            autoWipe = autoWipe,
            onErased = onErased,
            // P15.3: "Require PIN after restart" has no restart count on iPhone (§25.4, boot_count 0), so it never asks.
            settings = { currentSettings },
            onSecretUnlockOfFingerprintArea = lockdownModel::secretUnlockOfFingerprintArea,
            onFingerprintMustGo = lockdownModel::fingerprintOff,
        )

    override fun newRepairFlow(
        reason: RepairReason,
        onRepaired: (RepairResultV2) -> Unit,
        onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): RepairFlow =
        com.cairnlabs.core.backup.auto.iphoneRepairFlow(
            files, backups.sets, keys.unlockPlatform, worker, main, ::calibrate, reason, onRepaired, onUpgrade,
            onCounterDamaged = ::disarmWipe, refusedWait = refusedRepairWait,
        )

    /** One for every reset, so that leaving it and coming back does not skip a refused choice's wait. */
    private val refusedRepairWait = com.cairnlabs.core.unlock.RefusedChoiceWait()

    /** No v1 vault was ever made on iPhone; kept so a restored folder copied from an old phone still upgrades. */
    override fun newUpgradeFlow(
        v1: com.cairnlabs.core.engine.UnlockedVault,
        secret: com.cairnlabs.core.crypto.SecretBytes,
        onDone: (UnlockedVaultV2) -> Unit,
        onStopped: () -> Unit,
    ): com.cairnlabs.core.upgrade.UpgradeFlow =
        com.cairnlabs.core.upgrade.UpgradeFlow(
            engine = com.cairnlabs.core.engine.upgrade.UpgradeV1(files),
            v1 = v1,
            secret = secret,
            hardware = { keys.unlockPlatform.existingDeviceKey() },
            worker = worker,
            main = main,
            onDone = onDone,
            onStopped = onStopped,
            fingerprintWasOn = false,
        )

    override val fingerprint = keys.fingerprint

    /** P15.3: lockdown. No restart count on iPhone (§25.4): the boot count is always 0. */
    override val lockdownModel = com.cairnlabs.core.protection.LockdownModel(
        settings = { currentSettings },
        save = ::saveSettings,
        bootCount = { 0L },
        fingerprint = fingerprint,
        lock = { lock.lockdownNow() },
    )

    // ---- Settings --------------------------------------------------------------------------

    override fun settings(): AppSettings = currentSettings

    override fun updateSettings(settings: AppSettings, onNotSaved: (restored: AppSettings) -> Unit) {
        // P15.3: the lockdown flag and the boot count are the host's own and are never taken from the screens.
        saveSettings(
            settings.copy(lockdownPending = currentSettings.lockdownPending, lastSecretUnlockBoot = currentSettings.lastSecretUnlockBoot),
            onNotSaved,
        )
    }

    private fun saveSettings(settings: AppSettings, onNotSaved: (AppSettings) -> Unit = {}) = settingsSaver.save(settings, onNotSaved)

    private val settingsSaver by lazy {
        SettingsSaver(
            store = settingsStore,
            current = { currentSettings },
            apply = { s ->
                currentSettings = s
                lock.setIdleTimeout(s.idleTimeoutMs)
                refreshPanicSensor()
            },
            io = worker,
            main = main,
        )
    }

    // ---- Help and privacy (P33.22) ---------------------------------------------------------

    /** From the bundle: "1.0 (18)". */
    override val appVersion: String
        get() {
            val bundle = platform.Foundation.NSBundle.mainBundle
            fun value(key: String) = (bundle.objectForInfoDictionaryKey(key) as? String).orEmpty()
            return com.cairnlabs.core.ui.VaultWords.versionLine(value("CFBundleShortVersionString"), value("CFBundleVersion"))
        }

    /**
     * Another app, so the vault locks as this one goes to the background: no grace is begun (rule 5). Only the address and
     * the subject are given. [onDone] gets false when no app took it. Main thread.
     */
    internal fun openMail(onDone: (Boolean) -> Unit) {
        val url = platform.Foundation.NSURL.URLWithString(com.cairnlabs.core.ui.supportMailAddress())
        if (url == null) onDone(false) else UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>()) { opened -> onDone(opened) }
    }

    override fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

    override fun unlockKind() = UnlockKindStore(files).read()

    override fun protectionInfo(onResult: (ProtectionInfo?) -> Unit) {
        worker {
            val info = runCatching {
                readProtectionInfo(files) { keys.unlockPlatform.existingDeviceKey().securityLevel }
            }.getOrNull()
            main { onResult(info) }
        }
    }

    override fun setBackupReminderDays(vault: UnlockedVaultV2, days: Long, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching {
                vault.setAreaSettings(com.cairnlabs.core.backup.BackupReminder.withDays(vault.manifest.areaSettings, days))
            }.isSuccess
            main { onDone(ok) }
        }
    }

    // ---- Secrets, recovery words, decoy, duress (shared flows, as on Android) -------------------

    override fun newChangeSecretFlow(vault: UnlockedVaultV2): ChangeSecretFlow =
        ChangeSecretFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            vault = vault,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
        )

    override fun newRecoveryWordsFlow(vault: UnlockedVaultV2) =
        com.cairnlabs.core.recovery.RecoveryWordsFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            vault = vault,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
            saveWords = ::saveRecoveryWords,
        )

    /**
     * P33.13, choice 3: the owner picks a **folder**, and the page is written straight into it from memory (rule 2; Apple's
     * save window would need a readable copy first). The words are held here only while the folder picker is open; a lock
     * closes it, and nothing is then written.
     */
    override fun saveRecoveryWords(words: List<String>, onDone: (com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit) {
        val fromOpenVault = lock.manager.vault
        val opened = wordsPicker.open(folder = true) { url ->
            if (url == null || (fromOpenVault != null && fromOpenVault.isLocked)) {
                onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
            } else {
                val folder = IosPickedUrl(url)
                val (year, month, day) = com.cairnlabs.core.recovery.today()
                // Time from iOS, so that leaving the app now does not cut the file in half. Given back when it runs out:
                // iOS ends an app that keeps it.
                var time: (() -> Unit)? = null
                time = com.cairnlabs.core.session.AppBackgroundTime().ask { time?.invoke() }
                // Not on the vault's worker: a cloud folder may take long, and a lock must not wait for it.
                platform.darwin.dispatch_async(platform.darwin.dispatch_get_global_queue(platform.posix.QOS_CLASS_USER_INITIATED.toLong(), 0u)) {
                    // Asked again here: a lock may have come since the folder was picked. Then nothing is written.
                    val locked = fromOpenVault?.isLocked == true
                    val ok = !locked && runCatching { com.cairnlabs.core.recovery.IosRecoveryWordsFile.write(folder.url, words, year, month, day) }.getOrDefault(false)
                    folder.release()
                    main {
                        time?.invoke()
                        onDone(if (ok) com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED else com.cairnlabs.core.recovery.SaveWordsOutcome.FAILED)
                    }
                }
            }
        }
        if (!opened) onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
    }

    override fun newDecoySetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoySetupFlow =
        com.cairnlabs.core.protection.DecoySetupFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
            starterFoldersAt = ::nowMillis,
            saveWords = ::saveRecoveryWords,
        )

    override fun deleteDecoy(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        worker {
            // A decoy that owns the automatic backup set lets go of it first, as a duress unlock does.
            runCatching { backups.sets.forgetIfDecoyOwns(vault) }
            val result = runCatching { vault.deleteDecoy() }
            main {
                // Review M5: slot 2 opened the decoy and is now random, so its Face ID key goes too, as "off" does.
                if (result.getOrNull() == true) fingerprint.turnOff(vault) {}
                onDone(result.isSuccess)
            }
        }
    }

    override fun fingerprintOpens(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        worker {
            val mine = com.cairnlabs.core.protection.FingerprintDecoyNote.opensThisArea(vault)
            main { onDone(mine) }
        }
    }

    /** Not on iPhone until a vault that was taken back can be protected from "Delete the Decoy" (Owner, 2026-12-29). */
    override val findsLostDecoy: Boolean get() = false

    override fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow? = null

    override fun newDuressSetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DuressSetupFlow =
        com.cairnlabs.core.protection.DuressSetupFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
        )

    override fun removeDuress(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.removeDuressSecret() }.isSuccess
            main { onDone(ok) }
        }
    }

    // ---- Restore (P10.2): a file or a folder from the Files app -------------------------------

    override val hasFilePicker: Boolean get() = true

    override fun newRestoreFlow(
        onRestored: (com.cairnlabs.core.engine.upgrade.RestoreResultV2) -> Unit,
        onAlreadyExists: () -> Unit,
    ) = com.cairnlabs.core.backup.RestoreFlow(
        // P15.2 M5: a duress list left from a vault no longer here must not touch the restored one. A file or folder
        // an earlier restore screen held (one left with Back or that failed) is let go now.
        store = VaultStoreV2(files).also {
            duressErase.forget()
            releasePicked()
        },
        kindStore = UnlockKindStore(files),
        platform = keys.setupPlatform,
        temp = noBackup,
        pickFile = { onResult -> pickForRestore(folder = false) { picked -> onResult(picked?.let(::IosPickedBackup)) } },
        pickFolder = { onResult ->
            pickForRestore(folder = true) { picked ->
                if (picked == null) {
                    onResult(null)
                } else {
                    // Listing the folder reads the provider: on the worker, as on Android.
                    worker {
                        val set = IosPickedSet.from(picked)
                        main { onResult(set) }
                    }
                }
            }
        },
        worker = worker,
        main = main,
        calibrate = ::calibrate,
        onRestored = { result ->
            releasePicked()
            onRestored(result)
        },
        onAlreadyExists = {
            releasePicked()
            onAlreadyExists()
        },
        // Build 22 (P10.9 on iPhone): the restore alone opens this permit; the gate lets a request through only while it is
        // open or Drive backup is on (rule 3).
        permit = restorePermit,
        connectDrive = ::connectDriveForRestore,
        onRestoredFromDrive = { account, setHex ->
            backups.states.update { it.copy(oldDriveSet = com.cairnlabs.core.backup.auto.OldDriveSet(account, setHex)) }
        },
        canRestoreFromDrive = backups.auth.configured,
        // P34.5: a join keeps backing up into the set it joined, on the account it came from; the Keychain holds its sign-in.
        onJoinedDriveSet = { account, _, items ->
            backups.states.update {
                it.copy(
                    drive = com.cairnlabs.core.backup.auto.DriveDestinationState(account, itemsThere = items, lastSuccessAt = nowMillis()),
                    oldDriveSet = null,
                    sharesSet = true,
                )
            }
        },
        deviceName = { platform.UIKit.UIDevice.currentDevice.model.trim().ifEmpty { "iPhone" } },
        now = ::nowMillis,
    )

    /** The process's one restore permit (P10.9 decision 1). Only `RestoreFlow` opens it; it lives in memory. */
    private val restorePermit = com.cairnlabs.core.backup.drive.NetworkPermit()

    /** Main thread. Google's page for a restore, with no grace (there is no vault), then the account's sets through the gate. */
    private fun connectDriveForRestore(onResult: (com.cairnlabs.core.backup.DriveSignIn) -> Unit) {
        backups.auth.authorize(
            account = null,
            onFailed = { onResult(com.cairnlabs.core.backup.DriveSignIn.Failed) },
            onResult = { email ->
                if (email == null) {
                    onResult(com.cairnlabs.core.backup.DriveSignIn.Cancelled)
                } else {
                    val sets = backups.restoreSets(email, restorePermit, noBackup, com.cairnlabs.core.engine.VaultPaths.RESTORE)
                    onResult(com.cairnlabs.core.backup.DriveSignIn.Connected(email, sets))
                }
            },
            withGrace = false,
        )
    }

    private fun pickForRestore(folder: Boolean, onPicked: (IosPickedUrl?) -> Unit) {
        val opened = documentPicker.open(folder) { url ->
            releasePicked()
            val picked = url?.let(::IosPickedUrl)
            pickedForRestore = picked
            onPicked(picked)
        }
        if (!opened) onPicked(null)
    }

    private fun releasePicked() {
        pickedForRestore?.release()
        pickedForRestore = null
    }

    // ---- Photos: the picker, the import, the grid, the viewer ------------------------------------

    override fun pickMedia(onResult: (PickResult) -> Unit) = pickFromPhotos(scanRoom = null, onResult)

    private fun pickFromPhotos(scanRoom: Int?, onResult: (PickResult) -> Unit) {
        // Apple's picker opens on top of the app, so it needs no grace (rule 5 on iPhone); leaving the app while it
        // is open locks the vault as always. The idle lock waits while it is open, as Android's picker grace does.
        val idle = holdIdle()
        val opened = photoPicker.open(scanRoom) { providers ->
            idle()
            onResult(
                when {
                    !lock.manager.isUnlocked -> PickResult.Locked
                    providers.isEmpty() -> PickResult.Cancelled
                    else -> PickResult.Picked(providers)
                },
            )
        }
        if (!opened) {
            idle()
            onResult(PickResult.Cancelled)
        }
    }

    override fun newImport(vault: UnlockedVaultV2, onAdded: () -> Unit): com.cairnlabs.core.imports.ImportModel {
        val allowance = itemAllowance(vault)
        return com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            // Each item's place is held while it is encrypted (P11.3a review I1).
            importOne = { v, handle ->
                allowance.importing { allowed ->
                    IosMediaImporter.importOne(v, handle, ::nowMillis, allowed, onTrouble = { why -> main { if (importTrouble == null && !v.isLocked) importTrouble = why } }, capture = files as? com.cairnlabs.core.io.IosVaultFileSystem)
                }
            },
            worker = worker,
            main = main,
            holdIdle = ::holdIdle,
            onAdded = onAdded,
        )
    }

    override fun newGallery(vault: UnlockedVaultV2) = makeGallery(vault).also { gallery = it }

    /** Its thumbnails are the ones kept for every gallery of this vault, so a second one costs nothing. */
    override fun newThumbnails(vault: UnlockedVaultV2) = makeGallery(vault)

    private fun makeGallery(vault: UnlockedVaultV2) =
        com.cairnlabs.core.gallery.GalleryModel(
            vault = vault,
            thumbnails = gridThumbnails.borrow(vault),
            worker = worker,
            main = main,
            makeThumbnail = { v, item -> IosMissingThumbnails.regenerate(v, item) },
            noThumbnail = noThumbnail,
            now = ::nowMillis,
            view = galleryView,
            zoneOffsetMs = ::zoneOffsetMs,
        )

    /** The Compose screens' gallery, told what the Smart features found. Main thread; let go of at the lock. */
    private var gallery: com.cairnlabs.core.gallery.GalleryModel<androidx.compose.ui.graphics.ImageBitmap>? = null

    /**
     * The SwiftUI tabs' galleries, told the same: Photos', and the pictures of Audio, Notes and the camera. Weakly held, so
     * one whose tab has closed goes. Main thread; let go of at the lock.
     */
    private val swiftGalleries = mutableListOf<WeakReference<com.cairnlabs.core.gallery.GalleryModel<platform.UIKit.UIImage>>>()

    /** Every gallery of the open vault. Main thread. */
    private fun tellGalleries(what: (com.cairnlabs.core.gallery.GalleryModel<*>) -> Unit) {
        swiftGalleries.removeAll { it.get() == null }
        gallery?.let(what)
        swiftGalleries.toList().forEach { held -> held.get()?.let(what) }
    }

    // ---- P33.10: the SwiftUI Photos tab's models, with UIImage pictures ----------------------------

    /**
     * P33.10b: Save to Device. A copy as stored is written to `share/<random>/` on the worker, Apple's export picker
     * keeps its own copy where the owner chooses, and then the folder is deleted (a lock sweeps it too).
     */
    override fun exportFile(vault: UnlockedVaultV2, item: ItemV2, onDone: (com.cairnlabs.core.files.ExportOutcome) -> Unit) {
        val plain = plainFiles ?: return onDone(com.cairnlabs.core.files.ExportOutcome.CANCELLED)
        val idle = holdIdle()
        val folder = "${com.cairnlabs.core.engine.VaultPaths.SHARE}/${ObjectId.random().toHex()}"
        val path = "$folder/${com.cairnlabs.core.share.exportName(item)}"
        worker {
            val copied = runCatching {
                plain.createDirectories(folder)
                com.cairnlabs.core.share.copyAsStoredForExport(vault, plain, item, path)
            }.getOrDefault(false)
            main {
                val opened = copied && !vault.isLocked && exportPicker.open(platform.Foundation.NSURL.fileURLWithPath(plain.absolutePath(path))) { saved ->
                    idle()
                    worker { runCatching { plain.deleteRecursively(folder) } }
                    onDone(if (saved) com.cairnlabs.core.files.ExportOutcome.SAVED else com.cairnlabs.core.files.ExportOutcome.CANCELLED)
                }
                if (!opened) {
                    idle()
                    worker { runCatching { plain.deleteRecursively(folder) } }
                    onDone(if (copied && !vault.isLocked) com.cairnlabs.core.files.ExportOutcome.CANCELLED else com.cairnlabs.core.files.ExportOutcome.FAILED)
                }
            }
        }
    }

    /** P33.10b: "Auto-delete" for the SwiftUI Photos tab, in the phone's time zone. */
    internal fun newSwiftTimers(vault: UnlockedVaultV2) = openTimers.of(vault)

    /** P33.10b: one video's bytes for the SwiftUI player, from memory. */
    internal fun newSwiftVideo(vault: UnlockedVaultV2, item: ItemV2): com.cairnlabs.core.session.IosVideo =
        com.cairnlabs.core.session.IosVideo(vault, item, ::holdIdle, screenHolder())

    /** P33.10b: the slideshow keeps the screen on and the idle lock waiting until the returned function runs. */
    internal fun holdAwake(): () -> Unit {
        val idle = holdIdle()
        val screen = screenHolder()
        screen(true)
        var done = false
        return {
            if (!done) {
                done = true
                idle()
                screen(false)
            }
        }
    }

    /**
     * For the viewer's "Kept" line: Android's model of what is not backed up yet, on a second view of the folder backup
     * that starts nothing (it only answers). Its page closes it off at a lock.
     */
    internal fun pendingUploads(vault: UnlockedVaultV2) = com.cairnlabs.core.backup.auto.PendingUploads(
        vault,
        backups.sets,
        backups.states,
        com.cairnlabs.core.backup.auto.IosAutoBackup(backups, { it(null) }, worker, main) { vault.isLocked },
        worker,
        main,
    )

    /** Today's day number in the phone's zone, and the day [millis] falls on, for "Pick a Date…". */
    internal fun dayOf(millis: Long): Int = com.cairnlabs.core.notes.JournalDays.dayOf(millis, zoneOffsetMs(millis))

    internal fun zoneOffset(at: Long): Int = zoneOffsetMs(at)

    /** The gallery for the SwiftUI Photos tab: as [newGallery], with its own `UIImage` thumbnails, closed with it. */
    internal fun newSwiftGallery(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.GalleryModel<platform.UIKit.UIImage> =
        com.cairnlabs.core.gallery.GalleryModel(
            vault = vault,
            thumbnails = com.cairnlabs.core.media.IosUiThumbnailSource(vault),
            worker = worker,
            main = main,
            makeThumbnail = { v, item -> IosMissingThumbnails.regenerate(v, item) },
            noThumbnail = noThumbnail,
            now = ::nowMillis,
            view = galleryView,
            zoneOffsetMs = ::zoneOffsetMs,
            lastAutoBackupAt = { lastAutoBackupAt(vault) },
            autoBackupTrouble = { autoBackupTrouble(vault) },
            autoBackupOn = { backups.folderOn(vault) },
        ).also { model ->
            backups.onStanding = { if (!vault.isLocked) tellGalleries { it.refresh() } }
            swiftGalleries += WeakReference(model)
        }

    // ---- Backup (P33.14a) -------------------------------------------------------------------

    override fun lastAutoBackupAt(vault: UnlockedVaultV2): Long = backups.lastSuccessAt(vault)

    /** Build 22: a Google client ID is in this build ([com.cairnlabs.core.backup.drive.IosDriveAuth.clientId]). */
    internal val driveConfigured: Boolean get() = backups.auth.configured

    override fun autoBackupTrouble(vault: UnlockedVaultV2) = backups.trouble(vault)

    /** Apple's picker opens on top of the app, so it needs no grace (rule 5 on iPhone); the idle lock waits. */
    private fun pickForBackup(folder: Boolean, onPicked: (platform.Foundation.NSURL?) -> Unit) {
        val vault = lock.manager.vault
        val idle = holdIdle()
        val opened = backupPicker.open(folder) { url ->
            idle()
            onPicked(url.takeIf { vault != null && !vault.isLocked })
        }
        if (!opened) {
            idle()
            onPicked(null)
        }
    }

    override fun newAutoBackup(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.AutoBackupModel {
        val toFolder = com.cairnlabs.core.backup.auto.IosAutoBackup(backups, { pickForBackup(true, it) }, worker, main) { vault.isLocked }
        folderPlatform = toFolder
        // Turning it on schedules and turning it off cancels: either way what the cards may say has changed.
        val platform = object : com.cairnlabs.core.backup.auto.AutoBackupPlatform by toFolder {
            // While the settings of a lost backup are left, only the main vault gets a folder; the page says what it says of any it can't use.
            override fun probe(folder: com.cairnlabs.core.backup.auto.PickedFolder): Boolean =
                com.cairnlabs.core.backup.auto.mayTurnAFolderOn(vault, backups.sets.standing(vault), backups.states.readIfIntact()) && toFolder.probe(folder)

            override fun schedule(state: com.cairnlabs.core.backup.auto.AutoBackupState) {
                toFolder.schedule(state)
                backups.readStanding(vault)
            }

            override fun cancel(kind: com.cairnlabs.core.backup.auto.DestinationKind) {
                toFolder.cancel(kind)
                backups.readStanding(vault)
            }

            override fun cancelAll() {
                toFolder.cancelAll()
                backups.readStanding(vault)
            }
        }
        return com.cairnlabs.core.backup.auto.AutoBackupModel(vault, backups.sets, backups.states, platform, worker, main)
    }

    private var folderPlatform: com.cairnlabs.core.backup.auto.IosAutoBackup? = null

    /** Build 23 (parked until the iCloud entitlement): the next folder choice is the app's iCloud Drive folder. */
    internal fun chooseICloudNext() {
        folderPlatform?.iCloudNext = true
    }
    private var backupSaving: com.cairnlabs.core.backup.BackupExportModel? = null
    private var backupDocument: com.cairnlabs.core.backup.IosBackupDocument? = null

    /**
     * Stop, and always as the app leaves or the vault locks: a backup file being saved runs on the vault's own worker and
     * holds its changes back, so a note, a recording or the sweep of the temp files would wait behind it. Main thread.
     */
    internal fun stopBackupWork() {
        backupSaving?.stop()
        backupDocument?.interrupt()
        folderPlatform?.interrupt()
    }

    /** "Save a Backup File": into a folder the owner picks, under a name that is free. */
    internal fun newBackupExport(vault: UnlockedVaultV2): com.cairnlabs.core.backup.BackupExportModel {
        var picked: IosPickedUrl? = null
        val area = vault.area
        return com.cairnlabs.core.backup.BackupExportModel(
            vault = vault,
            chooseDocument = { name, onResult ->
                pickForBackup(true) { url ->
                    val folder = url?.let(::IosPickedUrl)
                    picked = folder
                    backupDocument = folder?.let { com.cairnlabs.core.backup.IosBackupDocument(it, name) }
                    onResult(backupDocument)
                }
            },
            // The model hands over the whole write and check as one block: the folder's access ends after it.
            worker = { block ->
                val folder = picked
                worker {
                    try {
                        block()
                    } finally {
                        folder?.release()
                    }
                }
            },
            main = main,
            suggestedName = {
                val (year, month, day) = com.cairnlabs.core.recovery.today()
                "backup-$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}.vault"
            },
            now = ::nowMillis,
            holdIdle = ::holdIdle,
            keepScreenOn = ::setKeepScreenOn,
            onLockedOutcome = { nav.sayLate(area, it) },
        ).also { backupSaving = it }
    }

    /** "Check a Backup": read where it is, on a queue of its own, so that a lock never waits for it. */
    internal fun newBackupCheck(vault: UnlockedVaultV2) = com.cairnlabs.core.backup.BackupCheckModel(
        pick = { onPicked -> pickForBackup(false) { url -> onPicked(url?.let { com.cairnlabs.core.backup.IosPickedBackup(IosPickedUrl(it)) }) } },
        release = { (it as com.cairnlabs.core.backup.IosPickedBackup).release() },
        worker = { block ->
            platform.darwin.dispatch_async(platform.darwin.dispatch_get_global_queue(platform.posix.QOS_CLASS_USER_INITIATED.toLong(), 0u), block)
        },
        main = main,
        isLocked = { vault.isLocked },
        holdIdle = ::holdIdle,
    )

    /** Recently Deleted for the SwiftUI Photos tab. */
    internal fun newSwiftDeleted(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.RecentlyDeletedModel<platform.UIKit.UIImage> =
        com.cairnlabs.core.gallery.RecentlyDeletedModel(
            vault = vault,
            thumbnails = com.cairnlabs.core.media.IosUiThumbnailSource(vault),
            worker = worker,
            main = main,
            now = ::nowMillis,
        )

    /**
     * P33.22, as [pictureOf] for SwiftUI: [item]'s picture decrypted into memory only (the photo itself, else its
     * thumbnail), null if there is none. The answer lets go of it and wipes it; a lock wipes it at once, whoever holds it.
     */
    internal fun swiftPictureOf(vault: UnlockedVaultV2, item: ItemV2, onLoaded: (platform.UIKit.UIImage?) -> Unit): () -> Unit {
        val longEdge = UIScreen.mainScreen.nativeBounds.useContents { IosPhotos.longEdgeFor(size.width.toInt(), size.height.toInt()) }
        val photos = com.cairnlabs.core.media.IosUiPhotos(vault, longEdge)
        val thumbnails = com.cairnlabs.core.media.IosUiThumbnailSource(vault)
        var gone = false
        var held: com.cairnlabs.core.engine.ThumbnailLease<platform.UIKit.UIImage>? = null
        worker {
            val shown = runCatching {
                val photo = if (item.mediaType == ItemV2.MEDIA_PHOTO) photos.load(item) else null
                (photo as? com.cairnlabs.core.viewer.PhotoResult.Shown)?.lease ?: thumbnails.lease(item.id)
            }.getOrNull()
            main {
                if (gone || vault.isLocked) {
                    worker { runCatching { shown?.close() } }
                    if (!gone) onLoaded(null)
                } else {
                    held = shown
                    onLoaded(shown?.value)
                }
            }
        }
        return {
            gone = true
            val lease = held
            held = null
            worker {
                runCatching { lease?.close() }
                runCatching { photos.close() }
                runCatching { thumbnails.close() }
            }
        }
    }

    /** The SwiftUI viewer's photos, as [newViewer]. */
    internal fun newSwiftViewer(
        vault: UnlockedVaultV2,
        items: () -> List<ItemV2>,
        start: Int,
    ): com.cairnlabs.core.viewer.ViewerModel<platform.UIKit.UIImage> {
        val longEdge = UIScreen.mainScreen.nativeBounds.useContents { IosPhotos.longEdgeFor(size.width.toInt(), size.height.toInt()) }
        val photos = com.cairnlabs.core.media.IosUiPhotos(vault, longEdge)
        return com.cairnlabs.core.viewer.ViewerModel(
            items = items,
            startIndex = start,
            photos = photos,
            worker = worker,
            main = main,
            onDispose = { runCatching { photos.close() } },
        )
    }

    /** The test-build note on why a photo was not added (P33.6), for the SwiftUI layer, which covers Compose's. */
    internal val importTroubleNow: String? get() = importTrouble

    internal fun dismissImportTrouble() {
        importTrouble = null
    }

    /** The screenshot note is due (rule 4 on iPhone), for the SwiftUI layer, which covers Compose's. */
    internal val screenshotNoteDue: Boolean get() = screenshotShowing && screenshotNotice?.showing == true

    internal fun dismissScreenshotNote() {
        screenshotNotice?.dismissed()
    }

    override fun newRecentlyDeleted(vault: UnlockedVaultV2) =
        com.cairnlabs.core.gallery.RecentlyDeletedModel(
            vault = vault,
            thumbnails = IosThumbnailSource(vault),
            worker = worker,
            main = main,
            now = ::nowMillis,
        )

    override fun newViewer(
        vault: UnlockedVaultV2,
        items: () -> List<ItemV2>,
        start: Int,
    ): com.cairnlabs.core.viewer.ViewerModel<androidx.compose.ui.graphics.ImageBitmap> {
        val longEdge = UIScreen.mainScreen.nativeBounds.useContents { IosPhotos.longEdgeFor(size.width.toInt(), size.height.toInt()) }
        val photos = IosPhotos(vault, longEdge)
        return com.cairnlabs.core.viewer.ViewerModel(
            items = items,
            startIndex = start,
            photos = photos,
            worker = worker,
            main = main,
            onDispose = { runCatching { photos.close() } },
        )
    }

    // ---- Shared screens with nothing of the platform's ---------------------------------------

    override fun newStorage(vault: UnlockedVaultV2) =
        com.cairnlabs.core.storage.StorageModel(vault = vault, files = files, worker = worker, main = main, now = ::nowMillis)

    override fun newUnlockHistory(vault: UnlockedVaultV2) =
        com.cairnlabs.core.history.UnlockHistoryModel(vault = vault, worker = worker, main = main, thumbnails = IosThumbnailSource(vault))

    // The vault's own fingerprint text is not copied anywhere on iPhone yet.
    override fun newFingerprintCheck(vault: UnlockedVaultV2) = com.cairnlabs.core.fingerprint.FingerprintModel(
        vault = vault,
        worker = worker,
        main = main,
        copier = { _ -> },
        holdIdle = ::holdIdle,
    )

    override val incoming = com.cairnlabs.core.imports.IncomingShare()

    /** Who wants iOS's idle timer off: the screens through [setKeepScreenOn], and Read now. Main thread. */
    private var screenKeptOn = false
    private var readNowKeepsOn = false

    /** The SwiftUI screens that can stand over one another (a video, the slideshow, a memory), each with a hold of its own. */
    private val screenHolds = com.cairnlabs.core.session.ScreenHolds(::applyIdleTimer)

    internal fun screenHolder(): (Boolean) -> Unit = screenHolds.holder()

    private fun applyIdleTimer() {
        UIApplication.sharedApplication.idleTimerDisabled = screenKeptOn || readNowKeepsOn || screenHolds.any
    }

    override fun setKeepScreenOn(on: Boolean) {
        screenKeptOn = on
        applyIdleTimer()
    }

    override fun setSystemBarsHidden(hidden: Boolean) {}

    override fun setBackHandler(handler: (() -> Unit)?) {
        backHandler = handler
    }

    // ---- Smart features: colours, photo search, pausing for heat and a low battery, Read now (Owner 2026-12-24) ----
    //
    // As AndroidAppHost. Photo search, faces and speech to text run on Core ML (Owner 2026-12-25: "Which ever is faster
    // we want that"), with the same model ids as Android, their models downloaded once when the owner turns each on
    // (Owner 2026-12-25, "switch now for both android and IOS"). Text reading has no model on iPhone yet:
    // `textReadingAvailable` stays false. Stop after two crashes as on Android (smart_run).

    /** The app is on screen (the lock manager's background and foreground). Main thread; read by the smart queue. */
    @kotlin.concurrent.Volatile
    private var onScreen = true

    /** Smart features' reading: below the app's own work, so it never holds up [worker]. One serial queue. */
    private val smartQueue by lazy { dispatch_queue_create("smart-index", dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_UTILITY, 0)) }

    private fun onSmart(block: () -> Unit) {
        dispatch_async(smartQueue, block)
    }

    /** Searches by meaning and note-text searches, one at a time: off the main thread, [worker] and the reading. */
    private val meaningQueue by lazy {
        dispatch_queue_create("meaning-search", dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_USER_INITIATED, 0))
    }

    private fun onMeaning(block: () -> Unit) {
        dispatch_async(meaningQueue, block)
    }

    /**
     * Everything on [faceIndex] and [peopleWords] but their wipes, one at a time in the order asked: loading, grouping, who is
     * who, and the People page's pictures. Its own queue, as Android's `facesIo`, since the reading can be busy for minutes
     * with one recording and "Who is this?" must not wait for it.
     */
    private val facesQueue by lazy { dispatch_queue_create("smart-faces", dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_UTILITY, 0)) }

    private fun onFaces(block: () -> Unit) {
        dispatch_async(facesQueue, block)
    }

    /**
     * The models that look at pictures and recordings on this phone, in Android's order: colours first (pure Kotlin
     * counting over a 64-pixel decode, no model), then photo search, then faces (2026-12-25), then speech to text last
     * (a recording takes about half its length). Text reading has no model here; on Android it sits between faces and
     * speech. Every feature is in the list; one whose models are not downloaded yet counts as off
     * ([com.cairnlabs.core.smart.NeedsModels]) until they are here (Owner 2026-12-25). Pixels come from
     * [com.cairnlabs.core.media.IosSmartPixels] and sound from [com.cairnlabs.core.smart.speech.IosAudioPcm]: decrypted and
     * decoded in memory only.
     */
    private val smartModels: List<com.cairnlabs.core.smart.SmartModel> by lazy {
        fun needs(feature: com.cairnlabs.core.smart.SmartFeature, model: com.cairnlabs.core.smart.SmartModel) =
            com.cairnlabs.core.smart.NeedsModels(
                // The files here, and then not removed in this decoy, where they count as missing.
                com.cairnlabs.core.smart.NeedsModels(model) { modelDownloader.ready(feature) },
            ) { !ownDownloads.isRemoved(feature) }
        listOf(
            com.cairnlabs.core.smart.colour.ColourModel({ file, side -> com.cairnlabs.core.media.IosSmartPixels.pixels(file, side) }),
            needs(
                com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH,
                com.cairnlabs.core.smart.photo.PhotoSearchModel({ clipModels }, { file, side -> com.cairnlabs.core.media.IosSmartPixels.pixels(file, side) }),
            ),
            needs(
                com.cairnlabs.core.smart.SmartFeature.FACES,
                com.cairnlabs.core.smart.face.FaceModel(
                    { com.cairnlabs.core.smart.face.IosFaceModels.open() },
                    { file, side -> com.cairnlabs.core.media.IosSmartPixels.pixels(file, side) },
                ),
            ),
            needs(
                com.cairnlabs.core.smart.SmartFeature.SPEECH,
                com.cairnlabs.core.smart.speech.SpeechModel(
                    { com.cairnlabs.core.smart.speech.IosWhisperModels.open() },
                    { com.cairnlabs.core.smart.speech.IosWhisperModels.vocab(modelDownloader.plain(com.cairnlabs.core.smart.ModelList.IOS_WHISPER_VOCAB)) },
                    { file -> com.cairnlabs.core.smart.speech.IosAudioPcm.open(file) },
                ),
            ),
        )
    }

    /**
     * Whether [vault] may be told what Smart features left on this phone for every area: that models are downloaded, how
     * much space they take, and that reading stopped after crashes (`smart_run`). Not in a decoy, known as the backups know
     * it (`closedTo`): by how it was opened (a duress unlock, or an erase begun or done), or by the areas it accounts for.
     * A decoy must look as if no other area had used them (owner's list, 2026-12-25; Android has no rule for it yet).
     * And not in an area that only may be one ([isSurelyMain]: not counted yet, not certain, a decoy's own decoy). Any thread.
     */
    internal fun smartInstallShown(vault: UnlockedVaultV2): Boolean = !(vault.isDecoyForBackup || vault.holdsADecoysAreas) &&
        vault.isSurelyMain

    /**
     * [feature]'s models are here, as [vault] may be told. In a decoy never: its switch asks first with the size, as if
     * they were missing, and its Download then has nothing to fetch. The files stay; nothing is deleted for a decoy.
     */
    internal fun modelReadyFor(vault: UnlockedVaultV2, feature: com.cairnlabs.core.smart.SmartFeature): Boolean =
        smartInstallShown(vault) && modelDownload(feature).ready

    // ---- Model downloads (CLAUDE.md rule 3, third exception, and iPhone rule 3; decided by Owner 2026-12-25) ----

    /** Bumped on the main thread whenever a download's state changes, so the screens read [modelDownload] again. */
    private var modelTick by mutableStateOf(0)

    /** Whether the phone is on mobile data, and the owner's yes to a download over it. Main thread. */
    internal val mobileData = com.cairnlabs.core.smart.MobileData { backups.network.onMobileData }

    /** The downloads' own serial queue: one feature at a time, below the app's own work, never [worker] or the reading. */
    private val modelQueue by lazy { dispatch_queue_create("model-download", dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_UTILITY, 0)) }

    /**
     * Downloads model files one feature at a time on [modelQueue], only on the owner's word ([downloadModels]), into
     * Application Support/models ("do not back up"), then compiles them with Core ML. It holds nothing of the vault and
     * never keeps it open, takes no grace and no idle hold; when iOS suspends the app the download stops, and the row
     * says how far it got. Folder: [com.cairnlabs.core.smart.IosModelDisk]; connection: [com.cairnlabs.core.smart.IosModelHttp].
     */
    private val modelDownloader: com.cairnlabs.core.smart.IosModelDownloader by lazy {
        val disk = com.cairnlabs.core.smart.IosModelDisk()
        com.cairnlabs.core.smart.IosModelDownloader(
            disk,
            com.cairnlabs.core.smart.IosModelHttp(),
            com.cairnlabs.core.smart.IosModelCompiler(disk),
            worker = { task -> dispatch_async(modelQueue, task) },
            main = main,
            onChange = { feature -> main { modelChanged(feature) } },
            sleep = { ms -> platform.Foundation.NSThread.sleepForTimeInterval(ms / 1000.0) },
            mobileData = mobileData::allows,
        ).also { d ->
            // At every launch: older models and stray folders go, and "do not back up" is set again (iPhone rule 7).
            d.sweep()
            dispatch_async(modelQueue) { disk.keepOutOfBackup() }
        }
    }

    /**
     * The downloads as the screens see them, changed only in [modelChanged], as on Android. The downloader's own state says
     * ready a moment earlier, on its queue: a screen that saw it would let go of Read now's hold before the reading it
     * leads to was asked for.
     */
    private val modelsShown = androidx.compose.runtime.mutableStateMapOf<com.cairnlabs.core.smart.SmartFeature, com.cairnlabs.core.smart.ModelDownload>()

    /**
     * Main thread. A feature whose models just became ready starts reading in the open vault: asked for in the same turn as
     * its download is shown as ready, so [smartReading] takes over from it with no frame between them.
     */
    private fun modelChanged(feature: com.cairnlabs.core.smart.SmartFeature) {
        modelTick++
        modelsShown[feature] = modelDownloader.state(feature)
        if (!modelDownloader.ready(feature)) return
        val vault = lock.manager.vault ?: return
        if (vault.isLocked) return
        when (feature) {
            com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH -> onSmart { loadPhotoVectors(vault) }
            com.cairnlabs.core.smart.SmartFeature.FACES -> onFaces { loadFaces(vault) }
            com.cairnlabs.core.smart.SmartFeature.SPEECH -> onSmart { loadTranscriptWords(vault) }
            else -> {}
        }
        // A model that would not load in this unlock gets another try with its new files.
        smartIndex?.takeIf { it.first === vault }?.second?.modelCameBack(feature.kind)
        startSmartIndex(vault)
    }

    /** What the open area may see and stop of the phone's downloads. Main thread; forgotten at the lock. */
    private val ownDownloads = com.cairnlabs.core.smart.IosOwnDownloads()

    /** [smartInstallShown] for the open vault; nothing is told while none is open. */
    private fun installShownNow(): Boolean = lock.manager.vault?.let { smartInstallShown(it) } == true

    /** [feature]'s switch in the open vault. */
    private fun isOnNow(feature: com.cairnlabs.core.smart.SmartFeature): Boolean {
        val vault = lock.manager.vault?.takeIf { !it.isLocked } ?: return false
        return when (feature) {
            com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH -> vault.photoSearchOn
            com.cairnlabs.core.smart.SmartFeature.FACES -> vault.facesOn
            com.cairnlabs.core.smart.SmartFeature.SPEECH -> vault.speechOn
            com.cairnlabs.core.smart.SmartFeature.TEXT_READING -> vault.textReadingOn
        }
    }

    /**
     * The phone's one stop after two crashes is taken back, without a word, when a feature is turned on in an area that is
     * not told of it ([com.cairnlabs.core.smart.IosOwnDownloads.takesBackTheStop]). Vault worker.
     */
    private fun turnedOn(vault: UnlockedVaultV2) {
        if (ownDownloads.takesBackTheStop(smartRunGuard.tripped, smartInstallShown(vault))) smartRunGuard.reset()
    }

    /** The vault whose switch was just kept, while its page is told ([asking]). Main thread. */
    private var askingNow: UnlockedVaultV2? = null

    /**
     * [tell] says that [vault]'s switch was kept: a download its page starts then is that area's, also when it was locked
     * meanwhile and another is open by now. Main thread.
     */
    private inline fun asking(vault: UnlockedVaultV2, tell: () -> Unit) {
        askingNow = vault
        try {
            tell()
        } finally {
            askingNow = null
        }
    }

    /** Photo search's models were removed in this decoy, where they count as missing though they are here. Any thread. */
    private fun clipGone(): Boolean = ownDownloads.isRemoved(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)

    /** At every launch, on the vault's worker: the downloads' folder is swept and marked "do not back up" again (iPhone rule 7). Opens no connection. */
    internal fun checkModelFiles() {
        modelDownloader.state(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)
    }

    /** [feature]'s download failed because the phone is full, for the row to say so. Main thread. */
    internal fun modelNoRoom(feature: com.cairnlabs.core.smart.SmartFeature): Boolean =
        modelDownload(feature).state == com.cairnlabs.core.smart.ModelDownload.State.FAILED && modelDownloader.noRoom(feature)

    override fun modelDownload(feature: com.cairnlabs.core.smart.SmartFeature): com.cairnlabs.core.smart.ModelDownload {
        modelTick
        if (!installShownNow()) return ownDownloads.shown(feature, modelsShown[feature] ?: modelDownloader.state(feature), isOnNow(feature), installShown = false)
        return modelsShown[feature] ?: modelDownloader.state(feature)
    }

    override fun downloadModels(feature: com.cairnlabs.core.smart.SmartFeature) = modelDownloader.start(feature).let { began ->
        modelTick++
        val wasGone = ownDownloads.isRemoved(feature)
        ownDownloads.asked(feature, (askingNow ?: lock.manager.vault)?.area, others = !began, after = modelDownloader.state(feature))
        // Removed in this decoy and asked for again: its reading goes on, as when a download ends.
        if (wasGone && !ownDownloads.isRemoved(feature)) modelChanged(feature)
    }

    override fun cancelModelDownload(feature: com.cairnlabs.core.smart.SmartFeature) {
        if (ownDownloads.stop(feature, installShownNow())) modelDownloader.cancel(feature)
        modelTick++
    }

    override val modelBytesOnPhone: Long get() {
        modelTick
        if (!installShownNow()) return com.cairnlabs.core.smart.SmartFeature.entries.sumOf {
            ownDownloads.bytes(it, modelsShown[it] ?: modelDownloader.state(it))
        }
        return com.cairnlabs.core.smart.SmartFeature.entries.sumOf { modelDownloader.state(it).doneBytes }
    }

    override fun removeModels(onDone: () -> Unit) {
        if (!ownDownloads.mayDelete(installShownNow())) {
            com.cairnlabs.core.smart.SmartFeature.entries.forEach(::cancelModelDownload)
            // Gone for this decoy alone, until it asks again; the files are the phone's and stay.
            com.cairnlabs.core.smart.SmartFeature.entries.forEach(ownDownloads::removed)
            modelTick++
            return onDone()
        }
        modelDownloader.removeAll {
            main {
                letGoOfClip()
                modelTick++
                onDone()
            }
        }
    }

    /**
     * Only photo search's encoders outlive the reading, for a search ([letGoOfClip]). Those of faces and speech are the
     * reading's, closed when it goes on to the next model or ends ([com.cairnlabs.core.smart.SmartModel.rest]).
     */
    override fun removeModel(feature: com.cairnlabs.core.smart.SmartFeature, onDone: () -> Unit) {
        if (!ownDownloads.mayDelete(installShownNow())) {
            cancelModelDownload(feature)
            ownDownloads.removed(feature)
            modelTick++
            return onDone()
        }
        modelDownloader.remove(feature) {
            main {
                if (feature == com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH) letGoOfClip()
                modelTick++
                onDone()
            }
        }
    }

    /** The encoders let go of their models; the next use finds them gone and waits for a download. Main thread. */
    private fun letGoOfClip() {
        onMeaning {
            searchHasText = false
            if (clipModelsLazy.isInitialized()) runCatching { clipModels.close() }
        }
        clipTokenizerCached = null
    }

    override val freeBytes: Long? get() = runCatching { files.usableSpace() }.getOrNull()?.takeIf { it > 0L }

    /** Photo search's models are downloaded and compiled. Any thread. */
    private fun clipReady() = modelDownloader.ready(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)

    /** Photo search's encoders: one instance for reading and searching, each half loaded from its model on first use. */
    private val clipModelsLazy = lazy { com.cairnlabs.core.smart.photo.IosClipModels.open() }
    private val clipModels: com.cairnlabs.core.smart.photo.IosClipModels by clipModelsLazy

    /** The merges, read (and checked) once they are downloaded; tried again while they are not. */
    @kotlin.concurrent.Volatile
    private var clipTokenizerCached: com.cairnlabs.core.smart.photo.ClipTokenizer? = null
    private val clipTokenizer: com.cairnlabs.core.smart.photo.ClipTokenizer?
        get() = clipTokenizerCached ?: (
            if (clipReady()) com.cairnlabs.core.smart.photo.IosClipModels.tokenizer(modelDownloader.plain(com.cairnlabs.core.smart.ModelList.IOS_CLIP_BPE)) else null
            )?.also { clipTokenizerCached = it }

    /** The open area's photo vectors, for search and Categories; filled after the start and each commit, wiped at the lock. */
    private val photoVectors = com.cairnlabs.core.smart.photo.PhotoVectors()
    private val meaningSearch = com.cairnlabs.core.smart.photo.MeaningSearch({ if (clipReady()) clipModels else null }, { clipTokenizer }, photoVectors)

    /** Main thread. Counts only. Cleared at the lock. */
    private var photoProgress by mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)

    override val photoSearchAvailable: Boolean get() = true

    override val photoSearchProgress: com.cairnlabs.core.smart.SmartProgress? get() = photoProgress

    override fun setPhotoSearch(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setPhotoSearchOn(on) }.isSuccess
            if (ok && on) turnedOn(vault)
            main {
                if (ok && !on && !vault.isLocked) {
                    photoProgress = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS)
                }
                asking(vault) { onDone(ok) }
                if (ok && !vault.isLocked) {
                    onSmart {
                        loadPhotoVectors(vault)
                        // On again with a search open: it looks in photos again, now that what was found is back.
                        if (on) main { if (!vault.isLocked) galleryView.searchAgain() }
                    }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun searchByMeaning(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) {
        if (clipGone()) {
            com.cairnlabs.core.find.ItemSearch.meaning = null
            return onDone(null)
        }
        if (!clipReady() || vault.isLocked || terms.isEmpty() || !vault.photoSearchOn) {
            com.cairnlabs.core.find.ItemSearch.meaning = null
            onDone(null)
            return
        }
        // Only the latest search answers, and only while nothing took its place (ItemSearch.meaning).
        val asked = com.cairnlabs.core.find.ItemSearch.askMeaning()
        categoryRuns.searchAsked()
        onMeaning {
            categoryRuns.searchBegins()
            if (vault.isLocked) return@onMeaning
            if (!com.cairnlabs.core.find.ItemSearch.isWanted(asked)) return@onMeaning
            val found = runCatching {
                val here = vault.shownItems(nowMillis())
                meaningSearch.search(terms.joinToString(" "), vault.smartCategories) { it in here }
            }.getOrNull()
            val hits = found?.let { m -> com.cairnlabs.core.smart.photo.MeaningHits(terms, m.best.map { it.first }, m.lessLikely.map { it.first }) }
            main {
                if (!vault.isLocked) {
                    val shown = hits.takeIf { vault.photoSearchOn }
                    if (com.cairnlabs.core.find.ItemSearch.answerMeaning(asked, shown)) onDone(shown)
                }
            }
            // After the answer is on its way: this can wait for a photo being read.
            searchHasText = textIsOpen()
        }
    }

    override fun categorize(
        vault: UnlockedVaultV2,
        categories: List<com.cairnlabs.core.format.v2.SmartCategory>,
        onDone: (List<Pair<com.cairnlabs.core.format.v2.SmartCategory, List<ObjectId>>>?) -> Unit,
    ) {
        if (clipGone()) return onDone(null)
        if (!clipReady() || vault.isLocked || !vault.photoSearchOn) return onDone(null)
        categoryRuns.searchAsked()
        onMeaning {
            categoryRuns.searchBegins()
            if (vault.isLocked) return@onMeaning
            val out = runCatching {
                // What was corrected is the vault's of this moment: the page's list may be from before (§27.8).
                val now = vault.smartCategories.associateBy { it.name.trim().lowercase() }
                val here = vault.shownItems(nowMillis())
                meaningSearch.categories(categories.map { c -> now[c.name.trim().lowercase()]?.let(c::withChoicesOf) ?: c }, keepGoing = { !vault.isLocked }) { it in here }
            }.getOrNull()
            main { if (!vault.isLocked) onDone(out) }
            searchHasText = textIsOpen()
        }
    }

    /** Reads the image vectors again into [photoVectors]. Smart queue. */
    private fun loadPhotoVectors(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS, com.cairnlabs.core.smart.photo.PHOTO_MODEL_ID, nowMillis())
        }.getOrNull() ?: return
        try {
            photoVectors.load(entries)
            categoryRuns.vectorsLoaded(entries.keys)
            // Asked last: a lock or a switch-off that came first is not undone by this load, and one after it wipes it.
            if (vault.isLocked) photoVectors.wipe()
            if (vault.isLocked || !vault.photoSearchOn) wipePhotoVectors()
        } finally {
            entries.values.forEach(VaultCrypto::wipe)
        }
        loadCategoryAlbums(vault)
    }

    /** Every wipe of [photoVectors]: what the categories were worked out from goes with it. Any thread. */
    private fun wipePhotoVectors() {
        photoVectors.wipe()
        categoryRuns.vectorsWiped()
    }

    // ---- What was found, as albums in Photos (docs/SMART_SCREENS_SPEC.md; Android's code) ----

    /** Photo search has photos left to read in this run; set on the smart queue, as [facesReading]. */
    @kotlin.concurrent.Volatile
    private var photosReading = false

    /** When the categories are worked out again, and which answer may be shown. */
    private val categoryRuns = com.cairnlabs.core.smart.photo.CategoryRuns()

    /** The vault whose categories wait for the search queue, so many changes ask for them once. */
    private val categoriesAsked = AtomicReference<UnlockedVaultV2?>(null)

    /** A search has used the text encoder since it was loaded, so it stays loaded until the lock. On the search queue. */
    @kotlin.concurrent.Volatile
    private var searchHasText = false

    /** On the search queue. */
    private fun textIsOpen(): Boolean = clipModelsLazy.isInitialized() && clipModels.textOpen

    /**
     * The text encoder that the categories loaded, or left loaded for a search, is let go of again unless a search has it.
     * While one waits that is seen to after it, so it is not loaded twice in a row. On the search queue.
     */
    private fun letGoOfText() {
        if (categoryRuns.searchWaiting) onMeaning(::letGoOfText)
        else if (!searchHasText && clipModelsLazy.isInitialized()) runCatching { clipModels.closeText() }
    }

    /**
     * The categories as albums, worked out again when the photos read or the list changed, on the search queue and out of the
     * way of the unlock, the grid and a search. True when a run waits. Any thread.
     */
    private fun loadCategoryAlbums(vault: UnlockedVaultV2): Boolean {
        if (vault.isLocked || !vault.photoSearchOn || !clipReady() || clipGone() || !categoryRuns.areNew(vault, vault.smartCategories, photosReading)) return false
        if (categoriesAsked.getAndSet(vault) !== vault) onMeaning { workOutCategories(vault) }
        return true
    }

    /**
     * One run of [loadCategoryAlbums]. It stops between two categories at a lock, when it is out of date, or when a search
     * waits, and is then asked for again behind that search; what it encoded is kept, so it goes on from there. The text
     * encoder is needed only for a phrase not seen in this unlock. On the search queue.
     */
    private fun workOutCategories(vault: UnlockedVaultV2) {
        categoriesAsked.compareAndSet(vault, null)
        if (vault.isLocked || !vault.photoSearchOn || !categoryRuns.areNew(vault, vault.smartCategories, photosReading)) return letGoOfText()
        if (!textIsOpen()) searchHasText = false
        val run = categoryRuns.begin(vault, vault.smartCategories)
        val found = runCatching {
            val here = vault.shownItems(nowMillis())
            // Nothing read yet: only what the owner added, and no encoder is needed.
            if (photoVectors.isEmpty) run.list.map { it to com.cairnlabs.core.smart.photo.CategoryPhotos.of(it, emptyList()) { id -> id in here } }
            else meaningSearch.categories(run.list, keepGoing = { categoryRuns.goesOn(run, vault.isLocked) }) { it in here }
        }.getOrNull()
        if (found == null) {
            // Stopped, not failed: again, behind the search it gave way to, and with the encoder left as it is.
            if (!run.stopped || !loadCategoryAlbums(vault)) letGoOfText()
            return
        }
        letGoOfText()
        main {
            if (lock.manager.vault !== vault || vault.isLocked || !vault.photoSearchOn) return@main
            // Corrected, restored, deleted or read again meanwhile: never what was found before that.
            if (!categoryRuns.mayShow(run, vault.smartCategories)) {
                loadCategoryAlbums(vault)
                return@main
            }
            galleryView.smart.foundCategories(found)
            tellGalleries { it.categoriesFound() }
        }
    }

    /**
     * The feature of [kind] went off, or its results were deleted: what it holds in memory goes now, not when the reading's
     * queue is free (it can be reading a long recording), and an open search lets go of what it found. No wipe here waits for
     * more than a lookup. Main thread.
     */
    private fun resultsGone(kind: Long) {
        when (kind) {
            com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT -> pictureWords.wipe()
            com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colourWords.wipe()
            com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> wipePhotoVectors()
            com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> transcriptWords.wipe()
            com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> {
                faceIndex.wipe()
                peopleWords.wipe()
            }
        }
        galleryView.resultsGone(kind)
        tellGalleries { it.refresh() }
    }

    /** What was in Recently deleted when the vault's items last changed. Main thread. */
    private var deletedSeen: Set<ObjectId> = emptySet()

    /**
     * Main thread. An item back from Recently deleted is found again by all that was read of it (words, colours, what is in
     * it, what was said, faces): that was left out while it was there. As much work as after a commit of the reading.
     */
    private fun lookForRestored(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val left = deletedSeen
        deletedSeen = vault.recentlyDeleted.mapTo(HashSet()) { it.id }
        val back = left - deletedSeen
        if (back.isEmpty() || vault.items.none { it.id in back }) return
        // Read before it was deleted: the vectors held do not change, but what the categories show does.
        categoryRuns.forget()
        onSmart { loadSmartShards(vault, faces = false) }
        // Not behind the reading, which can be busy with a recording.
        if (vault.facesOn) onFaces { loadFaces(vault) }
    }

    /** A person or a category that Photos is asked to open as an album; [back]: where leaving it goes, null: Photos. */
    internal class SmartAlbumAsked(val album: com.cairnlabs.core.gallery.OpenAlbum.Smart, val back: (() -> Unit)?)

    /** Asked by [openSmartAlbum]; Photos takes it once ([takeSmartAlbum]). Holds names and photos, so it goes inside the lock. */
    internal var smartAlbumAsked by mutableStateOf<SmartAlbumAsked?>(null)
        private set

    /**
     * Shows [album] (`OpenAlbum.Person(person)` or `OpenAlbum.Category(name, ids)`) in Photos as an album, as Android's
     * `AlbumToOpen`. Photos opens it with [takeSmartAlbum] and `GalleryModel.openAlbum(album, back)`. Main thread.
     */
    internal fun openSmartAlbum(album: com.cairnlabs.core.gallery.OpenAlbum.Smart, back: (() -> Unit)? = null) {
        if (openVault() == null) return
        smartAlbumAsked = SmartAlbumAsked(album, back)
        nav.home.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
    }

    internal fun takeSmartAlbum(): SmartAlbumAsked? = smartAlbumAsked.also { smartAlbumAsked = null }

    /** Reads every kind of shard search uses again: colours, photo vectors, transcripts, words, and faces unless asked for apart. Smart queue. */
    private fun loadSmartShards(vault: UnlockedVaultV2, faces: Boolean = true) {
        loadColourWords(vault)
        loadPhotoVectors(vault)
        loadTranscriptWords(vault)
        if (faces) onFaces { loadFaces(vault) }
        loadPictureWords(vault)
    }

    /**
     * The words Android read in this area's photos and PDFs (text shards under Android's model id, kept on iPhone since it
     * has no text model of its own, §27.3), for Smart search: a PDF or a photo is found by its words here too. Wiped at the lock.
     */
    private val pictureWords = com.cairnlabs.core.smart.text.PictureWords()

    /** Reads the text shards again into [pictureWords]. Smart queue. */
    private fun loadPictureWords(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT, com.cairnlabs.core.smart.text.TEXT_MODEL_ID, nowMillis())
        }.getOrNull() ?: return
        try {
            pictureWords.load(entries)
            // A lock may have come while the shards were read: then nothing stays.
            if (vault.isLocked) {
                com.cairnlabs.core.find.ItemSearch.pictureWords = null
                pictureWords.wipe()
            } else {
                // Turned off on Android: kept, and not searched, as there.
                if (!vault.textReadingOn) pictureWords.wipe()
                com.cairnlabs.core.find.ItemSearch.pictureWords = pictureWords.takeIf { !it.isEmpty }
            }
        } finally {
            entries.values.forEach(VaultCrypto::wipe)
        }
    }

    /**
     * Smart features (2026-12-25): a category or a person the SwiftUI pages asked Photos to show, by its name as the
     * search; Photos takes it once ([takePhotosSearch]). Its photos were set as [com.cairnlabs.core.find.ItemSearch.meaning].
     */
    internal var photosSearchAsked by mutableStateOf<String?>(null)
        private set

    /** Shows [ids] in Photos under the search [name], as Android's Categories and People do. Main thread. */
    internal fun askPhotosSearch(name: String, ids: Set<ObjectId>) {
        if (openVault() == null) return
        com.cairnlabs.core.find.ItemSearch.meaning = com.cairnlabs.core.smart.photo.MeaningHits(com.cairnlabs.core.find.ItemSearch.terms(name), ids)
        photosSearchAsked = name
        nav.home.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
    }

    internal fun takePhotosSearch(): String? = photosSearchAsked.also { photosSearchAsked = null }

    // ---- Speech to text (2026-12-25): Whisper base.en on Core ML, Android's model id ----

    override val speechAvailable: Boolean get() = true

    /** Main thread. Counts only. Cleared at the lock. */
    private var speechProgressState by mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    override val speechProgress: com.cairnlabs.core.smart.SmartProgress? get() = speechProgressState

    override fun setSpeech(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setSpeechOn(on) }.isSuccess
            if (ok && on) turnedOn(vault)
            main {
                if (ok && !on && !vault.isLocked) {
                    speechProgressState = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS)
                }
                asking(vault) { onDone(ok) }
                if (ok && !vault.isLocked) {
                    onSmart { loadTranscriptWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    /**
     * Show text for a recording: what speech to text saved for [item], on this phone or on Android (backups and syncs
     * carry it). Strings are made only while the vault is open.
     */
    override fun transcript(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (com.cairnlabs.core.smart.speech.TranscriptShown?) -> Unit) {
        worker {
            val shown = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.speech.TranscriptText.load(vault, item, nowMillis()) }.getOrNull()
            main { onDone(if (vault.isLocked) null else shown) }
        }
    }

    /** What was said in the open area's recordings, for search; filled after the start and each commit, wiped at the lock. */
    private val transcriptWords = com.cairnlabs.core.smart.speech.TranscriptWords()

    /** Reads the transcript shards again into [transcriptWords]. Smart queue. */
    private fun loadTranscriptWords(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS, com.cairnlabs.core.smart.speech.SPEECH_MODEL_ID, nowMillis())
        }.getOrNull() ?: return
        try {
            transcriptWords.load(entries)
            // Locked or turned off while they were read: then nothing stays.
            if (vault.isLocked || !vault.speechOn) transcriptWords.wipe()
            publishOtherWords(vault)
        } finally {
            entries.values.forEach(VaultCrypto::wipe)
        }
    }

    /** Whose words the search has now, set when its reading starts; null while locked. */
    @kotlin.concurrent.Volatile
    private var wordsOf: UnlockedVaultV2? = null

    /**
     * Search's other words: colours, what was said and people's names; none once [vault] locked. Each loader has wiped its own
     * by then, and one that ends only after the next vault opened leaves that one's words alone. Smart or faces queue.
     */
    private fun publishOtherWords(vault: UnlockedVaultV2) {
        if (wordsOf.let { it != null && it !== vault }) return
        com.cairnlabs.core.find.ItemSearch.otherWords = if (vault.isLocked) {
            colourWords.wipe()
            transcriptWords.wipe()
            peopleWords.wipe()
            emptyList()
        } else {
            listOf(colourWords, transcriptWords, peopleWords)
        }
    }

    // ---- Faces (2026-12-25): YuNet and AuraFace on Core ML, Android's model id ----

    override val facesAvailable: Boolean get() = true

    /** Main thread. Counts only. Cleared at the lock. */
    private var facesProgressState by mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    override val facesProgress: com.cairnlabs.core.smart.SmartProgress? get() = facesProgressState

    /** The open area's faces, for the People page and search by name; wiped at the lock. */
    private val faceIndex = com.cairnlabs.core.smart.face.FaceIndex()

    /** The names of the people in the open area's photos, for search; wiped at the lock. */
    private val peopleWords = com.cairnlabs.core.smart.face.PeopleWords()

    /**
     * Face pictures the People page holds; erased when it lets go of them and at the lock ([com.cairnlabs.core.media.IosImages.erase]
     * zeroes at once and frees a moment later, as a page leaving may still be drawn once). Main thread.
     */
    private val faceCrops = HashSet<org.jetbrains.skia.Bitmap>()

    /** Reads the face shards again into [faceIndex], and the names for search when someone is named. Faces queue. */
    private fun loadFaces(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_FACES, com.cairnlabs.core.smart.face.FACE_MODEL_ID, nowMillis())
        }.getOrNull() ?: return
        try {
            faceIndex.load(entries)
        } finally {
            entries.values.forEach(VaultCrypto::wipe)
        }
        loadPeopleWords(vault)
    }

    /** Each person in [vault]'s photos, with what the owner corrected (§27.9): [kept], the vault's people. Faces queue. */
    private fun shownPeople(vault: UnlockedVaultV2, fresh: Boolean, kept: List<com.cairnlabs.core.format.v2.SmartPerson> = vault.smartPeople): List<com.cairnlabs.core.smart.face.PersonShown> {
        val here = vault.shownItems(nowMillis())
        return faceIndex.people(kept, fresh) { it in here }
    }

    /**
     * [shown], worked out from [kept], as albums in Photos. When the vault's people changed meanwhile it is worked out again
     * instead, so a correction just made is never shown undone. Any thread.
     */
    private fun showPeopleAlbums(vault: UnlockedVaultV2, kept: List<com.cairnlabs.core.format.v2.SmartPerson>, shown: List<com.cairnlabs.core.smart.face.PersonShown>) {
        main {
            if (lock.manager.vault !== vault || vault.isLocked || !vault.facesOn) return@main
            if (vault.smartPeople != kept) return@main onFaces { loadPeopleWords(vault) }
            galleryView.smart.foundPeople(shown)
            tellGalleries { it.peopleFound() }
        }
    }

    /**
     * True while face reading has photos left in this run, set on the smart queue: grouping then waits for the end of
     * reading or the People page (Android's review fix, 2026-12-25), so it never competes with reading.
     */
    @kotlin.concurrent.Volatile
    private var facesReading = false

    /** People's names for search, and people as albums, named or not, from the last groups; grouped again only once reading has ended. Faces queue. */
    private fun loadPeopleWords(vault: UnlockedVaultV2) {
        val people = if (vault.isLocked) emptyList() else vault.smartPeople
        val named = people.any { it.name.isNotBlank() } && vault.facesOn
        val shown = if (vault.isLocked || !vault.facesOn) emptyList() else runCatching {
            val here = vault.shownItems(nowMillis())
            faceIndex.people(people, fresh = !facesReading) { it in here }
        }.getOrNull()
        if (named) peopleWords.load(shown.orEmpty()) else peopleWords.wipe()
        // Locked or turned off meanwhile: then nothing stays.
        if (vault.isLocked || !vault.facesOn) {
            faceIndex.wipe()
            peopleWords.wipe()
        }
        publishOtherWords(vault)
        if (shown != null) showPeopleAlbums(vault, people, shown)
    }

    override fun setFaces(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setFacesOn(on) }.isSuccess
            if (ok && on) turnedOn(vault)
            main {
                if (ok && !on && !vault.isLocked) {
                    facesProgressState = null
                    // As Android's review fix: the vectors and names go now, not at the lock. The wipe never waits for grouping.
                    faceIndex.wipe()
                    peopleWords.wipe()
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_FACES)
                }
                asking(vault) { onDone(ok) }
                if (ok && !vault.isLocked) {
                    onFaces { loadFaces(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun people(vault: UnlockedVaultV2, fresh: Boolean, onDone: (List<com.cairnlabs.core.smart.face.PersonShown>?) -> Unit) {
        if (vault.isLocked || !vault.facesOn) return onDone(null)
        onFaces {
            val kept = if (vault.isLocked) emptyList() else vault.smartPeople
            val shown = if (vault.isLocked || !vault.facesOn) null else runCatching { shownPeople(vault, fresh, kept) }.getOrNull()
            if (shown != null && kept.any { it.name.isNotBlank() }) {
                peopleWords.load(shown)
                if (vault.isLocked || !vault.facesOn) peopleWords.wipe()
                publishOtherWords(vault)
            }
            if (shown != null) showPeopleAlbums(vault, kept, shown)
            main { onDone(if (vault.isLocked) null else shown) }
        }
    }

    /** The People page's name before [renamePerson]; goes once that page uses it. */
    internal fun namePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, name: String, onDone: (Boolean) -> Unit) =
        changePeople(vault, onDone) { com.cairnlabs.core.smart.face.PeopleNames.withName(it, person, name) }

    override fun hidePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, hidden: Boolean, onDone: (Boolean) -> Unit) =
        changePeople(vault, onDone) { com.cairnlabs.core.smart.face.PeopleNames.withHidden(it, person, hidden) }

    /** Saves the people [edit] makes of the current ones on the vault's worker, then refreshes search's names. */
    private fun changePeople(
        vault: UnlockedVaultV2,
        onDone: (Boolean) -> Unit,
        edit: (List<com.cairnlabs.core.format.v2.SmartPerson>) -> List<com.cairnlabs.core.format.v2.SmartPerson>?,
    ) {
        worker {
            // Read and written under one lock, so a sync or another edit in between is not undone.
            val ok = runCatching { vault.editSmartPeople(edit) }.getOrDefault(false)
            main {
                if (!vault.isLocked) {
                    onDone(ok)
                    if (ok) onFaces { loadPeopleWords(vault) }
                }
            }
        }
    }

    // ---- Corrections by hand (docs/SMART_CORRECTIONS_SPEC.md, Owner 2026-12-26), as Android's ----

    override fun notThisPerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.notThisPerson(person, photos) }

    override fun addToPerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.addToPerson(person, photos) }

    override fun nameFace(vault: UnlockedVaultV2, who: com.cairnlabs.core.smart.face.FaceInPhoto, name: String, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Face(who, name)) }

    override fun renamePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, name: String, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Person(person, name)) }

    override fun agreeToJoin(vault: UnlockedVaultV2, ask: com.cairnlabs.core.engine.v2.HiddenJoin, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.nameOrAsk(ask) }

    override fun choosePersonThumb(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.choosePersonThumb(person, item) }

    override fun chooseCategoryThumb(vault: UnlockedVaultV2, category: String, item: ObjectId?, onDone: (Corrected) -> Unit) =
        correct(vault, onDone, people = false) { vault.chooseCategoryThumb(category, item) }

    override fun removeFromCategory(vault: UnlockedVaultV2, category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone, people = false) { vault.removeFromCategory(category, photos) }

    override fun addToCategory(vault: UnlockedVaultV2, category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone, people = false) { vault.addToCategory(category, photos) }

    override fun addToNewPerson(vault: UnlockedVaultV2, name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone) { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Photos(name, photos)) }

    override fun addToNewCategory(vault: UnlockedVaultV2, name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) =
        correct(vault, onDone, people = false) { vault.addToNewCategory(name, photos) }

    /** One correction on the vault's worker, then the [people] and search's names, or the categories, again. As [changePeople]. */
    private fun correct(vault: UnlockedVaultV2, onDone: (Corrected) -> Unit, people: Boolean = true, change: () -> Corrected) {
        worker {
            val out = corrected(change)
            main {
                if (vault.isLocked) return@main
                onDone(out)
                if (out.undo == null) return@main
                if (people) onFaces { loadPeopleWords(vault) } else loadCategoryAlbums(vault)
            }
        }
    }

    override fun undoCorrection(vault: UnlockedVaultV2, undo: CorrectionUndo, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.undoCorrection(undo) }.getOrDefault(false)
            main {
                if (vault.isLocked) return@main
                onDone(ok)
                if (!ok) return@main
                if (undo is CorrectionUndo.OfPeople) onFaces { loadPeopleWords(vault) } else loadCategoryAlbums(vault)
            }
        }
    }

    override fun facesIn(vault: UnlockedVaultV2, photo: ObjectId, onDone: (List<com.cairnlabs.core.smart.face.FaceInPhoto>?) -> Unit) {
        if (vault.isLocked || !vault.facesOn) return onDone(null)
        onFaces {
            val out = if (vault.isLocked || !vault.facesOn) null else runCatching {
                com.cairnlabs.core.smart.face.PeopleNames.facesIn(faceIndex.facesOf(photo), shownPeople(vault, fresh = false))
            }.getOrNull()
            main { if (!vault.isLocked) onDone(out) }
        }
    }

    override fun faceCrop(vault: UnlockedVaultV2, face: com.cairnlabs.core.smart.face.FaceRef, onLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit): () -> Unit {
        var gone = false
        var held: org.jetbrains.skia.Bitmap? = null
        val item = vault.items.firstOrNull { it.id == face.itemId }
        if (item == null) {
            onLoaded(null)
            return {}
        }
        onFaces {
            // A page already left does not hold up who is asked about next.
            val bitmap = if (gone || vault.isLocked) null else runCatching { cropFace(vault, item, face) }.getOrNull()
            main {
                if (gone || vault.isLocked || bitmap == null) {
                    bitmap?.let(com.cairnlabs.core.media.IosImages::erase)
                    if (!gone) onLoaded(null)
                } else {
                    held = bitmap
                    faceCrops += bitmap
                    onLoaded(bitmap.asComposeImageBitmap())
                }
            }
        }
        return {
            gone = true
            held?.let { b -> if (faceCrops.remove(b)) com.cairnlabs.core.media.IosImages.erase(b) }
            held = null
        }
    }

    /** The SwiftUI People page's face pictures (2026-12-25); erased when it lets go of them and at the lock. Main thread. */
    private val faceUiCrops = HashSet<com.cairnlabs.core.media.ErasableImage>()

    /**
     * [faceCrop] for the SwiftUI People page: the same crop as a `UIImage` over pixels of our own, which the returned
     * call erases, as the lock does for every one still held. [onLoaded] on the main thread, null if there is none.
     */
    internal fun swiftFaceCrop(vault: UnlockedVaultV2, face: com.cairnlabs.core.smart.face.FaceRef, onLoaded: (platform.UIKit.UIImage?) -> Unit): () -> Unit {
        var gone = false
        var held: com.cairnlabs.core.media.ErasableImage? = null
        val item = vault.items.firstOrNull { it.id == face.itemId }
        if (item == null || vault.isLocked) {
            onLoaded(null)
            return {}
        }
        onFaces {
            // A circle already scrolled away does not hold up the ones on screen.
            val image = if (gone || vault.isLocked) null else runCatching { cropFaceUi(vault, item, face) }.getOrNull()
            main {
                if (gone || vault.isLocked || image == null) {
                    image?.erase()
                    if (!gone) onLoaded(null)
                } else {
                    held = image
                    faceUiCrops += image
                    onLoaded(image.image)
                }
            }
        }
        return {
            gone = true
            held?.let { image -> if (faceUiCrops.remove(image)) image.erase() }
            held = null
        }
    }

    /** As [cropFace], into our own pixels for SwiftUI. Faces queue. */
    private fun cropFaceUi(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, face: com.cairnlabs.core.smart.face.FaceRef): com.cairnlabs.core.media.ErasableImage? {
        val px = IntArray(FACE_CROP_PX * FACE_CROP_PX)
        try {
            if (!drawFace(vault, item, face, px)) return null
            return com.cairnlabs.core.media.ErasableImage.fromArgb(px, FACE_CROP_PX)
        } finally {
            px.fill(0)
        }
    }

    /** [face], a little wider than its box and square, [FACE_CROP_PX] across, from a small in-memory decode of [item]. Faces queue. */
    private fun cropFace(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, face: com.cairnlabs.core.smart.face.FaceRef): org.jetbrains.skia.Bitmap? {
        val px = IntArray(FACE_CROP_PX * FACE_CROP_PX)
        try {
            if (!drawFace(vault, item, face, px)) return null
            return com.cairnlabs.core.media.IosImages.fromArgb(px, FACE_CROP_PX)
        } finally {
            px.fill(0)
        }
    }

    /**
     * Draws [face] into [px], [FACE_CROP_PX] square, from a small in-memory decode of [item]'s file as this phone holds it
     * (its own or its smaller Drive copy), or of its preview when neither is here, as Android's `cropFace`. False when
     * there is nothing to show. Faces queue.
     */
    private fun drawFace(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, face: com.cairnlabs.core.smart.face.FaceRef, px: IntArray): Boolean {
        // A whole photo or video is drawn from its preview, which every item has.
        val file = if (face.isWhole) null else vault.smartFile(item)
        val img = (if (file != null) com.cairnlabs.core.media.IosSmartPixels.pixels(file, FACE_DECODE_PX) else previewPixels(vault, item)) ?: return false
        try {
            val box = if (file != null) com.cairnlabs.core.smart.face.FaceCrop.square(face, img.width, img.height)
            else com.cairnlabs.core.smart.face.FaceCrop.squareInPreview(face, item.width, item.height, img.width) ?: return false
            com.cairnlabs.core.smart.face.FaceCrop.draw(img, box, px, FACE_CROP_PX)
            return true
        } finally {
            img.wipe()
        }
    }

    /** [item]'s preview, decoded in memory as a photo is; null when it has none. Faces queue. */
    private fun previewPixels(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.scan.ScanArgb? {
        val jpeg = vault.readThumbnail(item.id)
        return try { com.cairnlabs.core.media.IosSmartPixels.pixels(jpeg, FACE_DECODE_PX) } finally { VaultCrypto.wipe(jpeg) }
    }

    /** Lets go of every face, name and face picture, inside the lock. */
    private fun forgetFaces() {
        faceIndex.wipe()
        peopleWords.wipe()
        main {
            faceCrops.forEach(com.cairnlabs.core.media.IosImages::erase)
            faceCrops.clear()
            faceUiCrops.forEach { it.erase() }
            faceUiCrops.clear()
        }
    }

    /** The open vault's indexing loop (§27.3). Main thread. */
    private var smartIndex: Pair<UnlockedVaultV2, com.cairnlabs.core.smart.SmartIndexer>? = null

    /** The colours found in the open area's photos, for search; filled after the start and each commit, wiped at the lock. */
    private val colourWords = com.cairnlabs.core.smart.colour.ColourWords()

    /** Main thread. Counts only. Cleared at the lock. */
    private var colourProgress by mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)

    override val coloursAvailable: Boolean get() = true

    override val coloursProgress: com.cairnlabs.core.smart.SmartProgress? get() = colourProgress

    override fun setColours(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setColoursOn(on) }.isSuccess
            if (ok && on) turnedOn(vault)
            main {
                if (ok && !on && !vault.isLocked) {
                    colourProgress = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    onSmart { loadColourWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun setSmartCategories(vault: UnlockedVaultV2, categories: List<com.cairnlabs.core.format.v2.SmartCategory>, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setSmartCategories(categories) }.isSuccess
            main {
                onDone(ok && !vault.isLocked)
                if (ok && !vault.isLocked) loadCategoryAlbums(vault)
            }
        }
    }

    override fun setMemories(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setMemoriesOn(on) }.isSuccess
            main {
                // The open Photos page follows at once, as Android's.
                if (ok && !vault.isLocked) tellGalleries { it.refresh() }
                onDone(ok && !vault.isLocked)
            }
        }
    }

    override fun setSmartPlace(vault: UnlockedVaultV2, place: com.cairnlabs.core.format.v2.SmartPlace, shown: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.setSmartPlace(place, shown) }.isSuccess
            main {
                // The open Photos page follows at once, as Android's.
                if (ok && !vault.isLocked) tellGalleries { it.refresh() }
                onDone(ok && !vault.isLocked)
            }
        }
    }

    override fun deleteSmartResults(vault: UnlockedVaultV2, kind: Long, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { vault.deleteSmartResults(kind) }.isSuccess
            main {
                if (ok && !vault.isLocked) {
                    when (kind) {
                        com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colourProgress = null
                        com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> photoProgress = null
                        com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> speechProgressState = null
                        com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> facesProgressState = null
                    }
                    // As when the feature is turned off: what is in memory, and what an open search found, goes now.
                    resultsGone(kind)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    onSmart { loadSmartShards(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun smartSaved(vault: UnlockedVaultV2, onDone: (Map<Long, Int>) -> Unit) {
        val loop = smartIndex?.takeIf { it.first === vault }?.second
        val unknown = com.cairnlabs.core.format.v2.SmartShard.CARRIED.filterTo(HashSet()) { smartProgressOf(it) == null }
        worker {
            val counts = if (vault.isLocked) null else runCatching {
                com.cairnlabs.core.format.v2.SmartShard.CARRIED.associateWith { vault.smartSaved(it) }
            }.getOrNull()
            main { if (counts != null && !vault.isLocked) onDone(counts) }
            // A feature turned back on while the loop reads another one, with nothing left for it: ready, not waiting.
            val finished = if (vault.isLocked) null else runCatching { loop?.finished(unknown) }.getOrNull()
            if (!finished.isNullOrEmpty()) main { if (smartIndex?.second === loop && !vault.isLocked) finished.forEach(::showFinished) }
        }
    }

    /** How far the feature of [kind] is, as shown. Main thread. */
    private fun smartProgressOf(kind: Long): com.cairnlabs.core.smart.SmartProgress? = when (kind) {
        com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colourProgress
        com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> photoProgress
        com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> speechProgressState
        com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> facesProgressState
        else -> null
    }

    /** [p] is shown unless the loop itself said something meanwhile, which is newer. Main thread. */
    private fun showFinished(p: com.cairnlabs.core.smart.SmartProgress) {
        if (smartProgressOf(p.kind) != null) return
        when (p.kind) {
            com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colourProgress = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> photoProgress = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> speechProgressState = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> facesProgressState = p
        }
    }

    // ---- Similar photos (Settings > Storage), as Android's ----

    override fun newSimilarPhotos(vault: UnlockedVaultV2) = similarPhotos(vault, IosThumbnailSource(vault))

    /** [newSimilarPhotos] with `UIImage` pictures, for the SwiftUI Storage page. */
    internal fun newSwiftSimilarPhotos(vault: UnlockedVaultV2) = similarPhotos(vault, com.cairnlabs.core.media.IosUiThumbnailSource(vault))

    /** The model closes [thumbnails] with the page. */
    private fun <I> similarPhotos(vault: UnlockedVaultV2, thumbnails: com.cairnlabs.core.gallery.ThumbnailSource<I>) =
        com.cairnlabs.core.storage.SimilarPhotosModel(
            vault = vault,
            luma = { item -> thumbnailLuma(vault, item) },
            thumbnails = thumbnails,
            worker = worker,
            main = main,
            now = ::nowMillis,
        )

    /** A thumbnail as brightness, one byte a pixel (SimilarPhotos.kt); null when it has none that opens. Vault worker. */
    private fun thumbnailLuma(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.storage.LumaPicture? = runCatching {
        val jpeg = vault.readThumbnail(item.id)
        val img = try {
            com.cairnlabs.core.media.IosSmartPixels.pixels(jpeg, com.cairnlabs.core.media.ThumbnailFit.EDGE)
        } finally {
            VaultCrypto.wipe(jpeg)
        } ?: return@runCatching null
        try {
            com.cairnlabs.core.storage.LumaPicture(img.width, img.height, ByteArray(img.width * img.height) { i -> com.cairnlabs.core.scan.ScanFilters.lum(img.px[i]).toByte() })
        } finally {
            img.wipe()
        }
    }.getOrNull()

    /** Show text for a photo: the words Android read in it, which came over in a backup or a sync. Strings are made only while the vault is open. */
    override fun photoText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PhotoTextLine>?) -> Unit) {
        worker {
            val lines = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.text.PhotoShownText.load(vault, item, nowMillis()) }.getOrNull()
            main { onDone(if (vault.isLocked) null else lines) }
        }
    }

    /**
     * Show text in the PDF reader (Owner 2026-12-25): the saved words when Android read the PDF and they came over in a
     * backup or sync, else the text layer read once in memory (iPhone reads no pictures of pages: no text model here).
     */
    override fun pdfText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PdfPageText>?, Boolean) -> Unit) {
        worker {
            val pages = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.text.PdfShownText.load(vault, item, nowMillis()) }.getOrNull()
            // Never "not read yet": nothing on iPhone will read the pictures of pages.
            main { onDone(if (vault.isLocked) null else pages, false) }
        }
    }

    /**
     * Copy on iPhone: this phone's pasteboard only (never Universal Clipboard, so nothing reaches another device:
     * iPhone rule 3, no Handoff) and gone after two minutes.
     */
    override fun copyText(text: String, onDone: (String?) -> Unit) {
        val ok = text.isNotEmpty() && lock.manager.isUnlocked && runCatching {
            platform.UIKit.UIPasteboard.generalPasteboard.setItems(
                listOf(mapOf<Any?, Any?>("public.utf8-plain-text" to text)),
                options = mapOf<Any?, Any?>(
                    platform.UIKit.UIPasteboardOptionLocalOnly to true,
                    platform.UIKit.UIPasteboardOptionExpirationDate to platform.Foundation.NSDate.dateWithTimeIntervalSinceNow(COPY_KEPT_SECONDS),
                ),
            )
        }.isSuccess
        onDone(if (ok) com.cairnlabs.core.COPY_TEXT_DONE else com.cairnlabs.core.COPY_PDF_TEXT_FAILED)
    }

    /** The latest note-text search asked (main thread); an older one still queued is skipped. */
    @kotlin.concurrent.Volatile
    private var noteSearchAsked = 0L

    override fun searchNoteText(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) {
        if (vault.isLocked || terms.isEmpty()) return onDone(null)
        val asked = ++noteSearchAsked
        // On the search queue, as Android's `meaningIo`: off [worker], so imports and saves are not held up, and off the
        // reading, so a photo being read does not hold it up.
        categoryRuns.searchAsked()
        onMeaning {
            categoryRuns.searchBegins()
            if (asked != noteSearchAsked || vault.isLocked) return@onMeaning
            val hits = runCatching {
                com.cairnlabs.core.smart.photo.MeaningHits(terms, com.cairnlabs.core.find.NoteTextSearch.find(vault, vault.items, terms))
            }.getOrNull()
            main { if (!vault.isLocked) onDone(hits) }
        }
    }

    /** Reads the colour shards again into [colourWords]. Smart queue. */
    private fun loadColourWords(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS, com.cairnlabs.core.smart.colour.COLOUR_MODEL_ID, nowMillis())
        }.getOrNull() ?: return
        try {
            colourWords.load(entries)
            if (vault.isLocked || !vault.coloursOn) colourWords.wipe()
            publishOtherWords(vault)
        } finally {
            entries.values.forEach(VaultCrypto::wipe)
        }
    }

    /** Stop after two crashes, as on Android: one digit in `smart_run` beside `settings`; no item, area or time. */
    private val smartRunGuard = com.cairnlabs.core.smart.SmartRunGuard(
        read = { com.cairnlabs.core.smart.SmartRunGuard.parse(runCatching { if (files.exists(SMART_RUN)) files.readBytes(SMART_RUN) else null }.getOrNull()) },
        write = { n -> runCatching { writeSmartRun(n) } },
    )

    private fun writeSmartRun(n: Int) {
        if (n == 0) {
            if (files.exists(SMART_RUN)) files.delete(SMART_RUN)
        } else {
            files.writeDurably(SMART_RUN, n.toString().encodeToByteArray())
        }
    }

    override fun smartStoppedAfterCrashes(): Boolean = smartRunGuard.tripped

    override fun restartSmartFeatures() = smartRunGuard.reset()

    override fun startSmartIndex(vault: UnlockedVaultV2) {
        if (vault.isLocked || !lock.manager.isUnlocked) return
        if (smartIndex?.first !== vault) {
            smartIndex?.second?.stop()
            smartIndex = vault to com.cairnlabs.core.smart.SmartIndexer(
                vault, smartModels, ::onSmart, ::nowMillis, ::smartMayRun, guard = smartRunGuard,
                onCommitted = { loadSmartShards(vault) },
                onProgress = { p ->
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS) {
                        main { if (smartIndex?.first === vault && !vault.isLocked) colourProgress = p }
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS) {
                        main { if (smartIndex?.first === vault && !vault.isLocked) photoProgress = p }
                        photosReading = p.running && p.done < p.total
                        if (!photosReading) loadCategoryAlbums(vault)
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS) {
                        main { if (smartIndex?.first === vault && !vault.isLocked) speechProgressState = p }
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_FACES) {
                        main { if (smartIndex?.first === vault && !vault.isLocked) facesProgressState = p }
                        // On the smart queue. Reading ended: the faces are grouped again once, on theirs, for search by name.
                        val reading = p.running && p.done < p.total
                        val ended = facesReading && !reading
                        facesReading = reading
                        if (ended) onFaces { if (!vault.isLocked) loadPeopleWords(vault) }
                    }
                },
                onBusy = ::showSmartReading,
                soon = { start -> main { start(); lookForRestored(vault) } },
            )
            wordsOf = vault
            deletedSeen = vault.recentlyDeleted.mapTo(HashSet()) { it.id }
            onSmart {
                // §27.7: shards from before their size was recorded, so the backups can carry them.
                runCatching { vault.recordShardSizes() }
                loadSmartShards(vault)
            }
        }
        watchPauses(true)
        smartIndex?.second?.start()
    }

    private var smartReadingState by mutableStateOf(false)
    override val smartReading: Boolean get() = smartReadingState

    /**
     * The loop's [com.cairnlabs.core.smart.SmartIndexer.busy], on the main thread, as Android's: at once when asked there (a
     * start), so it shows with what caused it. Always read afresh, never passed on, so a late message cannot undo a newer
     * one. Any thread.
     */
    private fun showSmartReading() {
        if (platform.Foundation.NSThread.isMainThread) smartReadingState = smartIndex?.second?.busy == true
        else main { smartReadingState = smartIndex?.second?.busy == true }
    }

    // Pausing. iOS's battery and power readings are UIKit's (main thread), so the main thread reads them, at the start
    // and at each notification, and the loop reads only [pauseLast].

    private var pauseState by mutableStateOf<SmartPause?>(null)
    override val smartPause: SmartPause? get() = pauseState

    @kotlin.concurrent.Volatile
    private var pauseLast: SmartPause? = null

    /**
     * Whether the loop may take its next item: on screen, and the phone neither hot nor low on battery. The loop itself
     * also stops once its vault is locked. Smart queue.
     */
    private fun smartMayRun(): Boolean = onScreen && pauseLast == null

    /**
     * Now, from the phone. The two states are read by key-value coding as plain numbers, so nothing depends on how the
     * Kotlin bindings map Apple's enums. Main thread.
     */
    private fun pauseNow(): SmartPause? {
        val info = NSProcessInfo.processInfo
        val device = UIDevice.currentDevice
        return com.cairnlabs.core.smart.IosSmartPause.decide(
            thermalState = (info.valueForKey("thermalState") as? NSNumber)?.intValue ?: 0,
            batteryLevel = device.batteryLevel,
            batteryState = (device.valueForKey("batteryState") as? NSNumber)?.intValue ?: 0,
            lowPowerMode = info.lowPowerModeEnabled,
        )
    }

    /** Main thread. Starts the loop again when the phone has cooled down or is charging. */
    private fun refreshPause() {
        val pause = if (pauseObservers.isEmpty()) null else runCatching { pauseNow() }.getOrNull()
        pauseLast = pause
        pauseState = pause
        if (pause == null) smartIndex?.let { (v, loop) -> if (!v.isLocked) loop.start() }
    }

    /** The notification observers, only while reading runs or Read now is open; removed at the lock. Main thread. */
    private val pauseObservers = mutableListOf<NSObjectProtocol>()

    private fun watchPauses(on: Boolean) {
        if (on == pauseObservers.isNotEmpty()) return
        val center = NSNotificationCenter.defaultCenter
        if (on) {
            com.cairnlabs.core.backup.auto.IosPowerMonitor.begin()
            // Thermal and power notifications come on any thread: each reading goes to the main thread.
            for (name in listOf(
                NSProcessInfoThermalStateDidChangeNotification,
                NSProcessInfoPowerStateDidChangeNotification,
                UIDeviceBatteryLevelDidChangeNotification,
                UIDeviceBatteryStateDidChangeNotification,
            )) {
                pauseObservers += center.addObserverForName(name, null, null) { main { refreshPause() } }
            }
            refreshPause()
        } else {
            for (observer in pauseObservers) center.removeObserver(observer)
            pauseObservers.clear()
            // Shared with the backups' wait for the battery: off only once neither needs it.
            com.cairnlabs.core.backup.auto.IosPowerMonitor.end()
            pauseLast = null
            pauseState = null
        }
    }

    private val readNow = com.cairnlabs.core.smart.IosReadNow(
        unlocked = { lock.manager.isUnlocked },
        holdIdle = { lock.holdIdle() },
        setIdleTimerDisabled = { readNowKeepsOn = it; applyIdleTimer() },
    )

    override fun setReadNow(on: Boolean) {
        readNow.set(on)
        if (on && readNow.isOn) watchPauses(true)
        else if (!on && smartIndex == null) watchPauses(false)
    }

    init {
        lock.manager.addBackgroundListener { onScreen = false }
        lock.manager.addForegroundListener {
            onScreen = true
            if (pauseObservers.isNotEmpty()) refreshPause() else smartIndex?.second?.start()
        }
        // A lock's sweep ends, and iOS may suspend the app, only once each of these has let go of what it had decrypted.
        lock.waitAlsoFor { done -> onSmart { main(done) } }
        lock.waitAlsoFor { done -> onFaces { main(done) } }
        lock.waitAlsoFor { done -> onMeaning { main(done) } }
        lock.waitAlsoFor { done -> onScanWorker { main(done) } }
        lock.manager.addLockListener {
            // §27.3: what was found and not yet kept is wiped here, inside the lock.
            smartIndex?.second?.stop()
            smartIndex = null
            com.cairnlabs.core.find.ItemSearch.otherWords = emptyList()
            com.cairnlabs.core.find.ItemSearch.pictureWords = null
            pictureWords.wipe()
            colourWords.wipe()
            transcriptWords.wipe()
            // Faces: their vectors, the names for search and the People page's pictures go with the lock.
            forgetFaces()
            facesReading = false
            // Read now's word for reading lets go with the loop (as Android's lock).
            showSmartReading()
            com.cairnlabs.core.find.ItemSearch.meaning = null
            com.cairnlabs.core.find.ItemSearch.noteText = null
            photoVectors.wipe()
            categoryRuns.vectorsWiped()
            categoriesAsked.value = null
            photosReading = false
            wordsOf = null
            // Names, faces and photos shown as albums, and what this area asked to download: inside the lock (main thread).
            galleryView.smart.clear()
            gallery = null
            swiftGalleries.clear()
            smartAlbumAsked = null
            deletedSeen = emptySet()
            ownDownloads.locked()
            // After any search already queued: the typed words' vectors go, and the text half closes if it was ever
            // opened (never loaded here only to be closed).
            onMeaning {
                meaningSearch.wipe()
                searchHasText = false
                if (clipModelsLazy.isInitialized()) runCatching { clipModels.closeText() }
            }
            // The idle hold and iOS's idle timer, and the phone watchers, all go with the lock, inside it (main thread).
            runCatching { readNow.off() }
            runCatching { watchPauses(false) }
            main {
                photosSearchAsked = null
                colourProgress = null
                photoProgress = null
                speechProgressState = null
                facesProgressState = null
            }
        }
    }

    // ---- Off until their own step: they open, and say so or do nothing ------------------------

    /**
     * Where the files are not on Apple's file system (tests): no copy is ever written ([NoWrites]) and the share sheet is
     * never opened, so a share ends with nothing shared.
     */
    private val noShare = object : com.cairnlabs.core.share.ShareLauncher {
        override fun launch(files: List<com.cairnlabs.core.share.SharedFile>, onReturned: () -> Unit): Boolean = false

        override fun revokeAll() {}
    }

    /** P33.10b: sharing as stored, through copies in `share/` and Apple's share sheet. */
    override fun newShare(vault: UnlockedVaultV2) =
        com.cairnlabs.core.share.ShareModel(
            vault = vault,
            files = if (shareSheet != null) files else NoWrites(files),
            worker = worker,
            main = main,
            launcher = shareSheet ?: noShare,
            reencode = { _, _, _ -> throw com.cairnlabs.core.media.NotCleanedException("sharing is not on iPhone yet") },
            holdIdle = ::holdIdle,
        )

    /** P33.12: one file as stored, through a copy in `share/` and Apple's sheet, for at most 60 s (rule 5 on iPhone). */
    override fun newOpenInApp(vault: UnlockedVaultV2) =
        com.cairnlabs.core.share.OpenInAppModel(
            vault = vault,
            files = if (shareSheet != null) files else NoWrites(files),
            launcher = shareSheet ?: noShare,
            worker = worker,
            main = main,
            holdIdle = ::holdIdle,
        )

    override fun newPhotoEdit(
        vault: UnlockedVaultV2,
        item: ItemV2,
        width: Float,
        height: Float,
        onSaved: (ItemV2) -> Unit,
    ) = com.cairnlabs.core.edit.PhotoEditModel(
        vault = vault,
        item = item,
        orientedWidth = width,
        orientedHeight = height,
        // P33.10b: decoded whole in memory, cut and turned, encoded as a new JPEG; the photo's bytes are wiped after.
        renderer = { v, it, crop, rotation, covers ->
            val bytes = com.cairnlabs.core.media.decryptWhole(v, it)
            try {
                com.cairnlabs.core.media.IosImages.edit(bytes, crop, rotation, covers)
                    ?: throw com.cairnlabs.core.edit.EditRefusedException("This photo could not be edited.")
            } finally {
                VaultCrypto.wipe(bytes)
            }
        },
        worker = worker,
        main = main,
        now = ::nowMillis,
        onSaved = onSaved,
        allowance = itemAllowance(vault),
    )

    /** Videos (P33.10): the player says it could not play. */
    override fun newVideo(vault: UnlockedVaultV2, item: ItemV2) =
        com.cairnlabs.core.viewer.VideoModel(
            item = item,
            newEngine = { events -> NoVideo(events, main) },
            holdIdle = ::holdIdle,
            keepScreenOn = ::setKeepScreenOn,
        )

    @Composable
    override fun VideoSurface(model: com.cairnlabs.core.viewer.VideoModel, modifier: Modifier) {}

    // ---- The camera and the scanner (P33.11) -------------------------------------------------

    /** The app's private folder for recordings (`rec/`, rule 6 on iPhone), or null where it is not Apple's file system. */
    private val recFiles: com.cairnlabs.core.io.IosVaultFileSystem? = noBackup as? com.cairnlabs.core.io.IosVaultFileSystem

    /** Recordings started and not yet sealed or given up. Main thread. */
    private var recordingsInFlight = 0

    /** Held while recordings are sealed after the app left (rule 5): then the vault locks. */
    private var finishGrace: com.cairnlabs.core.session.GraceToken? = null

    init {
        lock.manager.addBackgroundListener {
            saveBeforeLock()
            // Before the lock manager looks for grace tokens: a recording in progress stops (releasing the camera does
            // it) and is still sealed, within the background time iOS gives, then the vault locks (rule 5 on iPhone).
            if (recordingsInFlight > 0 && finishGrace == null) {
                finishGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.CAMERA, sealsFirst = true)
            }
        }
    }

    private fun recordingSettled() {
        recordingsInFlight = (recordingsInFlight - 1).coerceAtLeast(0)
        if (recordingsInFlight == 0) {
            finishGrace?.release()
            finishGrace = null
        }
    }

    private val photoSaver = com.cairnlabs.core.camera.PhotoSaver(
        describe = { jpeg ->
            val made = com.cairnlabs.core.media.IosImages.thumbnail(jpeg)
            com.cairnlabs.core.camera.PhotoFacts(made?.jpeg, made?.details?.width ?: 0, made?.details?.height ?: 0)
        },
        now = ::nowMillis,
    )

    private val videoSaver = com.cairnlabs.core.camera.VideoSaver(
        temp = noBackup,
        describe = { path ->
            val full = recFiles?.absolutePath(path) ?: return@VideoSaver null
            val made = com.cairnlabs.core.media.IosVideoFacts.thumbnail(full)
            com.cairnlabs.core.camera.VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
        },
        now = ::nowMillis,
    )

    /**
     * P33.11: the vault's camera, on Apple's camera through [com.cairnlabs.core.camera.IosCameraEngine]. Photos are
     * saved from memory; a recording is sealed from `rec/` and deleted (rule 6), under rule 5's camera grace when the
     * app is left while it is sealed. The SwiftUI camera draws it (`iosApp/Cairn/Camera`).
     */
    override fun newCamera(vault: UnlockedVaultV2, onSaved: () -> Unit, scan: com.cairnlabs.core.camera.ScanTarget?) =
        com.cairnlabs.core.camera.CameraModel(
            permission = com.cairnlabs.core.camera.IosCameraPermission.camera,
            hasLens = { recFiles != null && com.cairnlabs.core.camera.IosCameraEngine.hasLens(it) },
            newEngine = { lens, events -> com.cairnlabs.core.camera.IosCameraEngine(lens, events, checkNotNull(recFiles)) },
            save = { jpeg, done ->
                // In order, on the vault's worker; a lock meanwhile loses the photo and wipes it.
                worker {
                    val item = runCatching { photoSaver.save(vault, jpeg) }.getOrNull()
                    main {
                        done(item?.let { com.cairnlabs.core.camera.CameraSaved.InVault(it) })
                        if (item != null) onSaved()
                    }
                }
            },
            shutterSound = com.cairnlabs.core.camera.IosShutterSound::play,
            requiredShutterSound = com.cairnlabs.core.camera.IosShutterSound::playRequired,
            microphone = com.cairnlabs.core.camera.IosCameraPermission.microphone,
            saveVideo = { path, startedAt, progress, done ->
                if (path == null) {
                    done(null)
                    recordingSettled()
                } else {
                    worker {
                        val item = runCatching {
                            videoSaver.save(vault, path, startedAt, mimeType = "video/quicktime") { p -> main { progress(p) } }
                        }.getOrNull()
                        main {
                            done(item?.let { com.cairnlabs.core.camera.CameraSaved.InVault(it) })
                            if (item != null) onSaved()
                            recordingSettled()
                        }
                    }
                }
            },
            recordingStarted = { recordingsInFlight++ },
            holdIdle = ::holdIdle,
            keepScreenOn = ::setKeepScreenOn,
            clock = ::nowMillis,
            // Spec v2 §17 (P14.7): the camera's settings are the open vault's, in its AreaSettings, as on Android.
            choices = com.cairnlabs.core.settings.CameraSettingsStore.choicesIn(vault),
            onChoices = { choices ->
                worker { runCatching { com.cairnlabs.core.settings.CameraSettingsStore.saveIn(vault, choices) } }
            },
            schedule = ::iosSchedule,
            fullBrightness = ::fullBrightness,
            gravity = { onReading -> com.cairnlabs.core.camera.startIosGravity(onReading) },
            scan = scan,
            allowance = itemAllowance(vault),
        )

    /** The brightness before the front camera's screen flash turned it up, to put back after. */
    private var brightnessBefore: Double? = null

    private fun fullBrightness(on: Boolean) {
        val screen = UIScreen.mainScreen
        if (on) {
            if (brightnessBefore == null) brightnessBefore = screen.brightness
            screen.brightness = 1.0
        } else {
            brightnessBefore?.let { screen.brightness = it }
            brightnessBefore = null
        }
    }

    /** The Compose camera is not drawn on iPhone: the SwiftUI camera shows the engine's own preview view instead. */
    @Composable
    override fun CameraPreview(model: com.cairnlabs.core.camera.CameraModel, modifier: Modifier) {}

    /** P33.11: the scanner, all in memory, with Apple's Vision for the page's corners. P33.22: one window holds every page. */
    override fun newScan(vault: UnlockedVaultV2, onSaved: (ItemV2) -> Unit) = com.cairnlabs.core.scan.ScanModel(
        vault = vault,
        platform = scanPlatform,
        worker = worker,
        main = main,
        now = ::nowMillis,
        zoneOffsetMs = ::zoneOffsetMs,
        onSaved = onSaved,
        scanWorker = ::onScanWorker,
        allowance = itemAllowance(vault),
        holdIdle = ::holdIdle,
        gallery = scanGallery,
    ).also {
        it.oneWindow = true
        // A little more than the editor's 0.2 s fade.
        it.wipeAfterFade = { wipe -> iosSchedule(300, wipe) }
        // The pages, the signature and their small pictures are wiped inside the lock, a picture still fading too.
        com.cairnlabs.core.session.atTheLock(::addLockListener, it::end)
        scanUsedPhotos = false
    }

    /** The newest scan was given photos from Apple's Photos, which still has them: the proof does not say it has none. Main thread. */
    internal var scanUsedPhotos = false
        private set

    /** Doc Scan's "+": photos from Apple's picker, read into memory only (rule 6); the originals are not touched. */
    private val scanGallery = object : com.cairnlabs.core.scan.ScanGallery {
        override fun pick(max: Int, onResult: (PickResult) -> Unit) = pickFromPhotos(max) { result ->
            if (result is PickResult.Picked && result.items.isNotEmpty()) scanUsedPhotos = true
            onResult(result)
        }

        override fun read(handle: Any): ByteArray? = read(handle) { false }

        override fun read(handle: Any, stop: () -> Boolean): ByteArray? {
            val provider = handle as? platform.Foundation.NSItemProvider ?: return null
            return kotlinx.cinterop.autoreleasepool {
                val photo = com.cairnlabs.core.imports.IosPickedPhoto(provider)
                try {
                    if (photo.load(stop)) photo.take() else null
                } finally {
                    photo.wipe()
                }
            }
        }
    }

    private val scanPlatform = com.cairnlabs.core.scan.IosScanPlatform()

    /** The scanner's own serial queue: finding pages and drawing them never waits behind the vault's work. */
    private val scanQueue = platform.darwin.dispatch_queue_create(
        "cairn.scan",
        // The owner waits for what it draws (P33.23): without a class of its own it could run on the slow cores.
        platform.darwin.dispatch_queue_attr_make_with_qos_class(null, platform.posix.QOS_CLASS_USER_INITIATED, 0),
    )

    private fun onScanWorker(block: () -> Unit) = platform.darwin.dispatch_async(scanQueue, block)

    private fun zoneOffsetMs(at: Long): Int =
        NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0)).toInt() * 1000
}

/** The tabs drawn in SwiftUI (P33.10, P33.12, P33.13): all five. */
private val SWIFTUI_TABS = setOf(
    com.cairnlabs.core.ui.VaultTab.PHOTOS,
    com.cairnlabs.core.ui.VaultTab.AUDIO,
    com.cairnlabs.core.ui.VaultTab.FILES,
    com.cairnlabs.core.ui.VaultTab.NOTES,
    com.cairnlabs.core.ui.VaultTab.VAULT,
)

/** How long leaving the app waits for a sound recording, or a note, to be saved before the vault locks (as Android's). */
private const val SAVE_WAIT_MS = 2_000L

/**
 * The iPhone's back swipe from the left edge as Android's Back (P33.6), while the screens have set a Back handler.
 * Compose's own handler: only for these test builds; the SwiftUI screens use the system's navigation.
 */
@Suppress("DEPRECATION")
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun IosBackGesture(enabled: Boolean, onBack: () -> Unit) {
    androidx.compose.ui.backhandler.BackHandler(enabled = enabled, onBack = onBack)
}

/** A video player that never plays (P33.10): it reports an error as soon as it is made. */
private class NoVideo(events: com.cairnlabs.core.viewer.VideoEvents, main: (() -> Unit) -> Unit) : com.cairnlabs.core.viewer.VideoEngine {
    init {
        main { events.onError() }
    }

    override fun play() {}
    override fun pause() {}
    override fun seekTo(positionMs: Long, exact: Boolean) {}
    override val positionMs: Long get() = 0L
    override fun release() {}
}

/**
 * [files] for reading only: every write throws and no space is free, so a share or an open-in-app copy is never
 * written (rule 6 on iPhone allows them, but nothing would use them until P33.15).
 */
private class NoWrites(private val files: VaultFileSystem) : VaultFileSystem by files {
    override fun openWrite(path: String): FileSink = refuse()
    override fun openAppend(path: String): FileSink = refuse()
    override fun writeDurably(path: String, bytes: ByteArray) = refuse()
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = refuse()
    override fun rename(from: String, to: String) = refuse()
    override fun createDirectories(path: String) = refuse()
    override fun usableSpace(): Long = 0L

    private fun refuse(): Nothing = throw UnsupportedOperationException("not on iPhone yet")
}

/**
 * A set the main thread and the worker share, as Android's `ConcurrentHashMap.newKeySet()`: every call takes one lock,
 * and iteration walks a copy.
 */
private class ConcurrentSet<T> : AbstractMutableSet<T>() {
    private val lock = platform.Foundation.NSLock()
    private val items = LinkedHashSet<T>()

    private inline fun <R> locked(block: () -> R): R {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    override val size: Int get() = locked { items.size }

    override fun contains(element: T): Boolean = locked { element in items }

    override fun add(element: T): Boolean = locked { items.add(element) }

    override fun remove(element: T): Boolean = locked { items.remove(element) }

    override fun clear() = locked { items.clear() }

    override fun iterator(): MutableIterator<T> {
        val copy = locked { items.toList() }.iterator()
        return object : MutableIterator<T> {
            private var last: T? = null
            override fun hasNext(): Boolean = copy.hasNext()
            override fun next(): T = copy.next().also { last = it }
            override fun remove() {
                @Suppress("UNCHECKED_CAST")
                this@ConcurrentSet.remove(last as T)
            }
        }
    }
}

/** The stop-after-two-crashes counter's file, in the vault folder beside `settings` (Application Support, not backed up). */
private const val SMART_RUN = "smart_run"

/** The People page's face pictures: cut from a decode at most this long, and this many pixels across (as Android). */
private const val FACE_DECODE_PX = 512
private const val FACE_CROP_PX = 160

/** How long copied text stays on the pasteboard. */
private const val COPY_KEPT_SECONDS = 120.0

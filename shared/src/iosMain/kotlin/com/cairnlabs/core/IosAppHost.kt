package com.cairnlabs.core

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.removeDuressSecret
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
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIScreen
import platform.UIKit.UIViewController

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
 *
 * Threads: [worker] is the vault's one serial queue (as Android's `vault-io`), [main] the main queue. Main thread
 * unless a member says otherwise.
 */
@OptIn(ExperimentalForeignApi::class)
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
            main {
                galleryView = com.cairnlabs.core.gallery.GalleryView()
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
                noteEditor = null
                refreshPanicSensor()
                // Build 22: what the last Drive sync saw is this vault's alone; another area may open next.
                syncView = null
                syncChanged = null
                sealAsked++
            }
        }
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
                if (vault != null && !vault.isLocked) onDriveSync { syncNow(vault) }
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

    private var owedQueued = false

    /** A sync left out or stopped for want of Wi-Fi, when the network allows it now. Main thread. */
    private fun syncIfOwed() {
        val vault = lock.manager.vault
        if (vault == null || vault.isLocked || owedQueued) return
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
            onDriveSync { syncNow(vault) }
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

    override fun decideHeldDeletes(vault: UnlockedVaultV2, keep: Boolean, onDone: (Boolean) -> Unit) {
        worker {
            val ok = runCatching { deviceSync.decideHeld(vault, keep) }.isSuccess
            main {
                if (ok && !vault.isLocked) syncView = syncView?.copy(heldDeletes = 0)
                onDone(ok)
            }
            if (ok) onDriveSync { syncNow(vault) }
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
        com.cairnlabs.core.session.IosSound(vault, item, worker, main, ::holdIdle)

    /** The sound recording and the note open now: leaving the app saves both, then the vault locks ([saveBeforeLock]). Main thread. */
    private var audioRecorder: com.cairnlabs.core.audio.AudioRecorderModel? = null
    private var noteEditor: com.cairnlabs.core.notes.NoteEditorModel? = null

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
    ).also { noteEditor = it }

    /**
     * Build 15: the vault is about to lock (any lock: the Lock button, the idle lock, leaving the app), the keys still
     * open. The note being written is saved first, holding the main thread for at most [SAVE_WAIT_MS]; its save does
     * not need the main thread. Nothing changed, nothing is saved.
     */
    internal fun saveOpenNote() {
        val editor = noteEditor ?: return
        val settled = platform.darwin.dispatch_semaphore_create(0)
        if (editor.saveNow { platform.darwin.dispatch_semaphore_signal(settled) }) {
            platform.darwin.dispatch_semaphore_wait(
                settled,
                platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, SAVE_WAIT_MS * platform.darwin.NSEC_PER_MSEC.toLong()),
            )
        }
    }

    /** [model]'s screen is gone and its text dropped: leaving the app must not save it again, now empty. */
    internal fun noteEditorClosed(model: com.cairnlabs.core.notes.NoteEditorModel) {
        if (noteEditor === model) noteEditor = null
    }

    /**
     * Rule 5: the app is leaving. A sound recording is sealed and a note being written is saved, as on Android, and only
     * then does the vault lock: this holds the main thread for at most [SAVE_WAIT_MS] each, within the time iOS gives an
     * app that leaves. Neither needs the main thread to finish.
     */
    private fun saveBeforeLock(remainingMs: () -> Long = { SAVE_WAIT_MS }) {
        // First: what is saved below waits behind it.
        stopBackupWork()
        fun wait(start: (() -> Unit) -> Boolean) {
            val settled = platform.darwin.dispatch_semaphore_create(0)
            if (start { platform.darwin.dispatch_semaphore_signal(settled) }) {
                platform.darwin.dispatch_semaphore_wait(
                    settled,
                    platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, remainingMs() * platform.darwin.NSEC_PER_MSEC.toLong()),
                )
            }
        }
        audioRecorder?.let { recorder -> wait(recorder::finish) }
        noteEditor?.let { editor -> wait(editor::saveNow) }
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

    override fun addLockListener(listener: () -> Unit): () -> Unit = lock.manager.addLockListener { listener() }

    override fun vaultReady(vault: UnlockedVaultV2) {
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

    /** A new secret refused on the auto-wipe's last counted try erased everything: the open vault locks at once. */
    private fun erasedWhileOpen() {
        lock.lockNow()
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
        RepairFlow(
            store = VaultStoreV2(files),
            legacy = com.cairnlabs.core.engine.VaultStore(files),
            onUpgrade = onUpgrade,
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            calibrate = ::calibrate,
            reason = reason,
            onRepaired = onRepaired,
        )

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
            autoWipe = autoWipe,
            onErased = ::erasedWhileOpen,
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
            autoWipe = autoWipe,
            onErased = ::erasedWhileOpen,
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

    override fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow =
        com.cairnlabs.core.protection.DecoyFindFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
            autoWipe = autoWipe,
            onErased = ::erasedWhileOpen,
        )

    override fun newDuressSetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DuressSetupFlow =
        com.cairnlabs.core.protection.DuressSetupFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = keys.unlockPlatform,
            worker = worker,
            main = main,
            onDamaged = ::disarmWipe,
            autoWipe = autoWipe,
            onErased = ::erasedWhileOpen,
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

    override fun newGallery(vault: UnlockedVaultV2) =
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
    internal fun newSwiftTimers(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.TimerActions =
        com.cairnlabs.core.gallery.TimerActions(vault, worker = worker, main = main, now = ::nowMillis, zoneOffsetMs = ::zoneOffsetMs)

    /** P33.10b: one video's bytes for the SwiftUI player, from memory. */
    internal fun newSwiftVideo(vault: UnlockedVaultV2, item: ItemV2): com.cairnlabs.core.session.IosVideo =
        com.cairnlabs.core.session.IosVideo(vault, item, ::holdIdle, ::setKeepScreenOn)

    /** P33.10b: the slideshow keeps the screen on and the idle lock waiting until the returned function runs. */
    internal fun holdAwake(): () -> Unit {
        val idle = holdIdle()
        setKeepScreenOn(true)
        var done = false
        return {
            if (!done) {
                done = true
                idle()
                setKeepScreenOn(false)
            }
        }
    }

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
        ).also { model -> backups.onStanding = { if (!vault.isLocked) model.refresh() } }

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

    override fun setKeepScreenOn(on: Boolean) {
        UIApplication.sharedApplication.idleTimerDisabled = on
    }

    override fun setSystemBarsHidden(hidden: Boolean) {}

    override fun setBackHandler(handler: (() -> Unit)?) {
        backHandler = handler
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
        renderer = { v, it, crop, rotation ->
            val bytes = com.cairnlabs.core.media.decryptWhole(v, it)
            try {
                com.cairnlabs.core.media.IosImages.edit(bytes, crop, rotation)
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

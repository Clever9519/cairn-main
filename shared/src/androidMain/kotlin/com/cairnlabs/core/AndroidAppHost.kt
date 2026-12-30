package com.cairnlabs.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.Argon2idCalibrator
import com.cairnlabs.core.crypto.LibsodiumArgon2idProbe
import com.cairnlabs.core.engine.RepairResult
import androidx.compose.ui.graphics.asAndroidBitmap
import com.cairnlabs.core.engine.v2.nameOrAsk
import com.cairnlabs.core.engine.v2.deleteSmartResults
import com.cairnlabs.core.engine.v2.smartSaved
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.engine.v2.recordShardSizes
import com.cairnlabs.core.engine.v2.knowSmartModels
import com.cairnlabs.core.engine.v2.setColoursOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.editSmartPeople
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.shownItems
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.corrected
import com.cairnlabs.core.engine.v2.addToCategory
import com.cairnlabs.core.engine.v2.addToNewCategory
import com.cairnlabs.core.engine.v2.removeFromCategory
import com.cairnlabs.core.engine.v2.addToPerson
import com.cairnlabs.core.engine.v2.notThisPerson
import com.cairnlabs.core.engine.v2.choosePersonThumb
import com.cairnlabs.core.engine.v2.chooseCategoryThumb
import com.cairnlabs.core.engine.v2.undoCorrection
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.engine.v2.smartEntry
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.engine.v2.setSmartPlace
import com.cairnlabs.core.engine.v2.smartEntries
import com.cairnlabs.core.smart.kind
import com.cairnlabs.core.smart.smartFile
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.bytesArrived
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.engine.v2.waitForLists
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.session.AndroidLockDriver
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.settings.readProtectionInfo
import com.cairnlabs.core.setup.AndroidSetupPlatform
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.ui.BackgroundSignal
import com.cairnlabs.core.unlock.AndroidUnlockPlatform
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKindStore
import java.util.concurrent.Executor

/**
 * [AppHost] on Android. Owned by `App`, so it outlives any one
 * Activity.
 *
 * @param files rooted at `filesDir`.
 * @param vaultIo the single `vault-io` thread every vault operation shares.
 * @param backupSets the owner's sealed backup set (P10.6); an auto-wipe erase forgets it.
 */
class AndroidAppHost(
    context: Context,
    private val files: VaultFileSystem,
    private val vaultIo: Executor,
    private val lock: AndroidLockDriver,
    private val backupSets: com.cairnlabs.core.backup.set.BackupSets,
    /** The launch sweep's one-time answer (F7): a phone-camera shot was cut short by Android closing the app. */
    private val phoneCameraCutShort: () -> Boolean = { false },
    /** The debug build's pretend Play (P11.4); null, as in every release, is Google Play. */
    billingLink: com.cairnlabs.core.pro.BillingLinkFactory? = null,
) : AppHost {

    private val appContext = context.applicationContext

    /** Inter from `androidApp/src/main/assets/fonts` (P21.1), one static file per weight; bundled, never downloaded. */
    override val brandFont: androidx.compose.ui.text.font.FontFamily? by lazy {
        runCatching {
            val weights = listOf(
                "Regular" to androidx.compose.ui.text.font.FontWeight.Normal,
                "Medium" to androidx.compose.ui.text.font.FontWeight.Medium,
                "SemiBold" to androidx.compose.ui.text.font.FontWeight.SemiBold,
                "Bold" to androidx.compose.ui.text.font.FontWeight.Bold,
                "ExtraBold" to androidx.compose.ui.text.font.FontWeight.ExtraBold,
                "Black" to androidx.compose.ui.text.font.FontWeight.Black,
            )
            androidx.compose.ui.text.font.FontFamily(
                weights.map { (name, weight) ->
                    androidx.compose.ui.text.font.Font("fonts/Inter-$name.ttf", appContext.assets, weight)
                },
            )
        }.getOrNull()
    }
    override fun newOnboardingImages(): com.cairnlabs.core.ui.onboarding.OnboardingImages =
        com.cairnlabs.core.ui.AndroidOnboardingImages(appContext.resources)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val settingsStore = AppSettingsStore(files)

    /** Read once at start (a twelve-byte file); every change goes through [updateSettings]. */
    @Volatile
    private var currentSettings: AppSettings = settingsStore.read()

    /** P23.6: Get started's ticks, in `noBackupFilesDir/guide` beside `pro`. */
    override val guide: com.cairnlabs.core.guide.GuideModel by lazy {
        com.cairnlabs.core.guide.GuideModel(
            com.cairnlabs.core.guide.GuideStore(com.cairnlabs.core.io.JavaVaultFileSystem(appContext.noBackupFilesDir, com.cairnlabs.core.io.OsDirectorySync)),
            io = { task -> vaultIo.execute(task) },
        )
    }

    /** P11.1c: the trial clock and Play, one per process. */
    val pro = com.cairnlabs.core.pro.AndroidPro(
        appContext, lock, vaultIo, activity = { lifecycleOwner as? android.app.Activity }, billingLink = billingLink,
    )

    /**
     * Release functions of the cameras and video players open now (P7.1).
     * Going to the background, or a lock, releases every one at once. Their
     * screens would release them too, but Compose does not redraw while the
     * app is in the background, so a screen ends only on return: the camera
     * stayed open behind the lock on the OnePlus until this was added.
     */
    private val openDevices = com.cairnlabs.core.session.OpenDevices()

    private fun releaseDevices() = openDevices.releaseAll()

    /**
     * P15.6: the accelerometer, listened to only while the vault is open, the app is on screen and
     * "Lock when turned face down or shaken" is on. A signal locks as the Lock button's tap does
     * ([AndroidLockDriver.panicNow]): at once, no grace, the same `lock()` path, so the vault camera and
     * any recording end exactly as at a manual lock. Main thread.
     */
    private val panicSensor = com.cairnlabs.core.session.AndroidPanicSensor(
        appContext,
        onPanic = { signal -> panicResponder.onPanic(signal) },
        // A shake is likely while the vault camera records a video or a sound recording runs: it is ignored
        // then (asked on every sample). Face down still locks, as a manual lock would (plan P15.6).
        shakeAllowed = { recordingsInFlight == 0 && audioRecorder?.active != true },
    )

    /**
     * P15.6 review I2, and the S25 check of 2026-11-24: a **shake** or a **face-down** phone first lets a sound recording and an
     * unsaved note save, the quick finish that leaving the app runs, within 1 s in all, then locks. A video
     * in the vault camera is not saved: lost, as at the Lock button.
     */
    private val panicResponder = com.cairnlabs.core.session.PanicResponder(
        lockNow = { lock.panicNow() },
        saveFirst = { budget ->
            finishRecording(budget.remainingMs())
            finishNote(budget.remainingMs())
        },
        clock = android.os.SystemClock::elapsedRealtime,
    )

    /** The app is on screen: true from the start (a vault arriving in the background is locked at once by the manager). */
    @Volatile
    private var onScreen = true

    /** The open vault's indexing loop (§27.3). Main thread. */
    private var smartIndex: Pair<UnlockedVaultV2, com.cairnlabs.core.smart.SmartIndexer>? = null

    /** Registers or unregisters the accelerometer to match the state above; called at every change of it. Main thread. */
    private fun refreshPanicSensor() {
        panicSensor.update(run = onScreen && lock.manager.isUnlocked && currentSettings.panicLock)
    }

    /**
     * Items whose thumbnail could not be made since the last unlock (P8.8), so
     * the gallery does not decrypt them again each time it comes back from
     * Settings. Written on the vault's worker, read on the main thread; emptied
     * by a lock, so each is tried once more after the next unlock.
     */
    private val noThumbnail: MutableSet<com.cairnlabs.core.format.ObjectId> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * The gallery's sort and filter while the vault is open (P16.4): kept here
     * so a visit to Settings does not reset them, replaced at every lock so the
     * next unlock starts from the default order. Main thread only.
     */
    @Volatile
    private var galleryView = com.cairnlabs.core.gallery.GalleryView()

    /**
     * The grid's thumbnails: one cache for as long as one vault is open (P22 B2), so a visit to a Vault page does
     * not decrypt them all again. The vault wipes and closes it at the lock; the lock listener drops the reference.
     */
    private val gridThumbnails = com.cairnlabs.core.gallery.KeptThumbnails<UnlockedVaultV2, androidx.compose.ui.graphics.ImageBitmap> {
        com.cairnlabs.core.gallery.AndroidThumbnailSource(it)
    }

    init {
        // Not that it is on the screen: a backup job starts the process too. The first page that starts says that, below.
        com.cairnlabs.core.backup.set.OpenedFiles.vaultIsOpen = { lock.manager.isUnlocked }
        lock.setIdleTimeout(currentSettings.idleTimeoutMs)
        lock.manager.addBackgroundListener {
            // P15.6: no listening off the screen; first, before anything below can take time.
            onScreen = false
            com.cairnlabs.core.backup.set.OpenedFiles.appIsOnScreen = false
            refreshPanicSensor()
            // Before the lock manager looks for grace tokens: a recording in progress
            // stops (releasing the camera does it) and is still saved, under rule 5's
            // camera grace of at most 60 s (P7.3 decision 3). Then the vault locks.
            // P11.2 option A: the screen turning off under it waits for the seal, within the 60 s.
            // Rule 5 (Owner 2026-12-28): the 60 s begin anew only where the owner has opened the app again since; the token before goes once there is a new one.
            if (recordingsInFlight > 0 && (finishGrace == null || lock.manager.openedAgain)) {
                val before = finishGrace
                finishGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.CAMERA, sealsFirst = true)
                keepAwake()
                before?.release()
            }
            // P18.1: a sound recording stops and is saved before the vault locks. Saving is one
            // last chunk and a manifest commit, so it is quick; it is waited for here, briefly,
            // with no grace token (rule 5 is unchanged). If the vault's worker holds the change
            // lock for longer (a large import), the wait ends, the vault locks, and the recording
            // is lost; the recorder says so after the next unlock.
            finishRecording()
            // P18.3: a note being edited is saved the same way, before the lock.
            finishNote()
            releaseDevices()
            // P9.2: a share waiting to be saved does not outlast leaving the app.
            incoming.drop()
            // P17.3: nor does a locked share's question; a locked save the owner chose goes on.
            lockedShare.onBackground()
            // P16.5: a file's viewer is over only once the vault is back after leaving for it.
            shareLauncher.onAppStopped()
        }
        lock.manager.addForegroundListener {
            // P16.5: back in the vault after another app had a file: its copy is deleted.
            shareLauncher.onAppStarted()
            // P15.6: on screen again; still unlocked only if a grace covered the stay.
            onScreen = true
            com.cairnlabs.core.backup.set.OpenedFiles.appIsOnScreen = true
            refreshPanicSensor()
            smartIndex?.second?.start()
        }
        // P35.26: while the owner's vault is open in this process, the keyless run leaves what waits to its sync.
        com.cairnlabs.core.backup.auto.DriveTurn.openCheck = { backupSets.isOpen }
        // P35.11: Drive was just turned on and its first upload ended: this phone joins the set's phones now, if the
        // vault is still open, not at the next unlock.
        com.cairnlabs.core.backup.auto.DriveTurn.onFirstCopy = {
            mainHandler.post {
                val vault = lock.manager.vault
                if (vault != null && !vault.isLocked) driveIo.execute { syncNow(vault, automatic = true) }
            }
        }
        lock.manager.addLockListener {
            // §27.3: what was found and not yet kept is wiped here, inside the lock.
            smartIndex?.second?.stop()
            smartIndex = null
            // Text search: the words read from pictures go with the lock, zero-filled.
            com.cairnlabs.core.find.ItemSearch.pictureWords = null
            pictureWords.wipe()
            com.cairnlabs.core.find.ItemSearch.otherWords = emptyList()
            colourWords.wipe()
            transcriptWords.wipe()
            // Faces: their vectors, the names for search and the People page's pictures go with the lock.
            forgetFaces()
            com.cairnlabs.core.find.ItemSearch.meaning = null
            com.cairnlabs.core.find.ItemSearch.noteText = null
            wipePhotoVectors()
            mainHandler.post(clearTextProgress)
            // Sandboxed decoding: the isolated process ends, and what it held of a picture with it.
            decodeSandbox.end()
            // P23.3: a scan asked for before an unlock that did not come is not opened at some later unlock.
            scanAfterUnlock = false
            recordAfterUnlock = false
            proAfterUnlock = false
            wordsForFile = null
            // P15.6: nothing to guard once locked.
            refreshPanicSensor()
            setStanding = null
            // P35.10: what a sync saw belongs to the vault that just closed; a decoy opened next must not show it.
            syncView = null
            deviceSync.locked()
            otherPhoneStays = false
            syncChanged = null
            downloading = null
            wifiWatch.stop()
            mainHandler.removeCallbacks(syncAgain)
            syncTries = 0
            releaseDevices()
            noThumbnail.clear()
            shownJpegs.forEach(com.cairnlabs.core.media.AndroidThumbnails::erase)
            shownJpegs.clear()
            // P22 B2: the vault has wiped and closed the grid's cache; the next vault gets its own.
            gridThumbnails.forget()
            galleryView = com.cairnlabs.core.gallery.GalleryView()
            // P8.6: a phone camera still open can no longer write into capture/.
            phoneCamera.onLock()
            // P9.1: no app may read a shared copy any more; Housekeeping sweeps share/.
            shareLauncher.onLock()
            // P16.5: the same for a file open in another app; the model deletes its copy too.
            openInApp?.onLocked()
            openInApp = null
            // P9.2: a share waiting to be saved is forgotten.
            mainHandler.post { incoming.drop() }
        }
    }

    override val background: BackgroundSignal = lock.manager::addBackgroundListener

    // Either format (P14.7): a v1 vault is shown the unlock screen, then upgraded.
    override fun vaultExists(): Boolean = com.cairnlabs.core.engine.VaultFolder.detect(files) != com.cairnlabs.core.engine.VaultFolder.NONE

    override fun isUnlocked(): Boolean = lock.manager.isUnlocked

    override fun lockNow() = lock.lockNow()

    override fun ownerUsed(use: com.cairnlabs.core.session.OwnerUse) = lock.used(use)

    // P36.1: another app, so the vault locks as it goes to the background: no grace is begun. Only the address and subject.
    override fun emailUs(): Boolean {
        val address = com.cairnlabs.core.ui.SUPPORT_EMAIL
        val subject = com.cairnlabs.core.ui.SUPPORT_SUBJECT
        val intent = android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:$address?subject=$subject"))
            .putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf(address))
            .putExtra(android.content.Intent.EXTRA_SUBJECT, subject)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(intent) }.isSuccess
    }

    override val appVersion: String
        get() = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull().orEmpty()

    override fun addLockListener(listener: () -> Unit): () -> Unit =
        lock.manager.addLockListener { listener() }

    override fun vaultReady(vault: UnlockedVaultV2) {
        // P17.4 fix round I1: the camera belongs to the unlock screen: a photo still being taken is dropped.
        runCatching { intruderTrigger.cancel() }
        lock.unlocked(vault)
        refreshPanicSensor() // P15.6
        pro.unlocked() // P11.1c: the trial clock, once a minute while open
        // P10.7f: queued after the lock manager's own afterUnlock task, so the set's owner is known by then.
        vaultIo.execute { refreshSetStanding(vault) }
        // A successful unlock re-arms an auto-wipe a damaged counter disarmed (spec §8 rule 2).
        if (currentSettings.wipeDisarmed) updateSettings(currentSettings.copy(wipeDisarmed = false))
    }

    private val eraser = androidVaultEraser(appContext, files)

    /**
     * P15.2: the duress erase's session half (spec §13 steps 3, 5, 6; V-5). On `vault-io`, so it
     * never runs beside an unlock or a change; its deleting runs only while the app is off the
     * screen, stops when it comes back, and outlives the lock (the list holds names, no key). A
     * kill part-way is finished at the next unlock of the decoy.
     */
    private val duressErase = com.cairnlabs.core.session.DuressErase(
        fs = files,
        worker = { task -> vaultIo.execute(task) },
        // P23.9: the erased vault's "Capture while locked" goes too, once the app is off the screen.
        onErasing = { captureWhileLockedOff() },
    ).also { it.attach(lock.manager) }

    /**
     * P23.9: "Capture while locked" off, its shortcuts with it. It is a component's enabled state, which outlives the
     * vault (Android's "Clear storage" keeps it), so the erases and every new vault turn it off themselves.
     */
    private fun captureWhileLockedOff() {
        runCatching { androidCameraWhileLocked.set(false) }
    }

    override fun galleryShown(vault: UnlockedVaultV2) = duressErase.galleryShown(vault)

    private val autoWipe = object : com.cairnlabs.core.unlock.AutoWipe {
        override fun isArmed(): Boolean = settingsStore.read().let { it.autoWipe && !it.wipeDisarmed }

        // Step 2: a job that fetches for the vault writes nothing beside this, or a folder that is being deleted would not be empty.
        override fun erase(): Boolean = arriving.closedWhile { eraser.erase() }.also { erased ->
            if (erased) {
                // P10.6 decision 8: the local bundle goes with the vault; remote copies stay.
                runCatching { backupSets.forget() }
                // P15.2 M5: and any duress list with it.
                duressErase.forget()
                mainHandler.post { applyDefaults() }
            }
        }
    }

    /** Worker thread: `vault.attempts` was damaged, so the auto-wipe stands down until the next unlock. */
    private fun disarmWipe() {
        val s = settingsStore.read()
        if (!s.wipeDisarmed) runCatching { settingsStore.write(s.copy(wipeDisarmed = true)) }
        mainHandler.post { currentSettings = currentSettings.copy(wipeDisarmed = true) }
    }

    private fun applyDefaults() {
        currentSettings = AppSettings()
        lock.setIdleTimeout(currentSettings.idleTimeoutMs)
    }

    override fun newSetupFlow(onCreated: (UnlockedVaultV2) -> Unit, onAlreadyExists: () -> Unit): SetupFlow =
        SetupFlow(
            // P15.2 M5: a duress list left from a vault no longer here must not touch the new one.
            // P23.9: "Capture while locked" off until the vault exists; P12.2: SetupFlow turns it on then (Owner 2026-12-08).
            store = VaultStoreV2(files).also {
                duressErase.forget()
                captureWhileLockedOff()
            },
            kindStore = UnlockKindStore(files),
            platform = AndroidSetupPlatform(appContext),
            saveWords = ::saveRecoveryWords,
            now = android.os.SystemClock::elapsedRealtime,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            calibrate = ::calibrate,
            onCreated = onCreated,
            onAlreadyExists = onAlreadyExists,
            startTrial = pro::startTrial,
            starterFoldersAt = ::nowMillis,
            // P24.5: the Camera shortcut sheet after the Private camera page. The switch was turned off above, as the
            // flow was made, so an Add from the sheet stays on into the new vault.
            shortcutControl = cameraWhileLocked,
            // P24.R: free during the trial, Pro after (Owner 2026-12-04): no sheet once Pro has ended on this install.
            proEnded = ::proHasEnded,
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
            platform = AndroidUnlockPlatform(appContext),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onUnlocked = onUnlocked,
            onDamaged = ::disarmWipe,
            fingerprint = fingerprint,
            autoWipe = autoWipe,
            onErased = onErased,
            // P15.3: "Require PIN after restart", and what a pattern or PIN unlock of the fingerprint's area writes.
            settings = { currentSettings },
            onSecretUnlockOfFingerprintArea = lockdownModel::secretUnlockOfFingerprintArea,
            onFingerprintMustGo = lockdownModel::fingerprintOff,
            // Phase 11 §6.1: once Pro has ended, no photo and no note, before an unlock turns the switches off.
            proEnded = ::proHasEnded,
            // P17.5: with "Unlock history" on, a counted wrong guess is noted through the locked inbox, after the pad has
            // its answer, on vault-io; every failure is swallowed.
            onWrongGuess = { photoAtMs ->
                com.cairnlabs.core.history.HistoryInbox.recordWrongGuess(
                    inboxWriter, System.currentTimeMillis(),
                    freeBytes = { runCatching { files.usableSpace() }.getOrNull() },
                    // P17.4: the intruder photo this guess started, linked by its capture time.
                    photoAtMs = photoAtMs,
                )
            },
            // P17.4: with "Photo after wrong tries" on, a due count starts the front camera's one photo, after the
            // pad has its answer and before the history note; no prompt, nothing that can change the guess.
            intruder = intruderTrigger,
            traffic = unlockTraffic,
            onVaultOpened = pro::vaultOpened,
        )

    override fun newRepairFlow(
        reason: RepairReason,
        onRepaired: (com.cairnlabs.core.engine.v2.RepairResultV2) -> Unit,
        onUpgrade: (com.cairnlabs.core.engine.UnlockedVault, com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): RepairFlow =
        RepairFlow(
            store = VaultStoreV2(files),
            legacy = com.cairnlabs.core.engine.VaultStore(files),
            onUpgrade = onUpgrade,
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            calibrate = ::calibrate,
            reason = reason,
            onRepaired = onRepaired,
            beforeLeavingOut = backupSets::keepInFolder,
            onCounterDamaged = ::disarmWipe,
            refusedWait = refusedRepairWait,
        )

    /** One for every reset, so that leaving it and coming back does not skip a refused choice's wait. */
    private val refusedRepairWait = com.cairnlabs.core.unlock.RefusedChoiceWait()

    override val fingerprint = com.cairnlabs.core.unlock.AndroidFingerprint(appContext, files, vaultIo)

    /**
     * P15.3: lockdown, the question that follows it, and the restart rule. The boot count is the lockout
     * clock's (`Settings.Global.BOOT_COUNT`, no permission); the lock is the same as the Lock button's
     * tap, with another reason.
     */
    override val lockdownModel = com.cairnlabs.core.protection.LockdownModel(
        settings = { currentSettings },
        save = ::saveSettings,
        bootCount = { com.cairnlabs.core.format.AndroidLockoutClock(appContext.contentResolver).bootCount() },
        fingerprint = fingerprint,
        lock = { lock.lockdownNow() },
    )

    /**
     * P15.4 (plan D7): the launcher look, four activity aliases with one on. Read from the phone, never stored.
     * After a switch the open Activity gives its recent-apps card the new name and icon ([refreshTaskDescription]).
     */
    val androidDisguise: com.cairnlabs.core.protection.AndroidDisguise by lazy {
        com.cairnlabs.core.protection.AndroidDisguise(
            appContext,
            onChanged = { refreshTaskDescription?.invoke() },
            onCloseRequested = { closeForDisguise?.invoke() },
        )
    }

    override val disguiseControl: com.cairnlabs.core.protection.DisguiseControl get() = androidDisguise

    /** "Camera while locked" (P17.2, plan E1): the Capture tile's component state, and the shortcut with it. */
    val androidCameraWhileLocked: com.cairnlabs.core.protection.AndroidCameraWhileLocked by lazy {
        com.cairnlabs.core.protection.AndroidCameraWhileLocked(appContext)
    }

    override val cameraWhileLocked: com.cairnlabs.core.protection.CameraWhileLockedControl get() = androidCameraWhileLocked

    /** P23.3: set by `Main` when the refused Scan shortcut opened it; cleared when read, or when `Main` leaves the screen still locked. Main thread. */
    var scanAfterUnlock = false

    override fun takeScanAfterUnlock(): Boolean = scanAfterUnlock.also { scanAfterUnlock = false }

    /** P23.4: as [scanAfterUnlock], for the refused Record shortcut and the vault's own recorder. Main thread. */
    var recordAfterUnlock = false

    override fun takeRecordAfterUnlock(): Boolean = recordAfterUnlock.also { recordAfterUnlock = false }

    /** P24.5: set by `Main` from Open the app on a shortcut opened without Pro; cleared as [scanAfterUnlock]. Main thread. */
    var proAfterUnlock = false

    override fun takeProAfterUnlock(): Boolean = proAfterUnlock.also { proAfterUnlock = false }

    /** Set by `Main` while it exists: re-applies its recent-apps card's name and icon. Main thread. */
    var refreshTaskDescription: (() -> Unit)? = null

    /** Set by `Main` while it exists: locks the vault and ends every task of the app, after a disguise switch (P15.4 review I2). Main thread. */
    var closeForDisguise: (() -> Unit)? = null

    override fun newUpgradeFlow(
        v1: com.cairnlabs.core.engine.UnlockedVault,
        secret: com.cairnlabs.core.crypto.SecretBytes,
        onDone: (UnlockedVaultV2) -> Unit,
        onStopped: () -> Unit,
    ): com.cairnlabs.core.upgrade.UpgradeFlow {
        val wasOn = runCatching { fingerprint.isOn() }.getOrDefault(false)
        return com.cairnlabs.core.upgrade.UpgradeFlow(
            engine = com.cairnlabs.core.engine.upgrade.UpgradeV1(files),
            v1 = v1,
            secret = secret,
            hardware = { AndroidUnlockPlatform(appContext).existingDeviceKey() },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDone = { vault ->
                // The old fingerprint key sealed the v1 slot; the v2 vault has none (decision 5). It goes now.
                if (wasOn) fingerprint.turnOff(vault) {}
                onDone(vault)
            },
            onStopped = onStopped,
            fingerprintWasOn = wasOn,
        )
    }

    override fun openVault(): UnlockedVaultV2? = lock.manager.vault

    /** The newest gallery, to re-read after an import elsewhere. Main thread. */
    private var gallery: com.cairnlabs.core.gallery.GalleryModel<androidx.compose.ui.graphics.ImageBitmap>? = null

    /** The recorder whose recording a background or lock must stop and save (P18.1). Main thread. */
    private var audioRecorder: com.cairnlabs.core.audio.AudioRecorderModel? = null

    /** Stops and saves the sound recording; waits at most [waitMs] (a face-down panic gives it the rest of 1 s). */
    private fun finishRecording(waitMs: Long = AUDIO_SAVE_WAIT_MS) {
        val recorder = audioRecorder ?: return
        val settled = java.util.concurrent.CountDownLatch(1)
        if (recorder.finish { settled.countDown() } && waitMs > 0) {
            runCatching { settled.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
    }

    override fun newAudioRecorder(vault: UnlockedVaultV2, onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit, onLost: () -> Unit) =
        com.cairnlabs.core.audio.AudioRecorderModel(
            newCapture = { com.cairnlabs.core.audio.AndroidAudioCapture(appContext) },
            beginDraft = { com.cairnlabs.core.audio.RecordingDraft.inVault(vault.beginItem()) },
            makeThumbnail = com.cairnlabs.core.audio.AndroidWaveform::render,
            markFavourite = { id -> vault.setFavourite(id, true) },
            main = { task -> mainHandler.post(task) },
            clock = System::currentTimeMillis,
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            keepScreenOn = whileSaving::screen,
            onSaved = onSaved,
            onLost = onLost,
            microphone = microphonePermission,
            freeSpace = { files.usableSpace() },
            indexSize = { files.size(vault.paths.index) },
        ).also { audioRecorder = it }

    /** The note editor open now, if any (P18.3). Main thread. */
    private var noteEditor: com.cairnlabs.core.notes.NoteEditorModel? = null

    private fun finishNote(waitMs: Long = AUDIO_SAVE_WAIT_MS) {
        val editor = noteEditor ?: return
        val settled = java.util.concurrent.CountDownLatch(1)
        if (editor.saveNow { settled.countDown() } && waitMs > 0) {
            runCatching { settled.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
    }

    override fun newNoteEditor(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2?,
        kind: Long,
        onSaved: () -> Unit,
        onLost: () -> Unit,
    ) = com.cairnlabs.core.notes.NoteEditorModel(
        vault = vault,
        existing = item,
        newKind = kind,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        clock = System::currentTimeMillis,
        onSaved = onSaved,
        onLost = onLost,
        zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
    ).also { noteEditor = it }

    override fun newAudioLibrary(vault: UnlockedVaultV2) =
        com.cairnlabs.core.audio.AudioLibrary(
            vault = vault,
            now = System::currentTimeMillis,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            // P36.7: the order and filters live as long as the grid's own: until the lock, never in a file.
            view = galleryView.audio,
        )

    override fun newNotesLibrary(vault: UnlockedVaultV2) = com.cairnlabs.core.notes.NotesLibrary(vault, view = galleryView.notes)

    override fun newJournalLibrary(vault: UnlockedVaultV2) =
        com.cairnlabs.core.notes.JournalLibrary(
            vault = vault,
            now = System::currentTimeMillis,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
        )

    override fun newFilesLibrary(vault: UnlockedVaultV2) =
        com.cairnlabs.core.files.FilesLibrary(
            vault = vault,
            now = System::currentTimeMillis,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
            view = galleryView.files,
        )

    override fun newFilesTab(
        vault: UnlockedVaultV2,
        library: com.cairnlabs.core.files.FilesLibrary,
        import: com.cairnlabs.core.imports.ImportModel,
    ) = com.cairnlabs.core.files.FilesTabModel(
        vault = vault,
        library = library,
        import = import,
        openPdf = { openPdf(vault, it) },
        deleteOriginals = ::deleteOriginals,
        // Opening, reading and drawing pages share the vault's one worker, in order.
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        now = System::currentTimeMillis,
    )

    // P34.4: combine and split read and store on the vault's one worker, as opening a PDF does.
    override fun newScanTools(
        vault: UnlockedVaultV2,
        allowance: com.cairnlabs.core.limits.ItemAllowance,
        onChanged: (List<com.cairnlabs.core.format.v2.ItemV2>) -> Unit,
    ) = com.cairnlabs.core.scan.ScanToolsModel(
        vault = vault,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        now = System::currentTimeMillis,
        zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
        allowance = allowance,
        onChanged = onChanged,
    )

    override fun newGallery(vault: UnlockedVaultV2) = makeGallery(vault).also { gallery = it }

    override fun newThumbnails(vault: UnlockedVaultV2) = makeGallery(vault)

    /** Its thumbnails are the ones kept for every gallery of this vault, so a second one costs nothing. */
    private fun makeGallery(vault: UnlockedVaultV2) =
        com.cairnlabs.core.gallery.GalleryModel(
            vault = vault,
            thumbnails = gridThumbnails.borrow(vault),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            makeThumbnail = { v, item -> com.cairnlabs.core.media.MissingThumbnails.regenerate(v, item) },
            noThumbnail = noThumbnail,
            now = System::currentTimeMillis,
            view = galleryView,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
            lastAutoBackupAt = { lastAutoBackupAt(vault) },
            autoBackupTrouble = { autoBackupTrouble(vault) },
        )

    override val incoming = com.cairnlabs.core.imports.IncomingShare()

    /**
     * Another app shared items (photos, videos, documents) to the vault (P9.2): `Main`'s
     * `ACTION_SEND` or `ACTION_SEND_MULTIPLE`. Only `content://` URIs that are
     * not the app's own providers are kept; nothing is read until the owner
     * says Save: after an unlock, or (P17.3) while locked, into the inbox. Main thread.
     */
    fun onSharedIn(intent: android.content.Intent) {
        val accepted = com.cairnlabs.core.imports.IncomingShareIntents.urisOf(intent, appContext.packageName)
        when {
            accepted.isNotEmpty() -> {
                incoming.arrived(accepted)
                // P17.3: locked, with a vault and its inbox.pub, the owner is asked (never saved without the tap, W-19).
                // Review M2: the inbox check reads the disk, so it runs on vault-io and the answer comes back here.
                if (!lock.manager.isUnlocked) {
                    vaultIo.execute {
                        val ready = inboxWriter.available()
                        // Phase 11 §6.1: once Pro has ended there is no saving while locked.
                        val canSave = !proHasEnded()
                        mainHandler.post { if (!lock.manager.isUnlocked) lockedShare.arrived(ready, canSave) }
                    }
                }
            }
            // P16.5 final review: share-in takes any type, so text and links come too; the owner hears why nothing is offered.
            com.cairnlabs.core.imports.IncomingShareIntents.isTextOnly(intent, appContext.packageName) -> incoming.onlyText()
        }
    }

    /** P17.3 fix round: on `vault-io`, where every vault change runs; a lock part-way only stops it (nothing to undo). */
    override fun afterFoldIn(vault: UnlockedVaultV2, onChanged: () -> Unit) {
        vaultIo.execute {
            val changed = runCatching { com.cairnlabs.core.imports.AfterFoldIn.run(vault, System.currentTimeMillis(), ::pdfPageCount) }.getOrDefault(false)
            afterUnlockHistory(vault)
            if (changed) mainHandler.post(onChanged)
        }
    }

    private val folderHolds by lazy {
        com.cairnlabs.core.backup.auto.FolderHolds(backupSets, com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup)) { treeUri, setId ->
            com.cairnlabs.core.backup.auto.SafFolderDestination(appContext, android.net.Uri.parse(treeUri), setId)
        }
    }

    /**
     * P34.6: the open vault's sync with its Drive set. The Drive gate lets a request through only while Drive
     * backup is on (rule 3); the folder's name is the set id, nothing names the app.
     */
    private val deviceSync by lazy {
        val states = com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup)
        com.cairnlabs.core.backup.auto.DeviceSync(
            sets = backupSets,
            states = states,
            openStore = { account, setHex, goOn ->
                val http = com.cairnlabs.core.backup.drive.DriveHttp(com.cairnlabs.core.backup.drive.net.UrlConnectionTransport()) { states.read().drive != null && goOn() }
                val client = com.cairnlabs.core.backup.drive.DriveClient(http, autoBackup.auth.tokens(account), Thread::sleep, Math::random)
                com.cairnlabs.core.backup.drive.DriveSyncStore(
                    client, setHex,
                    // P35.18: a long video stopped when Wi-Fi went goes on where it was, in the same place the background run keeps it.
                    resume = { states.read().drive?.takeIf { it.account == account }?.pending },
                    saveResume = { pending ->
                        states.update { s -> s.drive?.takeIf { it.account == account }?.let { s.copy(drive = it.copy(pending = pending)) } ?: s }
                    },
                    stop = { !goOn() },
                )
            },
            device = {
                val at = System.currentTimeMillis()
                com.cairnlabs.core.format.v2.SyncDevice(
                    android.os.Build.MODEL?.takeIf { it.isNotBlank() }?.take(40) ?: "Android phone",
                    com.cairnlabs.core.format.v2.SyncDevice.ANDROID, at, at,
                )
            },
            now = System::currentTimeMillis,
            // P36.18: a first backup makes copies for hours: not beside the camera or a video. A lock ends the wait.
            copies = object : com.cairnlabs.core.engine.v2.PhotoJpegMaker {
                private fun waitForCamera(vault: UnlockedVaultV2) {
                    while (openDevices.anyOpen && !vault.isLocked) Thread.sleep(500)
                }

                override fun jpeg(
                    vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, crop: com.cairnlabs.core.edit.NormRect, longEdge: Int?, jpegQuality: Int,
                ): com.cairnlabs.core.edit.EditedPhoto {
                    waitForCamera(vault)
                    return driveJpegs.jpeg(vault, item, crop, longEdge, jpegQuality)
                }

                override fun avif(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, longEdge: Int?, avifQuality: Int): com.cairnlabs.core.edit.EditedPhoto? {
                    waitForCamera(vault)
                    return driveJpegs.avif(vault, item, longEdge, avifQuality)
                }
            },
            onView = { vault, view -> mainHandler.post { if (!vault.isLocked) syncView = view } },
            network = { com.cairnlabs.core.backup.auto.AndroidAutoBackup.readPhoneConditions(appContext) },
            letNetworkSettle = { Thread.sleep(2_000) },
            lists = com.cairnlabs.core.backup.set.LockedLists(noBackup),
        )
    }

    /** Step 2: what [com.cairnlabs.core.backup.auto.CloudOpen] fetches. Several threads: one that was cancelled may still wait for its request to end. */
    private val cloudIo: java.util.concurrent.Executor by lazy {
        java.util.concurrent.Executors.newCachedThreadPool { task -> Thread(task, "cloud-open").apply { isDaemon = true } }
    }

    override fun newCloudOpen(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.CloudOpen? = com.cairnlabs.core.backup.auto.CloudOpen.of(
        vault, deviceSync, folderHolds, com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup),
        worker = { task -> cloudIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        arriving = arriving::open,
        cache = openedFiles,
    )

    override fun openCloud(vault: UnlockedVaultV2, onReady: (com.cairnlabs.core.ui.CloudParts?) -> Unit) {
        if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) return onReady(null)
        cloudIo.execute {
            val open = runCatching { newCloudOpen(vault) }.getOrNull()
            mainHandler.post {
                onReady(
                    open?.takeIf { !vault.isLocked }?.let {
                        com.cairnlabs.core.ui.CloudParts(vault, it, { downloads(vault) }, worker = { task -> cloudIo.execute(task) }, main = { task -> mainHandler.post(task) })
                    },
                )
            }
        }
    }

    /** Step 6: the opened photos and videos of the backup that stay on this phone, sealed. */
    private val openedFiles = com.cairnlabs.core.backup.set.OpenedFiles(files)

    /** Step 2, part C: what is on its way here from the backup, in the vault's own folder. */
    private val arriving = com.cairnlabs.core.backup.set.ArrivingFiles(files)

    /** Step 2, part C: a round of [com.cairnlabs.core.backup.auto.DownloadQueue] can take hours, so on a thread of its own. */
    private val downloadIo: java.util.concurrent.Executor by lazy { backgroundThread("cloud-queue") }

    /** The open vault, with its queue; gone at a lock. Main thread only. */
    private var downloading by androidx.compose.runtime.mutableStateOf<Pair<UnlockedVaultV2, com.cairnlabs.core.backup.auto.DownloadQueue>?>(null)

    override fun downloads(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.DownloadQueue? = downloading?.takeIf { it.first === vault }?.second

    /** Main thread, once the opening is done: the queue goes on where it was, with the notes that only the backup has first. Nothing while the switch is off, or for a decoy. */
    private fun goOnDownloading(vault: UnlockedVaultV2, notesAway: Set<String>) {
        if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) return
        downloadIo.execute {
            val queue = com.cairnlabs.core.backup.auto.DownloadQueue.of(
                vault, deviceSync, com.cairnlabs.core.backup.set.BackupSetStore(noBackup), arriving, com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup),
                worker = { task -> downloadIo.execute(task) },
                main = { task -> mainHandler.post { task(); lock.manager.vault?.let(::watchWifiIfOwed) } },
                later = { ms, task -> mainHandler.postDelayed(task, ms) },
                changed = { syncChanged?.invoke() },
            ) ?: return@execute
            mainHandler.post {
                if (vault.isLocked) return@post
                downloading = vault to queue
                queue.opened(notesAway)
            }
        }
    }

    /** P35.18: listens for Wi-Fi only while a sync is owed and the vault is open. */
    private val wifiWatch = com.cairnlabs.core.backup.auto.WifiWatch(appContext) { syncIfOwed() }

    /** Main thread, after every sync: a sync left out or stopped for want of Wi-Fi goes when Wi-Fi is back. */
    private fun watchWifiIfOwed(vault: UnlockedVaultV2) {
        val queued = downloading?.second?.state == com.cairnlabs.core.backup.auto.DownloadState.WaitsForWifi
        if ((deviceSync.waiting || queued) && !vault.isLocked) wifiWatch.start() else wifiWatch.stop()
    }

    /** P36.18: syncs in a row that left something and put nothing on Drive. Main thread only. */
    private var syncTries = 0

    private val syncAgain = Runnable {
        val vault = lock.manager.vault?.takeIf { !it.isLocked } ?: return@Runnable
        // "Back up now" may have done it meanwhile.
        driveIo.execute { if (deviceSync.owesRetry) syncNow(vault, automatic = true) }
    }

    /** Main thread, after every sync: one that was cut off, or left photos waiting, goes again while the vault stays open. */
    private fun syncAgainIfOwed(vault: UnlockedVaultV2) {
        mainHandler.removeCallbacks(syncAgain)
        if (vault.isLocked || !deviceSync.owesRetry) {
            syncTries = 0
            return
        }
        if (deviceSync.gotOn) syncTries = 0
        mainHandler.postDelayed(syncAgain, deviceSync.retryAfter(syncTries++))
    }

    private val owedQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * P35.18: the owed sync, if the network allows it now. Only a change of the network or of "Use mobile data" calls this,
     * never a sync or a backup job, so nothing goes round. Any thread.
     */
    private fun syncIfOwed() {
        mainHandler.post {
            val vault = lock.manager.vault
            downloading?.second?.wake()
            if (vault == null || vault.isLocked || !owedQueued.compareAndSet(false, true)) return@post
            driveIo.execute {
                owedQueued.set(false)
                if (deviceSync.waiting) syncNow(vault, automatic = true) { deviceSync.catchUp(vault) }
            }
        }
    }

    /** P35.10: Drive syncs only, below the app's own work, so a slow upload never holds up `vault-io`. */
    private val driveIo: java.util.concurrent.Executor = backgroundThread("drive-sync")

    /** Step 1c: a look at the backup folder, which can take seconds, so never on [vaultIo]. */
    private val folderIo: java.util.concurrent.Executor by lazy { backgroundThread("folder-look") }

    /** P35.26: the smaller copies made ahead, beside a sync and not behind it: a photo added during a long one is ready for the lock too. */
    private val copiesIo: java.util.concurrent.Executor = backgroundThread("drive-copies")

    /** P36.18: what "Photo quality on Drive" makes to compare; seconds each, and on `vault-io` the page's own thumbnails would wait behind them. */
    private val qualityIo: java.util.concurrent.Executor = backgroundThread("photo-quality")

    private fun backgroundThread(name: String): java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, name).apply { isDaemon = true }
    }

    /**
     * One sync on [driveIo]; then the screens read the index again if another phone's changes came in. Never throws.
     * Owner 2026-12-24: one the app starts by itself ([automatic]) waits while the battery is low and the phone is not
     * charging, or battery saver is on, and runs once it is plugged in or the battery is okay again; one the owner's own
     * step asked for runs at once.
     */
    private fun syncNow(
        vault: UnlockedVaultV2,
        automatic: Boolean = false,
        sync: () -> com.cairnlabs.core.engine.v2.VaultSyncOutcome? = { deviceSync.run(vault) },
    ) {
        if (automatic && batteryLow()) {
            sayWhetherOtherPhoneStays(vault)
            mainHandler.post { syncWhenCharged(vault) }
            return
        }
        // §27.7: the first sync of an unlock can come before the reading loop is made.
        vault.knowSmartModels(smartModels.associate { it.kind to it.modelId })
        val before = runCatching { vault.manifest.generation }.getOrNull()
        val outcome = runCatching(sync).getOrNull()
        val changed = when (outcome) {
            is com.cairnlabs.core.engine.v2.VaultSyncOutcome.Synced -> outcome.changed || outcome.received > 0
            // P35.18: stopped on the way, it may have merged already, and the next sync finds nothing new to tell.
            null -> runCatching { vault.manifest.generation }.getOrNull() != before
            else -> false
        }
        val stays = runCatching { deviceSync.otherPhoneStays(vault) }.getOrDefault(false)
        mainHandler.post {
            if (!vault.isLocked) otherPhoneStays = stays
            if (changed && !vault.isLocked) syncChanged?.invoke()
            watchWifiIfOwed(vault)
            syncAgainIfOwed(vault)
            // P35.26: it let go of the outbox; what changed while it ran needs a new one.
            prepareCopiesSoon()
        }
    }

    /** §26.12: a sync that waits for a charger holds back no warning: this needs no network. On the Drive sync thread. */
    private fun sayWhetherOtherPhoneStays(vault: UnlockedVaultV2) {
        val owed = runCatching { deviceSync.otherPhoneStays(vault) }.getOrDefault(false)
        mainHandler.post { if (!vault.isLocked) otherPhoneStays = owed }
    }

    /**
     * P35.23: a few seconds after the last change, a new photo's High quality or Saver copy is made, so that it is ready when
     * the vault locks; P35.26: then what waits for Drive is sealed and a job queued, as the lock will, in case the app is
     * killed before that. Never while the camera or a video is open: then it is asked again. Main thread.
     */
    private val prepareCopies = Runnable {
        sealAskedAt = 0
        val vault = lock.manager.vault?.takeIf { !it.isLocked } ?: return@Runnable
        // Owner 2026-12-24: Drive copies are not made on a low battery; they are made when it is charged (or at the lock's job).
        if (batteryLow()) return@Runnable syncWhenCharged(vault)
        if (openDevices.anyOpen) return@Runnable prepareCopiesSoon()
        copiesIo.execute {
            val made = runCatching { deviceSync.prepareCopies(vault) { !openDevices.anyOpen } }.getOrDefault(0)
            // A few at a time; broken off for the camera: the rest later.
            if (made > 0 || openDevices.anyOpen) mainHandler.post { prepareCopiesSoon(if (made > 0) 0 else 3_000) }
            else vaultIo.execute { sealWhileOpen(vault) }
        }
    }

    /** P35.26, on `vault-io`, so never beside an erase, Drive turned off, or the lock's own seal, which comes behind it. Never throws. */
    private fun sealWhileOpen(vault: UnlockedVaultV2) {
        // Nothing is sealed for a set this phone has not joined yet: its first copy can run for hours.
        if (vault.isLocked || vault.manifest.sync == null) return
        if (com.cairnlabs.core.backup.auto.DriveTurn.running) {
            // A run is ending that may have sent the last outbox: asked again once that is known.
            mainHandler.post { prepareCopiesSoon() }
            return
        }
        val states = com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup)
        // Step 2: and now and then the next snapshot, behind it.
        val waiting = runCatching { com.cairnlabs.core.backup.auto.sealWhileOpen(backupSets, vault, states) }.getOrDefault(false)
        if (waiting) com.cairnlabs.core.backup.auto.AndroidAutoBackup.queueWhileOpen(appContext)
    }

    /** P35.26: when the first change came that [prepareCopies] has not seen yet; 0 for none. Main thread only. */
    private var sealAskedAt = 0L

    private fun prepareCopiesSoon(afterMs: Long = com.cairnlabs.core.backup.auto.SEAL_AFTER_MS) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (sealAskedAt == 0L) sealAskedAt = now
        mainHandler.removeCallbacks(prepareCopies)
        mainHandler.postDelayed(prepareCopies, com.cairnlabs.core.backup.auto.sealDelay(sealAskedAt, now, afterMs))
    }

    /** Makes the open vault's screens read the index again after any sync. Main thread only; gone at a lock. */
    private var syncChanged: (() -> Unit)? = null

    /** P34.7: what the last Drive sync saw, for the Backup page; gone at a lock (another area may be opened next). Main thread only. */
    private var syncView by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.backup.auto.DriveSyncView?>(null)

    override val driveSyncView: com.cairnlabs.core.backup.auto.DriveSyncView? get() = syncView

    /** Main thread only; gone at a lock, as [syncView] is. */
    override var otherPhoneStays by androidx.compose.runtime.mutableStateOf(false)
        private set

    override fun removeSyncDevice(vault: UnlockedVaultV2, device: com.cairnlabs.core.sync.DeviceView, onDone: (Boolean) -> Unit) {
        driveIo.execute {
            val ok = runCatching { deviceSync.removeDevice(vault, device.id, device.merged) }.isSuccess
            mainHandler.post {
                if (ok && !vault.isLocked) syncView = syncView?.withRemoved(device.id)
                watchWifiIfOwed(vault)
                onDone(ok)
            }
        }
    }

    override fun decideHeldDeletes(vault: UnlockedVaultV2, keep: Boolean, asked: Int, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val left = runCatching { deviceSync.decideHeld(vault, keep, asked) }.getOrNull()
            val ok = left != null
            mainHandler.post {
                // P35.18: answered, also when the sync after it waits for Wi-Fi. More came in since: the page asks again, with the new number.
                if (left != null && !vault.isLocked) syncView = syncView?.withHeld(left)
                onDone(ok)
            }
            // Step 2: the answer goes with the next job, and this phone's `seen` behind it, which waited for it (§26.9).
            if (ok) if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) mainHandler.post { prepareCopiesSoon() } else driveIo.execute { syncNow(vault) }
        }
    }

    override fun countHeldDeletes(vault: UnlockedVaultV2, onDone: (com.cairnlabs.core.sync.HeldDeletes) -> Unit) {
        vaultIo.execute {
            val now = runCatching { deviceSync.heldNow(vault) }.getOrNull()
            mainHandler.post {
                if (now != null && !vault.isLocked) syncView = syncView?.withHeld(now.counts)
                onDone(now ?: com.cairnlabs.core.sync.HeldDeletes.NONE)
            }
        }
    }

    override fun deleteHeld(vault: UnlockedVaultV2, seen: com.cairnlabs.core.sync.HeldDeletes, onDone: (com.cairnlabs.core.sync.HeldDeletes?) -> Unit) {
        vaultIo.execute {
            val end = runCatching { deviceSync.deleteHeld(vault, seen) }
            mainHandler.post {
                if (end.isSuccess && !vault.isLocked) syncView = syncView?.withHeld(end.getOrNull()?.counts ?: com.cairnlabs.core.sync.HeldCounts())
                onDone(end.getOrNull())
            }
            val ok = end.isSuccess && end.getOrNull() == null
            if (ok) if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) mainHandler.post { prepareCopiesSoon() } else driveIo.execute { syncNow(vault) }
        }
    }

    override fun dismissRevokedNotice(vault: UnlockedVaultV2) {
        syncView = syncView?.copy(revoked = false)
        vaultIo.execute { runCatching { deviceSync.dismissTakenOver(vault) } }
    }

    /** P36.18, §26.10: only a still photo with nothing see-through in it becomes a copy; any other is refused, and goes as it is. */
    private val driveJpegs = object : com.cairnlabs.core.engine.v2.PhotoJpegMaker {
        override fun jpeg(
            vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, crop: com.cairnlabs.core.edit.NormRect, longEdge: Int?, jpegQuality: Int,
        ) = com.cairnlabs.core.edit.AndroidPhotoRenderer.driveCopy(vault, item, crop, longEdge, jpegQuality)

        // §26.10.1: Saver copies as AVIF, when the set allows it.
        override fun avif(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, longEdge: Int?, avifQuality: Int) =
            com.cairnlabs.core.edit.AndroidPhotoRenderer.renderAvif(vault, item, longEdge, avifQuality)
    }

    override fun photoAtQuality(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        quality: com.cairnlabs.core.quality.PhotoQuality,
        onDone: (com.cairnlabs.core.edit.EditedPhoto?) -> Unit,
    ) {
        qualityIo.execute {
            // Never two whole photos in memory at once: it takes turns with the copies made for Drive.
            val made = vault.driveCopyGuard.exclusive { com.cairnlabs.core.quality.atQuality(driveJpegs, vault, item, quality) }
            mainHandler.post {
                if (vault.isLocked) made?.let { com.cairnlabs.core.crypto.VaultCrypto.wipe(it.jpeg) }
                onDone(made.takeIf { !vault.isLocked })
            }
        }
    }

    /** P36.18: the pictures [showJpeg] gave that are not closed yet; a lock erases them. Main thread only. */
    private val shownJpegs = mutableSetOf<android.graphics.Bitmap>()

    override fun showJpeg(
        vault: UnlockedVaultV2,
        jpeg: ByteArray,
        onDone: (com.cairnlabs.core.engine.ThumbnailLease<androidx.compose.ui.graphics.ImageBitmap>?) -> Unit,
    ) {
        val screen = appContext.resources.displayMetrics
        val longEdge = com.cairnlabs.core.viewer.AndroidPhotos.longEdgeFor(screen.widthPixels, screen.heightPixels)
        vaultIo.execute {
            // An OutOfMemoryError too: the page then says that it cannot show it.
            val bitmap = if (vault.isLocked) null else runCatching { com.cairnlabs.core.viewer.AndroidPhotos.decodeBytes(jpeg, longEdge) }.getOrNull()
            mainHandler.post {
                if (bitmap == null || vault.isLocked) {
                    bitmap?.let(com.cairnlabs.core.media.AndroidThumbnails::erase)
                    onDone(null)
                    return@post
                }
                shownJpegs += bitmap
                onDone(object : com.cairnlabs.core.engine.ThumbnailLease<androidx.compose.ui.graphics.ImageBitmap> {
                    override val value = bitmap.asImageBitmap()
                    override fun close() {
                        if (shownJpegs.remove(bitmap)) com.cairnlabs.core.media.AndroidThumbnails.erase(bitmap)
                    }
                })
            }
        }
    }

    override fun syncDrive(vault: UnlockedVaultV2, onChanged: () -> Unit) {
        // Through `vault-io` first: the unlock's sweeps, queued before this, are done when it starts.
        syncChanged = onChanged
        // P35.23: called under the vault's change lock, so it only posts.
        vault.onChangeToSend = { mainHandler.post { prepareCopiesSoon() } }
        // Also what an earlier session left without its copy, when no sync may run now.
        prepareCopiesSoon()
        vaultIo.execute {
            val waiting = runCatching { deviceSync.viewAtUnlock(vault) }.getOrNull()
            if (waiting != null) mainHandler.post { if (!vault.isLocked && syncView == null) syncView = waiting }
            driveIo.execute { if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) openFromLists(vault) else syncNow(vault, automatic = true) }
        }
    }

    /** Step 2, part B: the sweep of the timers after the unlock, which waits for the opening's merge. Main thread to set, once an unlock; the opening takes it. */
    private val sweepAtOpening = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)

    /**
     * Step 2, part B, on [driveIo]: the opening, without a request ([com.cairnlabs.core.backup.auto.DeviceSync.openFromLists]). Then the screens
     * read the index again if it moved, and what is new for Drive is made ready and sealed, as after any change. Never throws.
     */
    private fun openFromLists(vault: UnlockedVaultV2) {
        val sweep = sweepAtOpening.getAndSet(null)
        // Step 6: before the merge and the sweep below, which delete.
        com.cairnlabs.core.backup.auto.CloudOpen.useCache(vault, deviceSync, com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup), openedFiles)
        val opening = runCatching { deviceSync.openFromLists(vault) { sweep?.invoke() } }.getOrNull()
        mainHandler.post {
            if (opening?.changed == true && !vault.isLocked) syncChanged?.invoke()
            prepareCopiesSoon()
            goOnDownloading(vault, opening?.notesAway.orEmpty())
        }
        // The one place where an opening goes on with a sync that needs the network: this phone has no finished place in the set, or a job could not
        // send what it was given. Cut off, it goes again while the vault is open ([syncAgainIfOwed], [watchWifiIfOwed]). Every other sync is the owner's tap.
        if (opening?.fullSync != null) syncNow(vault, automatic = true)
    }

    /** P18.9: on `vault-io`, queued behind [afterFoldIn]'s task; a lock part-way only stops it (the index is committed first). */
    override fun sweepTimers(vault: UnlockedVaultV2, timers: com.cairnlabs.core.gallery.TimerActions?, minute: Boolean, onDone: (Int?) -> Unit) {
        if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS && !minute) {
            // Step 2, part B: the one after the unlock comes behind the merge of the locked lists; [syncDrive], called right after this, begins that.
            vault.waitForLists()
            sweepAtOpening.set {
                val swept = com.cairnlabs.core.gallery.Timers.sweepFor(vault, System.currentTimeMillis(), timers, minute = false)
                mainHandler.post { onDone(swept) }
            }
            return
        }
        vaultIo.execute {
            val swept = com.cairnlabs.core.gallery.Timers.sweepFor(vault, System.currentTimeMillis(), timers, minute)
            // Always answered, even with 0: the caller queues no second sweep while one is waiting (review M7).
            mainHandler.post { onDone(swept) }
        }
    }

    override fun newTimerActions(vault: UnlockedVaultV2) =
        com.cairnlabs.core.gallery.TimerActions(
            vault = vault,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            now = System::currentTimeMillis,
            zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
        )

    /** The locked inbox's writer (P17.3): reads only `vault.hdr` and `inbox.pub`. */
    private val inboxWriter = com.cairnlabs.core.engine.v2.InboxWriterV2(files)

    /**
     * Set by `Main` while it exists: the Activity, whose lifecycle the intruder photo's camera follows (P17.4: it runs only while it is STARTED),
     * the unlock screen's. Main thread to set; read from any thread.
     */
    @Volatile
    var lifecycleOwner: androidx.lifecycle.LifecycleOwner? = null

    /** Whether a guess or the fingerprint prompt waits on `vault-io`: long jobs (an intruder photo's seal) let it go first (P17.4 fix round I2). */
    private val unlockTraffic = com.cairnlabs.core.unlock.UnlockTraffic()

    /**
     * "Photo after wrong tries" (P17.4, plan E3): the front camera's one photo into the inbox, started after a counted
     * wrong guess. The camera is [com.cairnlabs.core.camera.IntruderCamera]; the trigger keeps one in flight at most, reads
     * `inbox.pub` once when the photo starts (the seal key, fix round I1) and drops the photo when a vault opens
     * ([vaultReady]). The seal is queued on `vault-io`, never a second writer, and yields to a waiting guess (I2).
     */
    private val intruderTrigger by lazy {
        val camera = com.cairnlabs.core.camera.IntruderCamera(
            context = appContext,
            writer = inboxWriter,
            sealer = com.cairnlabs.core.intruder.IntruderPhotoSealer(
                com.cairnlabs.core.camera.InboxSavers(
                    describePhoto = { jpeg ->
                        val made = com.cairnlabs.core.media.AndroidThumbnails.imageFromBytes(jpeg)
                        com.cairnlabs.core.camera.PhotoFacts(made.jpeg, made.details.width, made.details.height)
                    },
                    temp = files,
                    describeVideo = { null },
                    now = System::currentTimeMillis,
                ),
                inboxWriter,
            ),
            jobs = com.cairnlabs.core.intruder.YieldingJobs({ task -> vaultIo.execute(task) }, unlockTraffic),
            lifecycleOwner = { lifecycleOwner },
            vaultOpen = { lock.manager.isUnlocked },
            sounds = sounds,
            freeBytes = { runCatching { files.usableSpace() }.getOrNull() },
        )
        com.cairnlabs.core.intruder.IntruderPhotoTrigger(
            canShoot = camera::canShoot,
            sealKey = camera::sealKey,
            shoot = camera::shoot,
            now = System::currentTimeMillis,
        )
    }

    /** The Camera permission is granted now (P17.4): Settings reads it, so it can say no photo is taken without it. */
    override fun cameraAllowed(): Boolean = cameraPermission.granted()

    /** Asks for the Camera permission from Settings, under rule 5's camera grace (P17.4); never from the unlock screen. */
    override fun askCameraPermission(onAsked: () -> Unit) {
        if (cameraPermission.granted()) return onAsked()
        cameraPermission.request { onAsked() }
    }

    /** Set by `Main` while it exists: puts the vault's task behind the app that shared (P17.3). Main thread. */
    var leaveShare: (() -> Unit)? = null

    /**
     * P17.3: a share while locked, sealed into the inbox through the file import's own pipeline (`source` 4), on
     * `vault-io` like every vault disk operation, so it never overlaps an unlock's fold-in.
     */
    override val lockedShare: com.cairnlabs.core.imports.LockedShareModel = com.cairnlabs.core.imports.LockedShareModel(
        incoming = incoming,
        // Fix round: the free space where the vault is (review M3) and Stop within an item (M4).
        saveOne = { handle ->
            fileImporter.saveLocked(inboxWriter, handle, freeBytes = { runCatching { files.usableSpace() }.getOrNull() }, stop = { lockedShare.stopping })
        },
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        leave = { leaveShare?.invoke() },
    )

    /** Set by `Main` while it exists: starts the share sheet (P9.1). Main thread. */
    var launchShare: ((android.content.Intent) -> Unit)? = null

    private val shareLauncher by lazy {
        com.cairnlabs.core.share.AndroidShareLauncher(
            appContext,
            start = { launchShare },
            beginGrace = { kind ->
                // Rule 5: the share sheet, or another app opening a file (P16.5), may cover the app
                // for at most 60 s without locking it.
                val grace = lock.beginGrace(kind)
                ({ grace.release() })
            },
            schedule = { delayMs, task ->
                val runnable = Runnable { task() }
                mainHandler.postDelayed(runnable, delayMs)
                ({ mainHandler.removeCallbacks(runnable) })
            },
        )
    }

    /** The newest open-in-app model, told about every lock (P16.5). Main thread. */
    private var openInApp: com.cairnlabs.core.share.OpenInAppModel? = null

    override fun newOpenInApp(vault: UnlockedVaultV2) =
        com.cairnlabs.core.share.OpenInAppModel(
            vault = vault,
            files = files,
            launcher = shareLauncher,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
        ).also { openInApp = it }

    /** `Main`'s result: the share sheet came back. Main thread. */
    fun onShareResult() = shareLauncher.onResult()

    override fun newPhotoEdit(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        width: Float,
        height: Float,
        onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit,
    ) = com.cairnlabs.core.edit.PhotoEditModel(
        vault = vault,
        item = item,
        orientedWidth = width,
        orientedHeight = height,
        renderer = com.cairnlabs.core.edit.AndroidPhotoRenderer,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        now = System::currentTimeMillis,
        onSaved = onSaved,
        allowance = itemAllowance(vault),
    )

    override fun newFingerprintCheck(vault: UnlockedVaultV2) = com.cairnlabs.core.fingerprint.FingerprintModel(
        vault = vault,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        copier = { text -> com.cairnlabs.core.fingerprint.SensitiveClip.copy(appContext, text) },
        holdIdle = {
            val hold = lock.holdIdle()
            ({ hold.release() })
        },
    )

    override fun pictureOf(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        onLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit,
    ): () -> Unit {
        // Both caches are the vault's own, so a lock erases what they hold. The page is about as wide as the screen.
        val photos = com.cairnlabs.core.viewer.AndroidPhotos(vault, appContext.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }.coerceAtLeast(1))
        val thumbnails = com.cairnlabs.core.gallery.AndroidThumbnailSource(vault)
        var gone = false
        var lease: com.cairnlabs.core.engine.ThumbnailLease<androidx.compose.ui.graphics.ImageBitmap>? = null
        vaultIo.execute {
            val shown = runCatching {
                val photo = if (item.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO) photos.load(item) else null
                (photo as? com.cairnlabs.core.viewer.PhotoResult.Shown)?.lease ?: thumbnails.lease(item.id)
            }.getOrNull()
            mainHandler.post {
                if (gone) {
                    vaultIo.execute { runCatching { shown?.close() } }
                } else {
                    lease = shown
                    onLoaded(shown?.value)
                }
            }
        }
        return {
            gone = true
            val held = lease
            lease = null
            vaultIo.execute {
                runCatching { held?.close() }
                runCatching { photos.close() }
                runCatching { thumbnails.close() }
            }
        }
    }

    override fun newRecentlyDeleted(vault: UnlockedVaultV2) =
        com.cairnlabs.core.gallery.RecentlyDeletedModel(
            vault = vault,
            thumbnails = com.cairnlabs.core.gallery.AndroidThumbnailSource(vault),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            now = System::currentTimeMillis,
        )

    override fun newSimilarPhotos(vault: UnlockedVaultV2): com.cairnlabs.core.storage.SimilarPhotosModel<androidx.compose.ui.graphics.ImageBitmap> {
        // One thumbnail source for the tiles and for brightness; the model closes it with the page.
        val thumbnails = com.cairnlabs.core.gallery.AndroidThumbnailSource(vault)
        return com.cairnlabs.core.storage.SimilarPhotosModel(
            vault = vault,
            luma = { item -> thumbnailLuma(thumbnails, item) },
            thumbnails = thumbnails,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            now = System::currentTimeMillis,
        )
    }

    /** A thumbnail as brightness, one byte a pixel (SimilarPhotos.kt); null when it has none that opens. Worker thread. */
    private fun thumbnailLuma(
        thumbnails: com.cairnlabs.core.gallery.AndroidThumbnailSource,
        item: com.cairnlabs.core.format.v2.ItemV2,
    ): com.cairnlabs.core.storage.LumaPicture? {
        val lease = runCatching { thumbnails.lease(item.id) }.getOrNull() ?: return null
        return lease.use {
            val b = it.value.asAndroidBitmap()
            val px = IntArray(b.width * b.height)
            try {
                b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                val luma = ByteArray(px.size) { i -> com.cairnlabs.core.scan.ScanFilters.lum(px[i]).toByte() }
                com.cairnlabs.core.storage.LumaPicture(b.width, b.height, luma)
            } catch (_: Exception) {
                null
            } finally {
                px.fill(0)
            }
        }
    }

    override fun newStorage(vault: UnlockedVaultV2) =
        com.cairnlabs.core.storage.StorageModel(
            vault = vault,
            files = files,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            now = System::currentTimeMillis,
        )

    override fun newUnlockHistory(vault: UnlockedVaultV2) =
        com.cairnlabs.core.history.UnlockHistoryModel(
            vault = vault,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            // P17.4: the intruder photo's thumbnail beside the try that took it.
            thumbnails = com.cairnlabs.core.gallery.AndroidThumbnailSource(vault),
        )

    override fun setKeepScreenOn(on: Boolean) {
        whileSaving.screen(on)
    }

    override fun setKeepUpright(on: Boolean) {
        keepUpright?.invoke(on)
    }

    override fun newShare(vault: UnlockedVaultV2) =
        com.cairnlabs.core.share.ShareModel(
            vault = vault,
            files = files,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            launcher = shareLauncher,
            reencode = com.cairnlabs.core.share.AndroidReencode::toJpeg,
            transform = com.cairnlabs.core.edit.AndroidPhotoRenderer::shareCopy,
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
        )

    /** Set by `Main` while it exists: launches the system photo picker. Main thread. */
    var launchPicker: (() -> Unit)? = null

    private var pendingPick: ((com.cairnlabs.core.imports.PickResult) -> Unit)? = null
    private var pickGrace: com.cairnlabs.core.session.GraceToken? = null

    override fun pickMedia(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {
        val launch = launchPicker ?: return onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
        if (pendingPick != null) return
        // Rule 5: the picker may cover the app for at most 60 s without locking it.
        pickGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.PHOTO_PICKER)
        pendingPick = onResult
        try {
            launch()
        } catch (e: Exception) {
            onPicked(emptyList())
        }
    }

    /** `Main`'s picker result. Main thread. */
    fun onPicked(items: List<Any>) {
        pickGrace?.release()
        pickGrace = null
        val callback = pendingPick ?: return
        pendingPick = null
        callback(
            when {
                !lock.manager.isUnlocked -> com.cairnlabs.core.imports.PickResult.Locked
                items.isEmpty() -> com.cairnlabs.core.imports.PickResult.Cancelled
                else -> com.cairnlabs.core.imports.PickResult.Picked(items)
            },
        )
    }

    private val importer = com.cairnlabs.core.imports.AndroidMediaImporter(appContext)

    /** The open vault's free limits, and which vault they are of; weakly, so no locked vault is kept reachable. */
    private var allowanceNow: Pair<java.lang.ref.WeakReference<UnlockedVaultV2>, com.cairnlabs.core.limits.ItemAllowance>? = null

    override fun itemAllowance(vault: UnlockedVaultV2): com.cairnlabs.core.limits.ItemAllowance {
        allowanceNow?.let { (of, allowance) -> if (of.get() === vault) return allowance }
        val of = java.lang.ref.WeakReference(vault)
        val allowance = com.cairnlabs.core.limits.ItemAllowance(pro.model.gate) { of.get()?.takeIf { !it.isLocked }?.items.orEmpty() }
        allowanceNow = of to allowance
        return allowance
    }

    override fun newImport(vault: UnlockedVaultV2, onAdded: () -> Unit): com.cairnlabs.core.imports.ImportModel {
        val allowance = itemAllowance(vault)
        return com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            // Each item's place is held while it is encrypted (P11.3a review I1).
            importOne = { v, handle -> allowance.importing { allowed -> importer.importOne(v, handle, allowed) } },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            onAdded = onAdded,
        )
    }

    // ---- Automatic backup to a folder (P10.7f) ----------------------------------------

    private val autoBackup = com.cairnlabs.core.backup.auto.AndroidAutoBackup(
        context = appContext,
        // Rule 5: the folder picker is a file picker (60 s); Google's account screens get 180 s (GOOGLE_ACCOUNT).
        beginGrace = { kind -> lock.beginGrace(kind) },
        isUnlocked = { lock.manager.isUnlocked },
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        askNotifications = { askNotificationPermission() },
    )

    /** Set by `Main` while it exists: opens the system folder picker with this intent. Main thread. */
    var launchOpenTree: ((android.content.Intent) -> Unit)?
        get() = autoBackup.launchOpenTree
        set(value) {
            autoBackup.launchOpenTree = value
        }

    /** Set by `Main` while it exists: starts Google's account screen (Drive sign-in) for this intent sender. Main thread. */
    var launchIntentSender: ((android.content.IntentSender) -> Unit)?
        get() = autoBackup.launchIntentSender
        set(value) {
            autoBackup.launchIntentSender = value
        }

    /** `Main`'s result from Google's account screen: its result code and `Intent`, whatever the code (P29.1). Main thread. */
    fun onIntentSenderResult(resultCode: Int, data: android.content.Intent?) = autoBackup.onIntentSenderResult(resultCode, data)

    /** `Main`'s result from the folder picker: the folder, or null if cancelled. Main thread. */
    fun onFolderPicked(uri: android.net.Uri?) {
        val restore = pendingRestoreTree
        if (restore == null) {
            autoBackup.onTreePicked(uri)
            return
        }
        pendingRestoreTree = null
        if (uri == null) return restore(null)
        // One-off: the tree is read during the restore only, so no permission is kept (P10.7h). The facts are gathered off the main thread.
        vaultIo.execute {
            val set = com.cairnlabs.core.backup.auto.SafPickedSet.from(appContext, uri)
            mainHandler.post { restore(set) }
        }
    }

    private var pendingRestoreTree: ((com.cairnlabs.core.backup.PickedSet?) -> Unit)? = null

    /** The restore's folder picker: no vault exists yet, so no grace, and no persisted permission. Main thread. */
    private fun pickBackupFolder(onResult: (com.cairnlabs.core.backup.PickedSet?) -> Unit) {
        val launch = autoBackup.launchOpenTree ?: return onResult(null)
        if (pendingRestoreTree != null) return onResult(null)
        pendingRestoreTree = onResult
        try {
            launch(
                android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),
            )
        } catch (e: Exception) {
            onFolderPicked(null)
        }
    }

    /**
     * This area's standing with the local backup set, for [lastAutoBackupAt]: computed on `vault-io`
     * after an unlock and after the folder is turned on or off, so the main thread never verifies the
     * bundle. Weakly held: no locked vault is kept reachable from here.
     */
    private class SetStanding(vault: UnlockedVaultV2, val status: com.cairnlabs.core.backup.set.SetStatus) {
        private val ref = java.lang.ref.WeakReference(vault)
        fun isFor(vault: UnlockedVaultV2) = ref.get() === vault
    }

    @Volatile
    private var setStanding: SetStanding? = null

    /** On `vault-io`, after [BackupSets.afterUnlock] for an unlock, or after the automatic backup was turned on or off. */
    private fun refreshSetStanding(vault: UnlockedVaultV2) {
        val status = runCatching { backupSets.status(vault) }.getOrNull() ?: return
        if (vault.isLocked) return
        setStanding = SetStanding(vault, status)
        // The gallery may already have read the old answer.
        mainHandler.post { gallery?.refresh() }
    }

    override fun lastAutoBackupAt(vault: UnlockedVaultV2): Long {
        val standing = setStanding
        if (standing == null || !standing.isFor(vault) || standing.status != com.cairnlabs.core.backup.set.SetStatus.OWNED) return 0L
        // A few-byte file; the bundle is not read here.
        return runCatching { com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup).read().lastSuccessAt }.getOrDefault(0L)
    }

    override fun autoBackupTrouble(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.BackupTrouble? {
        val standing = setStanding?.takeIf { it.isFor(vault) }?.status
        return runCatching {
            com.cairnlabs.core.backup.auto.autoBackupTroubleFor(
                standing,
                // A few-byte file, read only for the owner; the bundle is not read here.
                { com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup).read() },
                System.currentTimeMillis(),
            )
        }.getOrNull()
    }

    override fun newAutoBackup(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.AutoBackupModel {
        // Turning the folder on schedules and turning it off cancels: either way the standing may have changed.
        val platform = object : com.cairnlabs.core.backup.auto.AutoBackupPlatform by autoBackup {
            override fun schedule(state: com.cairnlabs.core.backup.auto.AutoBackupState) {
                autoBackup.schedule(state)
                refreshSetStanding(vault)
                // P35.18: "Use mobile data" was just turned on: the sync that waited for Wi-Fi goes now.
                if (state.driveOnMobileData) syncIfOwed()
                // Step 2: or the owner signed in again, or on another account.
                else mainHandler.post { downloading?.second?.wake() }
            }

            override fun downloadAll(vault: UnlockedVaultV2) { downloads(vault)?.everything(alsoDeleted = true) }

            override fun cancel(kind: com.cairnlabs.core.backup.auto.DestinationKind) {
                if (kind == com.cairnlabs.core.backup.auto.DestinationKind.DRIVE) wifiWatch.stop()
                autoBackup.cancel(kind)
                refreshSetStanding(vault)
            }

            override fun cancelAll() {
                autoBackup.cancelAll()
                refreshSetStanding(vault)
            }

            override fun onlyPhoneInSet(account: String): Boolean = !vault.isLocked && syncView?.onlyThisPhoneOn(account) == true

            // Step 2: from the lists of the last look while they are not older than a day; else Drive is asked, beside a sync and not behind it.
            override fun askOnlyPhoneInSet(vault: UnlockedVaultV2, account: String, known: Boolean, then: (Boolean) -> Unit) {
                if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS || known) return then(known)
                syncView?.aloneOn(account, System.currentTimeMillis())?.let { return then(it) }
                cloudIo.execute {
                    val alone = deviceSync.askOnlyPhone(vault, account)
                    vaultIo.execute { runCatching { then(alone) } }
                }
            }

            override fun syncThen(vault: UnlockedVaultV2, then: () -> Unit) = driveIo.execute {
                syncNow(vault)
                vaultIo.execute { runCatching(then) }
            }

            override fun removedHere(vault: UnlockedVaultV2, account: String) = deviceSync.removedHere(vault, account)

            override fun lookForRemoved(vault: UnlockedVaultV2, account: String, then: (com.cairnlabs.core.backup.auto.RemovedLook) -> Unit) = driveIo.execute {
                val look = runCatching { deviceSync.lookForRemoved(vault, account) }.getOrDefault(com.cairnlabs.core.backup.auto.RemovedLook.UNREACHED)
                vaultIo.execute { runCatching { then(look) } }
            }

            // Step 4: the answer on the sync's own thread, in its turn. The page asks for the sync after it.
            override fun answerRemoved(vault: UnlockedVaultV2, account: String, target: com.cairnlabs.core.format.ObjectId, share: Boolean, then: (Boolean) -> Unit) = driveIo.execute {
                val ok = runCatching { deviceSync.answerRemoved(vault, account, target, share) }.getOrDefault(false)
                vaultIo.execute { runCatching { then(ok) } }
            }

            override fun leaveRemoved(vault: UnlockedVaultV2, account: String, target: com.cairnlabs.core.format.ObjectId, then: (Boolean) -> Unit) = driveIo.execute {
                val ok = runCatching { deviceSync.leaveRemoved(vault, account, target) }.getOrDefault(false)
                vaultIo.execute { runCatching { then(ok) } }
            }

            // §26.14: asked before this phone's turn at Drive ends, so on the sync's own thread; the page goes on, on the vault's worker.
            override fun beforeDriveDelete(
                vault: UnlockedVaultV2,
                mark: () -> Unit,
                then: (com.cairnlabs.core.backup.auto.DriveDeleteAnswer) -> Unit,
            ) = driveIo.execute {
                val answer = runCatching { deviceSync.beforeDelete(vault, folderHolds.stillThere(vault), mark) }.getOrDefault(com.cairnlabs.core.backup.auto.DriveDeleteAnswer.Unreached)
                // Step 2: it may have heard of other phones' items before it answered.
                if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) mainHandler.post { if (!vault.isLocked) syncChanged?.invoke() }
                vaultIo.execute { runCatching { then(answer) } }
            }

            override fun alsoOnDrive(vault: UnlockedVaultV2) = folderHolds.alsoOnDrive(vault)

            // As [newRecoveryWordsFlow]: counted as on the unlock screen, and never the fingerprint.
            override fun newSecretCheck(vault: UnlockedVaultV2) = com.cairnlabs.core.unlock.SecretCheck(
                store = VaultStoreV2(files),
                kindStore = UnlockKindStore(files),
                platform = AndroidUnlockPlatform(appContext),
                vault = vault,
                worker = { task -> vaultIo.execute(task) },
                main = { task -> mainHandler.post(task) },
                onDamaged = ::disarmWipe,
            )

            override fun filesInFolder(
                vault: UnlockedVaultV2,
                setId: com.cairnlabs.core.format.ObjectId,
                then: (Set<com.cairnlabs.core.format.ObjectId>?) -> Unit,
            ) =
                folderIo.execute { then(runCatching { folderHolds.filesThere(vault, setId) }.getOrNull()) }

            // P21.32: the backups on the account, through the same gate as the worker's (rule 3: only while Drive backup is on).
            override fun driveBackups(account: String): com.cairnlabs.core.backup.drive.DriveBackupsAccess {
                val states = com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup)
                val http = com.cairnlabs.core.backup.drive.DriveHttp(com.cairnlabs.core.backup.drive.net.UrlConnectionTransport()) { states.read().drive != null }
                return com.cairnlabs.core.backup.drive.ClientDriveBackups(
                    com.cairnlabs.core.backup.drive.DriveClient(http, autoBackup.auth.tokens(account), Thread::sleep, Math::random),
                )
            }

            // Step 7a: counting a large backup can take minutes, so never on `vault-io`.
            override fun askDriveStorage(account: String, goOn: () -> Boolean, then: (com.cairnlabs.core.backup.drive.DriveStorageAccess?) -> Unit) = cloudIo.execute {
                val states = com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup)
                val http = com.cairnlabs.core.backup.drive.DriveHttp(com.cairnlabs.core.backup.drive.net.UrlConnectionTransport()) { states.read().drive != null && goOn() }
                then(
                    com.cairnlabs.core.backup.drive.ClientDriveStorage(
                        com.cairnlabs.core.backup.drive.DriveClient(http, autoBackup.auth.tokens(account), Thread::sleep, Math::random),
                    ),
                )
            }
        }
        return com.cairnlabs.core.backup.auto.AutoBackupModel(
            vault = vault,
            sets = backupSets,
            store = com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup),
            platform = platform,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
        )
    }

    /** Set by `Main` while it exists: opens the system file picker for several files of any type (P16.5). Main thread. */
    var launchOpenFiles: ((Array<String>) -> Unit)? = null

    private var pendingFiles: ((com.cairnlabs.core.imports.PickResult) -> Unit)? = null
    private var filesGrace: com.cairnlabs.core.session.GraceToken? = null

    override fun pickFiles(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) = pick(arrayOf("*/*"), onResult)

    /** The same picker, offering sound files first; a provider may still hand back anything, which the import then refuses. */
    override fun pickAudioFiles(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) = pick(arrayOf("audio/*", "application/ogg"), onResult)

    private fun pick(types: Array<String>, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {
        val launch = launchOpenFiles ?: return onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
        if (pendingFiles != null) return
        // Rule 5: the file picker may cover the app for at most 60 s without locking it.
        filesGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.FILE_PICKER)
        pendingFiles = onResult
        try {
            launch(types)
        } catch (e: Exception) {
            onFilesPicked(emptyList())
        }
    }

    /** `Main`'s result from `ACTION_OPEN_DOCUMENT` with several files. Main thread. */
    fun onFilesPicked(items: List<Any>) {
        filesGrace?.release()
        filesGrace = null
        val callback = pendingFiles ?: return
        pendingFiles = null
        callback(
            when {
                !lock.manager.isUnlocked -> com.cairnlabs.core.imports.PickResult.Locked
                items.isEmpty() -> com.cairnlabs.core.imports.PickResult.Cancelled
                else -> com.cairnlabs.core.imports.PickResult.Picked(items)
            },
        )
    }

    private val fileImporter = com.cairnlabs.core.files.AndroidFileImporter(appContext)

    override fun newFileImport(vault: UnlockedVaultV2, onAdded: () -> Unit, source: Long): com.cairnlabs.core.imports.ImportModel {
        val allowance = itemAllowance(vault)
        return com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            importOne = { v, handle -> allowance.importing { allowed -> fileImporter.importOne(v, handle, source, allowed) } },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            onAdded = onAdded,
            fromOtherApp = source == com.cairnlabs.core.format.v2.ItemV2.SOURCE_SHARE_IN,
        )
    }

    private val audioImporter = com.cairnlabs.core.audio.AndroidAudioImporter(appContext)

    override fun newAudioImport(vault: UnlockedVaultV2, onAdded: () -> Unit) =
        com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            importOne = { v, handle -> audioImporter.importOne(v, handle) },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            onAdded = onAdded,
            soundFiles = true,
        )

    private val originals = com.cairnlabs.core.files.AndroidOriginals(appContext)

    override fun deleteOriginals(handles: List<Any>, onResult: (com.cairnlabs.core.files.OriginalsResult) -> Unit) {
        val uris = handles.filterIsInstance<android.net.Uri>()
        vaultIo.execute {
            val result = originals.delete(uris)
            mainHandler.post { onResult(result) }
        }
    }

    override fun openPdf(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2) =
        com.cairnlabs.core.files.AndroidPdfDocument.open(vault, item)

    override fun newViewer(
        vault: UnlockedVaultV2,
        items: () -> List<com.cairnlabs.core.format.v2.ItemV2>,
        start: Int,
    ): com.cairnlabs.core.viewer.ViewerModel<androidx.compose.ui.graphics.ImageBitmap> {
        val screen = appContext.resources.displayMetrics
        val photos = com.cairnlabs.core.viewer.AndroidPhotos(
            vault,
            com.cairnlabs.core.viewer.AndroidPhotos.longEdgeFor(screen.widthPixels, screen.heightPixels),
        )
        return com.cairnlabs.core.viewer.ViewerModel(
            items = items,
            startIndex = start,
            photos = photos,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDispose = { runCatching { photos.close() } },
        )
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun newVideo(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2) =
        com.cairnlabs.core.viewer.VideoModel(
            item = item,
            newEngine = { events ->
                openDevices.track(com.cairnlabs.core.viewer.ExoVideoEngine(appContext, vault, item.id, events), { it.release() }, { it.isReleased })
            },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            keepScreenOn = whileSaving::screen,
            loading = com.cairnlabs.core.viewer.LoadWatch(loaded = { vault.bytesArrived(item.id) }, later = { ms, task -> mainHandler.postDelayed(task, ms) }),
        )

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @androidx.compose.runtime.Composable
    override fun VideoSurface(model: com.cairnlabs.core.viewer.VideoModel, modifier: androidx.compose.ui.Modifier) {
        val engine = model.engine as? com.cairnlabs.core.viewer.ExoVideoEngine ?: return
        androidx.compose.runtime.key(engine) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { context ->
                    // Secure: the window's FLAG_SECURE does not reliably cover a SurfaceView's own layer.
                    android.view.SurfaceView(context).apply { if (!ScreenCapturePolicy.allowed) setSecure(true) }
                },
                modifier = modifier,
                update = { engine.attach(it) },
                onRelease = { engine.detach(it) },
            )
        }
    }

    /** Set by `Main` while it exists: shows the system prompt for one runtime permission. Main thread. */
    var requestPermission: ((String) -> Unit)? = null
    private var pendingPermission: ((Boolean) -> Unit)? = null
    private var permissionGrace: com.cairnlabs.core.session.GraceToken? = null

    /** CAMERA (P7.1) and RECORD_AUDIO (P7.3): asked in the app, under rule 5's camera grace. */
    private inner class RuntimePermission(private val name: String) : com.cairnlabs.core.camera.CameraPermission {
        override fun granted(): Boolean =
            androidx.core.content.ContextCompat.checkSelfPermission(appContext, name) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED

        override fun request(onResult: (Boolean) -> Unit) {
            val launch = requestPermission ?: return onResult(false)
            // Another prompt is still open: answer this one now rather than never.
            if (pendingPermission != null) return onResult(false)
            // Rule 5: some phones treat the system prompt as leaving the app.
            permissionGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.CAMERA)
            pendingPermission = onResult
            try {
                launch(name)
            } catch (e: Exception) {
                onPermissionResult(false)
            }
        }

        override fun openSettings() {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", appContext.packageName, null),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(intent) }
        }
    }

    private val cameraPermission = RuntimePermission(android.Manifest.permission.CAMERA)
    private val microphonePermission = RuntimePermission(android.Manifest.permission.RECORD_AUDIO)

    /** `Main`'s permission result. Main thread. */
    /**
     * POST_NOTIFICATIONS (P10.7j), so the "Backing up" notification shows on
     * Android 13+. Asked by the automatic backup page after it starts a run;
     * refused, the run goes on without the notification. No grace: rule 5
     * does not list this prompt, and it is a dialog over the app, which stays
     * started; a phone that stops the app for it locks the vault.
     */
    private fun askNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val name = android.Manifest.permission.POST_NOTIFICATIONS
        if (androidx.core.content.ContextCompat.checkSelfPermission(appContext, name) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val launch = requestPermission ?: return
        if (pendingPermission != null) return
        pendingPermission = {}
        try {
            launch(name)
        } catch (e: Exception) {
            onPermissionResult(false)
        }
    }

    /**
     * `Main` is finishing (not a rotation): a permission prompt or a camera-app request it started can never be answered
     * now. Both are settled here, so neither blocks the next one for the rest of the process (P15.4 #9, #12).
     */
    fun onActivityFinishing() {
        if (pendingPermission != null) onPermissionResult(false)
        if (phoneCameraMade) phoneCamera.onHostGone()
        // P32.3: a scan picker that can no longer answer frees the scanner's "+".
        if (pendingScanPick != null) onScanPicked(emptyList())
    }

    fun onPermissionResult(granted: Boolean) {
        permissionGrace?.release()
        permissionGrace = null
        val callback = pendingPermission ?: return
        pendingPermission = null
        callback(granted && lock.manager.isUnlocked)
    }

    // ---- Recordings (P7.3) ----------------------------------------------------

    private val noBackup = com.cairnlabs.core.io.JavaVaultFileSystem(appContext.noBackupFilesDir, com.cairnlabs.core.io.OsDirectorySync)

    private val videoSaver = com.cairnlabs.core.camera.VideoSaver(
        temp = noBackup,
        describe = { path ->
            val made = com.cairnlabs.core.media.AndroidThumbnails.videoFromFile(java.io.File(appContext.noBackupFilesDir, path))
            com.cairnlabs.core.camera.VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
        },
        now = System::currentTimeMillis,
    )

    /** Recordings started and not yet saved or given up. */
    private var recordingsInFlight = 0

    /** Held while recordings are saved after the app left (decision 3): at most 60 s, then the vault locks. */
    private var finishGrace: com.cairnlabs.core.session.GraceToken? = null

    private fun recordingSettled() {
        recordingsInFlight = (recordingsInFlight - 1).coerceAtLeast(0)
        if (recordingsInFlight == 0) {
            finishGrace?.release()
            finishGrace = null
            letSleep()
        }
    }

    /**
     * With [finishGrace]: with the screen off the phone may put the processor to sleep, and the 60 s went by without the video being saved. It is held
     * awake only while there is a video to save, and lets go by itself when the vault locks at the latest. No new permission (WorkManager's, P10.7).
     */
    private val awake by lazy {
        appContext.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "vault:save-video").apply { setReferenceCounted(false) }
    }

    private fun keepAwake() {
        runCatching { awake.acquire(com.cairnlabs.core.session.LockManager.MAX_GRACE_MS) }
    }

    private fun letSleep() {
        runCatching { if (awake.isHeld) awake.release() }
    }

    private val photoSaver = com.cairnlabs.core.camera.PhotoSaver(
        describe = { jpeg ->
            val made = com.cairnlabs.core.media.AndroidThumbnails.imageFromBytes(jpeg)
            com.cairnlabs.core.camera.PhotoFacts(made.jpeg, made.details.width, made.details.height)
        },
        now = System::currentTimeMillis,
    )

    /** The shutter's sounds (P7.2, P8.10), shared with the locked camera (P17.2). */
    private val sounds by lazy { com.cairnlabs.core.camera.ShutterSounds(appContext) }

    /** The scanner's own thread (P18.6): decoding, clean-up and the PDF run here, so a long scan never holds up the vault's I/O thread. */
    private val scannerIo: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "scanner").apply { isDaemon = true }
    }

    /** The scanner's phone side (P34.3: a class, for the app context its corner model is read from the assets with). */
    private val scanPlatform by lazy { com.cairnlabs.core.scan.AndroidScanPlatform(appContext) }

    override fun newScan(vault: UnlockedVaultV2, onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit) = com.cairnlabs.core.scan.ScanModel(
        vault = vault,
        platform = scanPlatform,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        now = System::currentTimeMillis,
        zoneOffsetMs = { at -> java.util.TimeZone.getDefault().getOffset(at) },
        onSaved = onSaved,
        allowance = itemAllowance(vault),
        // P18.6 fix round (review I2, M4): rendering and the PDF on the scanner's own thread, never the vault's; no idle lock mid-save.
        scanWorker = { task -> scannerIo.execute(task) },
        holdIdle = {
            val hold = lock.holdIdle()
            ({ hold.release() })
        },
        gallery = scanGallery,
    )

    // ---- P32.3: the scanner's "+" (photos from the gallery) ------------------------------------

    /** Set by `Main` while it exists: the system photo picker for a scan, photos only, ordered, at most the given number. */
    var launchScanPicker: ((Int) -> Unit)? = null

    private var pendingScanPick: ((com.cairnlabs.core.imports.PickResult) -> Unit)? = null
    private var scanPickGrace: com.cairnlabs.core.session.GraceToken? = null

    private val scanGallery = object : com.cairnlabs.core.scan.ScanGallery {
        override fun pick(max: Int, onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {
            val launch = launchScanPicker ?: return onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
            if (pendingScanPick != null) return onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
            // Rule 5: the photo picker may cover the app for at most 60 s without locking it.
            scanPickGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.PHOTO_PICKER)
            pendingScanPick = onResult
            try {
                launch(max)
            } catch (e: Exception) {
                onScanPicked(emptyList())
            }
        }

        override fun read(handle: Any): ByteArray? = com.cairnlabs.core.scan.ScanGalleryReader.read(appContext, handle)
    }

    /** `Main`'s result for the scanner's picker, in the order the picker gave. Main thread. */
    fun onScanPicked(items: List<Any>) {
        scanPickGrace?.release()
        scanPickGrace = null
        val callback = pendingScanPick ?: return
        pendingScanPick = null
        callback(
            when {
                !lock.manager.isUnlocked -> com.cairnlabs.core.imports.PickResult.Locked
                items.isEmpty() -> com.cairnlabs.core.imports.PickResult.Cancelled
                else -> com.cairnlabs.core.imports.PickResult.Picked(items)
            },
        )
    }

    override fun newCamera(vault: UnlockedVaultV2, onSaved: () -> Unit, scan: com.cairnlabs.core.camera.ScanTarget?) = com.cairnlabs.core.camera.CameraModel(
        permission = cameraPermission,
        hasLens = { com.cairnlabs.core.camera.CameraXEngine.hasLens(appContext, it) },
        newEngine = { lens, events ->
            val rec = java.io.File(appContext.noBackupFilesDir, com.cairnlabs.core.engine.VaultPaths.REC)
            openDevices.track(com.cairnlabs.core.camera.CameraXEngine(appContext, lens, events, rec), { it.release() }, { it.isReleased })
        },
        save = { jpeg, done ->
            // In order, on the vault's worker; a lock meanwhile loses the photo and wipes it.
            vaultIo.execute {
                val item = runCatching { photoSaver.save(vault, jpeg) }.getOrNull()
                mainHandler.post {
                    done(item?.let { com.cairnlabs.core.camera.CameraSaved.InVault(it) })
                    if (item != null) onSaved()
                }
            }
        },
        shutterSound = { sounds.play() },
        requiredShutterSound = { sounds.playRequired() },
        microphone = microphonePermission,
        saveVideo = { path, startedAt, progress, done ->
            if (path == null) {
                done(null)
                recordingSettled()
            } else {
                val savingEnded = whileSaving.begin()
                vaultIo.execute {
                    val item = runCatching {
                        videoSaver.save(vault, path, startedAt) { p -> mainHandler.post { progress(p) } }
                    }.getOrNull()
                    mainHandler.post {
                        savingEnded()
                        done(item?.let { com.cairnlabs.core.camera.CameraSaved.InVault(it) })
                        if (item != null) onSaved()
                        recordingSettled()
                    }
                }
            }
        },
        recordingStarted = { recordingsInFlight++ },
        holdIdle = {
            val hold = lock.holdIdle()
            ({ hold.release() })
        },
        keepScreenOn = whileSaving::screen,
        clock = System::currentTimeMillis,
        // Spec v2 §17 (P14.7): the camera's settings are the open vault's, in its AreaSettings.
        choices = com.cairnlabs.core.settings.CameraSettingsStore.choicesIn(vault),
        onChoices = { choices ->
            vaultIo.execute { runCatching { com.cairnlabs.core.settings.CameraSettingsStore.saveIn(vault, choices) } }
        },
        schedule = { delayMs, block ->
            val run = Runnable(block)
            mainHandler.postDelayed(run, delayMs)
            ({ mainHandler.removeCallbacks(run) })
        },
        fullBrightness = { on -> fullBrightness?.invoke(on) },
        gravity = { onReading -> com.cairnlabs.core.camera.startGravity(appContext, mainHandler, onReading) },
        scan = scan,
        allowance = itemAllowance(vault),
    )

    // ---- The phone's own camera app (P8.6) -------------------------------------

    /** Set by `Main` while it exists: starts the phone's camera app for a result. Main thread. */
    var launchPhoneCamera: ((android.content.Intent) -> Unit)? = null

    private var phoneCameraMade = false

    /** Made on first use, or when a result arrives for a request this process never made. */
    private val phoneCamera by lazy {
        phoneCameraMade = true
        com.cairnlabs.core.camera.PhoneCamera(
            files = files,
            permission = cameraPermission,
            launcher = com.cairnlabs.core.camera.AndroidPhoneCameraLauncher(appContext) { launchPhoneCamera },
            beginGrace = {
                val grace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.CAMERA)
                ({ grace.release() })
            },
            openVault = { lock.manager.vault },
            save = { vault, photo -> photoSaver.savePhoneCameraPhoto(vault, photo) },
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            // P8.7, the only caller of the grace with no time limit (docs/OVERNIGHT_PLAN.md decision 1).
            beginVideoGrace = {
                val grace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.PHONE_CAMERA_VIDEO)
                ({ grace.release() })
            },
            saveVideo = { vault, path, progress -> phoneVideoSaver.savePhoneCameraVideo(vault, path, progress) },
            holdIdle = {
                val hold = lock.holdIdle()
                ({ hold.release() })
            },
            keepScreenOn = whileSaving::screen,
            lensOf = { photo -> com.cairnlabs.core.camera.AndroidPhoneCameraLauncher.lensOf(appContext, photo) },
        )
    }

    /** Stores a phone-camera video from its temp file in `<filesDir>/capture/` (P8.7). */
    private val phoneVideoSaver = com.cairnlabs.core.camera.VideoSaver(
        temp = files,
        describe = { path ->
            val made = com.cairnlabs.core.media.AndroidThumbnails.videoFromFile(java.io.File(appContext.filesDir, path))
            com.cairnlabs.core.camera.VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
        },
        now = System::currentTimeMillis,
    )

    override val systemScreenOpen: Boolean get() = lock.manager.graceHeld

    override fun takePhoneCameraPhoto(onDone: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit) =
        phoneCamera.take(onDone)

    override fun recordPhoneCameraVideo(onProgress: (Float) -> Unit, onDone: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit) =
        phoneCamera.record(onProgress, onDone)

    override fun takePhoneCameraCutShort(): Boolean {
        // F7: either sign says it, once. Both are taken, so neither says it again at a later unlock.
        val swept = phoneCameraCutShort()
        val lost = phoneCameraMade && phoneCamera.takeResultLost()
        return swept || lost
    }

    /** `Main`'s result from the phone's camera app: [ok] for `RESULT_OK`. Main thread. */
    fun onPhoneCameraResult(ok: Boolean) = phoneCamera.onResult(ok)

    /** Set by `Main` while it exists: the window at full brightness, for the front camera's screen flash. */
    var fullBrightness: ((Boolean) -> Unit)? = null

    @androidx.compose.runtime.Composable
    override fun CameraPreview(model: com.cairnlabs.core.camera.CameraModel, modifier: androidx.compose.ui.Modifier) {
        com.cairnlabs.core.camera.SecureCameraPreview(model, modifier)
    }

    /** Set by `Main` while it exists: keeps the screen on while a video plays. Main thread. */
    var keepScreenOn: ((Boolean) -> Unit)? = null

    /** Holds the idle lock and the screen while a video is saved; every page's own wish for the screen goes through it. */
    private val whileSaving = com.cairnlabs.core.session.WhileSaving(
        holdIdle = {
            val hold = lock.holdIdle()
            ({ hold.release() })
        },
        keepScreenOn = { on -> keepScreenOn?.invoke(on) },
    )

    /** Set by `Main` while it exists: keeps the window upright on a tablet or an open foldable (P36.13). Main thread. */
    var keepUpright: ((Boolean) -> Unit)? = null

    /** Set by `Main` while it exists: hides or shows the system bars. Main thread. */
    var systemBars: ((Boolean) -> Unit)? = null

    override fun setSystemBarsHidden(hidden: Boolean) {
        systemBars?.invoke(hidden)
    }

    // ---- Ember redesign (Android only; docs/android-ember-plan.md) ----

    override val emberUi: Boolean get() = true

    /**
     * Appearance lives beside `guide` and `pro` in noBackupFilesDir: it is not a secret, it stays on this phone,
     * and it is read before unlock so the lock screen already wears the chosen theme. Two lines: the theme
     * mode's name, then "reduce" when Reduce motion is on.
     */
    private val appearanceFile by lazy { java.io.File(appContext.noBackupFilesDir, "ember_appearance") }

    private fun appearanceLines(): List<String> =
        runCatching { if (appearanceFile.exists()) appearanceFile.readText().lines() else emptyList() }.getOrDefault(emptyList())

    private fun writeAppearance(mode: com.cairnlabs.core.ui.ember.ThemeMode, reduce: Boolean) {
        runCatching { appearanceFile.writeText(mode.name + "\n" + (if (reduce) "reduce" else "full")) }
    }

    override fun themeMode(): com.cairnlabs.core.ui.ember.ThemeMode {
        val name = appearanceLines().firstOrNull()?.trim()
        return com.cairnlabs.core.ui.ember.ThemeMode.entries.firstOrNull { it.name == name } ?: com.cairnlabs.core.ui.ember.ThemeMode.SYSTEM
    }

    override fun setThemeMode(mode: com.cairnlabs.core.ui.ember.ThemeMode) = writeAppearance(mode, reduceMotion())

    override fun reduceMotion(): Boolean = appearanceLines().getOrNull(1)?.trim() == "reduce"

    override fun setReduceMotion(on: Boolean) = writeAppearance(themeMode(), on)

    /** Private gallery 2b: the Photos grid's column count, one number in its own file beside `ember_appearance`. */
    private val photoGridFile by lazy { java.io.File(appContext.noBackupFilesDir, "photo_grid") }

    override fun photoGridColumns(): Int? =
        runCatching { if (photoGridFile.exists()) photoGridFile.readText().trim().toIntOrNull() else null }.getOrNull()?.takeIf { it in 1..16 }

    override fun setPhotoGridColumns(columns: Int?) {
        runCatching { if (columns == null) photoGridFile.delete() else photoGridFile.writeText(columns.toString()) }
    }

    /** Set by `Main` while it exists: dark bar icons on light screens (P8.2). Main thread. */
    var lightSystemBars: ((Boolean) -> Unit)? = null

    override fun setLightSystemBars(light: Boolean) {
        lightSystemBars?.invoke(light)
    }

    /** Set by `Main`: turns its Back callback on or off. Main thread. */
    var backEnabled: ((Boolean) -> Unit)? = null
    private var backHandler: (() -> Unit)? = null

    private var backPreview: BackPreview? = null

    override fun setBackHandler(handler: (() -> Unit)?) {
        backHandler = handler
        // A new owner of Back never inherits the last one's preview (P22.4). A gesture under way when Back changes
        // hands never reaches the old preview again, so it is told the gesture went (P22.R): else the viewer would
        // stay shrunk, its bars hidden and its swipe down off until the next Back gesture.
        backPreview?.cancelled()
        backPreview = null
        backEnabled?.invoke(handler != null)
    }

    override fun setBackPreview(preview: BackPreview?) {
        backPreview = preview
    }

    /** `Main`'s Back callback. */
    fun onBack() {
        val preview = backPreview
        backHandler?.invoke()
        preview?.committed()
    }

    /** `Main`'s predictive Back callbacks (Android 14 and later), for the owner's preview, if it has one. */
    fun onBackStarted(edge: BackEdge) {
        backPreview?.started(edge)
    }

    fun onBackProgressed(fraction: Float) {
        backPreview?.progress(fraction)
    }

    fun onBackCancelled() {
        backPreview?.cancelled()
    }

    /** Whether a Back handler is set, for an Activity created while one is. */
    val handlesBack: Boolean get() = backHandler != null

    /** From `onTrimMemory`: drop thumbnails not on screen. */
    fun trimMemory() {
        // P22 B2: the kept cache, which is there while a Vault page is shown and no gallery is.
        gridThumbnails.trim()
    }

    override fun settings(): AppSettings = currentSettings

    override fun updateSettings(settings: AppSettings, onNotSaved: (restored: AppSettings) -> Unit) {
        // P15.3: the screens hold a copy from when they opened; the lockdown flag and the boot count are the
        // host's own and are never taken from it.
        saveSettings(
            settings.copy(lockdownPending = currentSettings.lockdownPending, lastSecretUnlockBoot = currentSettings.lastSecretUnlockBoot),
            onNotSaved,
        )
    }

    /**
     * Applies [settings] at once and writes the file on `vault-io`, in the order the calls came (main thread). A
     * write that fails puts the change back (P12.3b 2.6, [com.cairnlabs.core.settings.SettingsSaver]).
     */
    private fun saveSettings(settings: AppSettings, onNotSaved: (AppSettings) -> Unit = {}) =
        settingsSaver.save(settings, onNotSaved)

    private val settingsSaver by lazy {
        com.cairnlabs.core.settings.SettingsSaver(
            store = settingsStore,
            current = { currentSettings },
            apply = { s ->
                currentSettings = s
                lock.setIdleTimeout(s.idleTimeoutMs)
                refreshPanicSensor() // P15.6: "Lock when turned face down or shaken" on or off
            },
            io = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
        )
    }

    override fun nowMillis(): Long = System.currentTimeMillis()

    override fun proAllows(feature: com.cairnlabs.core.pro.ProFeature): Boolean = pro.model.gate.allows(feature)

    override val proPaywall: com.cairnlabs.core.pro.ProPaywall = com.cairnlabs.core.pro.ProPaywall(
        pro.model,
        main = { task -> mainHandler.post(task) },
        io = { task -> vaultIo.execute(task) },
    )

    /** Read now, for the checks that run while locked; a read that fails says Pro has not ended. */
    private fun proHasEnded(): Boolean = runCatching { pro.model.hasEnded() }.getOrDefault(false)

    override fun proDowngrade(): String? = com.cairnlabs.core.pro.ProDowngrade.apply(
        ended = proHasEnded(),
        settings = currentSettings,
        updateSettings = ::updateSettings,
        noticeSeen = { pro.model.turnedOffNoticeSeen() },
        noticeShown = { vaultIo.execute { pro.model.turnedOffNoticeShown() } },
    )

    override fun setMemories(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setMemoriesOn(on) }.isSuccess
            mainHandler.post { onDone(ok) }
        }
    }

    override fun setSmartPlace(vault: UnlockedVaultV2, place: com.cairnlabs.core.format.v2.SmartPlace, shown: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setSmartPlace(place, shown) }.isSuccess
            mainHandler.post { onDone(ok) }
        }
    }

    /**
     * The models that look at pictures on this phone. Every feature is in the list; one whose files are not downloaded
     * yet counts as off ([com.cairnlabs.core.smart.NeedsModels]) until its download is checked (Owner 2026-12-25).
     */
    private val smartModels: List<com.cairnlabs.core.smart.SmartModel> by lazy {
        // Colours first: a fraction of a second a photo, so colour search is ready long before the slower reading is.
        // Then photo search (about a tenth of a second a photo), then the slow text reading, so each search works as
        // soon as it can (Owner 2026-12-24). Speech to text last (2026-12-25): a recording takes about half its length,
        // so every photo is ready first. Faces (2026-12-25) after photo search and before text: a tenth of a second for
        // each face found, so the People page fills before the slow reading of words.
        fun needs(feature: com.cairnlabs.core.smart.SmartFeature, model: com.cairnlabs.core.smart.SmartModel) =
            com.cairnlabs.core.smart.NeedsModels(model) { modelDownloader.ready(feature) }
        listOf(
            com.cairnlabs.core.smart.colour.ColourModel({ file, side -> decodeSandbox.pixels(file, side) }),
            needs(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH, com.cairnlabs.core.smart.photo.PhotoSearchModel({ clipModels }, { file, side -> decodeSandbox.pixels(file, side) })),
            needs(com.cairnlabs.core.smart.SmartFeature.FACES, com.cairnlabs.core.smart.face.FaceModel({ com.cairnlabs.core.smart.face.AndroidFaceModels.open(appContext) }, { file, side -> decodeSandbox.pixels(file, side) })),
            needs(
                com.cairnlabs.core.smart.SmartFeature.TEXT_READING,
                com.cairnlabs.core.smart.text.TextModel(
                    com.cairnlabs.core.smart.text.TEXT_MODEL_ID,
                    { com.cairnlabs.core.smart.text.AndroidOcrModels.open(appContext) },
                    ::picturePixels,
                    ::pdfPictures,
                ),
            ),
            needs(
                com.cairnlabs.core.smart.SmartFeature.SPEECH,
                com.cairnlabs.core.smart.speech.SpeechModel(
                    { com.cairnlabs.core.smart.speech.AndroidWhisperModels.open(appContext) },
                    { com.cairnlabs.core.smart.speech.AndroidWhisperModels.vocab(appContext) },
                    { file -> com.cairnlabs.core.smart.speech.AndroidAudioPcm.open(file) },
                ),
            ),
        )
    }

    // ---- Model downloads (CLAUDE.md rule 3, third exception, decided by Owner 2026-12-25) ----

    /** Bumped on the main thread whenever a download's state changes, so the screens read [modelDownload] again. */
    private var modelTick by androidx.compose.runtime.mutableIntStateOf(0)

    /**
     * The downloads as the screens see them, changed only in [modelChanged]. The downloader's own state says ready a
     * moment earlier, on its thread: a screen that saw it would let go of Read now's hold before the reading it leads to
     * was asked for.
     */
    private val modelsShown = androidx.compose.runtime.mutableStateMapOf<com.cairnlabs.core.smart.SmartFeature, com.cairnlabs.core.smart.ModelDownload>()

    /**
     * Downloads model files one feature at a time on a thread of its own, only on the owner's word ([downloadModels]).
     * It runs while the process does, behind the lock too (it holds nothing of the vault); one cut short by the app
     * closing goes on from its part when the owner starts it again.
     */
    private val modelDownloader: com.cairnlabs.core.smart.ModelDownloader by lazy {
        val io = backgroundThread("model-download")
        com.cairnlabs.core.smart.ModelDownloader(
            com.cairnlabs.core.smart.ModelFiles.dir(appContext),
            com.cairnlabs.core.smart.ModelHttp(),
            { task -> io.execute(task) },
            onChange = { feature -> mainHandler.post { modelChanged(feature) } },
        ).also { it.sweep() }
    }

    /**
     * Main thread. A feature whose files just became ready starts reading in the open vault: asked for in the same turn as
     * its download is shown as ready, so [smartReading] takes over from it with no frame between them.
     */
    private fun modelChanged(feature: com.cairnlabs.core.smart.SmartFeature) {
        modelTick++
        modelsShown[feature] = modelDownloader.state(feature)
        if (!modelDownloader.ready(feature)) return
        val vault = lock.manager.vault ?: return
        if (vault.isLocked) return
        if (feature == com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH) smartIo.execute { loadPhotoVectors(vault) }
        // A model that would not load in this unlock gets another try with its new files.
        smartIndex?.takeIf { it.first === vault }?.second?.modelCameBack(feature.kind)
        startSmartIndex(vault)
    }

    override fun modelDownload(feature: com.cairnlabs.core.smart.SmartFeature): com.cairnlabs.core.smart.ModelDownload {
        modelTick
        return modelsShown[feature] ?: modelDownloader.state(feature)
    }

    override fun downloadModels(feature: com.cairnlabs.core.smart.SmartFeature) = modelDownloader.start(feature)

    override fun cancelModelDownload(feature: com.cairnlabs.core.smart.SmartFeature) = modelDownloader.cancel(feature)

    override val modelBytesOnPhone: Long get() {
        modelTick
        return com.cairnlabs.core.smart.SmartFeature.entries.sumOf { modelDownloader.state(it).doneBytes }
    }

    override fun removeModels(onDone: () -> Unit) {
        modelDownloader.removeAll {
            mainHandler.post {
                letGoOfClip()
                modelTick++
                onDone()
            }
        }
    }

    /**
     * Only photo search's sessions outlive the reading, for a search ([letGoOfClip]). Those of faces, text and speech are the
     * smart worker's, and closed when it goes on to the next model or ends ([com.cairnlabs.core.smart.SmartModel.rest]): the
     * item being read now is finished from the open file, and nothing of it is kept once the switch is off.
     */
    override fun removeModel(feature: com.cairnlabs.core.smart.SmartFeature, onDone: () -> Unit) {
        modelDownloader.remove(feature) {
            mainHandler.post {
                if (feature == com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH) letGoOfClip()
                modelTick++
                onDone()
            }
        }
    }

    /** Photo search's sessions on files that are deleted let go; the next use finds them gone and waits for a download. Main thread. */
    private fun letGoOfClip() {
        meaningIo.execute {
            searchHasText = false
            runCatching { clipModelsHeld?.close() }
        }
        clipTokenizerCached = null
    }

    override val freeBytes: Long? get() = runCatching { files.usableSpace() }.getOrNull()

    override val speechAvailable: Boolean get() = true

    private var speechProgressState by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    override val speechProgress: com.cairnlabs.core.smart.SmartProgress? get() = speechProgressState

    override fun setSpeech(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setSpeechOn(on) }.isSuccess
            mainHandler.post {
                if (ok && !on) {
                    speechProgressState = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    smartIo.execute { loadTranscriptWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun transcript(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (com.cairnlabs.core.smart.speech.TranscriptShown?) -> Unit) {
        vaultIo.execute {
            // Strings are made only while the vault is open: load checks again before it decodes any.
            val shown = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.speech.TranscriptText.load(vault, item, System.currentTimeMillis()) }.getOrNull()
            mainHandler.post { onDone(if (vault.isLocked) null else shown) }
        }
    }

    /** What was said in the open area's recordings, for search; filled like [pictureWords], wiped at the lock. */
    private val transcriptWords = com.cairnlabs.core.smart.speech.TranscriptWords()

    /** Reads the transcript shards again into [transcriptWords]. Smart worker. */
    private fun loadTranscriptWords(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS, com.cairnlabs.core.smart.speech.SPEECH_MODEL_ID, System.currentTimeMillis())
        }.getOrNull() ?: return
        try {
            transcriptWords.load(entries)
            // Locked or turned off while they were read: then nothing stays.
            if (vault.isLocked || !vault.speechOn) transcriptWords.wipe()
            publishOtherWords(vault)
        } finally {
            entries.values.forEach(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
    }

    /**
     * Search's other words: colours, what was said and people's names; none once [vault] locked. Each loader wipes its own
     * then, on its own worker, so a late one never wipes what the next vault loaded. Smart or faces worker.
     */
    private fun publishOtherWords(vault: UnlockedVaultV2) {
        com.cairnlabs.core.find.ItemSearch.otherWords = if (vault.isLocked) emptyList() else listOf(colourWords, transcriptWords, peopleWords)
    }

    /**
     * The feature of [kind] went off, or its results were deleted (review fix 2026-12-26): what it holds in memory goes now,
     * not when the smart worker is free (it can be reading a long recording), and an open search lets go of what it found.
     * No wipe here waits for more than a lookup. Main thread.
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
        gallery?.refresh()
    }

    // ---- Faces (Owner 2026-12-25: AuraFace and YuNet, built in; faces and names in every backup) ----

    override val facesAvailable: Boolean get() = true

    private var facesProgressState by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    override val facesProgress: com.cairnlabs.core.smart.SmartProgress? get() = facesProgressState

    /** The open area's faces, for the People page and search by name; wiped at the lock. */
    private val faceIndex = com.cairnlabs.core.smart.face.FaceIndex()

    /** The names of the people in the open area's photos, for search; wiped at the lock. */
    private val peopleWords = com.cairnlabs.core.smart.face.PeopleWords()

    /**
     * Face crops the People page holds; their pixels are cleared when it lets go of them and at the lock. Cleared, not
     * recycled: a page leaving may still be drawn once as a picture, and a recycled bitmap would end the app. Main thread.
     */
    private val faceCrops = HashSet<android.graphics.Bitmap>()

    /**
     * Everything on [faceIndex] and [peopleWords] but their wipes, one at a time in the order asked: loading, grouping, who
     * is who, and the People page's pictures. Its own thread (review fix 2026-12-26), since the smart worker can be busy for
     * minutes with one recording, and "Who is this?" must not wait for it. What a task of a locked vault left is wiped
     * before a task of the next one runs.
     */
    private val facesIo: java.util.concurrent.Executor by lazy { backgroundThread("smart-faces") }

    /** Reads the face shards again into [faceIndex], and the names for search when someone is named. Faces worker. */
    private fun loadFaces(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_FACES, com.cairnlabs.core.smart.face.FACE_MODEL_ID, System.currentTimeMillis())
        }.getOrNull() ?: return
        try {
            faceIndex.load(entries)
        } finally {
            entries.values.forEach(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
        loadPeopleWords(vault)
    }

    /**
     * True while face reading has photos left in this run, set on the smart worker: grouping then waits for the end of
     * reading or the People page (review fix 2026-12-25), so it never competes with reading.
     */
    @Volatile
    private var facesReading = false

    /** Each person in [vault]'s photos, with what the owner corrected (§27.9): [kept], the vault's people. Faces worker. */
    private fun shownPeople(vault: UnlockedVaultV2, fresh: Boolean, kept: List<com.cairnlabs.core.format.v2.SmartPerson> = vault.smartPeople): List<com.cairnlabs.core.smart.face.PersonShown> {
        val here = vault.shownItems(System.currentTimeMillis())
        return faceIndex.people(kept, fresh) { it in here }
    }

    /**
     * [shown], worked out from [kept], as albums in Photos (docs/SMART_SCREENS_SPEC.md). When the vault's people changed
     * meanwhile it is worked out again instead, so a correction just made is never shown undone. Any thread.
     */
    private fun showPeopleAlbums(vault: UnlockedVaultV2, kept: List<com.cairnlabs.core.format.v2.SmartPerson>, shown: List<com.cairnlabs.core.smart.face.PersonShown>) {
        mainHandler.post {
            if (lock.manager.vault !== vault || vault.isLocked || !vault.facesOn) return@post
            if (vault.smartPeople != kept) return@post facesIo.execute { loadPeopleWords(vault) }
            galleryView.smart.foundPeople(shown)
            gallery?.peopleFound()
        }
    }

    /** People's names for search, and people as albums, named or not, from the last groups; grouped again only once reading has ended. Faces worker. */
    private fun loadPeopleWords(vault: UnlockedVaultV2) {
        val people = if (vault.isLocked) emptyList() else vault.smartPeople
        val named = people.any { it.name.isNotBlank() } && vault.facesOn
        val shown = if (vault.isLocked || !vault.facesOn) emptyList() else runCatching { shownPeople(vault, fresh = !facesReading, people) }.getOrNull()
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
        vaultIo.execute {
            val ok = runCatching { vault.setFacesOn(on) }.isSuccess
            mainHandler.post {
                if (ok && !on) {
                    facesProgressState = null
                    // Review fix 2026-12-25: the vectors and names go now, not at the lock. The wipe never waits for grouping.
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_FACES)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    facesIo.execute { loadFaces(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun people(vault: UnlockedVaultV2, fresh: Boolean, onDone: (List<com.cairnlabs.core.smart.face.PersonShown>?) -> Unit) {
        if (vault.isLocked || !vault.facesOn) return onDone(null)
        facesIo.execute {
            val kept = vault.smartPeople
            val shown = if (vault.isLocked || !vault.facesOn) null else runCatching { shownPeople(vault, fresh, kept) }.getOrNull()
            if (shown != null && vault.smartPeople.any { it.name.isNotBlank() }) {
                peopleWords.load(shown)
                if (vault.isLocked || !vault.facesOn) peopleWords.wipe()
                publishOtherWords(vault)
            }
            if (shown != null) showPeopleAlbums(vault, kept, shown)
            mainHandler.post { onDone(if (vault.isLocked) null else shown) }
        }
    }

    override fun hidePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, hidden: Boolean, onDone: (Boolean) -> Unit) =
        changePeople(vault, onDone) { com.cairnlabs.core.smart.face.PeopleNames.withHidden(it, person, hidden) }

    /** Saves the people [edit] makes of the current ones on the vault's worker, then refreshes search's names. */
    private fun changePeople(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit, edit: (List<com.cairnlabs.core.format.v2.SmartPerson>) -> List<com.cairnlabs.core.format.v2.SmartPerson>?) {
        vaultIo.execute {
            val ok = runCatching { vault.editSmartPeople(edit) }.getOrDefault(false)
            mainHandler.post {
                if (vault.isLocked) return@post
                onDone(ok)
                if (ok) facesIo.execute { loadPeopleWords(vault) }
            }
        }
    }

    // ---- Corrections by hand (docs/SMART_CORRECTIONS_SPEC.md, Owner 2026-12-26) ----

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
        vaultIo.execute {
            val out = corrected(change)
            mainHandler.post {
                if (vault.isLocked) return@post
                onDone(out)
                if (out.undo == null) return@post
                if (people) facesIo.execute { loadPeopleWords(vault) } else loadCategoryAlbums(vault)
            }
        }
    }

    override fun undoCorrection(vault: UnlockedVaultV2, undo: CorrectionUndo, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.undoCorrection(undo) }.getOrDefault(false)
            mainHandler.post {
                if (vault.isLocked) return@post
                onDone(ok)
                if (!ok) return@post
                if (undo is CorrectionUndo.OfPeople) facesIo.execute { loadPeopleWords(vault) } else loadCategoryAlbums(vault)
            }
        }
    }

    override fun facesIn(vault: UnlockedVaultV2, photo: ObjectId, onDone: (List<com.cairnlabs.core.smart.face.FaceInPhoto>?) -> Unit) {
        if (vault.isLocked || !vault.facesOn) return onDone(null)
        facesIo.execute {
            val out = if (vault.isLocked || !vault.facesOn) null else runCatching {
                com.cairnlabs.core.smart.face.PeopleNames.facesIn(faceIndex.facesOf(photo), shownPeople(vault, fresh = false))
            }.getOrNull()
            mainHandler.post { if (!vault.isLocked) onDone(out) }
        }
    }

    override fun faceCrop(vault: UnlockedVaultV2, face: com.cairnlabs.core.smart.face.FaceRef, onLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit): () -> Unit {
        val gone = java.util.concurrent.atomic.AtomicBoolean()
        var held: android.graphics.Bitmap? = null
        val item = vault.items.firstOrNull { it.id == face.itemId }
        if (item == null) {
            onLoaded(null)
            return {}
        }
        facesIo.execute {
            // A page already left does not hold up who is asked about next.
            val bitmap = if (vault.isLocked || gone.get()) null else runCatching { cropFace(vault, item, face) }.getOrNull()
            mainHandler.post {
                if (gone.get() || vault.isLocked || bitmap == null) {
                    bitmap?.let(com.cairnlabs.core.media.AndroidThumbnails::erase)
                    if (!gone.get()) onLoaded(null)
                } else {
                    held = bitmap
                    faceCrops += bitmap
                    onLoaded(bitmap.asImageBitmap())
                }
            }
        }
        return {
            gone.set(true)
            held?.let { b -> if (faceCrops.remove(b)) com.cairnlabs.core.media.AndroidThumbnails.erase(b) }
            held = null
        }
    }

    /**
     * [face], a little wider than its box and square, [FACE_CROP_PX] across, from a small sandboxed decode of [item], or of
     * its preview when neither the photo nor a smaller copy is on this phone. Faces worker.
     */
    private fun cropFace(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, face: com.cairnlabs.core.smart.face.FaceRef): android.graphics.Bitmap? {
        // A whole photo or video is drawn from its preview, which every item has.
        val file = if (face.isWhole) null else vault.smartFile(item)
        val img = (if (file != null) decodeSandbox.pixels(file, FACE_DECODE_PX) else previewPixels(vault, item)) ?: return null
        val px = IntArray(FACE_CROP_PX * FACE_CROP_PX)
        try {
            val box = if (file != null) com.cairnlabs.core.smart.face.FaceCrop.square(face, img.width, img.height)
            else com.cairnlabs.core.smart.face.FaceCrop.squareInPreview(face, item.width, item.height, img.width) ?: return null
            com.cairnlabs.core.smart.face.FaceCrop.draw(img, box, px, FACE_CROP_PX)
            // Mutable, so it can be wiped: a bitmap made from an IntArray is not, and wiping it threw (S25, 2026-12-26).
            return android.graphics.Bitmap.createBitmap(FACE_CROP_PX, FACE_CROP_PX, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { setPixels(px, 0, FACE_CROP_PX, 0, 0, FACE_CROP_PX, FACE_CROP_PX) }
        } finally {
            img.wipe()
            px.fill(0)
        }
    }

    /** [item]'s preview, decoded in the sandbox as a photo is; null when it has none. Faces worker. */
    private fun previewPixels(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.scan.ScanArgb? {
        val jpeg = vault.readThumbnail(item.id)
        return try { decodeSandbox.pixels(jpeg, FACE_DECODE_PX) } finally { com.cairnlabs.core.crypto.VaultCrypto.wipe(jpeg) }
    }

    /** Lets go of every face crop and face, inside the lock. */
    private fun forgetFaces() {
        faceIndex.wipe()
        peopleWords.wipe()
        mainHandler.post {
            faceCrops.forEach(com.cairnlabs.core.media.AndroidThumbnails::erase)
            faceCrops.clear()
        }
    }

    /** Photo search's files are downloaded and its switch may work (Owner 2026-12-25). Any thread. */
    private fun clipReady() = modelDownloader.ready(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)

    /**
     * Photo search's encoders: one instance for reading and searching, each session loaded on first use from its file.
     * One that could not start is not remembered, so the next unlock tries again (review F2, 2026-12-25).
     */
    @Volatile private var clipModelsHeld: com.cairnlabs.core.smart.photo.AndroidClipModels? = null
    private val clipModelsLock = Any()
    private val clipModels: com.cairnlabs.core.smart.photo.AndroidClipModels?
        get() = clipModelsHeld ?: synchronized(clipModelsLock) {
            clipModelsHeld ?: com.cairnlabs.core.smart.photo.AndroidClipModels.open(appContext)?.also { clipModelsHeld = it }
        }

    /** The merges, read once they are downloaded; tried again while they are not. */
    @Volatile private var clipTokenizerCached: com.cairnlabs.core.smart.photo.ClipTokenizer? = null
    private val clipTokenizer: com.cairnlabs.core.smart.photo.ClipTokenizer?
        get() = clipTokenizerCached ?: (if (clipReady()) com.cairnlabs.core.smart.photo.AndroidClipModels.tokenizer(appContext) else null)?.also { clipTokenizerCached = it }
    private val photoVectors = com.cairnlabs.core.smart.photo.PhotoVectors()
    private val meaningSearch = com.cairnlabs.core.smart.photo.MeaningSearch({ if (clipReady()) clipModels else null }, { clipTokenizer }, photoVectors)

    /** One search by meaning at a time, off the main thread and off the reading worker. */
    private val meaningIo = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Reads the image vectors again into [photoVectors]. Smart worker. */
    private fun loadPhotoVectors(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS, com.cairnlabs.core.smart.photo.PHOTO_MODEL_ID, System.currentTimeMillis())
        }.getOrNull() ?: return
        try {
            photoVectors.load(entries)
            categoryRuns.vectorsLoaded(entries.keys)
            // Asked last: a lock or a switch-off that came first is not undone by this load, and one after it wipes it.
            if (vault.isLocked || !vault.photoSearchOn) wipePhotoVectors()
        } finally {
            entries.values.forEach(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
        loadCategoryAlbums(vault)
    }

    /** Every wipe of [photoVectors]: what the categories were worked out from goes with it. Any thread. */
    private fun wipePhotoVectors() {
        photoVectors.wipe()
        categoryRuns.vectorsWiped()
    }

    /** Photo search has photos left to read in this run; set on the smart worker, as [facesReading]. */
    @Volatile private var photosReading = false

    /** When the categories are worked out again, and which answer may be shown. */
    private val categoryRuns = com.cairnlabs.core.smart.photo.CategoryRuns()

    /** The vault whose categories wait for [meaningIo], so many changes ask for them once. */
    private val categoriesAsked = java.util.concurrent.atomic.AtomicReference<UnlockedVaultV2?>()

    /** A search has used the text encoder since it was loaded, so it stays loaded until the lock. On [meaningIo]. */
    private var searchHasText = false

    /** What the owner asked for and waits to see, on [meaningIo]: the categories as albums give way to it. */
    private fun answerOnMeaningIo(task: () -> Unit) {
        categoryRuns.searchAsked()
        meaningIo.execute {
            categoryRuns.searchBegins()
            task()
        }
    }

    /**
     * The text encoder that the categories loaded, or left loaded for a search, is let go of again unless a search has it.
     * While one waits that is seen to after it, so it is not loaded twice in a row. On [meaningIo].
     */
    private fun letGoOfText() {
        if (categoryRuns.searchWaiting) meaningIo.execute(::letGoOfText)
        else if (!searchHasText) runCatching { clipModelsHeld?.closeText() }
    }

    /**
     * The categories as albums in Photos (docs/SMART_SCREENS_SPEC.md), worked out again when the photos read or the list
     * changed, on [meaningIo] and out of the way of the unlock, the grid and a search. True when a run waits. Any thread.
     */
    private fun loadCategoryAlbums(vault: UnlockedVaultV2): Boolean {
        if (vault.isLocked || !vault.photoSearchOn || !clipReady() || !categoryRuns.areNew(vault, vault.smartCategories, photosReading)) return false
        if (categoriesAsked.getAndSet(vault) !== vault) meaningIo.execute { workOutCategories(vault) }
        return true
    }

    /**
     * One run of [loadCategoryAlbums]. It stops between two categories at a lock, when it is out of date, or when a search
     * waits, and is then asked for again behind that search; what it encoded is kept, so it goes on from there. The text
     * encoder is needed only for a phrase not seen in this unlock. On [meaningIo].
     */
    private fun workOutCategories(vault: UnlockedVaultV2) {
        categoriesAsked.compareAndSet(vault, null)
        if (vault.isLocked || !vault.photoSearchOn || !categoryRuns.areNew(vault, vault.smartCategories, photosReading)) return letGoOfText()
        if (clipModelsHeld?.textOpen != true) searchHasText = false
        val run = categoryRuns.begin(vault, vault.smartCategories)
        val me = android.os.Process.myTid()
        val before = runCatching { android.os.Process.getThreadPriority(me) }.getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
        val found = try {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                val here = vault.shownItems(System.currentTimeMillis())
                // Nothing read yet: only what the owner added, and no encoder is needed.
                if (photoVectors.isEmpty) run.list.map { it to com.cairnlabs.core.smart.photo.CategoryPhotos.of(it, emptyList()) { id -> id in here } }
                else meaningSearch.categories(run.list, keepGoing = { categoryRuns.goesOn(run, vault.isLocked) }) { it in here }
            }.getOrNull()
        } finally {
            runCatching { android.os.Process.setThreadPriority(before) }
        }
        if (found == null) {
            // Stopped, not failed: again, behind the search it gave way to, and with the encoder left as it is.
            if (!run.stopped || !loadCategoryAlbums(vault)) letGoOfText()
            return
        }
        letGoOfText()
        mainHandler.post {
            if (lock.manager.vault !== vault || vault.isLocked || !vault.photoSearchOn) return@post
            // Corrected, restored, deleted or read again meanwhile: never what was found before that.
            if (!categoryRuns.mayShow(run, vault.smartCategories)) {
                loadCategoryAlbums(vault)
                return@post
            }
            galleryView.smart.foundCategories(found)
            gallery?.categoriesFound()
        }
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
        smartIo.execute { loadPictureWords(vault, faces = false) }
        // Not behind the smart worker, which can be busy with a recording.
        if (vault.facesOn) facesIo.execute { loadFaces(vault) }
    }

    override val photoSearchAvailable: Boolean get() = true

    private var photoProgress by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    override val photoSearchProgress: com.cairnlabs.core.smart.SmartProgress? get() = photoProgress

    override fun setPhotoSearch(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setPhotoSearchOn(on) }.isSuccess
            mainHandler.post {
                if (ok && !on) {
                    photoProgress = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    smartIo.execute {
                        loadPhotoVectors(vault)
                        // On again with a search open: it looks in photos again, now that what was found is back.
                        if (on) mainHandler.post { if (!vault.isLocked) galleryView.searchAgain() }
                    }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun setSmartCategories(vault: UnlockedVaultV2, categories: List<com.cairnlabs.core.format.v2.SmartCategory>, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setSmartCategories(categories) }.isSuccess
            mainHandler.post {
                if (vault.isLocked) return@post
                onDone(ok)
                if (ok) loadCategoryAlbums(vault)
            }
        }
    }

    override fun searchByMeaning(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) {
        if (!clipReady() || vault.isLocked || terms.isEmpty() || !vault.photoSearchOn) {
            com.cairnlabs.core.find.ItemSearch.meaning = null
            onDone(null)
            return
        }
        // Only the latest search answers, and only while nothing took its place (ItemSearch.meaning).
        val asked = com.cairnlabs.core.find.ItemSearch.askMeaning()
        answerOnMeaningIo {
            if (!com.cairnlabs.core.find.ItemSearch.isWanted(asked) || vault.isLocked) return@answerOnMeaningIo
            val found = runCatching {
                val here = vault.shownItems(System.currentTimeMillis())
                meaningSearch.search(terms.joinToString(" "), vault.smartCategories) { it in here }
            }.getOrNull()
            val hits = found?.let { m -> com.cairnlabs.core.smart.photo.MeaningHits(terms, m.best.map { it.first }, m.lessLikely.map { it.first }) }
            mainHandler.post {
                if (vault.isLocked) return@post
                val shown = hits.takeIf { vault.photoSearchOn }
                if (com.cairnlabs.core.find.ItemSearch.answerMeaning(asked, shown)) onDone(shown)
            }
            // After the answer is on its way: this can wait for a photo being read.
            searchHasText = clipModelsHeld?.textOpen == true
        }
    }

    /** The latest note-text search asked; an older one still queued is skipped. */
    private val noteSearchAsked = java.util.concurrent.atomic.AtomicLong()

    override fun searchNoteText(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) {
        if (vault.isLocked || terms.isEmpty()) return onDone(null)
        val asked = noteSearchAsked.incrementAndGet()
        answerOnMeaningIo {
            if (asked != noteSearchAsked.get() || vault.isLocked) return@answerOnMeaningIo
            val hits = runCatching { com.cairnlabs.core.smart.photo.MeaningHits(terms, com.cairnlabs.core.find.NoteTextSearch.find(vault, vault.items, terms)) }.getOrNull()
            mainHandler.post { if (!vault.isLocked) onDone(hits) }
        }
    }

    override fun categorize(
        vault: UnlockedVaultV2,
        categories: List<com.cairnlabs.core.format.v2.SmartCategory>,
        onDone: (List<Pair<com.cairnlabs.core.format.v2.SmartCategory, List<com.cairnlabs.core.format.ObjectId>>>?) -> Unit,
    ) {
        if (!clipReady() || vault.isLocked || !vault.photoSearchOn) return onDone(null)
        answerOnMeaningIo {
            val out = runCatching {
                // What was corrected is the vault's of this moment: the page's list may be from before (§27.8).
                val now = vault.smartCategories.associateBy { it.name.trim().lowercase() }
                val here = vault.shownItems(System.currentTimeMillis())
                meaningSearch.categories(categories.map { c -> now[c.name.trim().lowercase()]?.let(c::withChoicesOf) ?: c }, keepGoing = { !vault.isLocked }) { it in here }
            }.getOrNull()
            mainHandler.post { if (!vault.isLocked) onDone(out) }
            searchHasText = clipModelsHeld?.textOpen == true
        }
    }

    // ---- Pausing for heat and a low battery, and Read now (Owner 2026-12-24) ----

    private var pauseState by androidx.compose.runtime.mutableStateOf<SmartPause?>(null)
    override val smartPause: SmartPause? get() = pauseState

    private var smartReadingState by androidx.compose.runtime.mutableStateOf(false)
    override val smartReading: Boolean get() = smartReadingState

    /**
     * The loop's [com.cairnlabs.core.smart.SmartIndexer.busy], on the main thread: at once when asked there (a start), so it
     * shows with what caused it. Always read afresh, never passed on, so a late message cannot undo a newer one.
     */
    private fun showSmartReading() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) smartReadingState = smartIndex?.second?.busy == true
        else mainHandler.post { smartReadingState = smartIndex?.second?.busy == true }
    }

    /** Now, from the phone: why reading should wait, or null. Any thread. */
    private fun pauseNow(): SmartPause? {
        val power = appContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        if (android.os.Build.VERSION.SDK_INT >= 29 && power != null &&
            power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE
        ) return SmartPause.HOT
        val battery = appContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        if (battery != null) {
            val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
            val plugged = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (!plugged && level >= 0 && scale > 0 && level * 100 / scale <= LOW_BATTERY_PERCENT) return SmartPause.BATTERY_LOW
        }
        if (power?.isPowerSaveMode == true) return SmartPause.BATTERY_LOW
        return null
    }

    /** The battery is at 20% or less and not charging, or battery saver is on. Any thread. */
    private fun batteryLow(): Boolean = runCatching { batteryLowNow() }.getOrDefault(false)

    private fun batteryLowNow(): Boolean {
        val battery = appContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        val plugged = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val power = appContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        return (!plugged && level >= 0 && scale > 0 && level * 100 / scale <= LOW_BATTERY_PERCENT) || power?.isPowerSaveMode == true
    }

    /** Waiting for a charger or an okay battery to run the sync and copies that a low battery held back. Main thread. */
    private var chargedWatch: android.content.BroadcastReceiver? = null

    /** Runs a sync and the copies once the battery is fine again, while [vault] stays open. Main thread. */
    private fun syncWhenCharged(vault: UnlockedVaultV2) {
        if (chargedWatch != null || vault.isLocked) return
        val watch = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                if (vault.isLocked) return stopChargedWatch()
                if (batteryLow()) return
                stopChargedWatch()
                driveIo.execute { syncNow(vault, automatic = true) }
                prepareCopiesSoon()
            }
        }
        chargedWatch = watch
        runCatching { androidx.core.content.ContextCompat.registerReceiver(appContext, watch, powerIsBack(), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) }
            .onFailure { chargedWatch = null }
    }

    /** Plugged in, charged enough again, or power saving switched: what both watches wait for. */
    private fun powerIsBack() = android.content.IntentFilter().also { filter ->
        listOf(android.content.Intent.ACTION_POWER_CONNECTED, android.content.Intent.ACTION_BATTERY_OKAY, android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).forEach(filter::addAction)
    }

    private fun stopChargedWatch() {
        chargedWatch?.let { runCatching { appContext.unregisterReceiver(it) } }
        chargedWatch = null
    }

    @Volatile private var pauseCheckedAt = 0L
    @Volatile private var pauseLast: SmartPause? = null

    /**
     * Whether the reading loop may take its next item: on screen, and the phone neither hot nor low on battery. Asked
     * before every item, so the phone is asked at most every few seconds.
     */
    private fun smartMayRun(): Boolean {
        if (!onScreen) return false
        val now = android.os.SystemClock.elapsedRealtime()
        val pause = if (now - pauseCheckedAt < PAUSE_CHECK_MS) pauseLast else runCatching { pauseNow() }.getOrNull().also {
            pauseLast = it
            pauseCheckedAt = now
        }
        if (pause != pauseState) mainHandler.post { pauseState = pause }
        return pause == null
    }

    /** Starts the loop again when the phone cools down or is plugged in. */
    private val pauseWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) = resumeIfClear()
    }
    private var pauseWatching = false
    private val thermalListener: Any? = if (android.os.Build.VERSION.SDK_INT >= 29) android.os.PowerManager.OnThermalStatusChangedListener { resumeIfClear() } else null

    private fun resumeIfClear() {
        val pause = runCatching { pauseNow() }.getOrNull()
        pauseLast = pause
        pauseCheckedAt = android.os.SystemClock.elapsedRealtime()
        pauseState = pause
        if (pause == null) smartIndex?.let { (v, loop) -> if (!v.isLocked) loop.start() }
    }

    private fun watchPauses(on: Boolean) {
        if (on == pauseWatching) return
        pauseWatching = on
        val power = appContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        if (on) {
            runCatching {
                androidx.core.content.ContextCompat.registerReceiver(appContext, pauseWatch, powerIsBack(), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
                power?.addThermalStatusListener(appContext.mainExecutor, thermalListener as android.os.PowerManager.OnThermalStatusChangedListener)
            }
        } else {
            runCatching { appContext.unregisterReceiver(pauseWatch) }
            if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
                power?.removeThermalStatusListener(thermalListener as android.os.PowerManager.OnThermalStatusChangedListener)
            }
        }
    }

    private var readNowHold: com.cairnlabs.core.session.IdleHold? = null

    private var readNowScreen = false

    override fun setReadNow(on: Boolean) {
        if (on) {
            if (!lock.manager.isUnlocked) return
            if (readNowHold == null) readNowHold = lock.holdIdle()
            if (!readNowScreen) whileSaving.screen(true)
            readNowScreen = true
        } else {
            readNowHold?.release()
            readNowHold = null
            if (readNowScreen) whileSaving.screen(false)
            readNowScreen = false
        }
    }

    /** Pictures the app reads by itself are decoded in an isolated process (private gallery: sandboxed decoding). */
    private val decodeSandbox by lazy { com.cairnlabs.core.sandbox.DecodeSandbox(appContext) }

    /** A photo's pixels for reading, upright, its longest side at most PageReader.READ_SIDE, decoded in the sandbox. */
    private fun picturePixels(file: com.cairnlabs.core.smart.SmartFile): com.cairnlabs.core.scan.ScanArgb? =
        decodeSandbox.pixels(file, com.cairnlabs.core.smart.text.PageReader.READ_SIDE)

    /** A PDF's pages for reading the ones with no text layer, drawn in the sandbox from anonymous memory (PDF text). */
    private fun pdfPictures(pdf: ByteArray): com.cairnlabs.core.smart.text.PdfPictures? =
        com.cairnlabs.core.smart.text.AndroidPdfPictures.open(decodeSandbox, pdf)

    /** The words read from the open area's pictures, for search; filled after an unlock and each commit, wiped at the lock. */
    private val pictureWords = com.cairnlabs.core.smart.text.PictureWords()

    /** The colours found in the open area's photos, for search; filled like [pictureWords], wiped at the lock. */
    private val colourWords = com.cairnlabs.core.smart.colour.ColourWords()

    /** Reads the colour shards again into [colourWords]. Smart worker. */
    private fun loadColourWords(vault: UnlockedVaultV2) {
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS, com.cairnlabs.core.smart.colour.COLOUR_MODEL_ID, System.currentTimeMillis())
        }.getOrNull() ?: return
        try {
            colourWords.load(entries)
            if (vault.isLocked || !vault.coloursOn) colourWords.wipe()
            publishOtherWords(vault)
        } finally {
            entries.values.forEach(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
    }

    /** Reads the text shards again into [pictureWords], and the other kinds' shards ([faces]: unless asked for apart). Smart worker. */
    private fun loadPictureWords(vault: UnlockedVaultV2, faces: Boolean = true) {
        loadColourWords(vault)
        loadPhotoVectors(vault)
        loadTranscriptWords(vault)
        if (faces) facesIo.execute { loadFaces(vault) }
        if (vault.isLocked) return
        val entries = runCatching {
            vault.smartEntries(com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT, com.cairnlabs.core.smart.text.TEXT_MODEL_ID, System.currentTimeMillis())
        }.getOrNull() ?: return
        try {
            pictureWords.load(entries)
            // A lock may have come while the shards were read: then nothing stays.
            if (vault.isLocked) {
                com.cairnlabs.core.find.ItemSearch.pictureWords = null
                pictureWords.wipe()
            } else {
                if (!vault.textReadingOn) pictureWords.wipe()
                com.cairnlabs.core.find.ItemSearch.pictureWords = pictureWords
            }
        } finally {
            entries.values.forEach(com.cairnlabs.core.crypto.VaultCrypto::wipe)
        }
    }

    /** Below the app's own work, so looking at pictures never holds up `vault-io`. No thread until a model has work. */
    private val smartIo: java.util.concurrent.Executor by lazy { backgroundThread("smart-index") }

    /** Stop after two crashes: one digit in `smart_run`, beside `photo_grid`; no item, area or time. */
    private val smartRunFile by lazy { java.io.File(appContext.noBackupFilesDir, "smart_run") }

    private val smartRunGuard = com.cairnlabs.core.smart.SmartRunGuard(
        read = { com.cairnlabs.core.smart.SmartRunGuard.parse(runCatching { if (smartRunFile.exists()) smartRunFile.readBytes() else null }.getOrNull()) },
        write = { n -> runCatching { if (n == 0) smartRunFile.delete() else smartRunFile.writeText(n.toString()) } },
    )

    override fun smartStoppedAfterCrashes(): Boolean = smartModels.isNotEmpty() && smartRunGuard.tripped

    override val textReadingAvailable: Boolean get() = true

    override val coloursAvailable: Boolean get() = true

    override fun photoText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PhotoTextLine>?) -> Unit) {
        vaultIo.execute {
            // Strings are made only while the vault is open: load checks again before it decodes any.
            val lines = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.text.PhotoShownText.load(vault, item, System.currentTimeMillis()) }.getOrNull()
            mainHandler.post { onDone(if (vault.isLocked) null else lines) }
        }
    }

    override fun pdfText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PdfPageText>?, Boolean) -> Unit) {
        vaultIo.execute {
            // Strings are made only while the vault is open: load checks again before it decodes any.
            val pages = if (vault.isLocked) null else runCatching { com.cairnlabs.core.smart.text.PdfShownText.load(vault, item, System.currentTimeMillis()) }.getOrNull()
            val notRead = !vault.isLocked && runCatching { !com.cairnlabs.core.smart.text.PdfShownText.isRead(vault, item, System.currentTimeMillis()) }.getOrDefault(false)
            mainHandler.post { onDone(if (vault.isLocked) null else pages, notRead) }
        }
    }

    override fun copyText(text: String, onDone: (String?) -> Unit) {
        // Marked sensitive, so the phone hides it in its preview.
        val ok = text.isNotEmpty() && lock.manager.isUnlocked &&
            runCatching { com.cairnlabs.core.fingerprint.SensitiveClip.copy(appContext, text, "Text") }.isSuccess
        onDone(if (!ok) com.cairnlabs.core.COPY_PDF_TEXT_FAILED else if (android.os.Build.VERSION.SDK_INT >= 33) null else com.cairnlabs.core.COPY_TEXT_DONE)
    }

    /** Main thread. Counts only. Cleared at the lock. */
    private var textProgress by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    private var colourProgress by androidx.compose.runtime.mutableStateOf<com.cairnlabs.core.smart.SmartProgress?>(null)
    private val clearTextProgress = Runnable {
        textProgress = null
        colourProgress = null
        photoProgress = null
        speechProgressState = null
        facesProgressState = null
        facesReading = false
        photosReading = false
        deletedSeen = emptySet()
        showSmartReading()
        setReadNow(false)
        watchPauses(false)
        stopChargedWatch()
        // After any search already queued: the typed words' vectors go, and the text half closes if it was ever opened.
        meaningIo.execute {
            meaningSearch.wipe()
            searchHasText = false
            runCatching { clipModelsHeld?.closeText() }
        }
    }

    override val coloursProgress: com.cairnlabs.core.smart.SmartProgress? get() = colourProgress

    override fun setColours(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setColoursOn(on) }.isSuccess
            mainHandler.post {
                if (ok && !on) {
                    colourProgress = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS)
                }
                onDone(ok)
                if (ok && !vault.isLocked) {
                    smartIo.execute { loadColourWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override val textReadingProgress: com.cairnlabs.core.smart.SmartProgress? get() = textProgress

    override fun setTextReading(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.setTextReadingOn(on) }.isSuccess
            mainHandler.post {
                if (ok && !on) {
                    textProgress = null
                    resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT)
                }
                onDone(ok)
                // On: the loop plans again and reads; off: the words go from search at once.
                if (ok && !vault.isLocked) {
                    smartIo.execute { loadPictureWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun deleteSmartResults(vault: UnlockedVaultV2, kind: Long, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.deleteSmartResults(kind) }.isSuccess
            mainHandler.post {
                if (ok) {
                    when (kind) {
                        com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT -> textProgress = null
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
                    smartIo.execute { loadPictureWords(vault) }
                    startSmartIndex(vault)
                }
            }
        }
    }

    override fun smartSaved(vault: UnlockedVaultV2, onDone: (Map<Long, Int>) -> Unit) {
        val loop = smartIndex?.takeIf { it.first === vault }?.second
        val unknown = com.cairnlabs.core.format.v2.SmartShard.CARRIED.filterTo(HashSet()) { smartProgressOf(it) == null }
        vaultIo.execute {
            val counts = if (vault.isLocked) null else runCatching {
                com.cairnlabs.core.format.v2.SmartShard.CARRIED.associateWith { vault.smartSaved(it) }
            }.getOrNull()
            mainHandler.post { if (counts != null && !vault.isLocked) onDone(counts) }
            // A feature turned back on while the loop reads another one, with nothing left for it: ready, not waiting.
            val finished = if (vault.isLocked) null else runCatching { loop?.finished(unknown) }.getOrNull()
            if (!finished.isNullOrEmpty()) mainHandler.post { if (smartIndex?.second === loop && !vault.isLocked) finished.forEach(::showFinished) }
        }
    }

    /** How far the feature of [kind] is, as shown. Main thread. */
    private fun smartProgressOf(kind: Long): com.cairnlabs.core.smart.SmartProgress? = when (kind) {
        com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT -> textProgress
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
            com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT -> textProgress = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS -> colourProgress = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS -> photoProgress = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS -> speechProgressState = p
            com.cairnlabs.core.format.v2.SmartShard.KIND_FACES -> facesProgressState = p
        }
    }

    override fun restartSmartFeatures() = smartRunGuard.reset()

    override fun startSmartIndex(vault: UnlockedVaultV2) {
        if (smartModels.isEmpty() || vault.isLocked) return
        if (smartIndex?.first !== vault) {
            smartIndex?.second?.stop()
            smartIndex = vault to com.cairnlabs.core.smart.SmartIndexer(
                vault, smartModels, { smartIo.execute(it) }, System::currentTimeMillis, ::smartMayRun, smartRunGuard,
                onCommitted = { loadPictureWords(vault) },
                onProgress = { p ->
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_TEXT) {
                        mainHandler.post { if (smartIndex?.first === vault && !vault.isLocked) textProgress = p }
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_COLOURS) {
                        mainHandler.post { if (smartIndex?.first === vault && !vault.isLocked) colourProgress = p }
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_IMAGE_VECTORS) {
                        mainHandler.post { if (smartIndex?.first === vault && !vault.isLocked) photoProgress = p }
                        photosReading = p.running && p.done < p.total
                        if (!photosReading) loadCategoryAlbums(vault)
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_TRANSCRIPTS) {
                        mainHandler.post { if (smartIndex?.first === vault && !vault.isLocked) speechProgressState = p }
                    }
                    if (p.kind == com.cairnlabs.core.format.v2.SmartShard.KIND_FACES) {
                        mainHandler.post { if (smartIndex?.first === vault && !vault.isLocked) facesProgressState = p }
                        // On the smart worker. Reading ended: the faces are grouped again once, on theirs, for search by name.
                        val reading = p.running && p.done < p.total
                        val ended = facesReading && !reading
                        facesReading = reading
                        if (ended) facesIo.execute { if (!vault.isLocked) loadPeopleWords(vault) }
                    }
                },
                onBusy = ::showSmartReading,
                soon = { start -> mainHandler.post { start(); lookForRestored(vault) } },
            )
            deletedSeen = vault.recentlyDeleted.mapTo(HashSet()) { it.id }
            smartIo.execute {
                // §27.7: shards from before their size was recorded, so the backups can carry them.
                runCatching { vault.recordShardSizes() }
                loadPictureWords(vault)
            }
        }
        mainHandler.post { if (smartIndex != null && !vault.isLocked) watchPauses(true) }
        smartIndex?.second?.start()
    }

    override fun setBackupReminderDays(vault: UnlockedVaultV2, days: Long, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching {
                vault.setAreaSettings(com.cairnlabs.core.backup.BackupReminder.withDays(vault.manifest.areaSettings, days))
            }.isSuccess
            mainHandler.post { onDone(ok) }
        }
    }

    override fun unlockKind() = UnlockKindStore(files).read()

    override fun protectionInfo(onResult: (ProtectionInfo?) -> Unit) {
        vaultIo.execute {
            val info = runCatching {
                readProtectionInfo(files) { AndroidKeystoreHardwareSecret.existing().securityLevel }
            }.getOrNull()
            mainHandler.post { onResult(info) }
        }
    }

    override fun newChangeSecretFlow(vault: UnlockedVaultV2): ChangeSecretFlow =
        ChangeSecretFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            vault = vault,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDamaged = ::disarmWipe,
        )

    override fun newRecoveryWordsFlow(vault: UnlockedVaultV2) =
        com.cairnlabs.core.recovery.RecoveryWordsFlow(
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            vault = vault,
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDamaged = ::disarmWipe,
            saveWords = ::saveRecoveryWords,
        )

    /**
     * P15.1 fix round: "Find my decoy"'s last counted try erased everything, as a wrong guess at the unlock screen would. Main thread: the open vault locks at once.
     */
    private fun erasedWhileOpen() {
        lock.lockNow()
    }

    override fun newDecoySetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoySetupFlow =
        com.cairnlabs.core.protection.DecoySetupFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDamaged = ::disarmWipe,
            saveWords = ::saveRecoveryWords,
            starterFoldersAt = ::nowMillis,
        )

    override fun deleteDecoy(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            // Review I3: a decoy that owns the automatic backup set lets go of it first, as a duress unlock does.
            runCatching { backupSets.forgetIfDecoyOwns(vault) }
            val result = runCatching { vault.deleteDecoy() }
            mainHandler.post {
                // Review M5: slot 2 opened the decoy and is now random, so its Keystore key goes too, as "off" does.
                if (result.getOrNull() == true) fingerprint.turnOff(vault) {}
                onDone(result.isSuccess)
            }
        }
    }

    override fun fingerprintOpens(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val mine = com.cairnlabs.core.protection.FingerprintDecoyNote.opensThisArea(vault)
            mainHandler.post { onDone(mine) }
        }
    }

    override fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow =
        com.cairnlabs.core.protection.DecoyFindFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDamaged = ::disarmWipe,
            autoWipe = autoWipe,
            onErased = ::erasedWhileOpen,
        )

    override fun newDuressSetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DuressSetupFlow =
        com.cairnlabs.core.protection.DuressSetupFlow(
            vault = vault,
            store = VaultStoreV2(files),
            kindStore = UnlockKindStore(files),
            platform = AndroidUnlockPlatform(appContext),
            worker = { task -> vaultIo.execute(task) },
            main = { task -> mainHandler.post(task) },
            onDamaged = ::disarmWipe,
        )

    override fun removeDuress(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        vaultIo.execute {
            val ok = runCatching { vault.removeDuressSecret() }.isSuccess
            mainHandler.post { onDone(ok) }
        }
    }

    // ---- Restore (P10.2) -------------------------------

    /** Set by `Main` while it exists: opens the system file picker to choose a backup file. */
    var launchOpenBackup: (() -> Unit)? = null

    override val hasFilePicker: Boolean get() = true

    private var pendingOpen: ((com.cairnlabs.core.backup.PickedBackup?) -> Unit)? = null

    // ---- Exporting one file (P16.5) -------------------------------------------------

    /**
     * Set by `Main` while it exists: the system "save as" picker
     * (`ACTION_CREATE_DOCUMENT`) with this suggested name and type.
     */
    var launchCreateFile: ((name: String, mimeType: String) -> Unit)? = null

    private var pendingExport: ((com.cairnlabs.core.backup.BackupDocument?) -> Unit)? = null
    private var exportGrace: com.cairnlabs.core.session.GraceToken? = null

    override fun exportFile(
        vault: UnlockedVaultV2,
        chosen: com.cairnlabs.core.format.v2.ItemV2,
        onDone: (com.cairnlabs.core.files.ExportOutcome) -> Unit,
    ) {
        // §26.10: named and typed as the bytes on this phone are, when only the photo's Drive copy is here.
        val item = vault.asHeld(chosen)
        val launch = launchCreateFile ?: return onDone(com.cairnlabs.core.files.ExportOutcome.CANCELLED)
        // One picker at a time; a second request ends at once.
        if (pendingExport != null) return onDone(com.cairnlabs.core.files.ExportOutcome.CANCELLED)
        // Rule 5: the file picker may cover the app for at most 60 s. It covers the picker only, not the export.
        exportGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.FILE_PICKER)
        pendingExport = { document ->
            when {
                document == null && !lock.manager.isUnlocked -> onDone(com.cairnlabs.core.files.ExportOutcome.LOCKED)
                document == null -> onDone(com.cairnlabs.core.files.ExportOutcome.CANCELLED)
                else -> com.cairnlabs.core.files.FileExportModel(
                    vault = vault,
                    open = { document.openForWriting().flushedOnClose() },
                    worker = { task -> vaultIo.execute(task) },
                    main = { task -> mainHandler.post(task) },
                    holdIdle = {
                        val hold = lock.holdIdle()
                        ({ hold.release() })
                    },
                ).export(item) { outcome ->
                    // An unfinished document is not left behind as if it were the file.
                    if (outcome != com.cairnlabs.core.files.ExportOutcome.SAVED) vaultIo.execute { runCatching { document.delete() } }
                    onDone(outcome)
                }
            }
        }
        // P21.22: a photo or video keeps its own type's extension (an MKV is .mkv) and, with no name of its own, is "photo" or "video".
        val media = item.mediaType != com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE
        val ext = if (media) com.cairnlabs.core.files.sharedExtension(item.mimeType) else com.cairnlabs.core.files.extensionForMime(item.mimeType) ?: "bin"
        val name = item.originalName.takeIf { it.isNotBlank() } ?: com.cairnlabs.core.files.mediaExportName(item)
        try {
            launch(com.cairnlabs.core.files.safeFileName(name, ext), com.cairnlabs.core.files.outgoingMime(item.mimeType))
        } catch (e: Exception) {
            onExportDocumentCreated(null)
        }
    }

    // ---- The recovery words file (P19.2) ------------------------------------------------

    /** What waits for the picker's document; null when no words file is being saved. Holds no words: [wordsForFile]. Main thread. */
    private var pendingWords: ((android.net.Uri?) -> Unit)? = null

    /** The words themselves, until the picker answers or the vault locks (Owner, 2026-12-28: none stay after a lock). Main thread. */
    private var wordsForFile: List<String>? = null

    override fun saveRecoveryWords(words: List<String>, onDone: (com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit) {
        val launch = launchCreateFile ?: return onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
        // One picker at a time; a second request ends at once.
        if (pendingExport != null || pendingWords != null) return onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
        // Rule 5: the file picker may cover the app for at most 60 s (during setup there is no vault to hold open).
        val fromOpenVault = lock.manager.isUnlocked
        exportGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.FILE_PICKER)
        wordsForFile = words
        pendingWords = { uri ->
            val toWrite = wordsForFile
            wordsForFile = null
            if (uri != null && (toWrite == null || fromOpenVault && !lock.manager.isUnlocked)) {
                // The vault locked while the picker was open: nothing is written, and the empty document goes.
                vaultIo.execute { runCatching { android.provider.DocumentsContract.deleteDocument(appContext.contentResolver, uri) } }
                onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
            } else if (uri == null || toWrite == null) {
                onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
            } else {
                val today = java.time.LocalDate.now()
                vaultIo.execute {
                    val ok = com.cairnlabs.core.recovery.AndroidRecoveryWordsPdf.write(appContext, uri, toWrite, today.year, today.monthValue, today.dayOfMonth)
                    // A half-written file is not left behind as if it were the page.
                    if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(appContext.contentResolver, uri) }
                    mainHandler.post {
                        onDone(if (ok) com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED else com.cairnlabs.core.recovery.SaveWordsOutcome.FAILED)
                    }
                }
            }
        }
        try {
            launch(com.cairnlabs.core.recovery.RecoveryWordsPage.FILE_NAME, com.cairnlabs.core.recovery.RecoveryWordsPage.MIME_TYPE)
        } catch (e: Exception) {
            onExportDocumentCreated(null)
        }
    }

    /** `Main`'s result from the export's `ACTION_CREATE_DOCUMENT`: the new document, or null if cancelled. Main thread. */
    fun onExportDocumentCreated(uri: android.net.Uri?) {
        // P19.2: the recovery words file shares this picker; it needs no open vault (setup has none).
        pendingWords?.let { words ->
            exportGrace?.release()
            exportGrace = null
            pendingWords = null
            words(uri)
            return
        }
        exportGrace?.release()
        exportGrace = null
        val callback = pendingExport
        pendingExport = null
        val document = uri?.let { com.cairnlabs.core.backup.AndroidBackupDocument(appContext, it) }
        if (document != null && (callback == null || !lock.manager.isUnlocked)) {
            // Nobody is left to write into it: the vault locked while the picker was open, or the
            // app was restarted meanwhile. The empty document the picker made is removed.
            vaultIo.execute { runCatching { document.delete() } }
            callback?.invoke(null)
            return
        }
        callback?.invoke(document)
    }

    /** A sink whose close flushes to the document first, so an export is whole once it is closed. */
    private fun com.cairnlabs.core.backup.BackupSink.flushedOnClose(): com.cairnlabs.core.io.ByteSink {
        val sink = this
        return object : com.cairnlabs.core.io.ByteSink, AutoCloseable {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, length)

            override fun close() {
                try {
                    sink.sync()
                } finally {
                    sink.close()
                }
            }
        }
    }

    private fun pickBackup(onResult: (com.cairnlabs.core.backup.PickedBackup?) -> Unit) {
        val launch = launchOpenBackup ?: return onResult(null)
        if (pendingOpen != null) return onResult(null)
        pendingOpen = onResult
        try {
            launch()
        } catch (e: Exception) {
            onBackupPicked(null)
        }
    }

    /** `Main`'s result from `ACTION_OPEN_DOCUMENT`: the picked file, or null if cancelled. Main thread. */
    fun onBackupPicked(uri: android.net.Uri?) {
        val callback = pendingOpen ?: return
        pendingOpen = null
        callback(uri?.let { com.cairnlabs.core.backup.AndroidPickedBackup(appContext, it) })
    }

    override fun newRestoreFlow(
        onRestored: (com.cairnlabs.core.engine.upgrade.RestoreResultV2) -> Unit,
        onAlreadyExists: () -> Unit,
    ) = com.cairnlabs.core.backup.RestoreFlow(
        // P15.2 M5: a duress list left from a vault no longer here must not touch the restored one.
        // P23.9: off until the restored vault exists; P12.2: RestoreFlow turns it on then (Owner 2026-12-08).
        store = VaultStoreV2(files).also {
            duressErase.forget()
            captureWhileLockedOff()
        },
        kindStore = UnlockKindStore(files),
        platform = AndroidSetupPlatform(appContext),
        temp = noBackup,
        pickFile = ::pickBackup,
        pickFolder = ::pickBackupFolder,
        worker = { task -> vaultIo.execute(task) },
        main = { task -> mainHandler.post(task) },
        calibrate = ::calibrate,
        onRestored = onRestored,
        onAlreadyExists = onAlreadyExists,
        // P10.9, rule 3: the restore alone opens this permit, and the gate below lets a request through
        // only while Drive backup is on or the permit is open.
        permit = restorePermit,
        connectDrive = ::connectDriveForRestore,
        onRestoredFromDrive = { account, setHex ->
            com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup).update {
                it.copy(oldDriveSet = com.cairnlabs.core.backup.auto.OldDriveSet(account, setHex))
            }
        },
        canRestoreFromDrive = true,
        // P34.5: a join keeps backing up into the set it joined, on the account it came from; nothing is "old".
        onJoinedDriveSet = { account, _, items ->
            com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup).update {
                it.copy(
                    drive = com.cairnlabs.core.backup.auto.DriveDestinationState(
                        account, itemsThere = items, lastSuccessAt = System.currentTimeMillis(),
                        qualityAsked = true, // P36.18: a phone that joins uses the set's quality.
                        // Step 2, part C: a restore that opens before its files are here says what is to come, so a job can go on with it from the first lock.
                        synced = com.cairnlabs.core.backup.auto.CLOUD_ITEMS && com.cairnlabs.core.backup.set.BackupSetStore(noBackup).hasWanted(),
                    ),
                    oldDriveSet = null,
                    sharesSet = true, // P35.16: other phones use this set id
                )
            }
        },
        deviceName = { android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android phone" },
        startTrial = pro::startTrialAt,
        now = System::currentTimeMillis,
        // P12.2 (Owner 2026-12-08): on by default once the vault is restored.
        shortcutControl = cameraWhileLocked,
        // In memory, and only for this unlock: the lock makes a new view.
        onChoseFiles = { galleryView.cloud.startWithAll() },
    )

    /** The process's one restore permit (P10.9 decision 1). Only `RestoreFlow` opens it; it lives in memory. */
    private val restorePermit = com.cairnlabs.core.backup.drive.NetworkPermit()

    /**
     * Main thread. Google's sign-in for a restore from Drive, with no grace (there is no vault), then the
     * account's sets read through the one transport behind the gate (P10.9). The grant is kept afterwards.
     */
    private fun connectDriveForRestore(onResult: (com.cairnlabs.core.backup.DriveSignIn) -> Unit) {
        autoBackup.authorizeForRestore(
            onFailed = { onResult(com.cairnlabs.core.backup.DriveSignIn.Failed) },
            onResult = { email ->
                if (email == null) {
                    onResult(com.cairnlabs.core.backup.DriveSignIn.Cancelled)
                } else {
                    val gate = com.cairnlabs.core.backup.drive.restoreGate(
                        com.cairnlabs.core.backup.drive.net.UrlConnectionTransport(),
                        driveBackupOn = { com.cairnlabs.core.backup.auto.AutoBackupStateStore(noBackup).read().drive != null },
                        permit = restorePermit,
                    )
                    val client = com.cairnlabs.core.backup.drive.DriveClient(gate, autoBackup.auth.tokens(email), Thread::sleep, Math::random)
                    val sets = com.cairnlabs.core.backup.drive.DriveSets(client, noBackup, com.cairnlabs.core.engine.VaultPaths.RESTORE, Thread::sleep)
                    onResult(com.cairnlabs.core.backup.DriveSignIn.Connected(email, sets))
                }
            },
        )
    }

    private fun calibrate() = Argon2idCalibrator.calibrate(LibsodiumArgon2idProbe())
}

/**
 * The auto-wipe's eraser on Android: [VaultEraser] with the two Keystore keys
 * it must delete, and "Capture while locked" turned off (P23.9). `App` uses it
 * at launch to finish a wipe that was cut short.
 */
fun androidVaultEraser(context: android.content.Context, files: VaultFileSystem): com.cairnlabs.core.engine.VaultEraser =
    com.cairnlabs.core.engine.VaultEraser(files, deleteKeys = {
        runCatching { AndroidKeystoreHardwareSecret.delete() }
        runCatching { com.cairnlabs.core.crypto.BiometricKey.delete() }
        runCatching { com.cairnlabs.core.protection.AndroidCameraWhileLocked(context).set(false) }
    })

/** How long leaving the app waits for a sound recording, or a note being edited, to be saved before the vault locks (P18.1, P18.3). */
private const val AUDIO_SAVE_WAIT_MS = 3_000L

/** Reading waits at or under this battery level while not charging (Owner 2026-12-24). */
internal const val LOW_BATTERY_PERCENT = 20

/** The People page's face pictures: cut from a decode at most this long, and this many pixels across. */
private const val FACE_DECODE_PX = 512
private const val FACE_CROP_PX = 160

/** How often the reading loop asks the phone about heat and the battery. */
private const val PAUSE_CHECK_MS = 5_000L

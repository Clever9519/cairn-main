package com.cairnlabs.core

import com.cairnlabs.core.engine.v2.nameOrAsk
import com.cairnlabs.core.engine.v2.deleteSmartResults
import com.cairnlabs.core.engine.v2.smartSaved
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.engine.v2.setSmartPlace
import com.cairnlabs.core.engine.v2.setTextReadingOn
import com.cairnlabs.core.engine.v2.setColoursOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.editSmartPeople
import com.cairnlabs.core.engine.v2.Corrected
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
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.ui.BackgroundSignal
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockFlow

/**
 * What the shared UI needs from the platform app. On Android, `AndroidAppHost`,
 * made by `App`. Every call is on the main thread.
 */
interface AppHost {
    /** "The app went to the background", for wiping half-entered secrets. */
    val background: BackgroundSignal

    fun vaultExists(): Boolean

    fun isUnlocked(): Boolean

    fun lockNow()

    /**
     * The owner touched a dialog, a sheet or a menu, or typed on the phone's keyboard: windows the platform's own touch
     * hook does not see (`ui/OwnerUse.kt`). Restarts the idle lock. **A host with an idle lock must override it.**
     */
    fun ownerUsed(use: com.cairnlabs.core.session.OwnerUse) {}

    /**
     * P36.1: opens the phone's mail app with a new message to [com.cairnlabs.core.ui.SUPPORT_EMAIL], subject
     * [com.cairnlabs.core.ui.SUPPORT_SUBJECT] and nothing else. False when there is no mail app. No grace (rule 5):
     * leaving locks the vault as always.
     */
    fun emailUs(): Boolean = false

    /** The installed version's name, such as "0.2.0"; empty where the host cannot tell. */
    val appVersion: String get() = ""

    /**
     * Lockdown and the restart rule (P15.3, plan D5, D6): [lockdownModel] holds the rules and the three
     * settings they touch; the host builds it over its own settings, fingerprint and lock.
     */
    val lockdownModel: com.cairnlabs.core.protection.LockdownModel

    /**
     * A long press on a Lock button (P15.3): the vault locks as the tap does, and fingerprint unlock is
     * turned off. Nothing on screen says so; the button gives one short vibration.
     */
    fun lockdown() = lockdownModel.lockdown()

    /**
     * The launcher look: the app's icon and name, or a disguise (P15.4, plan D7). Null where there is no
     * launcher to change (tests): Settings then has no "App icon and name" row, in every area alike.
     */
    val disguiseControl: com.cairnlabs.core.protection.DisguiseControl? get() = null

    /**
     * "Camera while locked" (P17.2, plan E1): the Capture tile and shortcut, for the whole install. Null where there
     * is none (tests): Settings then has no such row, in every area alike.
     */
    val cameraWhileLocked: com.cairnlabs.core.protection.CameraWhileLockedControl? get() = null

    /**
     * P23.6: Get started's ticks (the `guide` file), for the whole install. Null where there is none (tests): Photos
     * then shows no Get started.
     */
    val guide: com.cairnlabs.core.guide.GuideModel? get() = null

    /**
     * P23.3: the Scan shortcut was refused while locked (the switch off; Pro ended asks for Pro instead, P24.5) and
     * asked for the vault's own scanner after the next unlock. True once; reading it clears it.
     */
    fun takeScanAfterUnlock(): Boolean = false

    /** P23.4: as [takeScanAfterUnlock], for the Record shortcut: the vault's own recorder after the next unlock. */
    fun takeRecordAfterUnlock(): Boolean = false

    /** P24.5: a home-screen shortcut opened without Pro asked for the Pro sheet ("Capture while locked") after the next unlock. True once. */
    fun takeProAfterUnlock(): Boolean = false

    /**
     * Whether [feature] may be turned on or chosen now (Phase 11 §1.3): with Pro or during the trial. True where there
     * is no store (tests).
     */
    fun proAllows(feature: com.cairnlabs.core.pro.ProFeature): Boolean = true

    /** The Pro sheet, the Pro row and the trial's messages (Phase 11 §6.3); null where there is no store (tests). */
    val proPaywall: com.cairnlabs.core.pro.ProPaywall? get() = null

    /**
     * At every unlock, before the vault is handed over (Phase 11 §6.1): once Pro has ended, turns off what it gave
     * ([com.cairnlabs.core.pro.ProDowngrade]) and returns the notice to show, or null. Main thread.
     */
    fun proDowngrade(): String? = null

    /**
     * The Camera permission is granted now (P17.4): "Photo after wrong tries" takes no photo without it. True where
     * there is no camera to ask about (tests).
     */
    fun cameraAllowed(): Boolean = true

    /**
     * Asks for the Camera permission from Settings (P17.4); the unlock screen never asks. [onAsked] runs on the main
     * thread once the prompt has been answered, whatever the answer. Where it cannot be asked it runs at once.
     */
    fun askCameraPermission(onAsked: () -> Unit) = onAsked()

    /** Called every time the vault locks. Returns a function that removes [listener]. */
    fun addLockListener(listener: () -> Unit): () -> Unit

    /** Hands a vault that was just made or opened to the lock manager (P5.2 decision 5). */
    fun vaultReady(vault: UnlockedVaultV2)

    /**
     * The gallery of [vault] has drawn its first frame (P15.2): a duress erase, if one is due, goes
     * on now ([com.cairnlabs.core.session.DuressErase]), and its files are deleted once the app has
     * left the screen. Main thread. Tests: nothing.
     */
    fun galleryShown(vault: UnlockedVaultV2) {}

    fun newSetupFlow(onCreated: (UnlockedVaultV2) -> Unit, onAlreadyExists: () -> Unit): SetupFlow

    /** True where the system file picker exists, so backup export and restore are offered (P10.1, P10.2). */
    val hasFilePicker: Boolean get() = false

    /**
     * Restore from a backup, offered on first run beside setup (P10.2). Null
     * where the platform has no file picker (tests).
     */
    fun newRestoreFlow(
        onRestored: (com.cairnlabs.core.engine.upgrade.RestoreResultV2) -> Unit,
        onAlreadyExists: () -> Unit,
    ): com.cairnlabs.core.backup.RestoreFlow? = null

    /**
     * [onUpgrade]: a v1 vault opened (P14.7); it and a copy of the secret go to
     * [newUpgradeFlow], which owns both.
     */
    fun newUnlockFlow(
        onUnlocked: (vault: UnlockedVaultV2, biometricTurnedOff: Boolean) -> Unit,
        onErased: () -> Unit,
        onUpgrade: (v1: com.cairnlabs.core.engine.UnlockedVault, secret: com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): UnlockFlow

    fun newRepairFlow(
        reason: RepairReason,
        onRepaired: (RepairResultV2) -> Unit,
        onUpgrade: (v1: com.cairnlabs.core.engine.UnlockedVault, secret: com.cairnlabs.core.crypto.SecretBytes) -> Unit,
    ): RepairFlow

    /**
     * The one-time upgrade of a v1 vault (P14.7). [onDone] gets the upgraded
     * vault; [onStopped] is called when it stopped and the vault is locked.
     */
    fun newUpgradeFlow(
        v1: com.cairnlabs.core.engine.UnlockedVault,
        secret: com.cairnlabs.core.crypto.SecretBytes,
        onDone: (UnlockedVaultV2) -> Unit,
        onStopped: () -> Unit,
    ): com.cairnlabs.core.upgrade.UpgradeFlow

    /** The open vault, or null while locked. */
    fun openVault(): UnlockedVaultV2?

    /** The settings now (P5.4). Cheap: held in memory. */
    fun settings(): AppSettings

    /**
     * Applies [settings] at once (the idle timeout too) and saves them in the background. It never changes
     * [AppSettings.lockdownPending] or [AppSettings.lastSecretUnlockBoot]: the host owns those (P15.3).
     * If the save fails, the change is put back and [onNotSaved] gets the settings now in force (P12.3b 2.6).
     */
    fun updateSettings(settings: AppSettings, onNotSaved: (restored: AppSettings) -> Unit = {})

    /** Reads the key storage and Argon2id figures off the main thread; [onResult] runs on it. */
    fun protectionInfo(onResult: (ProtectionInfo?) -> Unit)

    /** The unlock screen's kind (`unlock.kind`), for wording only (P21.11); null if it is not known. */
    fun unlockKind(): com.cairnlabs.core.unlock.UnlockKind? = null

    /** Milliseconds since the epoch, for Settings' "Last backup …" line (P10.4). Tests: 0. */
    fun nowMillis(): Long = 0L

    /**
     * When the last automatic backup to a folder succeeded, for the reminder and Settings' "Last backup"
     * line (P10.7d); 0 unless this area owns the backup set. Main thread. The sealed date is not rewritten.
     */
    fun lastAutoBackupAt(vault: UnlockedVaultV2): Long = 0L

    /**
     * An automatic backup (folder or Drive) failing for 3 days, for the card on Photos (P10.9); null
     * unless this area owns the backup set, so a decoy never sees it. Main thread.
     */
    fun autoBackupTrouble(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.BackupTrouble? = null

    /**
     * The automatic backup page's model for an open vault (P10.7f), or null where the platform has none.
     * Main thread; its heavy work runs on the vault's worker.
     */
    fun newAutoBackup(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.AutoBackupModel? = null

    /** Memories on or off in [vault]'s area, on its worker; [onDone] on the main thread with whether it was kept. */
    fun setMemories(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setMemoriesOn(on) }.isSuccess)
    }

    /** "Where they show": [place] shown or not in [vault]'s area (§27.1 `hidden_places`), on its worker; [onDone] as [setMemories]'s. */
    fun setSmartPlace(vault: UnlockedVaultV2, place: com.cairnlabs.core.format.v2.SmartPlace, shown: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setSmartPlace(place, shown) }.isSuccess)
    }

    /**
     * Looks at what [vault] holds that no model has looked at yet (§27.3), only while it is unlocked and the app is on
     * screen. The host has one loop for each open vault and ends it inside the lock. Nothing happens without a model.
     */
    fun startSmartIndex(vault: UnlockedVaultV2) {}

    /**
     * Where [feature]'s model files are on this phone (Owner 2026-12-25: each is downloaded once, when the owner turns
     * the feature on). Snapshot state. A platform that carries its models, or has none, says ready.
     */
    fun modelDownload(feature: com.cairnlabs.core.smart.SmartFeature): com.cairnlabs.core.smart.ModelDownload =
        com.cairnlabs.core.smart.ModelDownload.READY

    /**
     * Downloads what [feature] is missing (CLAUDE.md rule 3, third exception). Only on the owner's word: its switch
     * turned on after its size was shown, or Download or Retry pressed in Smart features. Main thread.
     */
    fun downloadModels(feature: com.cairnlabs.core.smart.SmartFeature) {}

    /** Stops [feature]'s download (its switch was turned off); what came stays for next time. Main thread. */
    fun cancelModelDownload(feature: com.cairnlabs.core.smart.SmartFeature) {}

    /** Bytes of downloaded model files on this phone, for "Remove downloaded models". Snapshot state. */
    val modelBytesOnPhone: Long get() = 0L

    /** Stops every download and deletes every model file; [onDone] on the main thread. The caller turns the features off first. */
    fun removeModels(onDone: () -> Unit) = onDone()

    /**
     * Stops [feature]'s download and deletes its model files, no other's; [onDone] on the main thread. The caller turns the
     * feature off first. It waits for another feature's download to end; [downloadModels] before that keeps the files.
     */
    fun removeModel(feature: com.cairnlabs.core.smart.SmartFeature, onDone: () -> Unit) = onDone()

    /** Free space on this phone, for the Downloads page; null when it cannot be told. */
    val freeBytes: Long? get() = null

    /**
     * "Delete the saved ..." for [kind] (a [com.cairnlabs.core.format.v2.SmartShard] kind): takes out what that feature saved in
     * [vault]'s area and turns it off, on its worker; [onDone] on the main thread with whether it was done.
     */
    fun deleteSmartResults(vault: UnlockedVaultV2, kind: Long, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.deleteSmartResults(kind) }.isSuccess)
    }

    /**
     * How many items each kind has a saved result for in [vault]'s area, also of a feature that is off (its results are kept,
     * §27.3); on its worker, [onDone] on the main thread, not called once the vault locked.
     */
    fun smartSaved(vault: UnlockedVaultV2, onDone: (Map<Long, Int>) -> Unit) {
        onDone(com.cairnlabs.core.format.v2.SmartShard.CARRIED.associateWith { vault.smartSaved(it) })
    }

    /** This build supports text reading, so Smart features offers "Read text in photos" (its models are downloaded: [modelDownload]). */
    val textReadingAvailable: Boolean get() = false

    /** How far text reading is in the open area, for Smart features; null when nothing is known. Snapshot state. */
    val textReadingProgress: com.cairnlabs.core.smart.SmartProgress? get() = null

    /** Text reading on or off in [vault]'s area (§27.1), on its worker; [onDone] on the main thread with whether it was kept. */
    fun setTextReading(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setTextReadingOn(on) }.isSuccess)
    }

    /** Smart features offers "Find colours in photos" (no model needed). */
    val coloursAvailable: Boolean get() = false

    /** How far finding colours is in the open area; null when nothing is known. Snapshot state. */
    val coloursProgress: com.cairnlabs.core.smart.SmartProgress? get() = null

    /** Colours on or off in [vault]'s area (§27.1 `colours_on`), on its worker; [onDone] on the main thread with whether it was kept. */
    fun setColours(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setColoursOn(on) }.isSuccess)
    }

    /** This build supports photo search, so Smart features offers it (its models are downloaded: [modelDownload]). */
    val photoSearchAvailable: Boolean get() = false

    /** How far photo search is in the open area; null when nothing is known. Snapshot state. */
    val photoSearchProgress: com.cairnlabs.core.smart.SmartProgress? get() = null

    /** Photo search on or off in [vault]'s area (§27.1 `photo_search_on`); [onDone] on the main thread with whether it was kept. */
    fun setPhotoSearch(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setPhotoSearchOn(on) }.isSuccess)
    }

    /** This build supports speech to text, so Smart features offers "Turn speech into text" (§27.2.4; models: [modelDownload]). */
    val speechAvailable: Boolean get() = false

    /** How far speech to text is in the open area; null when nothing is known. Snapshot state. */
    val speechProgress: com.cairnlabs.core.smart.SmartProgress? get() = null

    /** Speech to text on or off in [vault]'s area (§27.1 `speech_on`); [onDone] on the main thread with whether it was kept. */
    fun setSpeech(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setSpeechOn(on) }.isSuccess)
    }

    /** This build supports face grouping, so Smart features offers "Group photos by face" (§27.2.5; models: [modelDownload]). */
    val facesAvailable: Boolean get() = false

    /** This build has Smart search, so Get started has its step. */
    val smartSearchAvailable: Boolean get() = photoSearchAvailable || facesAvailable || textReadingAvailable || speechAvailable || coloursAvailable

    /** How far face grouping is in the open area; null when nothing is known. Snapshot state. */
    val facesProgress: com.cairnlabs.core.smart.SmartProgress? get() = null

    /**
     * Face grouping on or off in [vault]'s area (§27.1 `faces_on`). Off keeps the faces and every name in the vault, shown and
     * searched nowhere until it is on again; [deleteSmartResults] is what takes them out (§27.3, §27.9). [onDone] on the main thread.
     */
    fun setFaces(vault: UnlockedVaultV2, on: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setFacesOn(on) }.isSuccess)
    }

    /**
     * The People page (§27.9): each person in [vault]'s photos, worked out on the phone from the saved faces; [fresh]
     * groups them again if faces came since. Off the main thread; [onDone] on the main thread, null when face grouping
     * is off, cannot run, or the vault locked.
     */
    fun people(vault: UnlockedVaultV2, fresh: Boolean, onDone: (List<com.cairnlabs.core.smart.face.PersonShown>?) -> Unit) = onDone(null)

    /** Hides [person] from the People page and search, or shows them again; [onDone] with whether it was kept. */
    fun hidePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, hidden: Boolean, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.editSmartPeople { com.cairnlabs.core.smart.face.PeopleNames.withHidden(it, person, hidden) } }.getOrDefault(false))
    }

    /**
     * "Not Anna" (docs/SMART_CORRECTIONS_SPEC.md): takes [photos] out of [person], whose faces in them are never theirs
     * again. For someone named or hidden only: nobody else is kept. [onDone] on the main thread, with what came of it.
     */
    fun notThisPerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.notThisPerson(person, photos) })

    /** "Add to person": [photos] are [person]'s whole, also where no face was found. As [notThisPerson]. */
    fun addToPerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.addToPerson(person, photos) })

    /**
     * "Who is this?": the faces found in [photo], each with whom it is shown as now; [onDone] on the main thread. Empty: no
     * face was found, so only [addToPerson] can place it. Null as [people]'s.
     */
    fun facesIn(vault: UnlockedVaultV2, photo: com.cairnlabs.core.format.ObjectId, onDone: (List<com.cairnlabs.core.smart.face.FaceInPhoto>?) -> Unit) = onDone(null)

    /** "Who is this?" answered: the face of [who] is [name]'s, someone here (in any case) or a new person. [onDone] on the main thread. */
    fun nameFace(vault: UnlockedVaultV2, who: com.cairnlabs.core.smart.face.FaceInPhoto, name: String, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Face(who, name)) })

    /** Rename on [person]'s own page or the People page, with an Undo: joins them with whoever has [name] ([Corrected.renamed]). [onDone] on the main thread. */
    fun renamePerson(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, name: String, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Person(person, name)) })

    /** The owner said yes to [ask], which [nameFace], [renamePerson] or [addToNewPerson] came back with ([Corrected.ask]). [onDone] on the main thread. */
    fun agreeToJoin(vault: UnlockedVaultV2, ask: com.cairnlabs.core.engine.v2.HiddenJoin, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.nameOrAsk(ask) })

    /** "Choose thumbnail": [item], a photo or video of [person], who has a name, is shown for them; null: the automatic one. [onDone] on the main thread. */
    fun choosePersonThumb(vault: UnlockedVaultV2, person: com.cairnlabs.core.smart.face.PersonShown, item: com.cairnlabs.core.format.ObjectId?, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.choosePersonThumb(person, item) })

    /** As [choosePersonThumb], for the category named [category]. */
    fun chooseCategoryThumb(vault: UnlockedVaultV2, category: String, item: com.cairnlabs.core.format.ObjectId?, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.chooseCategoryThumb(category, item) })

    /** "Not in Dogs": takes [photos] out of the category named [category]; they stay in the vault. [onDone] on the main thread. */
    fun removeFromCategory(vault: UnlockedVaultV2, category: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.removeFromCategory(category, photos) })

    /** "Add to category": puts [photos] into the category named [category], first in it. [onDone] on the main thread. */
    fun addToCategory(vault: UnlockedVaultV2, category: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.addToCategory(category, photos) })

    /** "New name" for chosen photos: a new person called [name] has [photos] whole. [onDone] on the main thread. */
    fun addToNewPerson(vault: UnlockedVaultV2, name: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.Photos(name, photos)) })

    /** "Add a category" for chosen photos: a new category called [name] with [photos] in it. [onDone] on the main thread. */
    fun addToNewCategory(vault: UnlockedVaultV2, name: String, photos: Set<com.cairnlabs.core.format.ObjectId>, onDone: (Corrected) -> Unit) =
        onDone(corrected { vault.addToNewCategory(name, photos) })

    /** Undo of any correction, with its [Corrected.undo]; [onDone] on the main thread, false when it changed again since. */
    fun undoCorrection(vault: UnlockedVaultV2, undo: CorrectionUndo, onDone: (Boolean) -> Unit) =
        onDone(runCatching { vault.undoCorrection(undo) }.getOrDefault(false))

    /**
     * A round picture of [face] for the People page, cut in memory from a small decode of its photo. [onLoaded] on the
     * main thread, null if there is none. The answer lets go of the picture; a lock lets go of every one.
     */
    fun faceCrop(vault: UnlockedVaultV2, face: com.cairnlabs.core.smart.face.FaceRef, onLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit): () -> Unit {
        onLoaded(null)
        return {}
    }

    /**
     * Show text for a recording (Owner 2026-12-25): what speech to text saved for [item], read on [vault]'s worker;
     * [onDone] on the main thread, null when it could not be read or the vault locked.
     */
    fun transcript(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (com.cairnlabs.core.smart.speech.TranscriptShown?) -> Unit) = onDone(null)

    /**
     * Finds the photos [terms] describe in [vault] (photo search), off the main thread; [onDone] on the main thread with
     * the hits (null: photo search is off or cannot run). The host also sets [com.cairnlabs.core.find.ItemSearch.meaning].
     */
    fun searchByMeaning(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) = onDone(null)

    /** Notes whose whole text holds [terms] (Smart search), off the main thread; [onDone] on the main thread. */
    fun searchNoteText(vault: UnlockedVaultV2, terms: List<String>, onDone: (com.cairnlabs.core.smart.photo.MeaningHits?) -> Unit) = onDone(null)

    /** Saves the Categories album's list (§27.8) off the main thread; [onDone] on the main thread with whether it was saved. */
    fun setSmartCategories(vault: UnlockedVaultV2, categories: List<com.cairnlabs.core.format.v2.SmartCategory>, onDone: (Boolean) -> Unit) = onDone(false)

    /** The Categories album: each category with its photos; [onDone] on the main thread, null when photo search cannot run. */
    fun categorize(
        vault: UnlockedVaultV2,
        categories: List<com.cairnlabs.core.format.v2.SmartCategory>,
        onDone: (List<Pair<com.cairnlabs.core.format.v2.SmartCategory, List<com.cairnlabs.core.format.ObjectId>>>?) -> Unit,
    ) = onDone(null)

    /**
     * Why reading is paused now, for Smart features and Smart search: null while it may run. Snapshot state. Reading
     * runs only while the vault is open and the app on screen; it also waits while the phone is hot, or the battery is
     * low and not charging (Owner 2026-12-24).
     */
    val smartPause: SmartPause? get() = null

    /**
     * A reading run is asked for, planning or reading in the open vault ([com.cairnlabs.core.smart.SmartIndexer.busy]).
     * True in the same moment as what caused it (a finished download, a switch, new photos), so Read now sees no gap.
     * Snapshot state.
     */
    val smartReading: Boolean get() = false

    /**
     * Read now: while [on], the screen stays on and auto-lock is held off, only while that screen is shown. Never past
     * the screen turning off or the app leaving the screen, which lock the vault as always.
     */
    fun setReadNow(on: Boolean) {}

    /**
     * The lines read from a photo, with their places ([com.cairnlabs.core.smart.text.PhotoShownText]), read on [vault]'s
     * worker; [onDone] on the main thread, null when they could not be read or the vault locked.
     */
    fun photoText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PhotoTextLine>?) -> Unit) = onDone(null)

    /**
     * The PDF reader's Text view: [item]'s text page by page ([com.cairnlabs.core.smart.text.PdfShownText]), read on
     * [vault]'s worker; [onDone] on the main thread with the pages (null when they could not be read or the vault
     * locked) and whether text reading has not reached this PDF yet.
     */
    fun pdfText(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2, onDone: (List<com.cairnlabs.core.smart.text.PdfPageText>?, notRead: Boolean) -> Unit) = onDone(null, false)

    /** [text] put on the clipboard, marked sensitive; [onDone] at once with what to say, or null. Main thread. */
    fun copyText(text: String, onDone: (String?) -> Unit) = onDone(COPY_PDF_TEXT_FAILED)

    /** Indexing is off because two runs in a row never ended (stop after two crashes); Vault > Smart features says so. */
    fun smartStoppedAfterCrashes(): Boolean = false

    /** The owner turned smart features on again after [smartStoppedAfterCrashes]. */
    fun restartSmartFeatures() {}

    /**
     * Sets the open vault's backup reminder to [days] (P10.4): an index commit on the vault's
     * worker; [onDone] runs on the main thread with whether it worked. Tests run it inline.
     */
    fun setBackupReminderDays(vault: UnlockedVaultV2, days: Long, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.setAreaSettings(com.cairnlabs.core.backup.BackupReminder.withDays(vault.manifest.areaSettings, days)) }.isSuccess)
    }

    fun newChangeSecretFlow(vault: UnlockedVaultV2): ChangeSecretFlow

    /** Settings > Recovery words (P19.4); null where the platform cannot save a file or ask for the secret. */
    fun newRecoveryWordsFlow(vault: UnlockedVaultV2): com.cairnlabs.core.recovery.RecoveryWordsFlow? = null

    /** Setting up a decoy from Settings (P15.1); its Argon2id and commits run on the vault's worker. */
    fun newDecoySetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoySetupFlow

    /**
     * Deletes [vault]'s decoy, and the decoy's own decoy with it (P15.1, spec §2), on the vault's
     * worker. [onDone] runs on the main thread with whether it finished; a delete cut short is
     * finished by trying again, or by the next unlock. Tests run it inline.
     */
    fun deleteDecoy(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.deleteDecoy() }.isSuccess)
    }

    /**
     * Whether the fingerprint opens [vault]'s own area (P12.1b part 2, the decoy note), read on the vault's worker
     * under its change lock. [onDone] runs on the main thread. Tests run it inline.
     */
    fun fingerprintOpens(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        onDone(com.cairnlabs.core.protection.FingerprintDecoyNote.opensThisArea(vault))
    }

    /**
     * Whether "Find my decoy" exists here (P15.1). False on iPhone (Owner, 2026-12-29), in every area alike: a repaired decoy
     * can take back the vault above it, and "Delete the decoy" then erases that one. A repair then says nothing of a decoy, and
     * the row says what it says at the next unlock.
     */
    val findsLostDecoy: Boolean get() = true

    /** "Find my decoy", after a repair that lost the index (P15.1, spec §10.4). Null where [findsLostDecoy] is false. */
    fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow?

    /** Setting up or changing the duress PIN of [vault]'s decoy (P15.2); its check and commits run on the vault's worker. */
    fun newDuressSetup(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DuressSetupFlow

    /**
     * Removes the duress PIN of [vault]'s decoy (P15.2, plan D4), on the vault's worker. [onDone] runs
     * on the main thread with whether it finished; one cut short still shows "On", and removing
     * again finishes it. Tests run it inline.
     */
    fun removeDuress(vault: UnlockedVaultV2, onDone: (Boolean) -> Unit) {
        onDone(runCatching { vault.removeDuressSecret() }.isSuccess)
    }

    /** Items (photos, videos, documents) another app shared to the vault, waiting for an unlock and Save (P9.2). */
    val incoming: com.cairnlabs.core.imports.IncomingShare

    /**
     * Another app's share while the vault is locked (P17.3): Save to vault (into the locked inbox), Unlock first, or
     * Cancel. Null where there is no locked inbox: the share then waits for an unlock (P9.2).
     */
    val lockedShare: com.cairnlabs.core.imports.LockedShareModel? get() = null

    /**
     * The pass after an unlock's fold-in (P17.3 fix round, [com.cairnlabs.core.imports.AfterFoldIn]): items shared
     * while locked get `added_at` = now, `modified_on_import` and a PDF's page count, in one index commit, on the
     * vault's worker. [onChanged] runs on the main thread when anything was set, so the screens re-read the index.
     * Tests run it inline.
     */
    fun afterFoldIn(vault: UnlockedVaultV2, onChanged: () -> Unit) {
        val changed = com.cairnlabs.core.imports.AfterFoldIn.run(vault, nowMillis(), ::pdfPageCount)
        afterUnlockHistory(vault)
        if (changed) onChanged()
    }

    /**
     * Unlock history (P17.5, plan E4 and E5), run by [afterFoldIn] on the vault's worker, after the fold-in: this
     * area's waiting wrong-guess events are merged into its hidden history item with this unlock (when "Unlock
     * history" is on) and deleted for good. Every failure is swallowed: a lock part-way only stops it, and the
     * events still waiting are merged at the next unlock.
     */
    fun afterUnlockHistory(vault: UnlockedVaultV2) {
        runCatching { com.cairnlabs.core.history.UnlockHistory.afterUnlock(vault, nowMillis(), settings().unlockHistory) }
    }

    /**
     * Auto-delete timers (P18.9, plan F9): deletes for good what has run out ([com.cairnlabs.core.gallery.Timers.sweep]),
     * on the vault's worker, then calls [onDone] on the main thread with how many went (null: it failed; 0: nothing).
     * Run after [afterFoldIn] on each unlock (the worker is one queue, so after it) and once a minute while the vault
     * is open. Tests run it inline.
     */
    fun sweepTimers(vault: UnlockedVaultV2, timers: com.cairnlabs.core.gallery.TimerActions?, minute: Boolean, onDone: (Int?) -> Unit) {
        onDone(com.cairnlabs.core.gallery.Timers.sweepFor(vault, nowMillis(), timers, minute))
    }

    /**
     * P34.6: one sync of [vault] with its Drive set ([com.cairnlabs.core.backup.auto.DeviceSync]), on the vault's
     * Drive thread, after the unlock's sweeps. [onChanged] runs on the main thread when another phone's changes came in,
     * so the screens re-read the index. Does nothing where there is no Drive, and in tests.
     *
     * Step 2, part B ([com.cairnlabs.core.backup.auto.CLOUD_ITEMS]): then it asks Drive nothing. What a job fetched while the vault was locked is
     * merged ([com.cairnlabs.core.backup.auto.DeviceSync.openFromLists]), and the sweep that [sweepTimers] was asked for after the unlock
     * is done in there, behind the merge, as is the one of Recently deleted.
     */
    fun syncDrive(vault: UnlockedVaultV2, onChanged: () -> Unit) {}

    /**
     * Step 2, part A: opens [vault]'s items that are only in a backup. Null while [com.cairnlabs.core.backup.auto.CLOUD_ITEMS] is off, for
     * a decoy, and in tests. Only [openCloud] asks for it. It may read a file: not on the main thread.
     */
    fun newCloudOpen(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.CloudOpen? = null

    /**
     * docs/PLAN_CLOUD_3.md: [newCloudOpen] and [downloads] of [vault] as one, for its pages. [onReady] once, on the main thread; null where there is nothing of this. The caller
     * closes it.
     */
    fun openCloud(vault: UnlockedVaultV2, onReady: (com.cairnlabs.core.ui.CloudParts?) -> Unit) =
        onReady(newCloudOpen(vault)?.let { com.cairnlabs.core.ui.CloudParts(vault, it, { downloads(vault) }, worker = { task -> task() }, main = { task -> task() }) })

    /**
     * Step 2, part C: what comes to this phone from [vault]'s backup and stays ([com.cairnlabs.core.backup.auto.DownloadQueue]). Null while the switch is off, for a
     * decoy, in tests, and right after an unlock, until the lists are merged. Main thread.
     */
    fun downloads(vault: UnlockedVaultV2): com.cairnlabs.core.backup.auto.DownloadQueue? = null

    /**
     * P36.18: the whole of [item] as Drive would get it at [quality], for the page "Photo quality on Drive". [onDone] on the
     * main thread: the JPEG, its bytes the caller's to wipe, or null when the photo goes as it is ([quality] is Original, the
     * copy is not smaller, it moves, has a see-through part, or this phone cannot decode it) and when the vault locked.
     */
    fun photoAtQuality(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        quality: com.cairnlabs.core.quality.PhotoQuality,
        onDone: (com.cairnlabs.core.edit.EditedPhoto?) -> Unit,
    ) = onDone(null)

    /**
     * P36.18: [jpeg], a photo of [vault], as a picture bounded as the viewer's are. [onDone] on the main thread, always: null
     * when it cannot be read or the vault locked. Its close erases it, and so does a lock. [jpeg] is still the caller's to wipe.
     */
    fun showJpeg(
        vault: UnlockedVaultV2,
        jpeg: ByteArray,
        onDone: (com.cairnlabs.core.engine.ThumbnailLease<androidx.compose.ui.graphics.ImageBitmap>?) -> Unit,
    ) = onDone(null)

    /** P34.7: what the last Drive sync saw, as Compose state; null before one (or where there is no Drive). */
    val driveSyncView: com.cairnlabs.core.backup.auto.DriveSyncView? get() = null

    /** §26.12: a sync of this opening has ended, and the phone that a restore was to remove is still in the backup, as far as this one knows. Compose state. */
    val otherPhoneStays: Boolean get() = false

    /** P34.7: "Remove" on the Devices page. [onDone] on the main thread: whether the phone was removed. */
    fun removeSyncDevice(vault: UnlockedVaultV2, device: com.cairnlabs.core.sync.DeviceView, onDone: (Boolean) -> Unit) { onDone(false) }

    /** P34.7: the owner's answer on deletes another phone made, held by the guard: on the [asked] the page counted. [onDone] on the main thread. */
    fun decideHeldDeletes(vault: UnlockedVaultV2, keep: Boolean, asked: Int, onDone: (Boolean) -> Unit) { onDone(false) }

    /** What waits for that answer now, counted anew; [driveSyncView] says the same from then on. [onDone] on the main thread. */
    fun countHeldDeletes(vault: UnlockedVaultV2, onDone: (com.cairnlabs.core.sync.HeldDeletes) -> Unit) { onDone(com.cairnlabs.core.sync.HeldDeletes.NONE) }

    /**
     * The owner lets the deletes go through that the last step showed as [seen]. [onDone] on the main thread: null when that is done or failed; else nothing was deleted, for
     * something changed since, and this is what waits now.
     */
    fun deleteHeld(vault: UnlockedVaultV2, seen: com.cairnlabs.core.sync.HeldDeletes, onDone: (com.cairnlabs.core.sync.HeldDeletes?) -> Unit) { onDone(null) }

    /** P34.7: the owner read that another phone took over the backup. */
    fun dismissRevokedNotice(vault: UnlockedVaultV2) {}

    /** "Delete after…" and "Keep" for the ⋮ menus of an open vault (P18.9), in the phone's time zone. */
    fun newTimerActions(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.TimerActions =
        com.cairnlabs.core.gallery.TimerActions(vault, now = ::nowMillis)

    /** A stored PDF's page count, opened in memory as the reader opens it ([openPdf]); 0 if it cannot be read. Worker thread. */
    fun pdfPageCount(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): Int =
        when (val open = openPdf(vault, item)) {
            is com.cairnlabs.core.files.PdfOpen.Opened -> open.doc.use { it.pageCount }
            else -> 0
        }

    /** Sharing clean copies of items out of an open vault (P9.1). */
    fun newShare(vault: UnlockedVaultV2): com.cairnlabs.core.share.ShareModel

    /**
     * Opening one file in another app (P16.5), through a temp copy in
     * `share/` that is deleted when that app comes back, when no app takes
     * it, and on every lock. The host tells the newest one about a lock.
     */
    fun newOpenInApp(vault: UnlockedVaultV2): com.cairnlabs.core.share.OpenInAppModel

    /**
     * Exports one file (P16.5): the system "save as" picker opens under rule
     * 5's file-picker grace with the file's name suggested, and its content is
     * streamed from the vault into the document chosen there; an unfinished
     * document is deleted. [onDone] runs on the main thread, once. Where there
     * is no file picker, [com.cairnlabs.core.files.ExportOutcome.CANCELLED].
     */
    fun exportFile(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        onDone: (com.cairnlabs.core.files.ExportOutcome) -> Unit,
    ) {
        onDone(com.cairnlabs.core.files.ExportOutcome.CANCELLED)
    }

    /**
     * Saves the 12 [words] as the one-page recovery words file (P19.2): the system "save as" picker opens under rule
     * 5's file-picker grace with "Recovery words.pdf" suggested, and the page is written straight into the document
     * chosen there. Works with no vault yet (setup) as well as with one open. [onDone] runs on the main thread, once.
     * The caller keeps [words] until then and wipes them after. Where there is no file picker, CANCELLED.
     */
    fun saveRecoveryWords(words: List<String>, onDone: (com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit) {
        onDone(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED)
    }

    /**
     * Crop and rotate one photo (P16.7). [width] × [height] is the photo's
     * shape as shown; [onSaved] runs on the main thread with the new item.
     */
    fun newPhotoEdit(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        width: Float,
        height: Float,
        onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit,
    ): com.cairnlabs.core.edit.PhotoEditModel

    /**
     * Check and Copy for the fingerprint on every Details sheet (P18.8). Check reads on the vault's I/O thread;
     * Copy puts the fingerprint on the clipboard marked sensitive.
     */
    fun newFingerprintCheck(vault: UnlockedVaultV2): com.cairnlabs.core.fingerprint.FingerprintModel

    /** Keeps the screen on, or lets it sleep again (P16.7's slideshow). Holds nothing else. */
    fun setKeepScreenOn(on: Boolean)

    /** Keeps the window upright while the camera or the scanner is open (P36.13); a phone's always is. */
    fun setKeepUpright(on: Boolean) {}

    /** The Recently deleted screen for an open vault (P16.2). */
    fun newRecentlyDeleted(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.RecentlyDeletedModel<androidx.compose.ui.graphics.ImageBitmap>

    /** The storage screen for an open vault (P16.6). */
    fun newStorage(vault: UnlockedVaultV2): com.cairnlabs.core.storage.StorageModel

    /** Private gallery 3a: Storage's Similar photos; null hides it. */
    fun newSimilarPhotos(vault: UnlockedVaultV2): com.cairnlabs.core.storage.SimilarPhotosModel<androidx.compose.ui.graphics.ImageBitmap>? = null

    /** The Unlock history page's list for an open vault (P17.5). */
    fun newUnlockHistory(vault: UnlockedVaultV2): com.cairnlabs.core.history.UnlockHistoryModel

    /**
     * The sound recorder (P18.1): records straight into [vault], encrypted as
     * it goes, never a plaintext file. [onSaved] runs on the main thread after
     * each saved recording. Leaving the app stops and saves it before the lock.
     */
    fun newAudioRecorder(
        vault: UnlockedVaultV2,
        onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit,
        onLost: () -> Unit,
    ): com.cairnlabs.core.audio.AudioRecorderModel = com.cairnlabs.core.audio.AudioRecorderModel(
        newCapture = { com.cairnlabs.core.audio.NoAudioCapture },
        beginDraft = { com.cairnlabs.core.audio.RecordingDraft.inVault(vault.beginItem()) },
        makeThumbnail = { null },
        markFavourite = { id -> vault.setFavourite(id, true) },
        main = { it() },
        clock = { 0L },
        onSaved = onSaved,
        onLost = onLost,
    )

    /** The Audio tab's list of recordings (P18.1). */
    fun newAudioLibrary(vault: UnlockedVaultV2): com.cairnlabs.core.audio.AudioLibrary =
        com.cairnlabs.core.audio.AudioLibrary(vault, now = { 0L })

    /** The Notes tab's Journal view (P18.4), with days in the phone's time zone. */
    fun newJournalLibrary(vault: UnlockedVaultV2): com.cairnlabs.core.notes.JournalLibrary =
        com.cairnlabs.core.notes.JournalLibrary(vault, now = { 0L }, zoneOffsetMs = { 0 })

    /** The Files tab's list (P16.5), with dates in the phone's time zone. */
    fun newFilesLibrary(vault: UnlockedVaultV2): com.cairnlabs.core.files.FilesLibrary =
        com.cairnlabs.core.files.FilesLibrary(vault, now = { 0L })

    /**
     * The Files tab (P16.5) over [library], adding through [import] (a
     * [newFileImport]). PDFs open through [openPdf] and text is read on the
     * vault's worker.
     */
    fun newFilesTab(
        vault: UnlockedVaultV2,
        library: com.cairnlabs.core.files.FilesLibrary,
        import: com.cairnlabs.core.imports.ImportModel,
    ): com.cairnlabs.core.files.FilesTabModel = com.cairnlabs.core.files.FilesTabModel(
        vault = vault,
        library = library,
        import = import,
        openPdf = { openPdf(vault, it) },
        deleteOriginals = ::deleteOriginals,
        worker = { it() },
        main = { it() },
    )

    /**
     * P34.4: combine and split for a scan's menu in Files (spec S9, S10), on the vault's worker. [onChanged] gets the
     * new PDFs on the main thread.
     */
    fun newScanTools(
        vault: UnlockedVaultV2,
        allowance: com.cairnlabs.core.limits.ItemAllowance,
        onChanged: (List<com.cairnlabs.core.format.v2.ItemV2>) -> Unit,
    ): com.cairnlabs.core.scan.ScanToolsModel = com.cairnlabs.core.scan.ScanToolsModel(
        vault = vault,
        worker = { it() },
        main = { it() },
        now = { 0L },
        allowance = allowance,
        onChanged = onChanged,
    )

    /**
     * P33.12: "Offer to Delete Originals" on the Storage page: whether the app asks after an import from Files; null where
     * there is no such switch (Android, for now). Off keeps the originals without asking; it never deletes one.
     */
    fun asksAboutOriginals(): Boolean? = null

    fun changeAsksAboutOriginals(on: Boolean) {}

    /**
     * P33.22: the host draws the page after the first camera itself (iPhone: the proof only, no shortcut and no price, then
     * Photos with nothing said). Android never sets it: there Ember draws the pages.
     */
    val startPagesElsewhere: Boolean get() = false

    /** P33.12: true when the host does [action] on a tab it draws itself; false leaves it to the shared screens. */
    fun firstActionElsewhere(action: com.cairnlabs.core.ui.FirstAction): Boolean = false

    /**
     * P33.12: a scan was saved and the Files tab is on screen; [folder] is where it went and [open] the file to open, or
     * null. True when the host draws the Files tab itself and shows them there; false leaves it to the shared screens.
     */
    fun scanFinished(folder: com.cairnlabs.core.format.ObjectId?, open: com.cairnlabs.core.format.v2.ItemV2?): Boolean = false

    /** The Notes tab's list (P18.3). */
    fun newNotesLibrary(vault: UnlockedVaultV2): com.cairnlabs.core.notes.NotesLibrary = com.cairnlabs.core.notes.NotesLibrary(vault)

    /**
     * Editing one note (P18.3), or a new one of [kind] when [item] is null.
     * It saves itself on close, and on leaving the app before the lock.
     */
    fun newNoteEditor(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2?,
        kind: Long,
        onSaved: () -> Unit,
        onLost: () -> Unit,
    ): com.cairnlabs.core.notes.NoteEditorModel = com.cairnlabs.core.notes.NoteEditorModel(
        vault, item, kind, worker = { it() }, main = { it() }, clock = { 0L }, onSaved = onSaved, onLost = onLost,
    )

    /**
     * The free limits of [vault]'s area (Phase 11 §4): the same object for as long as the vault is open, so every add
     * path sees the others. Tests: no limits.
     */
    fun itemAllowance(vault: UnlockedVaultV2): com.cairnlabs.core.limits.ItemAllowance = com.cairnlabs.core.limits.ItemAllowance.none()

    /** The gallery for an open vault (P6.1). */
    fun newGallery(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.GalleryModel<androidx.compose.ui.graphics.ImageBitmap>

    /** P36.18: for a page that only shows photos to choose from: it does not take the app's own gallery's place. The caller disposes it. */
    fun newThumbnails(vault: UnlockedVaultV2): com.cairnlabs.core.gallery.GalleryModel<androidx.compose.ui.graphics.ImageBitmap>

    /**
     * Opens the photo picker under rule 5's grace token (P6.2 decision 3) and
     * reports what came back. [onResult] runs on the main thread.
     */
    fun pickMedia(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit)

    /** Importing into an open vault (P6.2); [onAdded] runs on the main thread after each item. */
    fun newImport(vault: UnlockedVaultV2, onAdded: () -> Unit): com.cairnlabs.core.imports.ImportModel

    /**
     * Opens the system file picker for several files of any type under rule
     * 5's file-picker grace (P16.5). [PickResult.Locked][com.cairnlabs.core.imports.PickResult.Locked]
     * if the grace ran out while it was open. [onResult] runs on the main thread.
     */
    fun pickFiles(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {
        onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
    }

    /**
     * The system file picker for several sound files, under the same grace as [pickFiles].
     * [onResult] runs on the main thread.
     */
    fun pickAudioFiles(onResult: (com.cairnlabs.core.imports.PickResult) -> Unit) {
        onResult(com.cairnlabs.core.imports.PickResult.Cancelled)
    }

    /**
     * Adding picked sound files from the phone as recordings in the Audio tab (FEEDBACK 2026-11-17):
     * each keeps its own name; its length is read by the phone; it has no waveform picture. [onAdded]
     * runs on the main thread after each item.
     */
    fun newAudioImport(vault: UnlockedVaultV2, onAdded: () -> Unit): com.cairnlabs.core.imports.ImportModel =
        com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            importOne = { _, _ -> com.cairnlabs.core.imports.ImportItemResult.FAILED },
            worker = { it() },
            main = { it() },
            holdIdle = { ({}) },
            onAdded = onAdded,
        )

    /**
     * Adding picked files into an open vault (P16.5): photos and videos go to
     * the library as [newImport] adds them, everything else becomes a file.
     * [onAdded] runs on the main thread after each item. [source] is recorded on
     * the files it adds (the picker, or another app's share).
     */
    fun newFileImport(vault: UnlockedVaultV2, onAdded: () -> Unit, source: Long = com.cairnlabs.core.format.v2.ItemV2.SOURCE_IMPORT): com.cairnlabs.core.imports.ImportModel =
        com.cairnlabs.core.imports.ImportModel(
            vault = vault,
            importOne = { _, _ -> com.cairnlabs.core.imports.ImportItemResult.FAILED },
            worker = { it() },
            main = { it() },
            holdIdle = { ({}) },
            onAdded = onAdded,
            fromOtherApp = source == com.cairnlabs.core.format.v2.ItemV2.SOURCE_SHARE_IN,
        )

    /**
     * Deletes the originals of files just added ([ImportModel.addedHandles][com.cairnlabs.core.imports.ImportModel.addedHandles]),
     * where their provider allows it (P16.5). [onResult] runs on the main thread.
     */
    fun deleteOriginals(handles: List<Any>, onResult: (com.cairnlabs.core.files.OriginalsResult) -> Unit) {
        onResult(com.cairnlabs.core.files.OriginalsResult(0, handles.map { com.cairnlabs.core.files.displayName(it.toString()) }))
    }

    /**
     * Opens a PDF item for the in-vault reader (P16.5), in memory only, never
     * a file. Worker thread. The vault's lock closes what it returns.
     */
    fun openPdf(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.files.PdfOpen =
        com.cairnlabs.core.files.PdfOpen.Unsupported

    /**
     * The photo viewer for [items] (the gallery's, or Recently deleted's), opened at [start] (P6.3). Its
     * decoded photos live in a cache the vault wipes on lock.
     */
    fun newViewer(
        vault: UnlockedVaultV2,
        items: () -> List<com.cairnlabs.core.format.v2.ItemV2>,
        start: Int,
    ): com.cairnlabs.core.viewer.ViewerModel<androidx.compose.ui.graphics.ImageBitmap>

    /**
     * Playback for one video in the viewer (P6.4). No player exists until it
     * is played; playing holds the idle lock and keeps the screen on.
     */
    fun newVideo(vault: UnlockedVaultV2, item: com.cairnlabs.core.format.v2.ItemV2): com.cairnlabs.core.viewer.VideoModel

    /** The secure surface a playing [model] draws into (P6.4 decision 5). */
    @androidx.compose.runtime.Composable
    fun VideoSurface(model: com.cairnlabs.core.viewer.VideoModel, modifier: androidx.compose.ui.Modifier)

    /**
     * The vault's own camera screen (P7.1). Nothing opens until its screen
     * starts it. Photos go into [vault] (P7.2); [onSaved] runs on the main
     * thread after each one, so the grid refreshes.
     */
    fun newCamera(vault: UnlockedVaultV2, onSaved: () -> Unit, scan: com.cairnlabs.core.camera.ScanTarget? = null): com.cairnlabs.core.camera.CameraModel

    /**
     * A document scan for the open vault (P18.6): pages held in memory only, saved as one PDF. The camera's Scan
     * mode and a photo's "Make a scan" each make one; its [com.cairnlabs.core.scan.ScanModel.end] wipes every page.
     */
    fun newScan(vault: UnlockedVaultV2, onSaved: (com.cairnlabs.core.format.v2.ItemV2) -> Unit): com.cairnlabs.core.scan.ScanModel

    /** A picker, share sheet or another system screen the app opened is in front, or about to be (P36.20): a grace is held. */
    val systemScreenOpen: Boolean get() = false

    /**
     * One photo taken by the phone's own camera app (P8.6), straight into the
     * open vault, never the gallery. Asks for CAMERA first if needed, and holds
     * rule 5's camera grace (at most 60 s) while the camera app is open.
     * [onDone] runs on the main thread, once. A second request while one is
     * open or saving is refused with [com.cairnlabs.core.camera.PhoneCameraOutcome.BUSY].
     */
    fun takePhoneCameraPhoto(onDone: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit) {
        onDone(com.cairnlabs.core.camera.PhoneCameraOutcome.NO_CAMERA_APP)
    }

    /**
     * One video recorded by the phone's own camera app (P8.7), straight into
     * the open vault, never the gallery. **The vault stays unlocked behind the
     * camera for as long as it records, with no time limit**; only the screen
     * turning off locks it, and the video is then deleted, not saved
     * (CLAUDE.md rule 5). [onProgress] gets 0..1 while the video is encrypted
     * after the camera comes back; [onDone] runs once. Both on the main thread.
     */
    fun recordPhoneCameraVideo(onProgress: (Float) -> Unit, onDone: (com.cairnlabs.core.camera.PhoneCameraOutcome) -> Unit) {
        onDone(com.cairnlabs.core.camera.PhoneCameraOutcome.NO_CAMERA_APP)
    }

    /**
     * True once when this launch found a phone-camera photo or video that was never saved because Android closed the
     * app while the phone's camera was open (P21 phone check F7). Asked at each unlock; false after the first yes.
     */
    fun takePhoneCameraCutShort(): Boolean = false

    /** The secure live preview of an open [model] (P7.1 decision 3). */
    @androidx.compose.runtime.Composable
    fun CameraPreview(model: com.cairnlabs.core.camera.CameraModel, modifier: androidx.compose.ui.Modifier)

    /** Hides or shows the status and navigation bars, for the viewer (P6.3). */
    fun setSystemBarsHidden(hidden: Boolean)

    /**
     * Dark status and navigation bar icons when [light] (the light theme), light
     * icons otherwise: the dark theme, the camera and the viewer (P8.2).
     */
    fun setLightSystemBars(light: Boolean) {}

    /**
     * The brand's typeface, Inter (P21.1), loaded from the app's bundled
     * assets. Null (tests, or a load failure) falls back to the system face.
     */
    val brandFont: androidx.compose.ui.text.font.FontFamily? get() = null

    /**
     * The Ember redesign (docs/android-ember-plan.md): true only on Android, so every other platform keeps the
     * original look. Each Ember branch in the UI reads `emberUi()`, which follows this.
     */
    val emberUi: Boolean get() = false

    /** Ember's Light / Dark / System choice. Only the Ember app stores one; elsewhere the theme follows the phone. */
    fun themeMode(): com.cairnlabs.core.ui.ember.ThemeMode = com.cairnlabs.core.ui.ember.ThemeMode.SYSTEM

    fun setThemeMode(mode: com.cairnlabs.core.ui.ember.ThemeMode) {}

    /** Ember's calmer motion (Settings > Appearance > Reduce motion): short fades in place of slides. */
    fun reduceMotion(): Boolean = false

    fun setReduceMotion(on: Boolean) {}

    /**
     * Private gallery 2b: the Photos grid's chosen column count, one number for the whole app, kept outside the vault and the
     * same in every area, so it says nothing about one. Null: the default.
     */
    fun photoGridColumns(): Int? = null

    fun setPhotoGridColumns(columns: Int?) {}

    /**
     * P36.10: one item's picture for the page right after the first capture, decrypted into memory only: the photo
     * itself, else its thumbnail. [onLoaded] runs on the main thread, null if there is none. The answer lets go of the
     * picture and wipes it, and is called as the page goes; a lock wipes it at once.
     */
    fun pictureOf(
        vault: UnlockedVaultV2,
        item: com.cairnlabs.core.format.v2.ItemV2,
        onLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit,
    ): () -> Unit {
        onLoaded(null)
        return {}
    }

    /** Phase 31: the welcome's bundled pictures, loaded as it draws them. Null (tests) draws plain blocks. */
    fun newOnboardingImages(): com.cairnlabs.core.ui.onboarding.OnboardingImages? = null

    /**
     * While [handler] is set, the system Back gesture calls it instead of
     * leaving the app (P6.3: Back closes the viewer). Null restores the default.
     */
    fun setBackHandler(handler: (() -> Unit)?)

    /**
     * P33.11: the vault's camera is open ([handoff]) or closed (null), for a host that draws the camera itself (the
     * iPhone's SwiftUI camera, `VaultApp`'s `cameraElsewhere`). Compose then draws nothing for it. Main thread.
     */
    fun cameraShown(handoff: com.cairnlabs.core.camera.CameraHandoff?) {}

    /** P33.11: true where the host draws the camera, the scanner and the corner's photo itself ([cameraShown]). */
    val cameraElsewhere: Boolean get() = false

    /** P33.11: the host's own Camera button asks for the camera here; `VaultApp` opens it and calls [cameraAskTaken]. */
    val cameraAsk: com.cairnlabs.core.camera.CameraAsk? get() = null

    fun cameraAskTaken() {}

    /** P33.11: the photo opened from the camera's corner, for a host that draws it itself, or null once it is closed. */
    fun cameraPhotoShown(photo: com.cairnlabs.core.camera.CameraPhoto?) {}

    /**
     * P22.4: what Android 14's predictive Back gesture draws while the finger is still down, for the owner of
     * Back that has something to show (the viewer, and Ember's pages, P36.4). [setBackHandler] clears it, so a new owner
     * of Back never inherits one; set it after the handler. Below Android 14 nothing calls it, and Back simply
     * commits through the handler.
     */
    fun setBackPreview(preview: BackPreview?) {}

    /** Fingerprint unlock (P5.4b). */
    val fingerprint: com.cairnlabs.core.unlock.Fingerprint
}

/** The edge a Back gesture came from; NONE for a button or three-button navigation. */
enum class BackEdge { LEFT, RIGHT, NONE }

/**
 * P22.4: the predictive Back gesture as it happens (Android 14 and later). [started] when the finger leaves the
 * edge, [progress] from 0 to 1 as it moves, and [cancelled] if it goes back; a commit arrives as the Back handler
 * itself, and then [committed]. Main thread.
 */
interface BackPreview {
    fun started(edge: BackEdge)
    fun progress(fraction: Float)
    fun cancelled()

    /** P36.4: the Back handler has just run. An owner whose handler did not leave puts its page back. */
    fun committed() {}
}

/** What copying text says. */
const val COPY_TEXT_DONE = "Text copied."
const val COPY_TEXT_FAILED = "No text could be copied from this photo."
const val COPY_PDF_TEXT_FAILED = "No text could be copied from this PDF."

/** Why Smart features' reading waits (AppHost.smartPause). */
enum class SmartPause { HOT, BATTERY_LOW }

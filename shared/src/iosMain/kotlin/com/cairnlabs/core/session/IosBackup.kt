package com.cairnlabs.core.session

import com.cairnlabs.core.backup.auto.driveStatusLine
import com.cairnlabs.core.backup.auto.maskAccount

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.backup.BackupCheckModel
import com.cairnlabs.core.backup.BackupExportModel
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.ExportResult
import com.cairnlabs.core.backup.ExportStep
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.intervalLabel
import com.cairnlabs.core.backup.exportResultText
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.ui.IphoneBackupStep
import com.cairnlabs.core.ui.IphoneBackupTop
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.ui.backupChanges
import com.cairnlabs.core.ui.backupPageView
import com.cairnlabs.core.ui.beforeFirstBackup
import com.cairnlabs.core.ui.iphoneBackupMessage
import com.cairnlabs.core.ui.iphoneBackupTop
import com.cairnlabs.core.ui.iphoneBackupView
import com.cairnlabs.core.ui.iphoneCase

/** One line of a list of choices: what Swift gives back, and what it shows. */
class IosChoice internal constructor(val value: Int, val title: String)

/** One phone in the Drive backup, for the SwiftUI list (build 23): its place, name and line; never its id. */
class IosPhone internal constructor(val index: Int, val name: String, val line: String, val removable: Boolean)

/**
 * P33.14a: the "Backup and Recovery" page (`iosApp/Cairn/Vault/BackupPage.swift`): the folder, how often, Back Up Now,
 * saving one backup file, checking one, and the reminder. Kept by [IosVaultTab] for as long as the tab is.
 *
 * It looks the same in every vault: where the phone's backup is not this vault's, the switch turns itself off again with
 * the message of any folder that cannot be used, and nothing is stored (THREAT_MODEL T5; [AutoBackupModel]). Main thread.
 */
class IosBackup internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val open: Boolean get() = !closed && !vault.isLocked

    private val auto: AutoBackupModel = host.newAutoBackup(vault)
    private val export: BackupExportModel = host.newBackupExport(vault)
    private val check: BackupCheckModel = host.newBackupCheck(vault)

    private var reminder by mutableStateOf(vault.manifest.areaSettings?.backupReminderDays ?: 0L)
    private var reminderFailed by mutableStateOf(false)

    /** What the ring last counted from: the vault itself is not observed, so an item added while the page shows draws it anew. */
    private var seen by mutableStateOf(backupChanges(vault, host.nowMillis()))

    fun watched(): Any? {
        auto.visible; auto.state; auto.busy; auto.message; auto.backingUp; auto.copying(DestinationKind.FOLDER)
        auto.requestedLine(DestinationKind.FOLDER)
        auto.copying(DestinationKind.DRIVE); auto.requestedLine(DestinationKind.DRIVE); auto.showingDriveNotice
        export.step; export.progress; export.result
        check.running; check.progress; check.result
        reminder; reminderFailed; seen
        host.driveSyncView; removingPhone; holdingDeletes
        return null
    }

    /** Every 2 s while the page shows, and when the tab comes back. */
    fun refresh() {
        if (!open) return
        auto.refresh()
        seen = backupChanges(vault, host.nowMillis())
    }

    /**
     * The page is left: what it was following is forgotten. A copy to the folder goes on. A file being saved stops: the page
     * has no way out while it is, since anything else saved meanwhile would wait behind it, so this is only for a lock.
     */
    fun left() {
        if (saving) host.stopBackupWork()
        auto.clearMessage()
        auto.forgetRequests()
        forgetFirst()
    }

    internal fun close() {
        closed = true
        host.stopBackupWork()
        check.stop()
    }

    // ---- The ring (P33.22), and what the Vault tab's card says ----

    /** This visit saw the vault before its first backup, so the first one that finishes shows the happy cat. */
    private var sawNoBackup = false

    /** The visit is over: the happy cat is not shown again. */
    internal fun forgetFirst() {
        sawNoBackup = false
    }

    /** Everything the page's top shows, from one reading: read it once for each drawing. */
    val top: IphoneBackupTop
        get() {
            if (!open) return IphoneBackupTop.GONE
            val now = host.nowMillis()
            val view = backupPageView(auto, now, vault.wordsSaved, changes = backupChanges(vault, now))
            if (beforeFirstBackup(iphoneBackupView(view))) sawNoBackup = true
            return iphoneBackupTop(view, ready, backingUp, sawNoBackup, vault.manifest.lastBackupAt)
        }

    /** The ring's main button, but for [IphoneBackupStep.WORDS], whose page Swift opens. */
    fun runMain() {
        when (top.mainStep) {
            IphoneBackupStep.CHOOSE_FOLDER -> chooseFolder()
            IphoneBackupStep.BACK_UP -> backUpNow()
            IphoneBackupStep.WORDS, IphoneBackupStep.PAGE, IphoneBackupStep.NOTHING -> Unit
        }
    }

    val folderOn: Boolean get() = auto.state.folder != null

    /** The folder's own name; "" while there is none. */
    val folderName: String get() = auto.state.folder?.label.orEmpty()

    /** A backup opens only with the 12 words, so none is made before they are saved (P19.5). */
    val wordsSaved: Boolean get() = open && vault.wordsSaved
    val ready: Boolean get() = open && auto.visible && !auto.busy
    private val backingUp: Boolean get() = auto.backingUp

    fun backUpNow() {
        if (ready && (folderOn || driveOn) && wordsSaved) auto.backUpNow()
    }

    // ---- Google Drive (build 22, P33.14b): Android's model, iPhone's sign-in ----

    /** A client ID is in this build: without one the row says so and cannot be turned on. */
    val driveSetUp: Boolean get() = host.driveConfigured
    val driveOn: Boolean get() = auto.state.drive != null

    /** The account, masked, and where its backup stands; "Off" while there is none. */
    val driveLine: String
        get() {
            val drive = auto.state.drive ?: return if (driveSetUp) VaultWords.OFF else VaultWords.DRIVE_NOT_SET_UP
            val stands = auto.requestedLine(DestinationKind.DRIVE) ?: driveStatusLine(drive, host.nowMillis(), auto.copying(DestinationKind.DRIVE))
            return maskAccount(drive.account) + "\n" + stands
        }

    /** Google refused the renewal key: the quiet Reconnect line shows, and nothing opens by itself. */
    val driveNeedsSignIn: Boolean get() = open && auto.driveNeedsSignIn

    fun reconnectDrive() {
        if (ready && driveNeedsSignIn) auto.signInAgain()
    }

    /** The question before Google's page opens, once. */
    val askingDrive: Boolean get() = open && auto.showingDriveNotice

    fun turnDriveOn() {
        if (ready && wordsSaved && driveSetUp && !driveOn) auto.turnDriveOn()
    }

    fun confirmDrive() = auto.confirmDriveNotice()
    fun cancelDrive() = auto.dismissDriveNotice()

    /** After its question. The copy on Drive stays unless [delete]. */
    fun turnDriveOff(delete: Boolean) {
        if (ready && driveOn) auto.turnDriveOff(delete)
    }

    val mobileData: Boolean get() = auto.state.driveOnMobileData
    fun setMobileData(on: Boolean) {
        if (ready && on != mobileData) auto.setDriveOnMobileData(on)
    }

    // ---- Phones in the Drive backup (build 23, Android's P34.7) ----

    private val sync: com.cairnlabs.core.backup.auto.DriveSyncView? get() = if (open && driveOn) host.driveSyncView else null
    private var removingPhone by mutableStateOf(false)
    private var holdingDeletes by mutableStateOf(false)

    /** "Phones using this backup": shown once a sync has seen at least this phone, and not after another took over. */
    val phonesShown: Boolean get() = sync?.let { v -> !v.revoked && v.devices.any { !it.revoked } } ?: false
    val phonesCount: Int get() = sync?.devices?.count { !it.revoked } ?: 0
    val phonesDetail: String get() = if (phonesCount <= 1) "Only this phone" else "This phone and ${phonesCount - 1} more"
    val phonesIntro: String get() = com.cairnlabs.core.ui.DEVICES_INTRO

    /** This phone first, then the others by when they were last seen, then removed ones. */
    val phones: List<IosPhone>
        get() = com.cairnlabs.core.ui.orderedDevices(sync?.devices.orEmpty()).mapIndexed { i, d ->
            IosPhone(i, com.cairnlabs.core.ui.deviceName(d), com.cairnlabs.core.ui.deviceLine(d), removable = !d.isThisPhone && !d.revoked)
        }

    val removingAPhone: Boolean get() = removingPhone

    /** Build 24: another phone uses this copy too, so deleting it from Drive deletes that phone's backup as well. */
    val driveShared: Boolean get() = (sync?.devices?.count { !it.revoked && !it.isThisPhone } ?: 0) > 0

    /**
     * After its question: [index] stops writing to the backup at its next sync. Nothing is deleted from it or from Drive
     * (§26.7). [name] must still match, so a list that moved under the owner's finger removes nothing.
     */
    fun removePhone(index: Int, name: String) {
        val view = sync ?: return
        if (removingPhone || !ready) return
        val d = com.cairnlabs.core.ui.orderedDevices(view.devices).getOrNull(index) ?: return
        if (d.isThisPhone || d.revoked || com.cairnlabs.core.ui.deviceName(d) != name) return
        removingPhone = true
        host.removeSyncDevice(vault, d) { ok ->
            removingPhone = false
            if (!ok) reminderFailed = true
        }
    }

    /** Another phone deleted many items at once; they wait here until the owner answers (§26.8). Null when none wait. */
    val heldDeletesText: String? get() = sync?.takeIf { it.heldDeletes > 0 }?.let { com.cairnlabs.core.ui.HeldWords.notice(it.held) }
    val heldDeletesCount: Int get() = sync?.heldDeletes ?: 0
    val holdingAnswer: Boolean get() = holdingDeletes

    /** Keep them on every phone ([keep]), or delete them here too, after its own question. */
    fun answerHeldDeletes(keep: Boolean) {
        if (holdingDeletes || !ready || heldDeletesCount == 0) return
        holdingDeletes = true
        host.decideHeldDeletes(vault, keep) { ok ->
            holdingDeletes = false
            if (!ok) reminderFailed = true
        }
    }

    /** Another phone took this one off the backup; everything here stays. */
    val revokedText: String? get() = if (open && host.driveSyncView?.revoked == true) com.cairnlabs.core.ui.REVOKED_NOTICE else null
    fun dismissRevoked() {
        if (open) host.dismissRevokedNotice(vault)
    }

    /** An older Cairn on another phone writes the backup, so this one waits. */
    val oldAppText: String? get() = if (sync?.oldAppSeen == true) com.cairnlabs.core.ui.OLD_APP_NOTICE else null

    // ---- Automatic ----

    /** Build 23 (parked): iCloud is set up in this build and on this phone, so the page asks iCloud Drive or a folder. */
    val iCloudOffered: Boolean get() = com.cairnlabs.core.backup.auto.IosICloud.available()
    val iCloudChosen: Boolean get() = auto.state.folder?.treeUri == com.cairnlabs.core.backup.auto.IosICloud.MARK

    /** Back up to the app's iCloud Drive folder: the same sealed set as a folder, with no picker. */
    fun chooseICloud() {
        if (!ready || !wordsSaved || !iCloudOffered) return
        host.chooseICloudNext()
        if (folderOn) auto.chooseFolderAgain() else auto.turnFolderOn()
    }

    fun chooseFolder() {
        if (!ready || !wordsSaved) return
        if (folderOn) auto.chooseFolderAgain() else auto.turnFolderOn()
    }

    /** After its question. The copy in the folder stays. */
    fun turnFolderOff() {
        if (ready && folderOn) auto.turnFolderOff()
    }

    val intervals: List<IosChoice>
        get() = CHOICES.let { if (auto.state.interval in it) it else it + auto.state.interval }
            .map { IosChoice(it.ordinal, iphoneCase(intervalLabel(it))) }
    val interval: Int get() = auto.state.interval.ordinal
    fun changeInterval(value: Int) {
        val next = BackupInterval.entries.getOrNull(value) ?: return
        if (ready && next != auto.state.interval) auto.setInterval(next)
    }

    /** Said once: a folder that cannot be used, a change that could not be saved. */
    val problem: String?
        get() = if (reminderFailed) AutoBackupModel.COULD_NOT_SAVE else auto.message?.let { iphoneBackupMessage(it, auto.state, surelyMain = open && vault.isSurelyMain) }

    fun dismissProblem() {
        reminderFailed = false
        auto.clearMessage()
    }

    // ---- By hand ----

    val saving: Boolean get() = export.step == ExportStep.WRITING || export.step == ExportStep.CHECKING
    val savingLine: String get() = if (export.step == ExportStep.CHECKING) VaultWords.CHECKING_FILE else VaultWords.SAVING_FILE
    val savedPart: Float get() = export.progress

    fun saveFile() {
        if (open && wordsSaved && !export.running && !check.running) {
            export.dismiss()
            export.start()
        }
    }

    fun stopSaving() = host.stopBackupWork()

    /** How saving ended, to say once, or null. */
    val saveResult: String?
        get() {
            val result = export.result ?: return null
            val text = exportResultText(result, export.partialDeleted, export.documentName)
            val kept = result == ExportResult.SAVED_AND_CHECKED || result == ExportResult.SAVED_NOT_CHECKED
            return if (kept && export.documentName.isNotEmpty()) "$text ${VaultWords.savedAs(export.documentName)}" else text
        }

    fun dismissSaveResult() = export.dismiss()

    val checking: Boolean get() = check.running
    val checkedPart: Float get() = check.progress

    fun checkFile() {
        if (open && !export.running) check.start()
    }

    fun stopChecking() = check.stop()

    val checkResult: String? get() = check.result?.let(VaultWords::checkText)

    fun dismissCheckResult() = check.dismiss()

    // ---- The reminder ----

    val reminders: List<IosChoice>
        get() = BackupReminder.CHOICES.let { if (reminder in it) it else it + reminder }
            .map { IosChoice(it.toInt(), iphoneCase(BackupReminder.choiceLabel(it))) }
    val reminderDays: Int get() = reminder.toInt()

    fun changeReminder(days: Int) {
        if (!open || days.toLong() == reminder) return
        val before = reminder
        reminder = days.toLong()
        host.setBackupReminderDays(vault, days.toLong()) { ok ->
            if (!ok && open) {
                reminder = before
                reminderFailed = true
            }
        }
    }

    private companion object {
        val CHOICES = listOf(BackupInterval.AFTER_CHANGES, BackupInterval.DAILY, BackupInterval.WEEKLY, BackupInterval.NEVER)
    }
}

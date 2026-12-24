package com.cairnlabs.core.session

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
import com.cairnlabs.core.ui.iphoneBackupTop
import com.cairnlabs.core.ui.iphoneBackupView
import com.cairnlabs.core.ui.iphoneCase

/** One line of a list of choices: what Swift gives back, and what it shows. */
class IosChoice internal constructor(val value: Int, val title: String)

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
        export.step; export.progress; export.result
        check.running; check.progress; check.result
        reminder; reminderFailed; seen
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
        if (ready && folderOn && wordsSaved) auto.backUpNow()
    }

    // ---- Automatic ----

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
        get() = if (reminderFailed) AutoBackupModel.COULD_NOT_SAVE else auto.message?.let(VaultWords::backupMessage)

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

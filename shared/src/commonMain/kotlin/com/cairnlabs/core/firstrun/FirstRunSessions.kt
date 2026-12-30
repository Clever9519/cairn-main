package com.cairnlabs.core.firstrun

import com.cairnlabs.core.AppHost
import com.cairnlabs.core.AppNav
import com.cairnlabs.core.backup.RestoreFlow
import com.cairnlabs.core.backup.RestoreStep
import com.cairnlabs.core.setup.KeepPicks
import com.cairnlabs.core.setup.SetupFlow
import com.cairnlabs.core.setup.SetupStep
import com.cairnlabs.core.ui.BackgroundSignal
import com.cairnlabs.core.ui.SecretPurpose
import com.cairnlabs.core.unlock.RepairFlow
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.RepairStep

/*
 * P33.9: the first-run flows opened and closed for the iPhone's SwiftUI screens, as `VaultApp.kt`'s `Setup`, `Unlock`,
 * `Restore` and `Repair` do for Android's: the flow is made from the host, started, told when the app goes to the
 * background (which wipes a half-entered secret), and disposed when its screen goes. What a flow ends in goes to the
 * same [AppNav] steps. A Swift view model holds one session and calls [FlowSession.close] when the page goes.
 * Main thread.
 */

/**
 * The lifetime of one flow on screen: [start] now, [onBackground] each time the app goes to the background, [dispose]
 * once at [close]. Kept apart from the flows so the order can be tested.
 */
class FlowSession(
    background: BackgroundSignal,
    start: () -> Unit,
    private val onBackground: () -> Unit,
    private val dispose: () -> Unit,
) {
    private var closed = false
    private val removeBackground: () -> Unit

    init {
        start()
        removeBackground = background { if (!closed) onBackground() }
    }

    val isClosed: Boolean get() = closed

    fun close() {
        if (closed) return
        closed = true
        removeBackground()
        dispose()
    }
}

/** First-run setup: the welcome pages, the new PIN or pattern, the 12 words, creating the vault. */
class SetupSession internal constructor(host: AppHost, nav: AppNav, shuffle: () -> Boolean) {
    val flow: SetupFlow
    val secret: NewSecretModel
    private val session: FlowSession

    init {
        var made: SetupFlow? = null
        flow = host.newSetupFlow(
            onCreated = { vault ->
                host.vaultReady(vault)
                nav.created(made?.picks ?: KeepPicks.DEFAULT)
                nav.setupFinished()
            },
            onAlreadyExists = nav::setupFinished,
        ).also { made = it }
        secret = NewSecretModel(
            flow, SecretPurpose.SETUP, confirming = { flow.step == SetupStep.CONFIRM }, shuffle = shuffle,
            page = { if (flow.warned) SetupStep.ENTER else flow.step },
        )
        session = FlowSession(
            host.background,
            start = flow::start,
            onBackground = {
                secret.background()
                flow.onBackground()
            },
            dispose = {
                secret.close()
                flow.dispose()
            },
        )
    }

    // The buttons, each only on the step that offers it, so a second quick tap is ignored rather than refused
    // (the flows `check` their step, and on iPhone an uncaught refusal ends the app).

    fun wroteDown() {
        if (flow.step == SetupStep.SHOW_PHRASE && flow.wordsShown && flow.keepAsk == null) flow.wroteDown()
    }

    fun skip() {
        if (flow.step == SetupStep.SHOW_PHRASE) flow.skip()
    }

    /** Build 15 (Owner): "Save as a File" on setup's words page too, as Android's; Apple's folder picker opens. */
    fun saveAsFile() {
        if (flow.step == SetupStep.SHOW_PHRASE && flow.keepAsk == null) flow.saveAsFile()
    }

    /** Apple's folder picker is open, saving the words. */
    val savingFile: Boolean get() = flow.step == SetupStep.SAVING_FILE

    fun skipConfirmed() {
        if (flow.step == SetupStep.CONFIRM_SKIP) flow.skipConfirmed()
    }

    fun skipCancelled() {
        if (flow.step == SetupStep.CONFIRM_SKIP) flow.skipCancelled()
    }

    fun keepWords() {
        if (flow.step == SetupStep.SHOW_PHRASE && flow.keepAsk != null) flow.keepWords()
    }

    fun removeWords() {
        if (flow.step == SetupStep.SHOW_PHRASE && flow.keepAsk != null) flow.removeWords()
    }

    fun retry() {
        if (flow.step == SetupStep.FAILED) flow.retry()
    }

    /**
     * The recovery word in place [i] (from 0), only while the words page shows them after Show; else null. One word at
     * a time, the wordlist's own string, for SwiftUI to draw and keep nothing (iPhone rule 2, approved 2026-12-21).
     */
    fun wordAt(i: Int): String? = if (flow.wordsShown) flow.words?.getOrNull(i) else null

    /** Reads every field the SwiftUI pages draw, for their `KotlinWatch`. */
    fun watched(): Any? {
        flow.step; flow.error; flow.phraseDiscarded; flow.words; flow.wordsShown; flow.keepAsk; flow.welcomePage
        flow.saveFailed; flow.kind
        secret.watched()
        return null
    }

    fun close() = session.close()
}

/** The unlock screen. A new flow every time it appears, so it reads the counter and `unlock.kind` again. */
class UnlockSession internal constructor(host: AppHost, nav: AppNav, shuffle: () -> Boolean) {
    val model: UnlockScreenModel
    private val session: FlowSession

    init {
        val flow = host.newUnlockFlow(nav::unlocked, nav::erased, nav::upgrade)
        model = UnlockScreenModel(flow, shuffle)
        session = FlowSession(host.background, start = model::opened, onBackground = model::background, dispose = model::close)
    }

    fun watched(): Any? = model.watched()

    fun close() = session.close()
}

/** Restore from a backup file or folder (P10.2). */
class RestoreSession internal constructor(val flow: RestoreFlow, private val nav: AppNav, host: AppHost, shuffle: () -> Boolean) {
    val secret = NewSecretModel(
        flow, SecretPurpose.RESTORE, confirming = { flow.step == RestoreStep.CONFIRM }, shuffle = shuffle,
        page = { if (flow.warned) RestoreStep.ENTER else flow.step },
    )
    val words = TwelveWordModel()
    private val session = FlowSession(
        host.background,
        start = flow::start,
        onBackground = {
            secret.background()
            val before = flow.step
            flow.onBackground()
            // As Android's word page, which leaves with its step: typed words go when the words page is not the one
            // left on screen (the flow wiped the phrase and went back to it, or another page was up).
            if (before != RestoreStep.PHRASE || flow.step != before) words.clear()
        },
        dispose = {
            words.clear()
            secret.close()
            flow.dispose()
        },
    )

    /** Back, or Cancel where the page offers it: a step back, else the restore ends. */
    fun back() {
        if (!flow.back()) nav.restoreCancelled()
    }

    fun cancel() = nav.restoreCancelled()

    /** Reads every field the SwiftUI pages draw, for their `KotlinWatch`. */
    fun watched(): Any? {
        flow.step; flow.error; flow.copyProgress; flow.restoredItems; flow.totalItems; flow.unreadableItems
        flow.missingThumbnails; flow.newestOfSeveral; flow.checking; flow.fileVerified; flow.neededBytes; flow.availableBytes
        flow.driveSets; flow.chosenSet
        secret.watched()
        words.watched()
        return null
    }

    /** "Continue" under the twelve words. */
    fun submitWords() {
        val list = words.words() ?: return
        if (flow.step == RestoreStep.PHRASE && !flow.checking) flow.phraseEntered(list)
    }

    // The buttons, each only on the step that offers it (a second quick tap is ignored, not refused).

    fun chooseFolder() {
        if (flow.step == RestoreStep.START || flow.step == RestoreStep.NEEDS_SCREEN_LOCK) flow.chooseFolder()
    }

    fun chooseFile() {
        if (flow.step == RestoreStep.START || flow.step == RestoreStep.NEEDS_SCREEN_LOCK) flow.chooseFile()
    }

    fun chooseAgain() {
        if (flow.step == RestoreStep.NEEDS_SCREEN_LOCK) flow.chooseAgain()
    }

    fun copyToPhone() {
        if (flow.step == RestoreStep.OFFER_COPY) flow.copyToPhone()
    }

    fun declineCopy() {
        if (flow.step == RestoreStep.OFFER_COPY) flow.declineCopy()
    }

    fun agreeToPartial() {
        if (flow.step == RestoreStep.CONSENT) flow.agreeToPartial()
    }

    // ---- From Google Drive (iPhone build 22, as Android's P10.9 and P35.20) ----

    /** The start page offers Google Drive: a client ID is in this build. */
    val canRestoreFromDrive: Boolean get() = flow.canRestoreFromDrive

    fun chooseDrive() {
        if (canRestoreFromDrive && (flow.step == RestoreStep.START || flow.step == RestoreStep.NEEDS_SCREEN_LOCK)) flow.chooseDrive()
    }

    /** "Choose a backup": one line for each set on the account, the newest first ("Last upload today · 2.40 GB"). */
    fun driveSetLines(now: Long): List<String> = flow.driveSets.map { com.cairnlabs.core.ui.driveSetText(it.lastUploadAt, it.bytes, now) }

    fun chooseSet(index: Int) {
        if (flow.step != RestoreStep.CHOOSE_SET) return
        flow.driveSets.getOrNull(index)?.let(flow::chooseSet)
    }

    /** Back from "Choose a backup", or from the question about other phones with one set. */
    fun backToStart() {
        if (flow.step == RestoreStep.CHOOSE_SET || flow.step == RestoreStep.OTHER_PHONES) flow.backToStart()
    }

    /** "Are you still using another phone with this backup?": false keeps both in step, true uses only this phone. */
    fun replaceOthers(replace: Boolean) {
        if (flow.step == RestoreStep.OTHER_PHONES) flow.chooseReplaceOthers(replace)
    }

    /** Above the twelve words when the backup is on Drive: how much it downloads. Null for a file or folder. */
    val downloadLine: String? get() = flow.chosenSet?.let { com.cairnlabs.core.ui.driveDownloadText(it.bytes) }

    fun retry() {
        if (flow.step == RestoreStep.FAILED && flow.canRetry) flow.retry()
    }

    fun close() = session.close()
}

/** The recovery-words reset ("Forgot PIN?") or repair (P5.3). */
class RepairSession internal constructor(host: AppHost, private val nav: AppNav, val reason: RepairReason, shuffle: () -> Boolean) {
    val flow: RepairFlow = host.newRepairFlow(reason, { nav.repaired(reason, it) }, nav::upgrade)
    val secret = NewSecretModel(
        flow, SecretPurpose.REPAIR, confirming = { flow.step == RepairStep.CONFIRM }, shuffle = shuffle,
        page = { if (flow.warned) RepairStep.ENTER else flow.step },
        refused = { flow.inUse },
        waiting = ::waiting,
    )
    val words = TwelveWordModel()
    private val session = FlowSession(
        host.background,
        start = flow::start,
        onBackground = {
            secret.background()
            flow.onBackground()
            words.clear() // Also those typed on the page that stays: whoever opens the app again may not see or use them.
        },
        dispose = {
            words.clear()
            secret.close()
            flow.dispose()
        },
    )

    /** Back, or Cancel where the page offers it: a step back, else back to the unlock screen. */
    fun back() {
        if (!flow.back()) nav.repairCancelled()
    }

    fun cancel() = nav.repairCancelled()

    /** As Change PIN's: the auto-wipe is never named. */
    private fun waiting(): String? = waitLine(flow.status.remainingMs(), flow.status.failedAttempts, wipeArmed = false, inUse = flow.inUse)

    /**
     * Over the twelve words when they are asked again after a refused choice: why, and the wait. Null: none. Time alone changes
     * it, so read it on a timer.
     */
    fun wordsNotice(): String? =
        listOfNotNull(if (flow.inUse) com.cairnlabs.core.protection.DecoySetupFlow.IN_USE else null, waiting()).joinToString(" ").ifEmpty { null }

    /** The vault's key file is too damaged for the words to tell (the failure page words it so). */
    val headerTooDamaged: Boolean
        get() = flow.unrepairableReason == com.cairnlabs.core.engine.VaultUnrepairableException.Reason.HEADER_TOO_DAMAGED

    /** Reads every field the SwiftUI pages draw, for their `KotlinWatch`. */
    fun watched(): Any? {
        flow.step; flow.error; flow.unreadableCount; flow.unrepairableReason; flow.checking; flow.inUse; flow.status.remainingMs()
        secret.watched()
        words.watched()
        return null
    }

    fun submitWords() {
        val list = words.words() ?: return
        if (flow.step == RepairStep.PHRASE && !flow.checking) flow.phraseEntered(list)
    }

    fun agreeToLeaveOut() {
        if (flow.step == RepairStep.CONSENT) flow.agreeToLeaveOut()
    }

    fun retry() {
        if (flow.step == RepairStep.FAILED && flow.error != com.cairnlabs.core.unlock.RepairError.UNREPAIRABLE) flow.retry()
    }

    fun close() = session.close()
}

/**
 * Opens the sessions above for one host and its navigation. [shuffle] is read each time a PIN pad draws its keys
 * ("Shuffle the PIN keypad", P15.5).
 */
class FirstRunSessions(private val host: AppHost, private val nav: AppNav) {
    private val shuffle: () -> Boolean = { runCatching { host.settings().shuffleKeypad }.getOrDefault(false) }

    /** The pattern trail is drawn while drawing (Settings; P5.4). */
    fun showPatternTrail(): Boolean = runCatching { host.settings().showPatternTrail }.getOrDefault(true)

    /** The kind the unlock screen shows first, for "Everything's back." (a pattern vault reads "duress pattern"). */
    fun unlockKind(): com.cairnlabs.core.unlock.UnlockKind? = runCatching { host.unlockKind() }.getOrNull()

    /** "I Already Have a Backup" is offered where the platform has a file picker. */
    val canRestore: Boolean get() = host.hasFilePicker

    fun openSetup(): SetupSession = SetupSession(host, nav, shuffle)

    fun openUnlock(): UnlockSession = UnlockSession(host, nav, shuffle)

    /** Null where restoring is not possible here; the restore then ends at once, as on Android. */
    fun openRestore(): RestoreSession? {
        val flow = host.newRestoreFlow(nav::restored, nav::restoreFoundVault)
        if (flow == null) {
            nav.restoreCancelled()
            return null
        }
        return RestoreSession(flow, nav, host, shuffle)
    }

    // ---- P33.13: the Vault tab's secret pages (VaultSessions.kt). Null once the vault has locked. ----

    private val hooks = PageHooks(host.background, host::addLockListener)

    fun openChangeSecret(): ChangeSecretSession? =
        host.openVault()?.let { ChangeSecretSession(host.newChangeSecretFlow(it), hooks, shuffle) }

    fun openRecoveryWords(): RecoveryWordsSession? =
        host.openVault()?.let { host.newRecoveryWordsFlow(it) }?.let { RecoveryWordsSession(it, hooks, shuffle) }

    fun openDecoySetup(): DecoySetupSession? = host.openVault()?.let { vault ->
        DecoySetupSession(host.newDecoySetup(vault), hooks, shuffle) { onNote ->
            host.fingerprintOpens(vault) { opens ->
                val says = !vault.isLocked && com.cairnlabs.core.protection.FingerprintDecoyNote.shows(
                    fingerprintOn = host.fingerprint.isOn(),
                    opensThisArea = opens,
                    hasDecoy = com.cairnlabs.core.protection.FingerprintDecoyNote.hasDecoy(vault),
                )
                onNote(if (says) com.cairnlabs.core.protection.FingerprintDecoyNote.DECOY_PAGE else null)
            }
        }
    }

    fun openDuressSetup(): DuressSetupSession? =
        host.openVault()?.let { DuressSetupSession(host.newDuressSetup(it), hooks, shuffle) }

    /** Null on iPhone for now ([com.cairnlabs.core.AppHost.findsLostDecoy]). */
    fun openDecoyFind(): DecoyFindSession? =
        host.openVault()?.let { host.newDecoyFind(it) }?.let { DecoyFindSession(it, hooks, shuffle) }

    /** The reset or repair the unlock screen asked for, or null when none is. */
    fun openRepair(): RepairSession? = nav.repairReason?.let { RepairSession(host, nav, it, shuffle) }
}

/** P33.9: the screens the iPhone draws in SwiftUI; the Compose layer under them draws nothing for these. */
val SWIFTUI_SCREENS: Set<com.cairnlabs.core.AppScreen> = setOf(
    com.cairnlabs.core.AppScreen.SETUP,
    com.cairnlabs.core.AppScreen.UNLOCK,
    com.cairnlabs.core.AppScreen.RESTORE,
    com.cairnlabs.core.AppScreen.RESTORED,
    com.cairnlabs.core.AppScreen.REPAIR,
)

/** For Swift, which cannot ask a Kotlin set easily: true when [screen] is drawn in SwiftUI. */
fun drawnInSwiftUI(screen: com.cairnlabs.core.AppScreen): Boolean = screen in SWIFTUI_SCREENS

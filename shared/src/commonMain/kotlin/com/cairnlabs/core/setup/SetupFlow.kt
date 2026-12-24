package com.cairnlabs.core.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.Argon2idCalibrationException
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.protection.CameraWhileLockedControl
import com.cairnlabs.core.protection.captureWhileLockedOnByDefault
import com.cairnlabs.core.protection.LockedShortcut
import com.cairnlabs.core.protection.ShortcutPinFlow
import com.cairnlabs.core.recovery.SaveWordsOutcome
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.SecretChoice
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore

/** Where first-run setup is (P5.2). In order. */
enum class SetupStep {
    WELCOME,

    /** No screen lock on the phone (decision 1). */
    NEEDS_SCREEN_LOCK,

    /** The PIN pad first (Onboarding v3, P21.33), with "Use a pattern instead"; no page to choose the kind. */
    ENTER,

    /** The choice has warnings, said in place on the entry page (P21.33): "Use anyway", or enter another (P5.1 decision 2). */
    WARNINGS,
    CONFIRM,

    /**
     * The 12 words, with "I've written them down", "Save as a file" and "Later" (P19.3, plan G3). After either way of
     * saving them, [SetupFlow.keepAsk] asks whether to keep them in the app (P21.33).
     */
    SHOW_PHRASE,

    /** The file picker is open to save the words file (P19.2); the app is behind it. */
    SAVING_FILE,

    /** "Skip saving your words?" (plan G5). */
    CONFIRM_SKIP,
    CREATING,

    /** Creation failed; [SetupFlow.error] says why, and [SetupFlow.retry] tries again with nothing lost. */
    FAILED,

    /** The vault exists and has been handed over. */
    DONE,
}

/** How the owner says they saved the words, for the keep-or-remove question's line (P21.33). */
enum class KeepAsk {
    /** "I've written them down". */
    PAPER,

    /** "Save as a file", saved. */
    FILE,
}

enum class SetupError {
    /** The Keystore said "try again" (spec §3.3). */
    KEYSTORE_BUSY,

    /** Not even the format's lowest Argon2id memory could be allocated. */
    NOT_ENOUGH_MEMORY,

    /** Anything else. Retrying is harmless: a half-made vault is swept (spec §9). */
    FAILED,
}

/**
 * First-run setup, as a state machine the JVM tests can drive end to end (P5.2).
 *
 * The order: welcome → what to keep ([KeepPick], P24.2) → screen lock check → pattern or PIN → its warnings →
 * enter it again → the recovery phrase, with "I've written them down", "Save as a file" or "Skip for now"
 * (P19.3, no typing back) → create.
 * Spec §3.3: no vault is created until the owner has chosen one of the three.
 *
 * **Secrets held, and when they go.** The chosen pattern or PIN (a
 * [SecretBytes]) from the confirm step until creation or a Back from the
 * words, and the [RecoveryPhrase] with its word list from the phrase step
 * until creation. Both are wiped when the vault is made, and when setup
 * restarts: the app goes to the background before creation starts
 * ([onBackground], decision 3), or Back reaches the value screens ([back]).
 * None of it is Compose saved state.
 *
 * **Threads.** Every public call is on the main thread. Argon2id calibration
 * and creation run through [worker], one task at a time and in order, so
 * creation always finds the calibration done; results come back through
 * [main].
 *
 * @param onCreated receives the new, unlocked vault; the app hands it to the
 *   lock manager (decision 5).
 * @param onAlreadyExists called if a vault turned out to exist; the app then
 *   shows the locked screen. A vault is never replaced.
 */
class SetupFlow(
    private val store: VaultStoreV2,
    private val kindStore: UnlockKindStore,
    private val platform: SetupPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val calibrate: () -> Argon2idCalibration,
    private val onCreated: (UnlockedVaultV2) -> Unit,
    private val onAlreadyExists: () -> Unit,
    private val newPhrase: () -> RecoveryPhrase = RecoveryPhrase::generate,
    /** P19.2: saves the 12 words as a file through the file picker; the outcome comes on the main thread. */
    private val saveWords: (List<String>, (SaveWordsOutcome) -> Unit) -> Unit = { _, done -> done(SaveWordsOutcome.CANCELLED) },
    /** A monotonic clock in ms, for the file picker's grace (P19.3). */
    private val now: () -> Long = { 0L },
    /** Worker thread: the vault was made, so the Pro trial starts (P11.1b, plan §3.3). Anything it throws is ignored. */
    private val startTrial: () -> Unit = {},
    /** P23.6: the wall clock for the new vault's starter folders; null (tests) makes none. */
    private val starterFoldersAt: () -> Long? = { null },
    /**
     * P24.5 (plan F3.4): "Capture while locked", for the Camera shortcut sheet after the Private camera value page;
     * null (tests, a phone without it) offers no sheet.
     */
    private val shortcutControl: CameraWhileLockedControl? = null,
    /**
     * P24.R (Owner 2026-12-04, "available during 3 days trail and later its pro only"): Pro has ended on this install
     * (the trial was used up and nothing bought), read from the local `pro` file. Then the sheet is not offered, since
     * setup cannot ask for Pro; a first install has not started its trial, so it is offered there.
     */
    private val proEnded: () -> Boolean = { false },
) : ChoosesNewSecret {
    var step by mutableStateOf(SetupStep.WELCOME)
        private set

    override val choice = SecretChoice()

    val kind: UnlockKind get() = choice.kind

    /** The words file could not be written (P19.3); the phrase screen says so. */
    var saveFailed by mutableStateOf(false)
        private set

    var error by mutableStateOf<SetupError?>(null)
        private set

    /**
     * True after leaving the app threw away a phrase that had been shown, so
     * the welcome screen says to cross out the old one.
     */
    var phraseDiscarded by mutableStateOf(false)
        private set

    /** The twelve words while the phrase steps are on screen; null otherwise. Wordlist references, not copies. */
    var words by mutableStateOf<List<String>?>(null)
        private set

    /**
     * "Show the words" was tapped (P21.8b), kept across the file picker and the skip question. It goes with the words
     * (F21): every wipe and every way back from the words hides them again.
     */
    var wordsShown by mutableStateOf(false)
        private set

    /**
     * After "I've written them down" or a saved file (P21.33): the sheet asking whether to keep the words in the app.
     * Null while it is not open. Goes with the words.
     */
    var keepAsk by mutableStateOf<KeepAsk?>(null)
        private set

    /** The value screen showing at [SetupStep.WELCOME], from 0. A restart goes back to the first one. */
    var welcomePage by mutableIntStateOf(0)
        private set

    /**
     * The kinds of paper that get a starter folder (P24.2). No screen offers a choice since P26.2 (audit H7 removed
     * "What you can keep here"), so this stays [KeepPicks.DEFAULT]. Memory only, never saved state or a file. Kept
     * until this flow is disposed so the app can read it for the Ready screen; a restart of setup resets it.
     */
    var picks by mutableStateOf(KeepPicks.DEFAULT)
        private set

    /** Tests drive the folders-by-pick path with it; no screen calls it (P26.2). */
    internal fun togglePick(pick: KeepPick) {
        picks = if (pick in picks) picks - pick else picks + pick
    }

    /**
     * P24.5 (plan F3.4): the launcher's "Add to Home screen?" for the Camera shortcut, from the sheet. Before the vault
     * exists the shortcut opens to "Set up the vault first" and takes nothing; without Pro it asks for Pro.
     */
    val shortcutPins: ShortcutPinFlow? = shortcutControl?.let(::ShortcutPinFlow)

    /** The Camera shortcut sheet is up. Memory only, as its answer. */
    var shortcutAsk by mutableStateOf(false)
        private set
    private var shortcutAsked = false

    /**
     * Leaving the Private camera value page forward (Next or a swipe): the sheet, **once** per setup, and only where the
     * launcher can pin, and only while Pro has not ended (P24.R: free during the trial, Pro after; Owner 2026-12-04).
     */
    fun offerShortcut() {
        if (shortcutAsked || step != SetupStep.WELCOME) return
        if (shortcutControl?.pinSupported() != true) return
        if (runCatching { proEnded() }.getOrDefault(false)) return
        shortcutAsked = true
        shortcutAsk = true
    }

    /** P36.10: Pro has ended on this install, so the pages before the vault do not promise free days again. */
    fun trialUsedUp(): Boolean = runCatching { proEnded() }.getOrDefault(false)

    /** Add on the sheet: "Capture while locked" on, then the launcher's question ([ShortcutPinFlow]). */
    fun addShortcut() {
        if (!shortcutAsk) return
        shortcutAsk = false
        shortcutPins?.start(listOf(LockedShortcut.CAPTURE))
    }

    /** Skip, Back or a tap outside the sheet. Not asked again. */
    fun skipShortcut() {
        shortcutAsk = false
    }

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    /** The confirmed pattern or PIN, from the confirm step until creation. */
    private var candidate: SecretBytes? = null
    private var savingSince = 0L
    private var lastWordsNotSaved = false
    private var lastKeepWords = true
    private var phrase: RecoveryPhrase? = null
    private var disposed = false

    // Written and read on the worker thread only.
    private var calibration: Argon2idCalibration? = null
    private var calibrationFailed = false

    /** Starts Argon2id calibration in the background, so creating does not stall at the end. */
    fun start() {
        worker {
            try {
                calibration = calibrate()
            } catch (_: Argon2idCalibrationException) {
                calibrationFailed = true
            }
        }
    }

    /** Next, Skip and the on-screen Back of the value screens. */
    fun showWelcomePage(page: Int) {
        welcomePage = page.coerceAtLeast(0)
    }

    fun showWords() {
        wordsShown = true
    }

    /** False only on the first value screen (no sheet up), where the system Back may leave the app (F22). */
    val handlesBack: Boolean get() = step != SetupStep.WELCOME || welcomePage > 0 || shortcutAsk

    /**
     * The system Back (F22): the on-screen Back or "Start over" of this step, else the step before. Nothing while the
     * vault is being made or the file picker is open.
     *
     * Back from the words returns to the pattern or PIN and **keeps the same words** in memory, so what was written
     * down stays right. Going back past the pattern-or-PIN choice, to the value screens, drops them and says so, as
     * leaving the app does (F23): from there Back or "I already have a backup" would end this setup unsaid.
     */
    fun back() {
        if (shortcutAsk) return skipShortcut()
        when (step) {
            SetupStep.WELCOME -> showWelcomePage(welcomePage - 1)
            SetupStep.NEEDS_SCREEN_LOCK -> step = SetupStep.WELCOME
            // Back from the PIN pad goes to the last value screen (P26.2), with the entry wiped.
            SetupStep.ENTER -> {
                choice.drop()
                if (phrase != null) restart() else step = SetupStep.WELCOME
            }
            SetupStep.WARNINGS -> tryAnother()
            SetupStep.CONFIRM -> startOver()
            SetupStep.SHOW_PHRASE -> if (keepAsk != null) {
                dismissKeepAsk()
            } else {
                candidate?.close()
                candidate = null
                choice.drop()
                saveFailed = false
                words = null
                wordsShown = false
                step = SetupStep.ENTER
            }
            SetupStep.CONFIRM_SKIP -> skipCancelled()
            SetupStep.FAILED -> step = SetupStep.SHOW_PHRASE
            SetupStep.SAVING_FILE, SetupStep.CREATING, SetupStep.DONE -> Unit
        }
    }

    /** The last value screen's button (and Skip, P24.1): straight to the PIN (P26.2, audit H7). */
    fun continueFromWelcome() {
        phraseDiscarded = false
        if (platform.isScreenLockSet()) startEntry() else step = SetupStep.NEEDS_SCREEN_LOCK
    }

    fun openScreenLockSettings() = platform.openScreenLockSettings()

    /** "Check again" on the screen-lock step. */
    fun recheckScreenLock() {
        if (platform.isScreenLockSet()) startEntry()
    }

    /** The first entry step (P21.33): a PIN, the board's default; a screen reader can only use a PIN anyway. */
    private fun startEntry() {
        choice.drop()
        choice.kind = UnlockKind.PIN
        step = SetupStep.ENTER
    }

    /** "Use a pattern instead" / "Use a PIN instead" on the entry page. */
    override fun choose(kind: UnlockKind) {
        check(step == SetupStep.ENTER || step == SetupStep.WARNINGS)
        choice.drop()
        choice.kind = kind
        step = SetupStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != SetupStep.ENTER) {
            secret.close()
            return
        }
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = SetupStep.WARNINGS
            SecretChoice.Entered.CONFIRM -> step = SetupStep.CONFIRM
        }
    }

    override val warned: Boolean get() = step == SetupStep.WARNINGS

    override fun useAnyway() {
        check(step == SetupStep.WARNINGS)
        step = SetupStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == SetupStep.WARNINGS)
        choice.drop()
        step = SetupStep.ENTER
    }

    /** The second entry, compared in constant time; a match moves on to the phrase. */
    override fun confirmed(secret: SecretBytes) {
        if (step != SetupStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        // After Back from the words (F23) this setup still holds them: the same ones are shown again.
        val p = phrase ?: newPhrase().also { phrase = it }
        words = p.words()
        step = SetupStep.SHOW_PHRASE
    }

    /** "Start over" from the confirm step: forget the first entry. */
    override fun startOver() {
        choice.drop()
        step = SetupStep.ENTER
    }

    /**
     * "I've written them down" (P19.3, plan G3; P21.33): no typing back. Then the keep-or-remove question
     * ([keepAsk]); the vault is made when it is answered.
     */
    fun wroteDown() {
        check(step == SetupStep.SHOW_PHRASE)
        saveFailed = false
        keepAsk = KeepAsk.PAPER
    }

    /** "Keep them in the app" (P21.33): the vault is made with the words in it, shown again after the PIN. */
    fun keepWords() {
        check(step == SetupStep.SHOW_PHRASE && keepAsk != null)
        keepAsk = null
        create(wordsNotSaved = false, keepWords = true)
    }

    /** "Remove from this phone" (P21.33): as [dontKeep]; the owner has them on paper or in a file. */
    fun removeWords() {
        check(step == SetupStep.SHOW_PHRASE && keepAsk != null)
        keepAsk = null
        create(wordsNotSaved = false, keepWords = false)
    }

    /**
     * The question closed unanswered: back to the words. A file saved stays good (the same words), and the question
     * comes back with the next "I've written them down" or file.
     */
    fun dismissKeepAsk() {
        keepAsk = null
    }

    /**
     * "Save as a file" (P19.2, P19.3): the file picker opens; the app is behind it, so leaving the app does not wipe
     * the words for up to [SAVE_FILE_GRACE_MS] (rule 5's file-picker grace). Saved, the vault is made; cancelled or
     * failed, back to the words.
     */
    fun saveAsFile() {
        check(step == SetupStep.SHOW_PHRASE)
        val shown = words ?: return
        saveFailed = false
        step = SetupStep.SAVING_FILE
        savingSince = now()
        saveWords(shown) { outcome -> fileSaveEnded(outcome) }
    }

    private fun fileSaveEnded(outcome: SaveWordsOutcome) {
        if (step != SetupStep.SAVING_FILE) return
        if (now() - savingSince > SAVE_FILE_GRACE_MS) {
            // Away longer than the grace: as if the app had been left. A file just written holds words of no vault.
            restart()
            return
        }
        when (outcome) {
            SaveWordsOutcome.SAVED -> {
                step = SetupStep.SHOW_PHRASE
                keepAsk = KeepAsk.FILE
            }
            SaveWordsOutcome.CANCELLED -> step = SetupStep.SHOW_PHRASE
            SaveWordsOutcome.FAILED -> {
                saveFailed = true
                step = SetupStep.SHOW_PHRASE
            }
        }
    }

    /**
     * "Don't keep them on this phone", after both confirmations on the screen (P19.8): the vault is made with no
     * words in its index; they count as saved (Owner's option 1: the owner says they have them).
     */
    fun dontKeep() {
        check(step == SetupStep.SHOW_PHRASE)
        saveFailed = false
        create(wordsNotSaved = false, keepWords = false)
    }

    /** "Skip for now": the warning first (plan G5). */
    fun skip() {
        check(step == SetupStep.SHOW_PHRASE)
        step = SetupStep.CONFIRM_SKIP
    }

    /** "Skip" on the warning: the vault is made with the words kept but not saved; backups stay off until they are. */
    fun skipConfirmed() {
        check(step == SetupStep.CONFIRM_SKIP)
        create(wordsNotSaved = true)
    }

    /** "Go back" on the warning: the same words again. */
    fun skipCancelled() {
        check(step == SetupStep.CONFIRM_SKIP)
        step = SetupStep.SHOW_PHRASE
    }

    /** After [SetupStep.FAILED]: tries creating again with the same secret and phrase. */
    fun retry() {
        check(step == SetupStep.FAILED)
        create(lastWordsNotSaved, lastKeepWords)
    }

    /**
     * The app went to the background (decision 3). Before creation this wipes
     * the secret and the phrase and starts setup again; during or after it,
     * nothing changes, since the vault is about to exist or does.
     */
    fun onBackground() {
        if (step == SetupStep.CREATING || step == SetupStep.DONE) return
        // P19.3: the file picker covers the app while the words file is saved; its own grace limit applies on return.
        if (step == SetupStep.SAVING_FILE) return
        val hadSecrets = candidate != null || phrase != null || choice.hasFirst
        if (!hadSecrets) return
        restart()
    }

    /** Throws away what was chosen and goes to the first value screen, which says so if there were words. */
    private fun restart() {
        phraseDiscarded = phrase != null
        wipe()
        welcomePage = 0
        picks = KeepPicks.DEFAULT
        shortcutAsk = false
        step = SetupStep.WELCOME
    }

    /** The setup screen left composition. Wipes everything unless creation is running, which then cleans up itself. */
    fun dispose() {
        disposed = true
        picks = KeepPicks.DEFAULT
        shortcutAsk = false
        if (step != SetupStep.CREATING) wipe()
    }

    private fun create(wordsNotSaved: Boolean, keepWords: Boolean = true) {
        lastWordsNotSaved = wordsNotSaved
        lastKeepWords = keepWords
        val secret = candidate ?: return
        val p = phrase ?: return
        error = null
        step = SetupStep.CREATING
        val chosenKind = kind
        // P24.2: a starter folder for each paper kind picked, or the usual pair.
        val folders = KeepPicks.folders(picks)
        worker {
            val outcome: () -> Unit = try {
                val parameters = calibration?.parameters
                if (parameters == null) {
                    val e = if (calibrationFailed) SetupError.NOT_ENOUGH_MEMORY else SetupError.FAILED
                    ({ fail(e) })
                } else {
                    val hardware = platform.hardwareSecret()
                    // Decision 4: the recovery slot takes the same calibrated parameters.
                    val vault = secret.use { store.create(it, p, hardware, parameters, parameters, wordsNotSaved = wordsNotSaved, keepWords = keepWords, starterFoldersAt = starterFoldersAt(), starterFolders = folders) }
                    // P10.4 decision 1: new vaults remind after 30 days. A failure leaves it off.
                    runCatching { BackupReminder.turnOnByDefault(vault) }
                    // A missing unlock.kind only means the pattern pad is shown first (spec §1).
                    runCatching { kindStore.write(chosenKind) }
                    runCatching { startTrial() }
                    ({ succeed(vault) })
                }
            } catch (_: HardwareSecretTemporarilyUnavailableException) {
                ({ fail(SetupError.KEYSTORE_BUSY) })
            } catch (_: VaultAlreadyExistsException) {
                ({ alreadyExists() })
            } catch (_: Exception) {
                ({ fail(SetupError.FAILED) })
            }
            main(outcome)
        }
    }

    private fun succeed(vault: UnlockedVaultV2) {
        wipe()
        step = SetupStep.DONE
        captureWhileLockedOnByDefault(shortcutControl)
        onCreated(vault)
    }

    private fun fail(e: SetupError) {
        error = e
        step = SetupStep.FAILED
        if (disposed) wipe()
    }

    private fun alreadyExists() {
        wipe()
        step = SetupStep.DONE
        captureWhileLockedOnByDefault(shortcutControl) // review: the vault there loses nothing to the flow's P23.9 off
        onAlreadyExists()
    }

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
        phrase?.close()
        phrase = null
        words = null
        wordsShown = false
        saveFailed = false
        keepAsk = null
    }

    companion object {
        /** Rule 5's file-picker grace, for the words file during setup (P19.3). */
        const val SAVE_FILE_GRACE_MS = 60_000L
    }
}

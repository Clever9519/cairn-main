package com.cairnlabs.core.protection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.DecoyExistsException
import com.cairnlabs.core.engine.v2.NoFreeAreaException
import com.cairnlabs.core.engine.v2.SecretInUseException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.finishDecoyStates
import com.cairnlabs.core.engine.v2.secretOpensAnySlot
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.ChildArea
import com.cairnlabs.core.setup.KeepAsk
import com.cairnlabs.core.unlock.AttemptCounter
import com.cairnlabs.core.unlock.AutoWipe
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.NewSecretCheck
import com.cairnlabs.core.unlock.SecretChoice
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform

/** Where the decoy setup is (P15.1). In order. */
enum class DecoyStep {
    EXPLAIN,

    /** The kind the unlock screen shows; the other is not offered, and the screen says why (spec §2). */
    CHOOSE,
    ENTER,
    WARNINGS,
    CONFIRM,

    /** The new secret is checked against every slot, counted as an unlock guess (fix round, [NewSecretCheck]). */
    CHECKING,

    /** The decoy's own recovery phrase: written down, saved as a file, or skipped (plan D3; P19.6).
     */
    PHRASE,

    /** The file picker is open to save the decoy's words file (P19.6); the vault's file-picker grace holds it open. */
    SAVING_FILE,

    /** Argon2id ×3 and three commits, on the vault's worker. */
    CREATING,
    DONE,
    FAILED,
}

enum class DecoyError {
    /** The Keystore said "try again"; nothing is left half done. */
    KEYSTORE_BUSY,

    /** The vault locked while it was being set up; the next unlock undoes what was started (spec §2). */
    LOCKED,

    /** This area has a decoy already, or no room for one: the Settings row was out of date. */
    NO_ROOM,
    FAILED,
}

/**
 * Setting up a decoy from Settings (P15.1; spec §2; plan D1, D3): explain →
 * the pattern or PIN, in the kind the unlock screen shows → its warnings →
 * again → checked → the decoy's recovery phrase, shown or skipped → [setUpDecoy].
 *
 * **A secret already in use** (§2) is refused right after the second entry,
 * before any phrase is shown, with one sentence whichever area it opened. The
 * check is **counted like an unlock guess** ([NewSecretCheck], fix round): the
 * attempt is written first, an accepted secret puts the count back, a refused
 * one stays counted with the unlock screen's delays and auto-wipe, and while a
 * delay runs the screen shows the wait. So the refusal is no cheaper an oracle
 * than the unlock screen itself.
 *
 * **Secrets** (CLAUDE.md rule 2): the chosen pattern or PIN, a [SecretBytes]
 * from the confirm step until the setup returns; the decoy's [RecoveryPhrase]
 * from the phrase step until then too. Both are wiped on success, on a
 * refusal, on a failure that cannot be retried, and when the screen leaves
 * ([dispose]), which a lock forces. Compose state holds the kind, the steps and
 * the phrase's words (wordlist references, as setup's do), never the bytes.
 *
 * Every call is on the main thread; the work runs through [worker].
 */
class DecoySetupFlow(
    private val vault: UnlockedVaultV2,
    store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Worker thread: `vault.attempts` was damaged and reset; the auto-wipe must stand down (as ChangeSecretFlow). */
    onDamaged: () -> Unit,
    autoWipe: AutoWipe = AutoWipe.Off,
    /** Main thread: the last refused try erased everything (the auto-wipe); the app locks. */
    private val onErased: () -> Unit = {},
    private val newPhrase: () -> RecoveryPhrase = RecoveryPhrase::generate,
    /** P19.6: saves the decoy's 12 words as a file through the file picker; the outcome comes on the main thread. */
    private val saveWords: (List<String>, (com.cairnlabs.core.recovery.SaveWordsOutcome) -> Unit) -> Unit = { _, done -> done(com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED) },
    /** P23.6: the wall clock for the decoy's starter folders; null (tests) makes none. */
    private val starterFoldersAt: () -> Long? = { null },
) : ChoosesNewSecret {

    /** The kind the unlock screen shows first (`unlock.kind`). Null when the file is missing: neither is the owner's choice then, so both kinds are offered here. */
    val fixedKind: UnlockKind? = kindStore.read()

    var step by mutableStateOf(DecoyStep.EXPLAIN)
        private set

    override val choice = SecretChoice().apply { fixedKind?.let { kind = it } }

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    /** The last pattern or PIN already opens a vault here (§2): "Choose another pattern or PIN." */
    var inUse by mutableStateOf(false)
        private set

    /** The phrase's twelve words on the phrase step. Wordlist references, not copies. */
    var words by mutableStateOf<List<String>?>(null)
        private set

    /** "Show the words" was tapped (P21.8b), kept across the file picker and the skip question; wiped with the words (F21). */
    var wordsShown by mutableStateOf(false)
        private set

    fun showWords() {
        wordsShown = true
    }

    var error by mutableStateOf<DecoyError?>(null)
        private set

    /** The owner chose not to write the phrase down (D3). */
    var phraseSkipped by mutableStateOf(false)
        private set

    /** The counter as the unlock screen would show it: the wait, and the auto-wipe's warning. */
    val status = NewSecretCheck.Status(platform.lockoutClock)

    private val gate = NewSecretCheck(AttemptCounter(store, platform.lockoutClock, onDamaged), autoWipe)
    private var candidate: SecretBytes? = null
    private var phrase: RecoveryPhrase? = null
    private var disposed = false

    /** Reads the counter, so a wait already running shows from the start. */
    fun start() {
        worker {
            val now = gate.current() ?: return@worker
            val armed = gate.wipeArmed()
            main { status.show(now, armed) }
        }
    }

    fun begin() {
        check(step == DecoyStep.EXPLAIN)
        // P27.2 (S3): one fixed kind is no choice; the pad comes at once.
        step = if (fixedKind != null) DecoyStep.ENTER else DecoyStep.CHOOSE
    }

    override fun choose(kind: UnlockKind) {
        check(step == DecoyStep.CHOOSE || step == DecoyStep.ENTER)
        if (fixedKind != null && kind != fixedKind) return
        choice.kind = kind
        step = DecoyStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != DecoyStep.ENTER) {
            secret.close()
            return
        }
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = DecoyStep.WARNINGS.also { inUse = false }
            SecretChoice.Entered.CONFIRM -> step = DecoyStep.CONFIRM.also { inUse = false }
        }
    }

    override val warned: Boolean get() = step == DecoyStep.WARNINGS

    override fun useAnyway() {
        check(step == DecoyStep.WARNINGS)
        step = DecoyStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == DecoyStep.WARNINGS)
        choice.drop()
        step = DecoyStep.ENTER
    }

    override fun confirmed(secret: SecretBytes) {
        if (step != DecoyStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        checkInUse()
    }

    override fun startOver() {
        choice.drop()
        step = if (fixedKind != null) DecoyStep.ENTER else DecoyStep.CHOOSE
    }

    fun phraseWrittenDown() {
        check(step == DecoyStep.PHRASE)
        create()
    }

    /**
     * P28.3: the question onboarding asks after "I've written them down" ("Keep a copy in the app?"). Null while it
     * is not asked. Memory only; it holds no words.
     */
    var keepAsk by mutableStateOf<KeepAsk?>(null)
        private set

    /** "I've written them down": asks whether to keep a copy in the app ([keepAsk]); the decoy is made when it is answered. */
    fun wroteDown() {
        check(step == DecoyStep.PHRASE)
        saveFailed = false
        keepAsk = KeepAsk.PAPER
    }

    /** "Keep them in the app": as before, [phraseWrittenDown]. */
    fun keepWords() {
        check(step == DecoyStep.PHRASE && keepAsk != null)
        keepAsk = null
        phraseWrittenDown()
    }

    /** "Remove from this phone": as before, [dontKeepPhrase]. */
    fun removeWords() {
        check(step == DecoyStep.PHRASE && keepAsk != null)
        keepAsk = null
        dontKeepPhrase()
    }

    /** The question closed unanswered: back to the words. */
    fun dismissKeepAsk() {
        keepAsk = null
    }

    /** The decoy's words file could not be written (P19.6); the screen says so. */
    var saveFailed by mutableStateOf(false)
        private set

    /** "Save as a file" (P19.6): saved, the decoy is made; cancelled or failed, back to the words. */
    fun saveAsFile() {
        check(step == DecoyStep.PHRASE)
        val shown = words ?: return
        saveFailed = false
        step = DecoyStep.SAVING_FILE
        saveWords(shown) { outcome ->
            if (step != DecoyStep.SAVING_FILE) return@saveWords
            when (outcome) {
                com.cairnlabs.core.recovery.SaveWordsOutcome.SAVED -> create()
                com.cairnlabs.core.recovery.SaveWordsOutcome.CANCELLED -> step = DecoyStep.PHRASE
                com.cairnlabs.core.recovery.SaveWordsOutcome.FAILED -> {
                    saveFailed = true
                    step = DecoyStep.PHRASE
                }
            }
        }
    }

    /** P19.8: "Don't keep them on this phone" was chosen; the decoy's index keeps no words. */
    private var wordsNotKept = false

    /** "Don't keep them on this phone", after both confirmations on the screen (P19.8): counts as saved. */
    fun dontKeepPhrase() {
        check(step == DecoyStep.PHRASE)
        wordsNotKept = true
        create()
    }

    /** D3: after the screen's plain warning was confirmed. */
    fun skipPhrase() {
        check(step == DecoyStep.PHRASE)
        phraseSkipped = true
        create()
    }

    fun retry() {
        check(step == DecoyStep.FAILED && retryable(error))
        if (phrase == null) checkInUse() else create()
    }

    /** The screen left (Back, Cancel, or a lock). Wipes everything unless work is running, which then cleans up itself. */
    fun dispose() {
        disposed = true
        if (step != DecoyStep.CREATING && step != DecoyStep.CHECKING) wipe()
    }

    /** One counted try (§2, §11): refused if the secret opens any slot of any area. */
    private fun checkInUse() {
        val secret = candidate ?: return
        error = null
        step = DecoyStep.CHECKING
        worker {
            val outcome: () -> Unit = try {
                val result = gate.check { secret.use { vault.secretOpensAnySlot(it, platform.existingDeviceKey()) } }
                val armed = gate.wipeArmed()
                when (result) {
                    is NewSecretCheck.Outcome.Accepted -> ({ status.show(result.state, armed); accepted() })
                    is NewSecretCheck.Outcome.Refused -> ({ status.show(result.state, armed); refused() })
                    is NewSecretCheck.Outcome.Waiting -> ({ status.show(result.state, armed); waiting() })
                    is NewSecretCheck.Outcome.Erased -> ({ wipe(); onErased() })
                    is NewSecretCheck.Outcome.Failed -> ({ status.show(result.state, armed); fail(reasonFor(result.cause)) })
                }
            } catch (e: Exception) {
                // The count could not be written: nothing was checked.
                ({ fail(reasonFor(e)) })
            }
            main(outcome)
        }
    }

    private fun accepted() {
        if (disposed) {
            wipe()
            return
        }
        if (phrase == null) {
            val p = newPhrase()
            phrase = p
            words = p.words()
        }
        step = DecoyStep.PHRASE
    }

    private fun create() {
        val secret = candidate ?: return
        val p = phrase ?: return
        error = null
        step = DecoyStep.CREATING
        worker {
            val outcome: () -> Unit = try {
                // Review M4: a setup an earlier error left "setting up" (its undo failed too) is undone first.
                if (vault.manifest.children.any { it.state == ChildArea.STATE_SETTING_UP }) vault.finishDecoyStates()
                val hardware = platform.existingDeviceKey()
                // P19.6: the decoy keeps its own words in its own index, with the flag if they were skipped.
                secret.use { s -> vault.setUpDecoy(s, p, hardware, wordsNotSaved = phraseSkipped, keepWords = !wordsNotKept, starterFoldersAt = starterFoldersAt()) }
                ({ wipe(); step = DecoyStep.DONE })
            } catch (_: SecretInUseException) {
                // Checked and counted just before; only a change in between gets here. Refused before anything was written.
                ({ refused() })
            } catch (e: Exception) {
                // A setup cut short after its first commit leaves the child "setting up": undo it now,
                // as the next unlock would, so "Try again" can work. A locked vault cannot; its next unlock does.
                if (e !is VaultLockedException) runCatching { vault.finishDecoyStates() }
                val reason = when (e) {
                    is DecoyExistsException, is NoFreeAreaException -> DecoyError.NO_ROOM
                    else -> reasonFor(e)
                }
                ({ fail(reason) })
            }
            main(outcome)
        }
    }

    private fun reasonFor(e: Exception) = when {
        e is HardwareSecretTemporarilyUnavailableException -> DecoyError.KEYSTORE_BUSY
        // P12.3c fix A: a save that failed after its rename locks the vault itself; its next unlock undoes the setup.
        e is VaultLockedException || vault.isLocked -> DecoyError.LOCKED
        else -> DecoyError.FAILED
    }

    private fun refused() {
        candidate?.close()
        candidate = null
        choice.drop()
        if (disposed) {
            wipe()
            return
        }
        inUse = true
        step = DecoyStep.ENTER
    }

    /** A delay was running: nothing was checked. The entry is dropped; the screen shows the wait. */
    private fun waiting() {
        candidate?.close()
        candidate = null
        choice.drop()
        if (disposed) {
            wipe()
            return
        }
        inUse = false
        step = DecoyStep.ENTER
    }

    private fun fail(e: DecoyError) {
        error = e
        step = DecoyStep.FAILED
        if (disposed || !retryable(e)) wipe()
    }

    private fun retryable(e: DecoyError?) = e == DecoyError.KEYSTORE_BUSY || e == DecoyError.FAILED

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
        phrase?.close()
        phrase = null
        words = null
        wordsShown = false
        keepAsk = null
    }

    companion object {
        /** The one refusal (plan behaviour 3), whichever area the secret opened. */
        const val IN_USE = "Choose another pattern or PIN."
    }
}

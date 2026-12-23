package com.cairnlabs.core.recovery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.unlock.AttemptCounter
import com.cairnlabs.core.unlock.CurrentSecretAsk
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform

enum class WordsStep {
    /** This vault keeps no words (made before P19.1): the page says they were shown at setup. */
    NOT_KEPT,

    /** The current pattern or PIN, counted as on the unlock screen; never the fingerprint (Phase 19 plan G8). */
    CURRENT,
    CHECKING,

    /** The 12 words, "I've written them down" and "Save as a file". */
    SHOW,
    SAVING_FILE,

    /** P19.8: "Don't keep them on this phone" was confirmed twice: the words are gone from this phone. */
    REMOVED,

    /** Marked saved: backups may be turned on. */
    DONE,
}

/**
 * Settings > Recovery words (P19.4), also opened from the "Save your recovery words" card and from a backup page
 * (P19.5): the current pattern or PIN first, then the words this area keeps in its index (P19.1), and either way of
 * keeping them marks them saved ([UnlockedVaultV2.markWordsSaved]).
 *
 * **Secrets:** each guess until it is checked; the phrase from [WordsStep.SHOW] until [dispose]. The vault locks when
 * the app goes to the background (the file picker's grace aside), which ends this screen.
 */
class RecoveryWordsFlow(
    store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    onDamaged: () -> Unit,
    /** P19.2: saves the 12 words as a file through the file picker; the outcome comes on the main thread. */
    private val saveWords: (List<String>, (SaveWordsOutcome) -> Unit) -> Unit,
) : CurrentSecretAsk {

    var step by mutableStateOf(if (vault.wordsKept) WordsStep.CURRENT else WordsStep.NOT_KEPT)
        private set

    /** First the pad `unlock.kind` names; this area's own kind may be the other (spec v2 §2). */
    override var currentPad by mutableStateOf(kindStore.read() ?: UnlockKind.PATTERN)
        private set
    override var wrong by mutableStateOf(false)
        private set
    override var tryAgain by mutableStateOf(false)
        private set
    override var failedAttempts by mutableStateOf(0L)
        private set

    /** The words file could not be written; the page says so. */
    var saveFailed by mutableStateOf(false)
        private set

    /** The 12 words while [WordsStep.SHOW] is on screen: wordlist references, not copies. */
    var words by mutableStateOf<List<String>?>(null)
        private set

    /** "Show the words" was tapped (P21.8b), kept while a file is saved; wiped with the words (F21). */
    var wordsShown by mutableStateOf(false)
        private set

    fun showWords() {
        wordsShown = true
    }

    override val checking: Boolean get() = step == WordsStep.CHECKING

    /** The secret's name in the page's text: the pad the current one was entered on. */
    val secretName: String get() = if (currentPad == UnlockKind.PIN) "PIN" else "pattern"

    private val counter = AttemptCounter(store, platform.lockoutClock, onDamaged)
    private var lockoutEndsAt by mutableStateOf(0L)
    private var phrase: RecoveryPhrase? = null
    private var disposed = false

    override fun remainingMs(): Long = (lockoutEndsAt - platform.lockoutClock.sinceBootMs()).coerceAtLeast(0)

    fun start() {
        worker {
            val now = runCatching { counter.current() }.getOrNull() ?: return@worker
            main { show(now.state) }
        }
    }

    override fun switchCurrentPad() {
        if (step != WordsStep.CURRENT) return
        currentPad = if (currentPad == UnlockKind.PATTERN) UnlockKind.PIN else UnlockKind.PATTERN
        wrong = false
        tryAgain = false
    }

    override fun submitCurrent(secret: SecretBytes) {
        if (step != WordsStep.CURRENT || remainingMs() > 0) {
            secret.close()
            return
        }
        step = WordsStep.CHECKING
        wrong = false
        tryAgain = false
        worker {
            val outcome: () -> Unit = try {
                when (val r = counter.guess { secret.use { vault.checkUnlockSecret(it, platform.existingDeviceKey()) } }) {
                    is AttemptCounter.Result.Opened -> {
                        val p = vault.recoveryWords()
                        ({ show(r.state); reveal(p) })
                    }
                    is AttemptCounter.Result.Wrong -> ({ show(r.state); wrong = true; step = WordsStep.CURRENT })
                    is AttemptCounter.Result.Refused -> ({ show(r.state); step = WordsStep.CURRENT })
                    is AttemptCounter.Result.NotAGuess -> ({ show(r.state); tryAgain = true; step = WordsStep.CURRENT })
                }
            } catch (_: Exception) {
                ({ tryAgain = true; step = WordsStep.CURRENT })
            } finally {
                secret.close()
            }
            main(outcome)
        }
    }

    private fun reveal(p: RecoveryPhrase?) {
        if (disposed || p == null) {
            p?.close()
            step = if (p == null) WordsStep.NOT_KEPT else step
            return
        }
        phrase = p
        words = p.words()
        step = WordsStep.SHOW
    }

    /** "I've written them down": marked saved. */
    fun wroteDown() {
        if (step != WordsStep.SHOW) return
        saveFailed = false
        markSaved()
    }

    /** "Save as a file" (P19.2). */
    fun saveAsFile() {
        if (step != WordsStep.SHOW) return
        val shown = words ?: return
        saveFailed = false
        step = WordsStep.SAVING_FILE
        saveWords(shown) { outcome ->
            if (step != WordsStep.SAVING_FILE) return@saveWords
            when (outcome) {
                SaveWordsOutcome.SAVED -> markSaved()
                SaveWordsOutcome.CANCELLED -> step = WordsStep.SHOW
                SaveWordsOutcome.FAILED -> {
                    saveFailed = true
                    step = WordsStep.SHOW
                }
            }
        }
    }

    /**
     * "Don't keep them on this phone", after both confirmations on the screen (P19.8): the words leave the index for
     * good and count as saved. A lock before the commit leaves them as they were.
     */
    fun dontKeep() {
        if (step != WordsStep.SHOW) return
        saveFailed = false
        wipeWords()
        step = WordsStep.REMOVED
        worker { runCatching { vault.forgetRecoveryWords() } }
    }

    private fun markSaved() {
        wipeWords()
        step = WordsStep.DONE
        // One commit, or none if already saved; a lock meanwhile leaves the flag as it was, and the card stays.
        worker { runCatching { vault.markWordsSaved() } }
    }

    /** The screen left: the words go. */
    fun dispose() {
        disposed = true
        wipeWords()
    }

    private fun wipeWords() {
        words = null
        wordsShown = false
        phrase?.close()
        phrase = null
    }

    private fun show(state: com.cairnlabs.core.format.AttemptsState.Known) {
        failedAttempts = state.failedAttempts
        lockoutEndsAt = if (state.lockoutMs == 0L) 0 else state.lockoutStartedAt + state.lockoutMs
    }
}

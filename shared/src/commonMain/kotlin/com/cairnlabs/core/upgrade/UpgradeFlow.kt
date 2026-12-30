package com.cairnlabs.core.upgrade

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.InvalidRecoveryPhraseException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.InsufficientSpaceException
import com.cairnlabs.core.engine.UnlockedVault
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.upgrade.UnreadableItemException
import com.cairnlabs.core.engine.upgrade.UpgradeV1
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId

enum class UpgradeStep {
    /** What is about to happen, and "keep the app open". */
    INTRO,

    /** The twelve words, checked against the old vault. */
    PHRASE,

    /** "I don't have it": a new phrase to write down. */
    NEW_PHRASE,

    /** The new phrase typed back. */
    CONFIRM_NEW_PHRASE,

    /** Space and readability are being checked. */
    CHECKING,

    /** Some items cannot be read: continue without them, or stop. */
    UNREADABLE,

    /** Not enough free space for both copies. */
    NO_SPACE,

    /** The new vault is being written. */
    RUNNING,

    /** Done: the vault is open, and the fingerprint may be turned back on. */
    DONE,

    /** It stopped; the old vault is as it was. */
    FAILED,
}

/**
 * The one-time upgrade of a v1 vault to v2 (P14.7), run right after the
 * unlock that opened it, with the pattern or PIN just entered. It owns [v1]
 * and [secret] and closes both, whatever happens.
 *
 * Nothing is written before the phrase is checked and the space and
 * readability checks pass; the engine ([UpgradeV1]) then builds the new vault
 * beside the old one and swaps them only once the new one opens. **Leaving
 * the app stops it** ([cancel], from the lock manager's background signal):
 * the old vault is locked, the half-built one is deleted at the next launch,
 * and the upgrade starts again at the next unlock.
 *
 * Threads as for the other flows: public calls on the main thread, work
 * through [worker], results through [main].
 */
class UpgradeFlow(
    private val engine: UpgradeV1,
    private var v1: UnlockedVault?,
    private var secret: SecretBytes?,
    private val hardware: () -> HardwareSecret,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Main thread: the upgraded vault, and whether fingerprint unlock was on before. */
    private val onDone: (vault: UnlockedVaultV2) -> Unit,
    /** Main thread: it stopped and the vault is locked again (left the app, or the owner said stop). */
    private val onStopped: () -> Unit,
    /** True when fingerprint unlock was on: the done screen offers to turn it back on. */
    val fingerprintWasOn: Boolean,
) {
    var step by mutableStateOf(UpgradeStep.INTRO)
        private set

    val itemCount: Int = v1?.manifest?.items?.size ?: 0

    /** Bytes the items take, for the time estimate on the first screen. */
    val totalBytes: Long = v1?.manifest?.items?.sumOf { it.plaintextSize } ?: 0

    var wrongPhrase by mutableStateOf(false)
        private set
    var invalidPhrase by mutableStateOf(false)
        private set

    /** The new phrase's words, at [UpgradeStep.NEW_PHRASE]. */
    var newWords by mutableStateOf<List<String>?>(null)
        private set
    var wrongPositions by mutableStateOf<Set<Int>>(emptySet())
        private set

    var unreadable by mutableStateOf<List<ObjectId>>(emptyList())
        private set
    var neededBytes by mutableStateOf(0L)
        private set
    var availableBytes by mutableStateOf(0L)
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    private var phrase: RecoveryPhrase? = null
    /** The phrase is a new one, made because the owner has lost theirs. */
    private var phraseIsNew = false
    private var leaveOut: Set<ObjectId> = emptySet()
    private var cancelled = false
    private var upgraded: UnlockedVaultV2? = null

    fun start() {
        check(step == UpgradeStep.INTRO)
        step = UpgradeStep.PHRASE
    }

    /** The twelve words of the existing phrase. */
    fun phraseEntered(words: List<String>) {
        check(step == UpgradeStep.PHRASE)
        val parsed = try {
            RecoveryPhrase.fromWords(words)
        } catch (_: InvalidRecoveryPhraseException) {
            invalidPhrase = true
            wrongPhrase = false
            return
        }
        invalidPhrase = false
        step = UpgradeStep.CHECKING
        worker {
            val ok = runCatching { engine.checkPhrase(parsed) }.getOrDefault(false)
            main {
                if (cancelled) return@main parsed.close()
                if (ok) {
                    usePhrase(parsed)
                } else {
                    parsed.close()
                    wrongPhrase = true
                    step = UpgradeStep.PHRASE
                }
            }
        }
    }

    /** "I don't have my phrase": a new one, written down and typed back, as at setup. */
    fun noPhrase() {
        check(step == UpgradeStep.PHRASE)
        val p = RecoveryPhrase.generate()
        phrase?.close()
        phrase = p
        phraseIsNew = true
        newWords = p.words()
        wrongPositions = emptySet()
        step = UpgradeStep.NEW_PHRASE
    }

    fun newPhraseWrittenDown() {
        check(step == UpgradeStep.NEW_PHRASE)
        wrongPositions = emptySet()
        step = UpgradeStep.CONFIRM_NEW_PHRASE
    }

    fun showNewPhraseAgain() {
        check(step == UpgradeStep.CONFIRM_NEW_PHRASE)
        step = UpgradeStep.NEW_PHRASE
    }

    fun checkNewPhrase(entered: List<String?>) {
        check(step == UpgradeStep.CONFIRM_NEW_PHRASE)
        val shown = newWords ?: return
        val wrong = (0 until RecoveryPhrase.WORD_COUNT).filter { entered.getOrNull(it) != shown[it] }.toSet()
        wrongPositions = wrong
        if (wrong.isEmpty()) {
            newWords = null
            checks()
        }
    }

    /** Back from the new phrase to typing the existing one. */
    fun backToPhrase() {
        phrase?.close()
        phrase = null
        newWords = null
        step = UpgradeStep.PHRASE
    }

    private fun usePhrase(p: RecoveryPhrase) {
        phrase?.close()
        phrase = p
        phraseIsNew = false
        checks()
    }

    /** Space, then readability; then it runs, or asks. */
    private fun checks() {
        val old = v1 ?: return stop()
        step = UpgradeStep.CHECKING
        worker {
            val outcome: () -> Unit = try {
                val needed = engine.spaceNeeded(old)
                val available = engine.spaceAvailable()
                if (needed > available) {
                    ({ neededBytes = needed; availableBytes = available; step = UpgradeStep.NO_SPACE })
                } else {
                    val bad = engine.unreadable(old)
                    if (bad.isEmpty()) ({ run() }) else ({ unreadable = bad; step = UpgradeStep.UNREADABLE })
                }
            } catch (_: Exception) {
                ({ step = UpgradeStep.FAILED })
            }
            main { if (!cancelled) outcome() }
        }
    }

    /** At [UpgradeStep.UNREADABLE]: carry on without them. */
    fun leaveOutUnreadable() {
        check(step == UpgradeStep.UNREADABLE)
        leaveOut = unreadable.toSet()
        run()
    }

    /** At [UpgradeStep.NO_SPACE]: check again, after the owner freed some. */
    fun checkSpaceAgain() {
        check(step == UpgradeStep.NO_SPACE)
        checks()
    }

    private fun run() {
        val old = v1 ?: return stop()
        val s = secret ?: return stop()
        val p = phrase ?: return stop()
        step = UpgradeStep.RUNNING
        progress = 0f
        val omit = leaveOut
        val isNew = phraseIsNew
        worker {
            val outcome: () -> Unit = try {
                val vault = s.use { raw ->
                    engine.run(old, raw, p, hardware(), omit, newPhrase = isNew) { done, total ->
                        main { if (step == UpgradeStep.RUNNING && total > 0) progress = done.toFloat() / total }
                    }
                }
                // P10.4 decision 1: upgraded vaults remind after 30 days. A failure leaves it off.
                runCatching { BackupReminder.turnOnByDefault(vault) }
                ({ finished(vault) })
            } catch (e: UnreadableItemException) {
                val id = e.itemId
                ({ unreadable = (unreadable + id).distinct(); step = UpgradeStep.UNREADABLE })
            } catch (e: InsufficientSpaceException) {
                val n = e.neededBytes
                val a = e.availableBytes
                ({ neededBytes = n; availableBytes = a; step = UpgradeStep.NO_SPACE })
            } catch (_: WrongCredentialException) {
                ({ wrongPhrase = true; step = UpgradeStep.PHRASE })
            } catch (_: Exception) {
                ({ step = UpgradeStep.FAILED })
            }
            main {
                if (cancelled) {
                    upgraded?.lock()
                } else {
                    outcome()
                }
            }
        }
    }

    private fun finished(vault: UnlockedVaultV2) {
        // The old vault is locked and gone; nothing of it or of the secret is kept.
        v1 = null
        secret?.close()
        secret = null
        phrase?.close()
        phrase = null
        upgraded = vault
        step = UpgradeStep.DONE
    }

    /** From the done screen: into the vault. */
    fun openVault() {
        check(step == UpgradeStep.DONE)
        val vault = upgraded ?: return stop()
        upgraded = null
        onDone(vault)
    }

    /**
     * The app left the screen, or the owner chose to stop: everything is
     * wiped and the vault locks. A write in flight stops at its next chunk,
     * since the old vault's keys are gone.
     */
    fun cancel() {
        if (cancelled) return
        cancelled = true
        stop()
    }

    private fun stop() {
        cancelled = true
        runCatching { v1?.lock() }
        v1 = null
        secret?.close()
        secret = null
        phrase?.close()
        phrase = null
        newWords = null
        upgraded?.lock()
        upgraded = null
        onStopped()
    }
}

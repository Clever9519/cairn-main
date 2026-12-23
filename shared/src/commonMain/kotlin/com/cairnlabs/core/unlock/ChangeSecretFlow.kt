package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.secretOpensAnySlot
import com.cairnlabs.core.format.AttemptsState

enum class ChangeStep { CURRENT, CHECKING, CHOOSE_KIND, ENTER, WARNINGS, CONFIRM, SAVING, DONE, FAILED }

enum class ChangeError {
    /** The Keystore said "try again". The current pattern was right; nothing changed. */
    KEYSTORE_BUSY,

    /** The vault locked while saving; nothing changed (a header commit is all or nothing). */
    LOCKED,
    FAILED,
}

/**
 * Changing the pattern or PIN from Settings (P5.4, decision 2): the current
 * one first, counted and delayed exactly as on the unlock screen
 * ([AttemptCounter]), so an unlocked phone left on a table does not let anyone
 * guess at it freely; then a new one of either kind with warnings and a second
 * entry; then [UnlockedVaultV2.changeUnlockSecret] and `unlock.kind`.
 *
 * Secrets: each current-pattern guess until it is checked, and the new one
 * from its confirm step until it is saved. The vault locks when the app goes
 * to the background, which ends this screen and wipes both ([dispose]).
 */
class ChangeSecretFlow(
    private val store: VaultStoreV2,
    private val kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /**
     * Worker thread: `vault.attempts` was damaged and has been reset to
     * failures that never happened, so the auto-wipe must stand down (spec §8
     * rule 2). Required, with no default (P8.8): the app once left it out
     * here, and those failures then counted towards a wipe.
     */
    onDamaged: () -> Unit,
    /** The auto-wipe, for a new secret refused on its last try (P15.1 fix round, [NewSecretCheck]). */
    autoWipe: AutoWipe = AutoWipe.Off,
    /** Main thread: that try erased everything; the app locks. */
    private val onErased: () -> Unit = {},
) : ChoosesNewSecret, CurrentSecretAsk {

    /** The pad shown first (`unlock.kind`); this area's own kind may be the other (spec v2 §2). */
    private val shownKind: UnlockKind? = kindStore.read()

    var step by mutableStateOf(ChangeStep.CURRENT)
        private set

    /** The pad for the current pattern or PIN; once that is right, it is this area's kind. */
    override var currentPad by mutableStateOf(shownKind ?: UnlockKind.PATTERN)
        private set

    override var wrong by mutableStateOf(false)
        private set

    override var tryAgain by mutableStateOf(false)
        private set

    override var failedAttempts by mutableStateOf(0L)
        private set

    var error by mutableStateOf<ChangeError?>(null)
        private set

    override val choice = SecretChoice().apply { shownKind?.let { kind = it } }

    /**
     * The line while the new secret is of the other kind (P21.12): a decoy or duress secret keeps the kind it was
     * set up in. It reads only the two pads, never what the vault holds, so every area says the same. Null when the
     * kind stays.
     */
    val keptKindNotice: String?
        get() = when {
            choice.kind == currentPad -> null
            currentPad == UnlockKind.PATTERN -> "A decoy or duress pattern you already set up stays a pattern."
            else -> "A decoy or duress PIN you already set up stays a PIN."
        }

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    private val counter = AttemptCounter(store, platform.lockoutClock, onDamaged)
    private val gate = NewSecretCheck(counter, autoWipe)
    private var lockoutEndsAt by mutableStateOf(0L)

    /**
     * The new one already opens a slot of some area (spec §2; P15.1 fix round,
     * review I4): "Choose another pattern or PIN." Counted as a wrong guess.
     */
    var inUse by mutableStateOf(false)
        private set
    private var candidate: SecretBytes? = null
    private var disposed = false

    override fun remainingMs(): Long = (lockoutEndsAt - platform.lockoutClock.sinceBootMs()).coerceAtLeast(0)

    override val checking: Boolean get() = step == ChangeStep.CHECKING

    fun start() {
        worker {
            // As on the unlock screen (P8.8): a counter that cannot be read or rewritten now is
            // not fatal; the next guess reads it again and is refused if it still cannot be written.
            val now = runCatching { counter.current() }.getOrNull() ?: return@worker
            main { show(now.state) }
        }
    }

    override fun switchCurrentPad() {
        if (step != ChangeStep.CURRENT) return
        currentPad = if (currentPad == UnlockKind.PATTERN) UnlockKind.PIN else UnlockKind.PATTERN
        wrong = false
        tryAgain = false
    }

    /** The current pattern or PIN. Takes ownership of [secret]. */
    override fun submitCurrent(secret: SecretBytes) {
        if (step != ChangeStep.CURRENT || remainingMs() > 0) {
            secret.close()
            return
        }
        step = ChangeStep.CHECKING
        wrong = false
        tryAgain = false
        worker {
            val outcome: () -> Unit = try {
                // Proves the pattern against this area's own slot only: no second unlock (P14.7).
                when (val r = counter.guess { secret.use { vault.checkUnlockSecret(it, platform.existingDeviceKey()) } }) {
                    is AttemptCounter.Result.Opened -> ({ show(r.state); choice.kind = ownKind(); step = ChangeStep.ENTER })
                    is AttemptCounter.Result.Wrong -> ({ show(r.state); wrong = true; step = ChangeStep.CURRENT })
                    is AttemptCounter.Result.Refused -> ({ show(r.state); step = ChangeStep.CURRENT })
                    is AttemptCounter.Result.NotAGuess -> ({ show(r.state); tryAgain = true; step = ChangeStep.CURRENT })
                }
            } catch (_: Exception) {
                ({ tryAgain = true; step = ChangeStep.CURRENT })
            } finally {
                secret.close()
            }
            main(outcome)
        }
    }

    override fun choose(kind: UnlockKind) {
        check(step == ChangeStep.CHOOSE_KIND || step == ChangeStep.ENTER)
        choice.kind = kind
        step = ChangeStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != ChangeStep.ENTER) {
            secret.close()
            return
        }
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = ChangeStep.WARNINGS.also { inUse = false }
            SecretChoice.Entered.CONFIRM -> step = ChangeStep.CONFIRM.also { inUse = false }
        }
    }

    override val warned: Boolean get() = step == ChangeStep.WARNINGS

    override fun useAnyway() {
        check(step == ChangeStep.WARNINGS)
        step = ChangeStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == ChangeStep.WARNINGS)
        choice.drop()
        step = ChangeStep.ENTER
    }

    override fun confirmed(secret: SecretBytes) {
        if (step != ChangeStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        save()
    }

    override fun startOver() {
        choice.drop()
        choice.kind = ownKind()
        step = ChangeStep.ENTER
    }

    /** P28.2: the new secret starts on the owner's own pad (`unlock.kind`); PIN with no file or a screen reader on. */
    private fun ownKind(): UnlockKind = if (platform.isScreenReaderOn()) UnlockKind.PIN else shownKind ?: UnlockKind.PIN

    fun retry() {
        check(step == ChangeStep.FAILED && error != ChangeError.LOCKED)
        save()
    }

    fun dispose() {
        disposed = true
        if (step != ChangeStep.SAVING) wipe()
    }

    private fun save() {
        val secret = candidate ?: return
        val kind = choice.kind
        error = null
        step = ChangeStep.SAVING
        worker {
            val outcome: () -> Unit = try {
                // P15.1 fix round (review I4): a new secret that already opens any slot is refused, and the
                // check is counted exactly like an unlock guess (NewSecretCheck), in every area alike.
                when (val r = gate.check { secret.use { vault.secretOpensAnySlot(it, platform.existingDeviceKey()) } }) {
                    is NewSecretCheck.Outcome.Accepted -> {
                        secret.use { vault.changeUnlockSecret(it, platform.existingDeviceKey()) }
                        runCatching { kindStore.write(kind) }
                        ({ show(r.state); wipe(); step = ChangeStep.DONE })
                    }
                    is NewSecretCheck.Outcome.Refused -> ({ show(r.state); refused(inUse = true) })
                    is NewSecretCheck.Outcome.Waiting -> ({ show(r.state); refused(inUse = false) })
                    is NewSecretCheck.Outcome.Erased -> ({ wipe(); onErased() })
                    is NewSecretCheck.Outcome.Failed -> {
                        val e = r.cause
                        ({
                            show(r.state)
                            fail(
                                when (e) {
                                    is HardwareSecretTemporarilyUnavailableException -> ChangeError.KEYSTORE_BUSY
                                    is VaultLockedException -> ChangeError.LOCKED
                                    else -> ChangeError.FAILED
                                },
                            )
                        })
                    }
                }
            } catch (_: HardwareSecretTemporarilyUnavailableException) {
                ({ fail(ChangeError.KEYSTORE_BUSY) })
            } catch (_: VaultLockedException) {
                ({ fail(ChangeError.LOCKED) })
            } catch (_: Exception) {
                ({ fail(ChangeError.FAILED) })
            }
            main(outcome)
        }
    }

    /** Back to the new secret's first entry, the refused one wiped; [inUse] false when a delay was running instead. */
    private fun refused(inUse: Boolean) {
        wipe()
        if (disposed) return
        this.inUse = inUse
        step = ChangeStep.ENTER
    }

    private fun fail(e: ChangeError) {
        error = e
        step = ChangeStep.FAILED
        if (disposed || e == ChangeError.LOCKED) wipe()
    }

    private fun show(state: AttemptsState.Known) {
        failedAttempts = state.failedAttempts
        lockoutEndsAt = if (state.lockoutMs == 0L) 0 else state.lockoutStartedAt + state.lockoutMs
    }

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
    }
}

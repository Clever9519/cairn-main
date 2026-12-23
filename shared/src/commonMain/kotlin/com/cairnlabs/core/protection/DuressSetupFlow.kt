package com.cairnlabs.core.protection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.NoDecoyException
import com.cairnlabs.core.engine.v2.SecretInUseException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.unlock.AttemptCounter
import com.cairnlabs.core.unlock.AutoWipe
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.NewSecretCheck
import com.cairnlabs.core.unlock.SecretChoice
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform

/** Where the duress PIN's setup or change is (P15.2). In order. */
enum class DuressStep {
    /** What it does and what it cannot do (the help text, word for word in DECISIONS "P15.2"). Skipped for a change. */
    EXPLAIN,

    /** The kind the unlock screen shows; the other is not offered, and the screen says why (spec §2). */
    CHOOSE,
    ENTER,
    WARNINGS,
    CONFIRM,

    /** One counted try ([NewSecretCheck]): refused if it opens any other slot, else written (two commits). */
    SAVING,
    DONE,
    FAILED,
}

enum class DuressError {
    /** The Keystore said "try again"; nothing was written. */
    KEYSTORE_BUSY,

    /** The vault locked while it was being saved. */
    LOCKED,

    /** The decoy is gone: the Settings row was out of date. */
    NO_DECOY,
    FAILED,
}

/**
 * Setting up, or changing, the duress PIN of this area's decoy from Settings
 * (P15.2; spec §13; plan D4): explain → the kind the unlock screen shows → the
 * pattern or PIN, its warnings, again → saved by [setDuressSecret].
 *
 * **One counted try** ([NewSecretCheck], P15.1 fix round): the attempt is
 * written first; a secret that opens any other slot (§2) is refused with
 * [DecoySetupFlow.IN_USE], stays counted with the unlock screen's waits and
 * auto-wipe, and nothing is written; an accepted one is saved in the same try
 * and the count goes back. The duress place itself is not "in use", so setting
 * the same one again, or a retry after a save cut short, is accepted.
 *
 * **A change** (the duress PIN is on) starts at [DuressStep.CHOOSE]: the parent
 * is open, as for deleting the decoy, so no current PIN is asked for.
 *
 * **Secrets** (CLAUDE.md rule 2): the chosen pattern or PIN is a [SecretBytes]
 * from the confirm step until the save returns, wiped on success, on a refusal,
 * on a failure that cannot be retried, and when the screen leaves ([dispose]),
 * which a lock forces.
 *
 * Every call is on the main thread; the work runs through [worker].
 */
class DuressSetupFlow(
    private val vault: UnlockedVaultV2,
    store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Worker thread: `vault.attempts` was damaged and reset; the auto-wipe must stand down. */
    onDamaged: () -> Unit,
    autoWipe: AutoWipe = AutoWipe.Off,
    /** Main thread: the last refused try erased everything (the auto-wipe); the app locks. */
    private val onErased: () -> Unit = {},
) : ChoosesNewSecret {

    /** The duress PIN is on already: this is a change. */
    val changing: Boolean = vault.manifest.children.singleOrNull()?.duressSet == true

    /** The kind the unlock screen shows first (`unlock.kind`). Null when the file is missing: neither is the owner's choice then, so both kinds are offered here. */
    val fixedKind: UnlockKind? = kindStore.read()

    var step by mutableStateOf(if (changing) (if (fixedKind != null) DuressStep.ENTER else DuressStep.CHOOSE) else DuressStep.EXPLAIN)
        private set

    override val choice = SecretChoice().apply { fixedKind?.let { kind = it } }

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    /** The last pattern or PIN already opens a vault here (§2): "Choose another pattern or PIN." */
    var inUse by mutableStateOf(false)
        private set

    var error by mutableStateOf<DuressError?>(null)
        private set

    /** The counter as the unlock screen would show it: the wait, and the auto-wipe's warning. */
    val status = NewSecretCheck.Status(platform.lockoutClock)

    private val gate = NewSecretCheck(AttemptCounter(store, platform.lockoutClock, onDamaged), autoWipe)
    private var candidate: SecretBytes? = null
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
        check(step == DuressStep.EXPLAIN)
        // P27.2 (S3): one fixed kind is no choice; the pad comes at once.
        step = if (fixedKind != null) DuressStep.ENTER else DuressStep.CHOOSE
    }

    override fun choose(kind: UnlockKind) {
        check(step == DuressStep.CHOOSE || step == DuressStep.ENTER)
        if (fixedKind != null && kind != fixedKind) return
        choice.kind = kind
        step = DuressStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != DuressStep.ENTER) {
            secret.close()
            return
        }
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = DuressStep.WARNINGS.also { inUse = false }
            SecretChoice.Entered.CONFIRM -> step = DuressStep.CONFIRM.also { inUse = false }
        }
    }

    override val warned: Boolean get() = step == DuressStep.WARNINGS

    override fun useAnyway() {
        check(step == DuressStep.WARNINGS)
        step = DuressStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == DuressStep.WARNINGS)
        choice.drop()
        step = DuressStep.ENTER
    }

    override fun confirmed(secret: SecretBytes) {
        if (step != DuressStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        save()
    }

    override fun startOver() {
        choice.drop()
        step = if (fixedKind != null) DuressStep.ENTER else DuressStep.CHOOSE
    }

    fun retry() {
        check(step == DuressStep.FAILED && retryable(error))
        save()
    }

    /** The screen left (Back, Cancel, or a lock). Wipes everything unless the save is running, which then cleans up itself. */
    fun dispose() {
        disposed = true
        if (step != DuressStep.SAVING) wipe()
    }

    /** One counted try (§2, §11): refused if the secret opens any other slot, else saved. */
    private fun save() {
        val secret = candidate ?: return
        error = null
        step = DuressStep.SAVING
        worker {
            val outcome: () -> Unit = try {
                val result = gate.check {
                    secret.use { s ->
                        try {
                            vault.setDuressSecret(s, platform.existingDeviceKey())
                            false
                        } catch (_: SecretInUseException) {
                            true
                        }
                    }
                }
                val armed = gate.wipeArmed()
                when (result) {
                    is NewSecretCheck.Outcome.Accepted -> ({ status.show(result.state, armed); saved() })
                    is NewSecretCheck.Outcome.Refused -> ({ status.show(result.state, armed); refused() })
                    is NewSecretCheck.Outcome.Waiting -> ({ status.show(result.state, armed); waiting() })
                    is NewSecretCheck.Outcome.Erased -> ({ wipe(); onErased() })
                    is NewSecretCheck.Outcome.Failed -> {
                        // A first set writes "On" before arming the slot (fix round M1), so one stopped
                        // part-way never hides an armed secret; it may say "On" with nothing armed.
                        // Undone now, so the row says "Set up" again; a locked vault keeps "On" until
                        // changed or removed. A change leaves the old or the new one, "On" either way.
                        if (!changing && result.cause !is VaultLockedException) runCatching { vault.removeDuressSecret() }
                        ({ status.show(result.state, armed); fail(reasonFor(result.cause)) })
                    }
                }
            } catch (e: Exception) {
                // The count could not be written: nothing was checked or saved.
                ({ fail(reasonFor(e)) })
            }
            main(outcome)
        }
    }

    private fun saved() {
        wipe()
        step = DuressStep.DONE
    }

    private fun reasonFor(e: Exception) = when {
        e is HardwareSecretTemporarilyUnavailableException -> DuressError.KEYSTORE_BUSY
        // P12.3c fix A: a save that failed after its rename locks the vault itself.
        e is VaultLockedException || vault.isLocked -> DuressError.LOCKED
        e is NoDecoyException -> DuressError.NO_DECOY
        else -> DuressError.FAILED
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
        step = DuressStep.ENTER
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
        step = DuressStep.ENTER
    }

    private fun fail(e: DuressError) {
        error = e
        step = DuressStep.FAILED
        if (disposed || !retryable(e)) wipe()
    }

    private fun retryable(e: DuressError?) = e == DuressError.KEYSTORE_BUSY || e == DuressError.FAILED

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
    }

    /**
     * The help text of the explain step (plan P15.2), word for word in DECISIONS
     * "P15.2". The same in every area: a decoy setting up a duress PIN for its own
     * decoy reads exactly this (THREAT_MODEL T5).
     */
    object Help {
        const val TITLE = "A duress PIN"

        /** What it does, and that nothing on screen shows it. */
        const val WHAT =
            "A second pattern or PIN for the decoy. Entered on the unlock screen, it opens the decoy as usual and, " +
                "at the same moment, erases this vault and every other vault in the app except the decoy. Nothing on " +
                "screen shows it: no message, no wait. The erased files are deleted once you leave the app."

        /** What is gone afterwards, and what the duress PIN does when used again (§13). */
        val AFTER get() =
            "Afterwards, this vault's pattern or PIN, its 12 words, and ${com.cairnlabs.core.unlock.BiometricWords.now.theOne} if it opens this vault, " +
                "open nothing. Entered again, the duress PIN only opens the decoy."

        /** What an erase cannot reach (spec §14, THREAT_MODEL T5). */
        const val CANT_REACH =
            "An erase can't reach copies made before: a backup file, the backup folder, or the copy on Google " +
                "Drive, which this vault's 12 words still open. Nor a copy of the phone's storage someone took " +
                "before, or traces the phone's flash memory can keep after a delete."

        /** The law (THREAT_MODEL T5, "not promised"). */
        const val LAW =
            "In some countries, erasing data after being ordered to unlock is a crime. Know the law where you are " +
                "before you use it."

        /** On the done step and the duress page. */
        const val DONT_TRY = "Don't try it out: it erases at once, and that can't be undone."
    }
}

package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.Argon2idCalibrationException
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.InvalidRecoveryPhraseException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.RepairNeedsConsentException
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.SecretInUseException
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.VaultUnrepairableException
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.format.AttemptsState

/** Why the reset was opened; the screens word their opening line by it. */
enum class RepairReason { FORGOT, KEY_GONE, DAMAGED, ROLLBACK }

enum class RepairStep { PHRASE, CHOOSE_KIND, ENTER, WARNINGS, CONFIRM, REPAIRING, CONSENT, FAILED }

enum class RepairError {
    /** The words are not a valid phrase (unknown word or bad checksum): a copying mistake. */
    INVALID_PHRASE,

    /**
     * The words pass the checksum but open no slot: another vault's phrase,
     * or one of the 1 in 16 copying slips the 4-bit checksum lets through.
     */
    WRONG_PHRASE,
    KEYSTORE_BUSY,
    NOT_ENOUGH_MEMORY,

    /** Spec §7.4 cannot run; only a backup helps. No retry. */
    UNREPAIRABLE,
    FAILED,
}

/**
 * The wait that the last refused choice of [RepairFlow] began. The host keeps one for all its flows, so that leaving the reset and
 * coming back does not skip it. It is measured from the phone's start, so changing the clock does nothing. **It ends with the app's
 * process**: `vault.attempts` keeps the count and the delay, but not that a refusal began it, since that would tell whoever reads
 * the phone's files that another vault or a duress PIN is here. Worker thread only.
 */
class RefusedChoiceWait {
    /** The counter as that refusal wrote it: while the file still says so, its delay is this wait and no other. */
    internal var began: AttemptsState.Known? = null
}

/**
 * The recovery-phrase reset (P5.3, decision 5): "forgot my pattern" on a
 * healthy vault, and the repair of a damaged or rolled-back vault or one whose
 * device key is gone. All of them are `repairWithRecoveryPhrase` (spec §7.4).
 *
 * Order: the twelve words (checked against the phrase's own 4-bit checksum
 * when entered, which catches 15 in 16 copying slips, then on the worker against the vault, so another vault's words
 * stop here too: F28) → a new pattern or PIN, either kind, with warnings and a second
 * entry → the repair. Argon2id is calibrated again in the background from
 * [start], since a damaged header may hold no usable parameters. If items
 * would be left out, it stops at [RepairStep.CONSENT] first. Afterwards it
 * writes `unlock.kind` and deletes the biometric key, whose slot the repair
 * dropped. The words are not rate-limited: the phrase cannot be guessed (decision 1).
 *
 * **The new pattern or PIN is** (Owner, 2026-12-29). One that opens anything here but this vault's own unlock place, another
 * vault or a duress PIN, is refused as Change PIN refuses it ([inUse]), before anything is written, and counted as a wrong guess
 * with the usual wait ([status]), up to [LockoutPolicy.LONGEST_FROM] and never past it: a refusal never erases and never brings
 * the erase nearer. From that count on every refusal brings the longest wait and asks for the twelve words again. It is the same
 * with auto-wipe off, so it says nothing of that setting. Only a refusal's own wait holds a choice back here, never one that wrong
 * tries at the unlock screen began. What a refusal writes is what an ordinary wrong try writes, and nothing else. Every other
 * answer ends the reset or needs the words again, so a guess here costs more than one at the unlock screen by someone who knows a
 * decoy's PIN (§11).
 *
 * Secrets: the [RecoveryPhrase] from the phrase step and the new pattern or
 * PIN from its confirm step, until the repair finishes. Leaving the app or the
 * reset wipes both and returns to the phrase step. While the repair is using
 * them they cannot be wiped: then it happens as soon as it returns, whatever its
 * answer is ([leftBehind]).
 */
class RepairFlow(
    private val store: VaultStoreV2,
    private val kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val calibrate: () -> Argon2idCalibration,
    val reason: RepairReason,
    private val onRepaired: (RepairResultV2) -> Unit,
    /** The v1 engine, when the folder holds a v1 vault (P14.7): it repairs, and the result goes to [onUpgrade]. */
    private val legacy: com.cairnlabs.core.engine.VaultStore? = null,
    /** Main thread: a repaired v1 vault and a copy of the new secret, for the upgrade, which closes both. */
    private val onUpgrade: (v1: com.cairnlabs.core.engine.UnlockedVault, secret: SecretBytes) -> Unit = { v, s -> v.lock(); s.close() },
    /** Worker: the files of what the repair is about to leave out; the backup folder may have their only good copy ([com.cairnlabs.core.backup.set.BackupSets.keepInFolder]). */
    private val beforeLeavingOut: (Set<com.cairnlabs.core.format.ObjectId>) -> Unit = {},
    /** Worker: the attempt counter was damaged when a refusal was counted, so the auto-wipe stands down (spec §8 rule 2). */
    onCounterDamaged: () -> Unit = {},
    private val refusedWait: RefusedChoiceWait = RefusedChoiceWait(),
) : ChoosesNewSecret {

    private val counter = AttemptCounter(store, platform.lockoutClock, onCounterDamaged)

    /** The wait after a refused choice, for the screen. The auto-wipe is never named here, as in Change PIN. */
    val status = NewSecretCheck.Status(platform.lockoutClock)

    /** The last choice opens something else here: "Choose another pattern or PIN." Kept over [RepairStep.PHRASE] when the words are asked again. */
    var inUse by mutableStateOf(false)
        private set

    var step by mutableStateOf(RepairStep.PHRASE)
        private set

    override val choice = SecretChoice().apply { kindStore.read()?.let { kind = it } }

    var error by mutableStateOf<RepairError?>(null)
        private set

    /** How many items would be left out, at [RepairStep.CONSENT]. */
    var unreadableCount by mutableStateOf(0)
        private set

    var unrepairableReason by mutableStateOf<VaultUnrepairableException.Reason?>(null)
        private set

    override val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    private var phrase: RecoveryPhrase? = null
    private var candidate: SecretBytes? = null
    private var dropUnreadable = false
    private var disposed = false

    /** The app was left while the repair ran: see [leftBehind]. */
    private var leftMeanwhile = false

    // Worker thread only.
    private var calibration: Argon2idCalibration? = null
    private var calibrationFailed = false

    fun start() {
        worker {
            // Before the calibration, which takes a while: a wait that an earlier flow's refusal began still runs.
            waiting()?.let { s -> main { if (!disposed) status.show(s, armed = false) } }
            try {
                calibration = calibrate()
            } catch (_: Argon2idCalibrationException) {
                calibrationFailed = true
            }
        }
    }

    /**
     * True while the words are checked against the vault (F28): the step stays [RepairStep.PHRASE], the entry shows
     * "Checking…" and takes no input.
     */
    var checking by mutableStateOf(false)
        private set

    /** Main thread. Bumped by whatever drops a check under way, so its late result is ignored. */
    private var checkRun = 0

    /**
     * The twelve words from the keypad, as wordlist strings. Checked first against the phrase's own checksum, then
     * on the worker against the vault (F28): words that certainly open nothing here stop at this step, before a new
     * PIN is asked for. Anything the check cannot be sure of goes on, and the repair decides as before.
     */
    fun phraseEntered(words: List<String>) {
        if (checking) return
        check(step == RepairStep.PHRASE)
        val parsed = try {
            RecoveryPhrase.fromWords(words)
        } catch (_: InvalidRecoveryPhraseException) {
            error = RepairError.INVALID_PHRASE
            return
        }
        error = null
        inUse = false
        checking = true
        val run = ++checkRun
        worker {
            // The worker owns [parsed] until the result is back on the main thread.
            val wrong = try {
                val v1 = legacy?.takeIf { store.folder() == com.cairnlabs.core.engine.VaultFolder.V1 }
                if (v1 != null) {
                    !com.cairnlabs.core.engine.upgrade.UpgradeV1(store.fsForRepair).checkPhrase(parsed)
                } else {
                    store.recoveryPhraseIsWrong(parsed)
                }
            } catch (_: Exception) {
                false // not certain: the repair decides
            }
            main { phraseChecked(run, parsed, wrong) }
        }
    }

    private fun phraseChecked(run: Int, parsed: RecoveryPhrase, wrong: Boolean) {
        if (run != checkRun || disposed) {
            parsed.close() // cancelled, left or backgrounded meanwhile
            return
        }
        checking = false
        if (wrong) {
            parsed.close()
            error = RepairError.WRONG_PHRASE
            return
        }
        phrase?.close()
        phrase = parsed
        // P28.2: the owner's own pad first; "Use a PIN/pattern instead" switches. CHOOSE_KIND is never entered.
        choice.kind = ownKind()
        step = RepairStep.ENTER
    }

    /** Drops a check under way: its result, when it comes, is ignored and its words closed. */
    private fun dropCheck() {
        if (!checking) return
        checkRun++
        checking = false
    }

    override fun choose(kind: UnlockKind) {
        check(step == RepairStep.CHOOSE_KIND || step == RepairStep.ENTER)
        choice.kind = kind
        step = RepairStep.ENTER
    }

    override fun entered(secret: SecretBytes) {
        if (step != RepairStep.ENTER) {
            secret.close()
            return
        }
        inUse = false
        when (choice.enter(secret)) {
            SecretChoice.Entered.REFUSED -> Unit
            SecretChoice.Entered.WARNINGS -> step = RepairStep.WARNINGS
            SecretChoice.Entered.CONFIRM -> step = RepairStep.CONFIRM
        }
    }

    override val warned: Boolean get() = step == RepairStep.WARNINGS

    override fun useAnyway() {
        check(step == RepairStep.WARNINGS)
        step = RepairStep.CONFIRM
    }

    override fun tryAnother() {
        check(step == RepairStep.WARNINGS)
        choice.drop()
        step = RepairStep.ENTER
    }

    override fun confirmed(secret: SecretBytes) {
        if (step != RepairStep.CONFIRM || !choice.hasFirst) {
            secret.close()
            return
        }
        if (!choice.confirm(secret)) return
        candidate = choice.take()
        repair(dropUnreadable = false)
    }

    override fun startOver() {
        choice.drop()
        choice.kind = ownKind()
        step = RepairStep.ENTER
    }

    /** P28.2: `unlock.kind` if there is one, else PIN; PIN too with a screen reader on (no pattern pad then). */
    private fun ownKind(): UnlockKind = if (platform.isScreenReaderOn()) UnlockKind.PIN else kindStore.read() ?: UnlockKind.PIN

    /** At [RepairStep.CONSENT]: leave the unreadable items out and repair. */
    fun agreeToLeaveOut() {
        check(step == RepairStep.CONSENT)
        repair(dropUnreadable = true)
    }

    /** After a failure that can be retried. */
    fun retry() {
        check(step == RepairStep.FAILED && error != RepairError.UNREPAIRABLE)
        repair(dropUnreadable)
    }

    /**
     * The system Back (F22): the on-screen "Start over" or "Try another" of this step, else the step before. False
     * where Back leaves the reset (the screen's Cancel); the caller then does what Cancel does. Nothing while the
     * repair runs.
     */
    fun back(): Boolean {
        when (step) {
            RepairStep.PHRASE -> {
                dropCheck()
                return false
            }
            RepairStep.CONSENT, RepairStep.FAILED -> return false
            RepairStep.CHOOSE_KIND, RepairStep.ENTER -> {
                // The typed words left with their screen: they are typed again.
                wipe()
                error = null
                inUse = false
                step = RepairStep.PHRASE
            }
            RepairStep.CONFIRM -> startOver()
            RepairStep.WARNINGS -> tryAnother()
            RepairStep.REPAIRING -> Unit
        }
        return true
    }

    fun onBackground() {
        if (step == RepairStep.REPAIRING) {
            leftMeanwhile = true
            return
        }
        inUse = false
        if (checking) {
            dropCheck()
            error = null
            return
        }
        if (phrase == null && candidate == null && !choice.hasFirst) return
        wipe()
        error = null
        step = RepairStep.PHRASE
    }

    fun dispose() {
        disposed = true
        dropCheck()
        if (step != RepairStep.REPAIRING) wipe()
    }

    private fun repair(dropUnreadable: Boolean) {
        val secret = candidate ?: return
        val p = phrase ?: return
        this.dropUnreadable = dropUnreadable
        error = null
        leftMeanwhile = false
        step = RepairStep.REPAIRING
        val kind = choice.kind
        worker {
            val outcome: () -> Unit = try {
                val parameters = calibration?.parameters
                if (parameters == null) {
                    val e = if (calibrationFailed) RepairError.NOT_ENOUGH_MEMORY else RepairError.FAILED
                    ({ fail(e) })
                } else if (waiting() != null) {
                    ({ stillWaiting() })
                } else {
                    val hardware = platform.deviceKeyForReset()
                    val v1 = legacy?.takeIf { store.folder() == com.cairnlabs.core.engine.VaultFolder.V1 }
                    if (v1 != null) {
                        // A v1 vault (P14.7): v1's repair, then the upgrade with the new secret.
                        var copy: SecretBytes? = null
                        val repaired = secret.use { raw ->
                            v1.repairWithRecoveryPhrase(p, raw, hardware, parameters, dropUnreadable, platform.nowMillis()).also { copy = SecretBytes.of(raw) }
                        }
                        runCatching { kindStore.write(kind) }
                        runCatching { platform.deleteBiometricKey() }
                        val kept = copy!!
                        ({
                            if (leftBehind()) {
                                // Nothing would lock it: the lock manager only knows the upgraded vault. It is repaired, and opens at the next unlock.
                                repaired.vault.lock()
                                kept.close()
                            } else {
                                wipe()
                                onUpgrade(repaired.vault, kept)
                            }
                        })
                    } else {
                        val result = secret.use { store.repairWithPhrase(p, it, hardware, platform.nowMillis(), dropUnreadable, beforeLeavingOut = beforeLeavingOut) }
                        runCatching { kindStore.write(kind) }
                        runCatching { platform.deleteBiometricKey() }
                        ({ succeed(result) })
                    }
                }
            } catch (_: WrongCredentialException) {
                ({ wrongPhrase() })
            } catch (_: SecretInUseException) {
                countedRefusal()
            } catch (e: RepairNeedsConsentException) {
                val n = e.unreadable.size
                ({ needsConsent(n) })
            } catch (e: VaultUnrepairableException) {
                val r = e.reason
                ({ unrepairableReason = r; fail(RepairError.UNREPAIRABLE) })
            } catch (_: HardwareSecretTemporarilyUnavailableException) {
                ({ fail(RepairError.KEYSTORE_BUSY) })
            } catch (_: Exception) {
                ({ fail(RepairError.FAILED) })
            }
            main(outcome)
        }
    }

    /** Worker. The counter while a refusal's own wait runs, else null. */
    private fun waiting(): AttemptsState.Known? =
        refusedWait.began?.takeIf { runCatching { store.readAttempts() == it && counter.remainingMs(it) > 0 }.getOrDefault(false) }

    /** Worker. The count is written before the answer is given; if it cannot be, the answer is not given. */
    private fun countedRefusal(): () -> Unit = try {
        val r = counter.countRefusal()
        refusedWait.began = r.state
        ({ refused(r) })
    } catch (_: Exception) {
        ({ fail(RepairError.FAILED) })
    }

    private fun refused(r: AttemptCounter.Refusal) {
        status.show(r.state, armed = false)
        if (leftBehind()) return
        inUse = true
        if (r.wordsAgain) {
            wipe()
            step = RepairStep.PHRASE
        } else {
            chooseAgain()
        }
    }

    /** Nothing was checked: the screen shows the wait. */
    private fun stillWaiting() {
        if (leftBehind()) return
        inUse = false
        chooseAgain()
    }

    private fun chooseAgain() {
        candidate?.close()
        candidate = null
        step = RepairStep.ENTER
    }

    /**
     * True when the app or the reset was left while the repair ran. The words and the new pattern or PIN are then wiped, now that the
     * worker no longer uses them, and nothing of its answer is kept or said: it starts at the words again.
     */
    private fun leftBehind(): Boolean {
        if (!leftMeanwhile && !disposed) return false
        wipe()
        error = null
        inUse = false
        step = RepairStep.PHRASE
        return true
    }

    private fun succeed(result: RepairResultV2) {
        wipe()
        // Left meanwhile, and perhaps opened again by somebody else: the new pattern or PIN is set, and only it opens the vault.
        // Handed over locked, the lock manager shows the unlock screen, wherever the app is now.
        if (leftMeanwhile || disposed) result.vault.lock()
        onRepaired(result)
    }

    private fun wrongPhrase() {
        if (leftBehind()) return
        wipe()
        error = RepairError.WRONG_PHRASE
        step = RepairStep.PHRASE
    }

    private fun needsConsent(n: Int) {
        if (leftBehind()) return
        unreadableCount = n
        step = RepairStep.CONSENT
    }

    private fun fail(e: RepairError) {
        if (leftBehind()) return
        error = e
        step = RepairStep.FAILED
    }

    private fun wipe() {
        choice.drop()
        candidate?.close()
        candidate = null
        phrase?.close()
        phrase = null
    }
}

package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.HardwareSecretUnavailableException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.intruder.IntruderPhoto
import com.cairnlabs.core.intruder.IntruderPhotoTrigger
import com.cairnlabs.core.protection.LockdownModel
import com.cairnlabs.core.settings.AppSettings

enum class UnlockStep {
    /** The pad, or a countdown while a delay runs. */
    ENTER,

    /** A guess is being checked. */
    CHECKING,

    /** The device key is gone (factory reset, cleared Keystore): only the recovery phrase opens the vault. */
    KEY_GONE,

    /** A vault file is damaged: repair with the recovery phrase. */
    DAMAGED,

    /** The files match neither saved state; an older copy may have been put back (spec §7.1). */
    ROLLBACK,
}

/** The unlock screen's line when fingerprint unlock stops: an enrolment change, and (W-7) a slot that opens nothing. */
internal val FINGERPRINT_CHANGED get() = "${BiometricWords.now.unlock} was turned off because ${BiometricWords.now.whatChanged} changed."

/**
 * The unlock screen's logic (P5.3), with spec §8's two rules.
 *
 * **Count first.** Each guess is written to `vault.attempts` as a failure, with
 * the next step's delay already running, *before* Argon2id and the Keystore
 * run; only an opened slot resets it. Killing the app mid-guess cannot make a
 * guess free.
 *
 * **Only a wrong guess stays counted** (decision 2). Damage, a possible
 * rollback, a missing device key or a busy Keystore is not a guess (§2.1), so
 * the count from before is written back.
 *
 * **A damaged counter fails closed.** It becomes [LockoutPolicy.DAMAGED_FAILED_ATTEMPTS]
 * failures and the longest delay from now, written at once, and
 * [counterWasDamaged] says so.
 *
 * Threads as for [com.cairnlabs.core.setup.SetupFlow]: public calls on the main
 * thread, file and crypto work through [worker], results through [main].
 */
class UnlockFlow(
    private val store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val onUnlocked: (vault: UnlockedVaultV2, biometricTurnedOff: Boolean) -> Unit,
    /** Worker thread: `vault.attempts` was damaged and has been reset (P5.4c disarms the auto-wipe). */
    private val onDamaged: () -> Unit = {},
    private val fingerprint: Fingerprint = NoFingerprint,
    private val autoWipe: AutoWipe = AutoWipe.Off,
    /** Main thread: the vault was erased by the auto-wipe (P5.4c). */
    private val onErased: () -> Unit = {},
    /**
     * The v1 engine, for a v1 vault's last unlock (P14.7). When the folder
     * holds a v1 vault, a guess is checked by it, under v1's counter rule,
     * and [onUpgrade] gets the opened vault instead of [onUnlocked].
     */
    private val legacy: com.cairnlabs.core.engine.VaultStore? = null,
    /** Main thread: a v1 vault opened; the upgrade owns it and a copy of the secret, and closes both. */
    private val onUpgrade: (v1: com.cairnlabs.core.engine.UnlockedVault, secret: SecretBytes) -> Unit = { v, s -> v.lock(); s.close() },
    /** The install's settings now, for the restart rule (P15.3). Any thread: the host's copy is volatile. */
    private val settings: () -> AppSettings = { AppSettings() },
    /**
     * Main thread, just before the vault is handed over: a pattern or PIN unlock opened **the area the
     * fingerprint opens** (the one whose `fingerprint_slot_hash` matches slot 2), so the restart rule
     * is met for this boot (P15.3, spec v2 §17). Not called for any other area (a decoy, a duress
     * unlock), nor for a fingerprint unlock, which never gets here.
     */
    private val onSecretUnlockOfFingerprintArea: () -> Unit = {},
    /**
     * Main thread, just before the vault is handed over (P15.3 review I1): a pattern or PIN unlock of an area
     * **the fingerprint does not open** came while "Require pattern or PIN after restart" is on, not yet met
     * since this boot, and the fingerprint is on. The fingerprint goes off as in a lockdown (without the lock),
     * so a forced decoy unlock after a restart can never leave a fingerprint that opens the real vault,
     * whatever is switched in Settings afterwards; the real vault asks to turn it back on at its next unlock.
     */
    private val onFingerprintMustGo: () -> Unit = {},
    /**
     * Worker thread, **after** the pad already shows the wrong guess (P17.5, plan E4): with "Unlock history" on, a
     * wrong guess that was counted is noted through the inbox. It never delays the pad and never changes the result:
     * it runs once the outcome is posted, and anything it throws is swallowed. Not called for a fingerprint, a guess
     * that is not one (damage, a busy Keystore), a refused guess, or the guess that erases the vault. The argument
     * is the capture time of the intruder photo this guess started (P17.4), or 0 for none, to link it in the note.
     */
    private val onWrongGuess: (photoAtMs: Long) -> Unit = {},
    /**
     * Worker thread, **after** the pad already shows the wrong guess (P17.4, plan E3): when "Photo after wrong tries"
     * is on and the count is due ([com.cairnlabs.core.intruder.IntruderPhoto.due]), the front camera is started for one
     * photo into the inbox. Started before the note above, so it is not held up by it. [begin][IntruderPhotoTrigger.begin]
     * never throws and never waits for the camera; a guess is judged and counted as it always was. Not called for
     * the same cases as [onWrongGuess].
     */
    private val intruder: IntruderPhotoTrigger? = null,
    /** Whether a guess or the fingerprint prompt is waiting on the worker, so long jobs (an intruder photo's seal) let it go first (P17.4 fix round I2). */
    private val traffic: UnlockTraffic = UnlockTraffic(),
    /**
     * Main thread, just before an opened vault is handed over, whichever area it is and however it opened: the Pro
     * trial's checkpoint, which also starts it for a vault older than the trial (P11.1b, plan §3.3). The host takes
     * its file work off the main thread. Anything it throws is ignored.
     */
    private val onVaultOpened: () -> Unit = {},
    /**
     * Pro has ended (Phase 11 §6.1): until an unlock turns them off, a wrong guess takes no photo and is not noted,
     * whatever the settings say. Asked only when one of the two is on. Worker thread.
     */
    private val proEnded: () -> Boolean = { false },
) {
    /** The folder holds a v1 vault, to be upgraded once it opens (P14.7). */
    private fun onV1(): Boolean = legacy != null && store.folder() == com.cairnlabs.core.engine.VaultFolder.V1

    var step by mutableStateOf(UnlockStep.ENTER)
        private set

    /** The pad on screen: first the one `unlock.kind` names (pattern if it is missing or damaged), then [switchKind]. */
    var kind by mutableStateOf(kindStore.read() ?: UnlockKind.PATTERN)
        private set

    /** The last guess was wrong. */
    var wrong by mutableStateOf(false)
        private set

    /** The Keystore said "try again" (spec §3.3), or the counter could not be written. */
    var tryAgain by mutableStateOf(false)
        private set

    /** Wrong guesses in a row, as stored. */
    var failedAttempts by mutableStateOf(0L)
        private set

    /** `vault.attempts` was damaged and was reset to the longest delay (spec §8). */
    var counterWasDamaged by mutableStateOf(false)
        private set

    /** When the current delay ends, in [UnlockPlatform.lockoutClock] time; 0 for none. */
    private var lockoutEndsAt by mutableStateOf(0L)

    val screenReaderOn: Boolean get() = platform.isScreenReaderOn()

    /** The auto-wipe is on and armed, so the screen warns as it nears (P5.4c). */
    var wipeArmed by mutableStateOf(false)
        private set

    /** Fingerprint unlock is on and this phone can do it (P5.4b). */
    // Not on a v1 vault: the upgrade needs the pattern or PIN itself (P14.7). Not after a restart until a
    // pattern or PIN unlock, when "Require PIN after restart" is on (P15.3); nothing on screen says why.
    var fingerprintOffered by mutableStateOf(
        fingerprint.isAvailable() && fingerprint.isOn() && !onV1() &&
            LockdownModel.fingerprintMayBeOffered(settings(), platform.bootCount()),
    )
        private set

    /** Why fingerprint unlock just stopped, for one line on the screen; null otherwise. */
    var fingerprintNotice by mutableStateOf<String?>(null)
        private set

    /** A slot that would not open this session; the next pattern unlock clears it (spec §2.2). */
    private var fingerprintFailed = false
    private var cancelPrompt: (() -> Unit)? = null

    private val v2Counter = AttemptCounter(store, platform.lockoutClock, onDamaged)
    private val v1Counter = legacy?.let { AttemptCounter(it, platform.lockoutClock, onDamaged) }
    private val counter: AttemptCounter get() = if (onV1()) v1Counter!! else v2Counter

    /** Milliseconds of delay left now. The screen calls this once a second. */
    fun remainingMs(): Long = (lockoutEndsAt - platform.lockoutClock.sinceBootMs()).coerceAtLeast(0)

    /** Reads the counter, and starts showing any delay in progress. Call when the screen opens. */
    fun start() {
        worker {
            // A counter that cannot be read or rewritten just now (full storage, a failing disk)
            // must not take the app down with it (P8.8): the pad stays, and the next guess reads
            // the counter again and is refused if it still cannot be written.
            val now = runCatching { counter.current() }.getOrNull()
            val armed = runCatching { autoWipe.isArmed() }.getOrDefault(false)
            main {
                now?.let { show(it.state, it.damaged) }
                wipeArmed = armed
            }
        }
    }

    /**
     * The other pad, one tap away on every unlock screen in every install (spec v2 §2, W-15): each area keeps its
     * own kind. Not while a guess is being checked. Nothing is written, and a guess counts the same on either pad.
     */
    fun switchKind() {
        if (step != UnlockStep.ENTER) return
        kind = if (kind == UnlockKind.PATTERN) UnlockKind.PIN else UnlockKind.PATTERN
        wrong = false
        tryAgain = false
    }

    /** A guess from the pad. Takes ownership of [secret]. */
    fun submit(secret: SecretBytes) {
        if (step != UnlockStep.ENTER || remainingMs() > 0) {
            secret.close()
            return
        }
        step = UnlockStep.CHECKING
        wrong = false
        tryAgain = false
        traffic.guessStarted()
        worker {
            try {
                guess(secret)
            } finally {
                traffic.guessEnded()
            }
        }
    }

    /**
     * Shows the fingerprint prompt (P5.4b). Allowed during a delay and never
     * counted (spec §2.2). The screen calls it once when it opens, and from
     * its "Use fingerprint" button.
     */
    fun useFingerprint() {
        if (!fingerprintOffered || step != UnlockStep.ENTER || cancelPrompt != null) return
        fingerprintNotice = null
        val label = if (kind == UnlockKind.PATTERN) "Use pattern" else "Use PIN"
        traffic.fingerprintPrompt(true)
        cancelPrompt = fingerprint.unlock(label) { result ->
            traffic.fingerprintPrompt(false)
            cancelPrompt = null
            onFingerprint(result)
        }
    }

    /** The screen opened: the fingerprint is offered once now, where the phone's prompt allows it ([Fingerprint.promptsAtOpen]). */
    fun opened() {
        if (fingerprint.promptsAtOpen) useFingerprint()
    }

    /** The screen is going away: close any prompt. */
    fun stop() {
        cancelPrompt?.invoke()
        traffic.fingerprintPrompt(false)
        cancelPrompt = null
    }

    private fun onFingerprint(result: FingerprintResult) {
        when (result) {
            is FingerprintResult.Opened -> {
                // Spec v2 §11: a right entry does not clear the count, the fingerprint's included.
                handOver(result.vault, biometricTurnedOff = false)
            }
            FingerprintResult.UsePattern, FingerprintResult.Ended -> Unit
            FingerprintResult.TurnedOff -> {
                fingerprintOffered = false
                fingerprintNotice = FINGERPRINT_CHANGED
            }
            FingerprintResult.OpensNothing -> {
                // W-7 (P15.2 I2): as after a new fingerprint is enrolled. The key is still valid here, so
                // the next pattern or PIN unlock is told to clean up (a changed enrolment is found there
                // by the key itself); both end with fingerprint unlock off and the same words.
                fingerprintFailed = true
                fingerprintOffered = false
                fingerprintNotice = FINGERPRINT_CHANGED
            }
            FingerprintResult.SlotFailed -> {
                fingerprintFailed = true
                fingerprintOffered = false
                fingerprintNotice = "${BiometricWords.now.unlock} could not open the vault, so it will be turned off."
            }
            FingerprintResult.VaultDamaged -> step = UnlockStep.DAMAGED
            FingerprintResult.Rollback -> step = UnlockStep.ROLLBACK
            FingerprintResult.Failed -> fingerprintNotice = "${BiometricWords.now.unlock} did not work this time."
        }
    }

    /** Back to the pad from a message screen. */
    fun backToPad() {
        step = UnlockStep.ENTER
    }

    // ---- Worker thread ----------------------------------------------------

    /**
     * A guess at a v1 vault (P14.7): v1's engine and counter rule; an opened
     * vault goes to [onUpgrade] with a copy of the secret, which the v2 vault's
     * unlock slot is sealed under.
     */
    private fun guessV1(secret: SecretBytes) {
        val v1 = legacy!!
        var copy: SecretBytes? = null
        val outcome: () -> Unit = try {
            val result = v1Counter!!.guess {
                secret.use { raw -> v1.openWithPattern(raw, platform.existingDeviceKey()).also { copy = SecretBytes.of(raw) } }
            }
            when (result) {
                is AttemptCounter.Result.Opened -> {
                    val opened = result.value
                    val kept = copy!!
                    copy = null
                    ({ show(result.state, result.damaged); wrong = false; step = UnlockStep.ENTER; runCatching { onVaultOpened() }; onUpgrade(opened, kept) })
                }
                is AttemptCounter.Result.Wrong -> {
                    val erase = !result.damaged &&
                        result.state.failedAttempts >= AutoWipe.AFTER_FAILURES &&
                        runCatching { autoWipe.isArmed() }.getOrDefault(false)
                    if (erase && autoWipe.erase()) ({ onErased() }) else ({ show(result.state, result.damaged); wrong = true; step = UnlockStep.ENTER })
                }
                is AttemptCounter.Result.Refused -> ({ show(result.state, result.damaged); step = UnlockStep.ENTER })
                is AttemptCounter.Result.NotAGuess -> {
                    val next = when (result.cause) {
                        is HardwareSecretUnavailableException -> UnlockStep.KEY_GONE
                        is DamagedVaultException -> UnlockStep.DAMAGED
                        is RollbackDetectedException -> UnlockStep.ROLLBACK
                        else -> null
                    }
                    ({ show(result.state, result.damaged); if (next == null) { tryAgain = true; step = UnlockStep.ENTER } else step = next })
                }
            }
        } catch (_: Exception) {
            ({ tryAgain = true; step = UnlockStep.ENTER })
        } finally {
            secret.close()
            copy?.close()
        }
        main(outcome)
    }

    private fun guess(secret: SecretBytes) {
        if (onV1()) return guessV1(secret)
        // P17.5: set when this guess was counted wrong and the vault stays; the note is made after the pad has its answer.
        var noteWrongGuess = false
        var photoDue = false
        val outcome: () -> Unit = try {
            val result = counter.guess(clearsOnOpen = true) { secret.use { store.unlock(it, platform.existingDeviceKey()) } }
            when (result) {
                is AttemptCounter.Result.Opened -> {
                    val vault = result.value
                    val biometricOff = runCatching { platform.afterPatternUnlock(vault, fingerprintFailed) }.getOrDefault(false)
                    // P15.3: only the area the fingerprint opens counts (its hash matches slot 2 as it is now).
                    val opensTheFingerprint = !biometricOff && runCatching { vault.fingerprintIsMine() }.getOrDefault(false)
                    // P15.3 I1: the restart rule is on and unmet, and this area is not the fingerprint's: it goes.
                    val mustGo = !biometricOff && !opensTheFingerprint && runCatching {
                        val s = settings()
                        s.pinAfterRestart && !LockdownModel.fingerprintMayBeOffered(s, platform.bootCount()) && fingerprint.isOn()
                    }.getOrDefault(false)
                    ({
                        show(result.state, result.damaged)
                        if (opensTheFingerprint) onSecretUnlockOfFingerprintArea()
                        if (mustGo) onFingerprintMustGo()
                        handOver(vault, biometricOff)
                    })
                }
                is AttemptCounter.Result.Wrong -> {
                    // P5.4c: only a wrong guess on a sound header gets here, counted in an intact counter.
                    val erase = !result.damaged &&
                        result.state.failedAttempts >= AutoWipe.AFTER_FAILURES &&
                        runCatching { autoWipe.isArmed() }.getOrDefault(false)
                    if (erase && autoWipe.erase()) {
                        ({ onErased() })
                    } else {
                        // The guess was wrong whether or not the counter was damaged: a damaged one only lost the count.
                        noteWrongGuess = runCatching { settings().unlockHistory }.getOrDefault(false)
                        // P17.4: whether this count calls for a photo (the setting is read as it is now).
                        photoDue = intruder != null && runCatching { IntruderPhoto.due(result.state.failedAttempts, result.damaged, settings()) }.getOrDefault(false)
                        ({ show(result.state, result.damaged); wrong = true; step = UnlockStep.ENTER })
                    }
                }
                is AttemptCounter.Result.Refused -> ({ show(result.state, result.damaged); step = UnlockStep.ENTER })
                is AttemptCounter.Result.NotAGuess -> {
                    val next = when (result.cause) {
                        is HardwareSecretUnavailableException -> UnlockStep.KEY_GONE
                        is DamagedVaultException, is com.cairnlabs.core.format.v2.DamagedV2Exception -> UnlockStep.DAMAGED
                        is RollbackDetectedException -> UnlockStep.ROLLBACK
                        else -> null // busy Keystore, or anything else: try again
                    }
                    ({
                        show(result.state, result.damaged)
                        if (next == null) {
                            tryAgain = true
                            step = UnlockStep.ENTER
                        } else {
                            step = next
                        }
                    })
                }
            }
        } catch (_: Exception) {
            // The count could not be written, so the guess was not evaluated.
            ({ tryAgain = true; step = UnlockStep.ENTER })
        } finally {
            secret.close()
        }
        main(outcome)
        // Phase 11 §6.1 (P11.3b review): asked only now, so reading the `pro` file never holds up the pad's answer.
        if ((noteWrongGuess || photoDue) && runCatching { proEnded() }.getOrDefault(false)) {
            noteWrongGuess = false
            photoDue = false
        }
        // P17.4: the pad has its answer. The photo is started first (it never waits for the camera) so the history
        // note below, which may take a moment, cannot delay it; the note keeps its capture time as the link.
        var photoAtMs = 0L
        if (photoDue) {
            photoAtMs = try {
                intruder?.begin() ?: 0L
            } catch (_: Throwable) {
                0L
            }
        }
        // P17.5: the note may take as long as it likes on this worker, and may fail.
        if (noteWrongGuess) {
            try {
                onWrongGuess(photoAtMs)
            } catch (_: Throwable) {
                // Never a part of the guess.
            }
        }
    }

    // ---- Main thread ------------------------------------------------------

    /**
     * The vault opened. The pad comes back first (P8.8): if the app left the
     * screen while the guess was checked, the lock manager locks the vault
     * again at once and this same flow is shown on return, where a step left
     * at [UnlockStep.CHECKING] would keep the pad disabled for good.
     */
    private fun handOver(vault: UnlockedVaultV2, biometricTurnedOff: Boolean) {
        wrong = false
        step = UnlockStep.ENTER
        // P17.4 fix round I1: a photo still being taken is dropped: the camera belongs to the unlock screen only.
        runCatching { intruder?.cancel() }
        runCatching { onVaultOpened() }
        onUnlocked(vault, biometricTurnedOff)
    }

    private fun show(state: AttemptsState.Known, damaged: Boolean) {
        failedAttempts = state.failedAttempts
        // Sticky for the session: the file is valid again once rewritten.
        counterWasDamaged = counterWasDamaged || damaged
        lockoutEndsAt = if (state.lockoutMs == 0L) 0 else state.lockoutStartedAt + state.lockoutMs
    }
}

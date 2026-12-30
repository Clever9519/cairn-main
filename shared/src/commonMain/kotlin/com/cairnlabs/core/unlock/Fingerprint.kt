package com.cairnlabs.core.unlock

import com.cairnlabs.core.engine.v2.UnlockedVaultV2

/** How a fingerprint unlock ended (P5.4b). */
sealed interface FingerprintResult {
    class Opened(val vault: UnlockedVaultV2) : FingerprintResult

    /** The user chose the pattern or PIN instead. */
    data object UsePattern : FingerprintResult

    /** The prompt was closed, or the phone stopped it after too many tries. Nothing counted. */
    data object Ended : FingerprintResult

    /** The key was invalidated (fingerprints or screen lock changed): fingerprint unlock is off now. */
    data object TurnedOff : FingerprintResult

    /**
     * The finger was accepted but slot 2 is not the one the opened area recorded (spec v2 §3.4,
     * W-5): damage, never a wrong guess.
     */
    data object SlotFailed : FingerprintResult

    /**
     * The finger was accepted but slot 2 opens nothing under the key (its seal fails). This is
     * what a duress erase leaves (spec §13 step 1 makes slot 2 random and keeps the Keystore key,
     * W-7), and also a slot damaged on disk. **W-7: it fails the way it does after a new
     * fingerprint is enrolled**: [TurnedOff]'s words, offered no more, and cleaned up at the next
     * pattern or PIN unlock (P15.2 fix round I2).
     */
    data object OpensNothing : FingerprintResult

    data object VaultDamaged : FingerprintResult

    data object Rollback : FingerprintResult

    /** Anything else; the pattern still works. */
    data object Failed : FingerprintResult
}

/** How turning fingerprint unlock on ended. */
enum class FingerprintSetup { ON, CANCELLED, FAILED }

/**
 * Fingerprint unlock, spec §2.2 layout B (P5.4b): slot 2 holds the VMK sealed
 * by a Keystore key that needs a strong fingerprint for every use. On
 * Android, `AndroidFingerprint`. Calls and callbacks are on the main thread;
 * the implementation does its Keystore and file work off it.
 *
 * Fingerprint attempts never touch `vault.attempts`: spec §2.2 says they
 * never count, and that fingerprint unlock stays available during a delay.
 */
interface Fingerprint {
    /** The phone can do it: API 28 or later and a strong fingerprint enrolled. */
    /**
     * Whether the unlock screen starts the prompt by itself as it opens (P5.4b). True on Android, whose prompt always
     * has "Use pattern" on it. False on iPhone (P33.6): Face ID's sheet offers the pad only after a failed look and the
     * cover hides the pad meanwhile, so the owner starts Face ID with its button and can always use the pad instead.
     */
    val promptsAtOpen: Boolean get() = true

    fun isAvailable(): Boolean

    /** It is on for this vault: its key exists (P4.7 decision 1). */
    fun isOn(): Boolean

    /** Prompts, and on an accepted finger opens the vault. Returns a function that cancels. */
    fun unlock(usePatternLabel: String, onResult: (FingerprintResult) -> Unit): () -> Unit

    /** Prompts once, then seals slot 2 for [vault]. Returns a function that cancels. */
    fun turnOn(vault: UnlockedVaultV2, onResult: (FingerprintSetup) -> Unit): () -> Unit

    /** Clears slot 2, then deletes the key (P4.7's order). */
    fun turnOff(vault: UnlockedVaultV2, onDone: () -> Unit)

    /**
     * Lockdown (P15.3, spec §3.4): turns fingerprint unlock off **without an open vault**, so the lock
     * that comes with it never waits. The Keystore key is deleted at once (after that the fingerprint
     * opens nothing and is not offered), then slot 2 is made random on the vault's worker
     * ([com.cairnlabs.core.engine.v2.VaultStoreV2.clearFingerprintSlot]), which leaves every area's
     * `fingerprint_slot_hash` as it is. Never throws; main thread.
     */
    fun lockdown()
}

/** For phones and tests without it. */
object NoFingerprint : Fingerprint {
    override fun isAvailable() = false
    override fun isOn() = false
    override fun unlock(usePatternLabel: String, onResult: (FingerprintResult) -> Unit): () -> Unit = { }
    override fun turnOn(vault: UnlockedVaultV2, onResult: (FingerprintSetup) -> Unit): () -> Unit = { }
    override fun turnOff(vault: UnlockedVaultV2, onDone: () -> Unit) = onDone()
    override fun lockdown() {}
}

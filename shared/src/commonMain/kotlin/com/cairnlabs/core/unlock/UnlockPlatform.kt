package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.LockoutClock

/** What unlocking and the recovery-phrase reset need from the phone (P5.3). On Android, `AndroidUnlockPlatform`. */
interface UnlockPlatform {

    /** Time since boot and the boot count, for delays (spec §8). */
    val lockoutClock: LockoutClock

    /**
     * The device key, which must already exist. Called on the worker thread.
     * Never makes one: a key made at unlock would turn "key gone" into a
     * wrong pattern, and count it.
     *
     * @throws com.cairnlabs.core.crypto.HardwareSecretUnavailableException if it is gone.
     * @throws com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException to try again.
     */
    fun existingDeviceKey(): HardwareSecret

    /** The device key for a reset, made if it is gone (spec §7.4 writes a new slot 0). Worker thread. */
    fun deviceKeyForReset(): HardwareSecret

    /**
     * After every pattern unlock (spec §2.2): clears a biometric slot whose key
     * was invalidated, or that would not open in a fingerprint attempt this
     * session ([fingerprintFailed]). Returns true if fingerprint unlock was
     * turned off. Worker thread.
     */
    fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean): Boolean

    /** After a reset, which drops the biometric slot: delete its key too. Worker thread. */
    fun deleteBiometricKey()

    fun isScreenReaderOn(): Boolean

    /** Milliseconds since the epoch, the `added_at` of items a repair takes back in. */
    fun nowMillis(): Long

    /**
     * How many times the phone has booted, or null if it will not say (P15.3: "Require PIN after
     * restart" compares it with the boot count at the last pattern or PIN unlock). Android:
     * `Settings.Global.BOOT_COUNT`, through the lockout clock, which already reads it.
     */
    fun bootCount(): Long? = lockoutClock.bootCount()
}

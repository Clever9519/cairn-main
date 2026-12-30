package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.HardwareSecretUnavailableException
import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.LockoutClock

/** A clock the tests move by hand. */
internal class FakeLockoutClock(var sinceBoot: Long = 5_000_000, var boot: Long? = 7) : LockoutClock {
    override fun sinceBootMs() = sinceBoot
    override fun bootCount() = boot
}

/**
 * [UnlockPlatform] for the JVM tests. [onKeyUse] runs inside every device-key
 * call, which is the moment the guess is being evaluated; the tests use it to
 * look at `vault.attempts` then.
 */
internal class FakeUnlockPlatform : UnlockPlatform {
    override val lockoutClock = FakeLockoutClock()
    var keyGone = false
    var busy = 0
    var onKeyUse: () -> Unit = {}
    var afterPatternUnlocks = 0
    var biometricKeysDeleted = 0
    var resetKeysMade = 0
    var screenReader = false

    override fun existingDeviceKey(): HardwareSecret {
        if (keyGone) throw HardwareSecretUnavailableException()
        if (busy > 0) {
            busy--
            throw HardwareSecretTemporarilyUnavailableException()
        }
        return Watched()
    }

    override fun deviceKeyForReset(): HardwareSecret {
        resetKeysMade++
        keyGone = false
        return AppVaults.hardware
    }

    var lastFingerprintFailed: Boolean? = null

    override fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean): Boolean {
        afterPatternUnlocks++
        lastFingerprintFailed = fingerprintFailed
        return fingerprintFailed
    }

    override fun deleteBiometricKey() {
        biometricKeysDeleted++
    }

    override fun isScreenReaderOn() = screenReader

    override fun nowMillis() = 1_750_000_000_000

    private inner class Watched : HardwareSecret {
        override val securityLevel = HardwareSecurityLevel.SOFTWARE
        override fun compute(input: ByteArray): SecretBytes {
            onKeyUse()
            return AppVaults.hardware.compute(input)
        }
    }
}

/** A [Fingerprint] the tests answer by hand: [unlock] keeps the callback until [answer]. */
internal class FakeFingerprint(var available: Boolean = true, var on: Boolean = true, var atOpen: Boolean = true) : Fingerprint {
    override val promptsAtOpen: Boolean get() = atOpen
    var pending: ((FingerprintResult) -> Unit)? = null
    var prompts = 0
    var cancelled = 0
    override fun isAvailable() = available
    override fun isOn() = on
    override fun unlock(usePatternLabel: String, onResult: (FingerprintResult) -> Unit): () -> Unit {
        prompts++
        pending = onResult
        return { cancelled++ }
    }
    var turnOns = 0
    var turnOnCancelled = 0
    private var pendingOn: ((FingerprintSetup) -> Unit)? = null
    override fun turnOn(vault: UnlockedVaultV2, onResult: (FingerprintSetup) -> Unit): () -> Unit {
        turnOns++
        pendingOn = onResult
        return { turnOnCancelled++ }
    }

    /** The prompt of [turnOn] ends with [result]; a successful one leaves the fingerprint on, as the real one does. */
    fun answerTurnOn(result: FingerprintSetup) {
        val callback = pendingOn ?: error("no turn-on prompt showing")
        pendingOn = null
        if (result == FingerprintSetup.ON) on = true
        callback(result)
    }
    override fun turnOff(vault: UnlockedVaultV2, onDone: () -> Unit) = onDone()

    /** P15.3: what the real one does at once, the key; [lockdowns] counts the calls. Slot 2 is [VaultStoreV2]'s, tested there. */
    var lockdowns = 0

    /** What the Android one also does, on the vault's worker: slot 2 random (a test sets it to `VaultStoreV2.clearFingerprintSlot`). */
    var onLockdown: () -> Unit = {}
    override fun lockdown() {
        lockdowns++
        on = false
        onLockdown()
    }

    fun answer(result: FingerprintResult) {
        val callback = pending ?: error("no prompt showing")
        pending = null
        callback(result)
    }
}

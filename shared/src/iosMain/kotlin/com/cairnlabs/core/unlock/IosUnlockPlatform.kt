package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.IosHardwareKey
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.IosLockoutClock
import com.cairnlabs.core.format.LockoutClock
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIAccessibilityIsVoiceOverRunning

/**
 * [UnlockPlatform] on iPhone (P33.4), as `AndroidUnlockPlatform` is on Android.
 *
 * - The device key is the Enclave key (VAULT_FORMAT §25.2): [existingDeviceKey] **never makes one**
 *   ([IosHardwareKey.existing]); only [deviceKeyForReset] may, when the Keychain says it is gone.
 * - The Face ID key's clean-up is [IosFaceIdSlot]'s.
 * - [lockoutClock] has no restart count (§25.4): `boot_count` is always 0.
 */
internal class IosUnlockPlatform(
    private val hardwareKey: IosHardwareKey,
    private val faceId: IosFaceIdSlot,
) : UnlockPlatform {

    override val lockoutClock: LockoutClock = IosLockoutClock()

    override fun existingDeviceKey(): HardwareSecret = hardwareKey.existing()

    override fun deviceKeyForReset(): HardwareSecret = hardwareKey.getOrCreate()

    override fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean): Boolean =
        faceId.afterPatternUnlock(vault, faceIdFailedThisSession = fingerprintFailed)

    override fun deleteBiometricKey() = faceId.deleteKey()

    override fun isScreenReaderOn(): Boolean = UIAccessibilityIsVoiceOverRunning()

    override fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
}

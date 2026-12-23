package com.cairnlabs.core.unlock

import android.content.Context
import android.view.accessibility.AccessibilityManager
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.BiometricKey
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.AndroidLockoutClock
import com.cairnlabs.core.format.LockoutClock

/** [UnlockPlatform] on Android. No new permission. */
class AndroidUnlockPlatform(private val context: Context) : UnlockPlatform {

    override val lockoutClock: LockoutClock = AndroidLockoutClock(context.contentResolver)

    override fun existingDeviceKey(): HardwareSecret = AndroidKeystoreHardwareSecret.existing()

    override fun deviceKeyForReset(): HardwareSecret = AndroidKeystoreHardwareSecret.getOrCreate()

    override fun afterPatternUnlock(vault: UnlockedVaultV2, fingerprintFailed: Boolean): Boolean =
        BiometricKey.afterPatternUnlock(vault, biometricFailedThisSession = fingerprintFailed)

    override fun deleteBiometricKey() = BiometricKey.delete()

    override fun isScreenReaderOn(): Boolean =
        context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    override fun nowMillis(): Long = System.currentTimeMillis()
}

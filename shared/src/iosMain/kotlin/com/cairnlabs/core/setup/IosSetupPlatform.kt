package com.cairnlabs.core.setup

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.IosHardwareKey
import platform.Foundation.NSURL
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.UIKit.UIAccessibilityIsVoiceOverRunning
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

/**
 * [SetupPlatform] on iPhone (P33.4), as `AndroidSetupPlatform` is on Android.
 *
 * - [hardwareSecret]: the Enclave key, made here at vault creation if the Keychain says there is none
 *   ([IosHardwareKey.getOrCreate]). No Secure Enclave: [com.cairnlabs.core.crypto.NoSecureEnclaveException], no vault.
 * - [isScreenLockSet]: a passcode is set (`canEvaluatePolicy(.deviceOwnerAuthentication)`).
 * - [openScreenLockSettings]: iOS lets an app open only its own page in Settings, not the passcode page.
 */
internal class IosSetupPlatform(private val hardwareKey: IosHardwareKey) : SetupPlatform {

    override fun isScreenLockSet(): Boolean {
        val context = LAContext()
        return try {
            context.canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, null)
        } finally {
            context.invalidate()
        }
    }

    /** Main thread. */
    override fun openScreenLockSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>(), null)
    }

    override fun isScreenReaderOn(): Boolean = UIAccessibilityIsVoiceOverRunning()

    override fun hardwareSecret(): HardwareSecret = hardwareKey.getOrCreate()
}

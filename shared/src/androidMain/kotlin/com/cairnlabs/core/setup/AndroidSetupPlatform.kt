package com.cairnlabs.core.setup

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.HardwareSecret

/** [SetupPlatform] on Android: the Keyguard, Settings, TalkBack and the Keystore key. No new permission. */
class AndroidSetupPlatform(private val context: Context) : SetupPlatform {

    override fun isScreenLockSet(): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    override fun openScreenLockSettings() {
        val intents = listOf(Settings.ACTION_SECURITY_SETTINGS, Settings.ACTION_SETTINGS)
        for (action in intents) {
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
                // Some phones rename the security screen; fall back to Settings itself.
            }
        }
    }

    override fun isScreenReaderOn(): Boolean =
        context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    override fun hardwareSecret(): HardwareSecret = AndroidKeystoreHardwareSecret.getOrCreate()
}

package com.cairnlabs.core.ui

import com.cairnlabs.core.unlock.BiometricWords

/**
 * Where a setting is found, inside a sentence, as each phone names it: Android's left menu ("Settings › …"), or the
 * iPhone's Vault tab ("Vault › …", its pages in Apple's capitals, `VaultWords`). Both phones share the sentences around it
 * (`FirstRunWords.kt`, `AppNav.kt`). The iPhone is known by the words its host sets once at start ([BiometricWords.now]).
 */
internal object SettingsPlaces {
    private val iphone get() = BiometricWords.now.system == "iOS"
    val backup get() = if (iphone) "Vault › ${VaultWords.BACKUP}" else "Settings › Encrypted backup"
    val disguise get() = if (iphone) "Vault › ${VaultWords.PRIVACY}" else "Settings › Disguise and decoy"
    val lock get() = if (iphone) "Vault › ${VaultWords.LOCK}" else "Settings › Unlock and lock"
}

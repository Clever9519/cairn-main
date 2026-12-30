package com.cairnlabs.core.setup

import com.cairnlabs.core.crypto.HardwareSecret

/** What first-run setup needs from the phone (P5.2). On Android, `AndroidSetupPlatform`. */
interface SetupPlatform {

    /**
     * True when the phone has a PIN, pattern or password lock. Decision 1 of
     * P5.2: no vault without one, until the device test proves the Keystore
     * key behaves on a phone with no screen lock (spec §3.3).
     */
    fun isScreenLockSet(): Boolean

    /** Opens the system screen to set a screen lock. */
    fun openScreenLockSettings()

    /** True when a screen reader such as TalkBack is on; setup then suggests a PIN. */
    fun isScreenReaderOn(): Boolean

    /**
     * The device key (spec §3.3), made if it does not exist yet. Called on the
     * worker thread.
     *
     * @throws com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
     */
    fun hardwareSecret(): HardwareSecret
}

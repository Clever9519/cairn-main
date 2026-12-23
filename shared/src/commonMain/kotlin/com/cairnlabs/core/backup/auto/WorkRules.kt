package com.cairnlabs.core.backup.auto

/** The network a background backup run needs before it may start. */
internal enum class RequiredNetwork { NONE, CONNECTED, UNMETERED }

/**
 * What a background backup run waits for (P10.8f). Pure, so the JVM tests pin
 * it; `AndroidAutoBackup` maps it to WorkManager's constraints.
 */
internal data class WorkRules(val network: RequiredNetwork, val batteryNotLow: Boolean) {

    companion object {
        /**
         * - Folder "Back up now": no constraints, as before P10.8 (the owner asked for it).
         * - Folder periodic job: battery not low, no network constraint (P10.8 decision 2).
         * - Drive, one-time or periodic: Wi-Fi (an unmetered network), or any connection
         *   when "use mobile data" is on, and battery not low.
         */
        fun of(kind: DestinationKind, periodic: Boolean, driveOnMobileData: Boolean): WorkRules = when (kind) {
            DestinationKind.FOLDER -> WorkRules(RequiredNetwork.NONE, batteryNotLow = periodic)
            DestinationKind.DRIVE -> WorkRules(
                if (driveOnMobileData) RequiredNetwork.CONNECTED else RequiredNetwork.UNMETERED,
                batteryNotLow = true,
            )
        }
    }
}

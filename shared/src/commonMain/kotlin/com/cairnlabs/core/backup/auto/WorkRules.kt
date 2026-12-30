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
         *   when "use mobile data" is on. P36.18: "battery not low" is no rule of WorkManager's here, since that one holds
         *   on the charger too, for as long as the level is low, and so does its "charging". The run asks for itself
         *   ([waitsForCharger]) and looks again later.
         */
        fun of(kind: DestinationKind, periodic: Boolean, driveOnMobileData: Boolean): WorkRules = when (kind) {
            DestinationKind.FOLDER -> WorkRules(RequiredNetwork.NONE, batteryNotLow = periodic)
            DestinationKind.DRIVE -> WorkRules(
                if (driveOnMobileData) RequiredNetwork.CONNECTED else RequiredNetwork.UNMETERED,
                batteryNotLow = false,
            )
        }

        /**
         * P36.18: a Drive run sends nothing at a low battery off the charger, whether it is starting or on its way. Only the
         * charger ends that, so whatever was to go waits for it. Not for a copy being deleted: that is a few requests.
         */
        fun waitsForCharger(kind: DestinationKind, phone: PhoneConditions): Boolean = kind == DestinationKind.DRIVE && phone.batteryLow
    }
}

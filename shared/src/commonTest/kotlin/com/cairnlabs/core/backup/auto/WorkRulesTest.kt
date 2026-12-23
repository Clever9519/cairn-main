package com.cairnlabs.core.backup.auto

import kotlin.test.Test
import kotlin.test.assertEquals

/** P10.8f review fix: what each background backup run waits for. */
class WorkRulesTest {

    @Test
    fun folderBackUpNowHasNoConstraints() {
        for (mobile in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.NONE, batteryNotLow = false), WorkRules.of(DestinationKind.FOLDER, periodic = false, driveOnMobileData = mobile))
        }
    }

    @Test
    fun folderPeriodicWaitsForBatteryOnly() {
        for (mobile in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.NONE, batteryNotLow = true), WorkRules.of(DestinationKind.FOLDER, periodic = true, driveOnMobileData = mobile))
        }
    }

    @Test
    fun driveWaitsForWifiAndBattery() {
        for (periodic in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.UNMETERED, batteryNotLow = true), WorkRules.of(DestinationKind.DRIVE, periodic, driveOnMobileData = false))
        }
    }

    @Test
    fun driveOnMobileDataWaitsForAnyConnectionAndBattery() {
        for (periodic in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.CONNECTED, batteryNotLow = true), WorkRules.of(DestinationKind.DRIVE, periodic, driveOnMobileData = true))
        }
    }
}

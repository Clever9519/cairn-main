package com.cairnlabs.core.backup.auto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun driveWaitsForWifi() {
        for (periodic in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.UNMETERED, batteryNotLow = false), WorkRules.of(DestinationKind.DRIVE, periodic, driveOnMobileData = false))
        }
    }

    @Test
    fun driveOnMobileDataWaitsForAnyConnection() {
        for (periodic in listOf(false, true)) {
            assertEquals(WorkRules(RequiredNetwork.CONNECTED, batteryNotLow = false), WorkRules.of(DestinationKind.DRIVE, periodic, driveOnMobileData = true))
        }
    }

    /** P36.18: found on the S25: on the charger at 7 %, and WorkManager's "battery not low" held every run back for good. */
    @Test
    fun atALowBatteryADriveRunWaitsForTheChargerAndNoOther() {
        val low = PhoneConditions(connected = true, unmetered = true, batteryLow = true)
        assertTrue(WorkRules.waitsForCharger(DestinationKind.DRIVE, low))
        assertFalse(WorkRules.waitsForCharger(DestinationKind.DRIVE, low.copy(batteryLow = false)))
        assertFalse(WorkRules.waitsForCharger(DestinationKind.FOLDER, low), "the folder keeps its own rules")
    }
}

package com.cairnlabs.core.backup

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Owner 2026-12-24: with the battery at 20% or less and not charging, or battery saver on, the syncs and Drive copies the
 * app starts by itself wait for a charger; one the owner's own step asks for still runs. Read from the source, since the
 * battery is the phone's.
 */
class LowBatterySourceTest {
    private val host = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt") }.first { it.exists() }.readText()

    @Test
    fun automaticSyncsAndCopiesWaitOnALowBattery() {
        assertTrue("if (automatic && batteryLow())" in host)
        assertTrue("if (batteryLow()) return@Runnable syncWhenCharged(vault)" in host, "copies wait too")
        val unlock = host.substringAfter("deviceSync.viewAtUnlock(vault)").substringBefore("\n    }\n")
        assertTrue("syncNow(vault, automatic = true)" in unlock, "the sync at the unlock is automatic")
        assertTrue("syncNow(vault, automatic = true) { deviceSync.catchUp(vault) }" in host)
    }

    /** §26.12: "The other phone could not be removed" is no sync: a low battery must not keep it from the owner. */
    @Test
    fun aSyncThatWaitsStillSaysThatTheOtherPhoneStays() {
        val waits = host.substringAfter("if (automatic && batteryLow()) {").substringBefore("return\n")
        assertTrue("sayWhetherOtherPhoneStays(vault)" in waits)
        val says = host.substringAfter("private fun sayWhetherOtherPhoneStays(").substringBefore("\n    }\n")
        assertTrue("deviceSync.otherPhoneStays(vault)" in says)
        assertTrue("if (!vault.isLocked) otherPhoneStays = owed" in says, "never in the area that opens next")
    }

    @Test
    fun theOwnersOwnStepsStillSync() {
        val fromOwner = host.substringAfter("override fun syncThen(").substringBefore("\n            }")
        assertTrue("syncNow(vault)" in fromOwner && "automatic" !in fromOwner)
    }

    @Test
    fun theWatchEndsAtTheLock() {
        val clear = host.substringAfter("private val clearTextProgress = Runnable {").substringBefore("\n    }\n")
        assertTrue("stopChargedWatch()" in clear)
    }
}

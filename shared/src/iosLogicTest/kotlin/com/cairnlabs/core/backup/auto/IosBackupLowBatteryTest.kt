package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.IosSmartPause
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner 2026-12-24, both phones: at 20% or less and not charging, or in Low Power Mode, the backups and syncs the app
 * starts by itself wait, and go once the battery is fine; one the owner starts still runs.
 */
class IosBackupLowBatteryTest {
    private val day = 86_400_000L
    private val now = 1_000L * day
    private val states = AutoBackupStateStore(MemoryFileSystem())
    private val queue = ArrayDeque<() -> Unit>()
    private val plans = mutableListOf<Long?>()
    private var copies = 0
    private var low = true
    private var watching = mutableListOf<Boolean>()
    private val power = PowerWait(low = { low }, watch = { watching += it })

    private val runner = IosBackupRunner(
        states = states,
        headHere = { 3L },
        copy = { copies++; RunOutcome.DONE },
        interrupt = {},
        queue = { queue.addLast(it) },
        post = { it() },
        later = { _, _ -> },
        backgroundTime = { { } },
        plan = { plans += it },
        clock = { now },
        batteryLow = power::isLow,
        waitForPower = { then -> power.until("folder", then) },
    )

    private fun run() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    init {
        states.write(AutoBackupState(BackupInterval.AFTER_CHANGES, FolderDestinationState("mark", "Backups", headGenerationThere = 1, lastSuccessAt = now)))
    }

    @Test
    fun aRunAfterALockWaitsAndGoesOnceTheBatteryIsFine() {
        runner.ifDue()
        run()
        assertEquals(0, copies, "waits on a low battery")
        assertTrue(power.isWaiting)
        assertEquals(listOf(true), watching, "iOS's notifications are watched while it waits")
        assertTrue(plans.isNotEmpty(), "iPhone is still asked for its next time")
        power.changed()
        run()
        assertEquals(0, copies, "still low: still waiting")
        low = false
        power.changed()
        run()
        assertEquals(1, copies)
        assertFalse(power.isWaiting)
        assertEquals(listOf(true, false), watching, "and no longer watched")
    }

    @Test
    fun backUpNowStillRuns() {
        runner.now()
        run()
        assertEquals(1, copies)
        assertFalse(power.isWaiting)
    }

    @Test
    fun iphonesTimeIsAnsweredAtOnceOnALowBattery() {
        val answers = mutableListOf<Boolean>()
        val expired = runner.inBackground { answers += it }
        run()
        assertEquals(0, copies)
        assertEquals(listOf(false), answers, "answered once, nothing done")
        expired()
        assertEquals(listOf(false), answers)
        assertTrue(power.isWaiting)
        low = false
        power.changed()
        run()
        assertEquals(1, copies)
    }

    @Test
    fun theWaitKeepsOneAskPerNameAndRunsEachOnce() {
        val ran = mutableListOf<String>()
        power.until("sync") { ran += "sync 1" }
        power.until("sync") { ran += "sync 2" }
        power.until("drive") { ran += "drive" }
        power.drop("drive")
        low = false
        power.changed()
        power.changed()
        assertEquals(listOf("sync 2"), ran)
        assertEquals(listOf(true, false), watching)
    }

    @Test
    fun aFailedReadingIsNotLow() {
        val broken = PowerWait(low = { error("no reading") }, watch = {})
        assertFalse(broken.isLow())
    }

    @Test
    fun theBatteryRuleIsSmartFeatures() {
        assertTrue(IosSmartPause.batteryLow(0.20f, IosSmartPause.BATTERY_UNPLUGGED, false))
        assertFalse(IosSmartPause.batteryLow(0.21f, IosSmartPause.BATTERY_UNPLUGGED, false))
        assertFalse(IosSmartPause.batteryLow(0.10f, IosSmartPause.BATTERY_CHARGING, false), "charging")
        assertFalse(IosSmartPause.batteryLow(-1f, IosSmartPause.BATTERY_UNKNOWN, false), "unknown is not low")
        assertTrue(IosSmartPause.batteryLow(0.90f, IosSmartPause.BATTERY_FULL, true), "Low Power Mode")
        // A hot phone holds back reading, not backups.
        assertFalse(IosSmartPause.batteryLow(0.90f, IosSmartPause.BATTERY_UNPLUGGED, false))
    }
}

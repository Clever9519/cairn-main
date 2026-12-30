package com.cairnlabs.core.backup.auto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P35.13: the Android wiring read as text (it cannot run on a JVM). Google's grant is shared by every phone on the
 * account, so a duress unlock or an auto-wipe never gives it back, and the deleting run does only when told to.
 */
class DriveAccessSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String =
        root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    private val android = "shared/src/androidMain/kotlin/com/cairnlabs/core"

    @Test
    fun anEraseOnlyStopsThisPhonesJobs() {
        val auto = code("$android/backup/auto/AndroidAutoBackup.kt")
        assertTrue("revoke" !in auto.substringAfter("fun cancelAllJobs(context: Context) {").substringBefore("fun scheduleAgain("))
        assertEquals(1, Regex("""\.revoke\(""").findAll(auto).count(), "only revokeDrive, which the model decides on")
        val app = code("androidApp/src/main/kotlin/app/fl/App.kt")
        assertTrue(app.contains("beforeForget = { AndroidAutoBackup.cancelAllJobs(this) }"))
        assertFalse(app.contains("revoke"))
    }

    @Test
    fun theDeletingRunRevokesOnlyWhenNoOtherPhoneUsedTheSet() {
        val worker = code("$android/backup/auto/BackupWorker.kt")
        assertTrue(worker.contains("run.accountToRevoke?.let { auth?.revoke(it) }"))
        assertEquals(1, Regex("""\.revoke\(""").findAll(worker).count())
    }

    /** P35.16: a joined phone is marked as sharing its set, and each unlock gives it a bundle once the set's owner is known. */
    @Test
    fun aJoinMarksTheSetAsSharedAndAnUnlockGivesItABundle() {
        val host = code("$android/AndroidAppHost.kt")
        val joins = host.substringAfter("onJoinedDriveSet = {").substringBefore("deviceName =")
        assertTrue("sharesSet = true" in joins)
        assertTrue("itemsThere = items" in joins)
        val unlock = code("androidApp/src/main/kotlin/app/fl/App.kt").substringAfter("afterUnlock = { v ->")
        val order = listOf("backupSets.afterUnlock(v)", "backupSets.holdJoinedSet(v, AutoBackupStateStore(noBackupFs))", "AndroidAutoBackup.ensureScheduled(this)")
        assertTrue(order.all { it in unlock })
        assertEquals(order, order.sortedBy { unlock.indexOf(it) })
    }

    @Test
    fun aloneIsReadFromThisUnlocksOwnSync() {
        val host = code("$android/AndroidAppHost.kt")
        assertTrue(host.contains("override fun onlyPhoneInSet(account: String): Boolean = !vault.isLocked && syncView?.onlyThisPhoneOn(account) == true"))
    }

    /** P35.18: the open vault's sync asks the network before each request, and an owed one goes only when the network or the setting changes. */
    @Test
    fun theSyncFollowsUseMobileData() {
        val host = code("$android/AndroidAppHost.kt")
        val sync = host.substringAfter("private val deviceSync by lazy {").substringBefore("private val wifiWatch")
        assertTrue("{ states.read().drive != null && goOn() }" in sync)
        assertTrue("stop = { !goOn() }" in sync)
        // The reading that throws: the sync takes a failed check for "not allowed", where the page shows nothing of it.
        assertTrue("network = { com.cairnlabs.core.backup.auto.AndroidAutoBackup.readPhoneConditions(appContext) }" in sync)
        assertTrue("letNetworkSettle = { Thread.sleep(2_000) }" in sync)
        assertTrue("if (kind == com.cairnlabs.core.backup.auto.DestinationKind.DRIVE) wifiWatch.stop()" in host, "Drive off: nothing to listen for")
        assertEquals(2, Regex("""\bsyncIfOwed\(\)(?! \{)""").findAll(host).count(), "Wi-Fi came back, or the setting was turned on")
        assertTrue("WifiWatch(appContext) { syncIfOwed() }" in host)
        assertTrue("if (state.driveOnMobileData) syncIfOwed()" in host)
        assertTrue("wifiWatch.stop()" in host.substringAfter("lock.manager.addLockListener {").substringBefore("releaseDevices()"))
        val watch = code("$android/backup/auto/WifiWatch.kt")
        assertTrue("NET_CAPABILITY_NOT_METERED" in watch && "NET_CAPABILITY_VALIDATED" in watch)
        assertFalse("requestNetwork" in watch, "it only listens")
    }
}

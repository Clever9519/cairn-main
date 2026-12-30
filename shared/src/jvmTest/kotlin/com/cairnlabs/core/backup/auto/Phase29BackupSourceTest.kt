package com.cairnlabs.core.backup.auto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P29: the Android wiring read as text (it cannot run on a JVM).
 * - Google's account screen passes its answer on whatever the result code (P29.1).
 * - A lock queues "After changes" runs only when it sealed something, and an unlock re-schedules only for the
 *   area that owns the set (P29.2).
 * - The after-lock runs are cancelled with their destination (P29.2).
 */
class Phase29BackupSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    /** The code without comments, so a KDoc that names a rule does not count as following it. */
    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val main = code("androidApp/src/main/kotlin/app/fl/Main.kt")
    private val app = code("androidApp/src/main/kotlin/app/fl/App.kt")
    private val auto = code("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/AndroidAutoBackup.kt")

    @Test
    fun googlesAnswerGoesOnWhateverTheResultCode() {
        assertTrue(main.contains("host.onIntentSenderResult(result.resultCode, result.data)"))
        assertFalse(main.contains("onIntentSenderResult(if (result.resultCode == RESULT_OK)"), "a refusal must not be dropped as a back-out")
    }

    @Test
    fun onlyALockThatSealedSomethingQueuesAfterChangesRuns() {
        // The run shows "Backing up" while it sends, under its own id, and takes it away at any end (Owner, 2026-12-20).
        val worker = code("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt")
        assertTrue("if (foreground || afterChanges) {" in worker)
        assertTrue("if (afterChanges) afterLockId(kind) else NOTIFICATION_ID" in worker)
        assertTrue(Regex("""finally \{\s+if \(shown && !foreground\) runCatching \{ .*\.cancel\(afterLockId\(kind\)\) \}""").containsMatchIn(worker))
        assertTrue("builder.setTimeoutAfter(timeoutMs)" in worker)
        val lock = app.substringAfter("beforeLock = { v ->").substringBefore("afterUnlock = { v ->")
        assertTrue("val sealed = task != null && runCatching { task() }.isSuccess" in lock)
        // P35.21: the outbox is sealed before the keys go, kept after the bundle, and only while Drive backup is on.
        assertTrue(lock.indexOf("backupSets.outboxAtLock(v)") in 0 until lock.indexOf("vaultIo.execute"))
        assertTrue(lock.indexOf("task()") < lock.indexOf("keepForDrive("))
        assertTrue("val waiting = keepForDrive(AutoBackupStateStore(noBackupFs), outbox)" in lock)
        assertTrue("if (sealed || waiting || owed) AndroidAutoBackup.queueAfterChanges(this, toSend = waiting, lockedAt = lockedAt, driveOnly = !sealed && !waiting)" in lock)
        assertTrue("if (state.folder != null && !driveOnly) queueUnlessWaiting(" in auto, "a Drive backup that is owed is not the folder's")
        assertTrue("val owed = owners && " in lock && lock.indexOf("val owners = backupSets.isOpen") < lock.indexOf("vaultIo.execute"), "never at another area's lock")
        // P35.26: the run starts at once, and it sends nothing while the vault counts as open.
        assertTrue(lock.indexOf("keepForDrive(") < lock.indexOf("backupSets.locked(v)"))
        assertTrue(lock.indexOf("backupSets.locked(v)") < lock.indexOf("queueAfterChanges"), "queued once the vault no longer counts as open")
    }

    /** P35.26: the open vault's seal shares the lock's thread, its conditions and its job, and waits for the same things a copy does. */
    @Test
    fun theOpenVaultSealsAheadOfTheLock() {
        val host = code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertTrue("DriveTurn.openCheck = { backupSets.isOpen }" in host)
        val ahead = host.substringAfter("private val prepareCopies = Runnable {").substringBefore("private fun prepareCopiesSoon(")
        assertTrue("copiesIo.execute {" in ahead && "driveIo" !in ahead, "never behind a sync")
        assertTrue("if (made > 0 || openDevices.anyOpen)" in ahead.substringBefore("vaultIo.execute { sealWhileOpen(vault) }"), "not with the camera or a video open")
        assertTrue(ahead.indexOf("DriveTurn.running") < ahead.indexOf("sealWhileOpen(backupSets, vault, states)"))
        assertTrue("if (waiting) com.cairnlabs.core.backup.auto.AndroidAutoBackup.queueWhileOpen(appContext)" in ahead)
        assertTrue("prepareCopiesSoon()" in host.substringAfter("private fun syncNow(").substringBefore("private val prepareCopies"), "again after a sync")
    }

    /** P35.26: every change of the Drive run goes through the turn, so a run that looks again brings back no cancelled job. */
    /** P36.18: a sync cut off goes again while the vault is open, and never after a lock. */
    @Test
    fun theOpenVaultsSyncGoesAgain() {
        val host = code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertTrue("syncAgainIfOwed(vault)" in host.substringAfter("private fun syncNow(").substringBefore("private val prepareCopies"))
        assertTrue("mainHandler.removeCallbacks(syncAgain)" in host.substringAfter("lock.manager.addLockListener {").substringBefore("gridThumbnails.forget()"))
        assertTrue("if (vault.isLocked || !deviceSync.owesRetry)" in host)
        assertTrue("deviceSync.retryAfter(syncTries++)" in host, "not soon on a full phone")
    }

    /** P36.18: at a low battery every Drive run gives way to one that looks again, and turning Drive off ends that one too. */
    @Test
    fun aLowBatteryLeavesOneRunThatLooksAgain() {
        val worker = code("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt")
        assertTrue(worker.indexOf("if (mustWait()) {") in 0 until worker.indexOf("goForeground(context, notificationId"), "before any notification")
        assertTrue("isStopped || wentLow" in worker && "wentLow = mustWait()" in worker, "nor does a run go on once the battery is low")
        assertTrue(auto.substringAfter("fun waitForCharger(").let { it.indexOf("if (!driveJobHasWork(") in 0 until it.indexOf("enqueueUniqueWork") }, "only while something is left")
        assertTrue("afterJob.ifSame(seen) {" in auto.substringAfter("fun waitForCharger(").substringBefore("DRIVE_LOW_BATTERY, ExistingWorkPolicy.APPEND_OR_REPLACE"))
        for (cancel in listOf("override fun cancel(kind: DestinationKind)" to "override fun cancelAll", "fun cancelAllJobs(" to "fun scheduleAgain(", "fun cancelDriveJobs(" to "internal fun periodicName")) {
            assertTrue("cancelUniqueWork(DRIVE_LOW_BATTERY)" in auto.substringAfter(cancel.first).substringBefore(cancel.second), cancel.first)
        }
        for (line in auto.lines().filter { "cancelUniqueWork(DRIVE_LOW_BATTERY)" in it }) assertTrue("afterJob.change {" in line || line.trim() == "work.cancelUniqueWork(DRIVE_LOW_BATTERY)", line)
        assertFalse("setRequiresCharging" in auto, "Android's own \"charging\" also needs a battery that is not low")
        assertTrue("it.constraints.requiresBatteryNotLow()" in auto.substringAfter("private fun checkScheduled("), "jobs queued by an older version are made anew")
    }

    @Test
    fun aCancelledAfterChangesRunStaysCancelled() {
        for (line in auto.lines().filter { "cancelUniqueWork(DRIVE_AFTER)" in it || "cancelUniqueWork(afterName(" in it }) assertTrue("afterJob.change {" in line, line)
        assertTrue("if (kind == DestinationKind.DRIVE) afterJob.change {" in auto, "the folder going off leaves Drive's run alone")
        assertTrue("afterJob.change {" in auto.substringAfter("fun cancelAllJobs(").substringBefore("cancelUniqueWork(name)"))
        assertTrue("afterJob.ifSame(seen) {" in auto.substringAfter("fun lookAgain(").substringBefore("enqueueUniqueWork"))
        for (part in listOf("private fun checkScheduled(" to "private fun afterRun(", "private fun requeueWaitingDriveNow(" to "private fun constraints(")) {
            val code = auto.substringAfter(part.first).substringBefore(part.second)
            assertTrue("afterJob.ifSame(seen) {" in code && "afterJob.change {" !in code, part.first)
        }
        assertTrue(auto.substringAfter("private fun checkScheduled(").let { it.indexOf("afterJob.now()") in 0 until it.indexOf("readIfIntact()") }, "taken before the state is read")
        val worker = code("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt")
        assertTrue(worker.indexOf("afterJob.now()") < worker.indexOf("inputData."), "taken before anything is read")
    }

    @Test
    fun onlyTheOwnersUnlockReschedules() {
        val unlock = app.substringAfter("afterUnlock = { v ->").substringBefore("},")
        assertTrue(unlock.contains("SetStatus.OWNED"))
        assertTrue(unlock.indexOf("backupSets.afterUnlock(v)") < unlock.indexOf("ensureScheduled"), "after a duress forget has run")
    }

    @Test
    fun afterLockRunsGoWithTheirDestination() {
        val cancel = auto.substringAfter("override fun cancel(kind: DestinationKind)").substringBefore("override fun cancelAll")
        assertTrue(cancel.contains("afterName(kind)"))
        val driveJobs = auto.substringAfter("fun cancelDriveJobs(").substringBefore("internal fun periodicName")
        assertTrue(driveJobs.contains("DRIVE_AFTER"), "a duress forget or turning Drive off also drops a waiting after-lock run")
        val after = auto.substringAfter("fun queueAfterChanges(").substringBefore("fun ensureScheduled(")
        assertTrue(after.contains("BackupInterval.AFTER_CHANGES"))
        assertFalse(after.contains("KEY_FOREGROUND"), "a background run, with no notification")
    }
}

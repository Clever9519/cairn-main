package com.cairnlabs.core.backup.auto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/DESIGN_CLOUD_1.md, part K: files may leave a phone only once the screens of step 5 are there to say so. The code read as text. */
class BackupOnlySourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(file: File): String =
        file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("(?<!:)//.*$"), "") }

    private val main: Map<String, String> = listOf("shared/src", "androidApp/src").flatMap { root.resolve(it).listFiles().orEmpty().toList() }
        .filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) }
        .flatMap { it.walkTopDown().filter { f -> f.extension == "kt" }.toList() }
        .associate { it.relativeTo(root).invariantSeparatorsPath to code(it) }

    private fun users(pattern: String) = main.filterValues { Regex(pattern).containsMatchIn(it) }.keys.map { it.substringAfterLast('/') }.toSet()

    @Test
    fun nothingInTheAppFreesAFileYet() {
        assertTrue(main.size > 300, "the app's own code was read: ${main.size}")
        assertEquals(setOf("BackupOnlyV2.kt", "DeviceSync.kt"), users("""\bfreeToDrive\b"""))
        assertEquals(setOf("BackupOnlyV2.kt", "FolderHolds.kt"), users("""\bfreeToFolder\b"""))
        // The two that call them, each called by nobody.
        assertEquals(setOf("DeviceSync.kt", "FolderHolds.kt"), users("""\bfun takeOffPhone\("""))
        assertEquals(emptySet(), users("""(\.|::)takeOffPhone\b"""))
    }

    /**
     * docs/DESIGN_CLOUD_2.md, part G: until the screens for them exist, nothing of the items that are only in a backup may show. The
     * switch is off, only its default decides, and no screen asks. Owner's to change, in job 7.
     */
    @Test
    fun cloudItemsStayOffUntilTheScreens() {
        val open = main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/backup/auto/CloudOpen.kt")
        assertEquals(listOf("const val CLOUD_ITEMS = false"), Regex("const val CLOUD_ITEMS.*").findAll(open).map { it.value.trim() }.toList())
        assertTrue("on: Boolean = CLOUD_ITEMS" in open)
        assertTrue("if (!on || !vault.mayUseDriveSync || sync.refuses(vault)) null" in open)
        // The host makes one, and leaves the switch alone; only its own `openCloud`, for the screens, asks for it, and that ends at the switch.
        assertEquals(setOf("AndroidAppHost.kt"), users("CloudOpen\\.of\\("))
        assertEquals(setOf("AndroidAppHost.kt", "AppHost.kt"), users("\\bnewCloudOpen\\b"))
        val made = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").substringAfter("override fun newCloudOpen(").substringBefore("\n    )")
        assertFalse(Regex("\\bon = ").containsMatchIn(made), made)
        val androidHost = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertEquals(2, Regex("\\bnewCloudOpen\\(").findAll(androidHost).count(), "made once, asked for once")
        val opens = androidHost.substringAfter("override fun openCloud(").substringBefore("\n    }")
        assertEquals("if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) return onReady(null)", opens.lines()[1].trim())
        assertTrue("newCloudOpen(vault)" in opens)
        assertEquals(setOf("AndroidAppHost.kt", "AppHost.kt", "VaultApp.kt"), users("\\bopenCloud\\("))
        val asks = main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").substringBefore("host.openCloud(").substringAfterLast("@Composable")
        assertTrue("if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS || whereabouts == null) return" in asks, "the screens end at the switch too")
        // Part B: the sync, the opening and a repair go by the same switch, and nobody in the app says otherwise.
        for (file in listOf("backup/auto/DeviceSync.kt", "engine/v2/VaultSyncV2.kt", "engine/v2/RepairV2.kt", "backup/set/BackupSets.kt", "backup/auto/BackupRun.kt", "backup/auto/AfterLock.kt")) {
            assertTrue("cloudItems: Boolean = CLOUD_ITEMS," in main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/$file"), file)
        }
        assertEquals(setOf("DeviceSync.kt"), users("""\bcloudItems = """))
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertTrue("if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) openFromLists(vault) else syncNow(vault, automatic = true)" in host)
        assertTrue("if (deviceSync.owesRetry) syncNow(vault, automatic = true)" in host, "a retry waits for the battery too")
        assertTrue("if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS && !minute) {" in host)
        assertTrue("if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) model.purgeExpired()" in main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt"))
    }

    /** Part C: no job writes into the vault's folder while an auto-wipe deletes it, and a restore that goes on later says so, so that a job may go on with it. */
    @Test
    fun aWipeStopsWhatIsArrivingAndARestoreLetsTheJobGoOn() {
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertTrue("arriving.closedWhile { eraser.erase() }" in host)
        assertEquals(1, host.split("eraser.erase()").size - 1)
        assertTrue(".closedWhile { androidVaultEraser(this, files).finishIfPending() }" in main.getValue("androidApp/src/main/kotlin/app/fl/App.kt"))
        assertTrue("synced = com.cairnlabs.core.backup.auto.CLOUD_ITEMS && " in host.substringAfter("onJoinedDriveSet = {").substringBefore("deviceName ="))
    }

    /**
     * docs/DESIGN_CLOUD_2.md, part B: the job has no key and opens no record, a lock seals no snapshot, and the only sync that an opening makes by itself is the one
     * that [com.cairnlabs.core.backup.auto.Opening.fullSync] asks for.
     */
    @Test
    fun theJobHasNoKeyAndTheLockSealsNoSnapshot() {
        for (file in listOf("LockedFetch.kt", "LockedQueue.kt", "OutboxRun.kt", "BackupRun.kt")) {
            val code = main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/backup/auto/$file")
            for (never in listOf("UnlockedVaultV2", "syncKey", "openInfo", "openSeen", "openChange", "openSnapshot", "SecretBytes")) assertFalse(never in code, "$file: $never")
        }
        assertEquals(setOf("BackupSets.kt", "NotesV2.kt"), users("""\bsealSnap\("""))
        assertEquals(setOf("BackupSets.kt", "AfterLock.kt"), users("""\bsnapWhileOpen\("""))
        val app = main.getValue("androidApp/src/main/kotlin/app/fl/App.kt")
        val lock = app.substringAfter("beforeLock = { v ->").substringBefore("afterUnlock = { v ->")
        assertFalse("sealWhileOpen" in lock || "snapWhileOpen" in lock)
        assertTrue("else if (owners && lookIsDue(" in lock && lock.indexOf("vaultIo.execute") < lock.indexOf("lookIsDue("), "never on the main thread, nor at another area's lock")
        assertTrue("accountNow = { AutoBackupStateStore(noBackupFs).read().drive?.takeIf { !it.deleting }?.account }," in app)
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertTrue("if (opening?.fullSync != null) syncNow(vault, automatic = true)" in host.substringAfter("private fun openFromLists(").substringBefore("override fun sweepTimers("))
        assertTrue("if (ok) if (com.cairnlabs.core.backup.auto.CLOUD_ITEMS) mainHandler.post { prepareCopiesSoon() } else driveIo.execute { syncNow(vault) }" in host)
        assertTrue("lists = LockedLists(noBackup)," in main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt"))
    }

    /**
     * docs/DESIGN_CLOUD_2.md, part C: the choice on a new phone, the queue and the questions before files are let go of go by the same switch, and nobody
     * in the app says otherwise. The job goes on with the queue only after a lock of the vault that owns it, and never on the main thread.
     */
    @Test
    fun aNewPhoneFetchesAsBeforeUntilTheScreens() {
        val common = "shared/src/commonMain/kotlin/com/cairnlabs/core"
        assertTrue("private val cloudItems: Boolean = com.cairnlabs.core.backup.auto.CLOUD_ITEMS," in main.getValue("$common/backup/RestoreFlow.kt"))
        assertTrue("private val cloudItems: Boolean = CLOUD_ITEMS," in main.getValue("$common/backup/auto/AutoBackupModel.kt"))
        val queue = main.getValue("$common/backup/auto/DownloadQueue.kt")
        assertTrue("on: Boolean = CLOUD_ITEMS," in queue)
        assertTrue("if (!on || !vault.mayUseDriveSync || sync.refuses(vault)) null" in queue)
        assertTrue("cloudItems: Boolean = CLOUD_ITEMS): Boolean = cloudItems && states.driveIsOn()" in main.getValue("$common/backup/auto/LockedQueue.kt"))
        assertEquals(setOf("AndroidAppHost.kt"), users("""\bDownloadQueue\.of\("""))
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val made = host.substringAfter("private fun goOnDownloading(").substringBefore("private val wifiWatch")
        assertTrue("if (!com.cairnlabs.core.backup.auto.CLOUD_ITEMS) return" in made)
        assertFalse(Regex("\\bon = ").containsMatchIn(made), made)
        assertTrue("downloading = null" in host.substringAfter("lock.manager.addLockListener {").substringBefore("releaseDevices()"))
        // Only a restore and the queue write what is wanted.
        assertEquals(setOf("BackupSetStore.kt", "RestoreFlow.kt"), users("""\bwriteWanted\("""))
        assertEquals(setOf("BackupSetStore.kt", "DownloadQueue.kt", "LockedQueue.kt"), users("""\bchangeWanted\("""))
        assertEquals(setOf("BackupWorker.kt"), users("""\bqueue = LockedQueue\("""))
        val app = main.getValue("androidApp/src/main/kotlin/app/fl/App.kt")
        val lock = app.substringAfter("beforeLock = { v ->").substringBefore("afterUnlock = { v ->")
        assertTrue("if (owners && downloadsWait(" in lock && lock.indexOf("vaultIo.execute") < lock.indexOf("downloadsWait("))
        assertTrue(lock.indexOf("backupSets.locked(v)") < lock.indexOf("queueDownloads("), "queued once the vault no longer counts as open")
    }

    /** Rule: only the folder the owner chose, only the set's own files, and nothing made there by asking. */
    @Test
    fun theFolderIsReadBackThroughItsOwnTreeOnly() {
        val saf = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/SafFolder.kt")
        val body = saf.substringAfter("override fun readBack(): SetFiles?").substringBefore("override fun writeSynced(")
        assertTrue("isSetFile(it.name)" in body)
        assertTrue("openRandomAccess(resolver, docUri(treeUri, it))" in body)
        for (never in listOf("setDir()", "createDocument", "deleteDoc", "Uri.parse", "childrenOfSet")) assertFalse(never in body, never)
    }

    /** The answer of Drive and the mark in the state file belong to one turn at Drive, on the sync's own thread. */
    @Test
    fun theDeleteOnDriveIsAskedOnTheSyncsThread() {
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val body = host.substringAfter("override fun beforeDriveDelete(").substringBefore("override fun driveBackups(")
        assertTrue(Regex("""\) = driveIo\.execute \{\s*val answer = runCatching \{ deviceSync\.beforeDelete\(vault, folderHolds\.stillThere\(vault\), mark\) }""").containsMatchIn(body))
        assertTrue("vaultIo.execute { runCatching { then(answer) } }" in body)
        assertTrue("override fun alsoOnDrive(vault: UnlockedVaultV2) = folderHolds.alsoOnDrive(vault)" in host)
        assertTrue("folderNow = { AutoBackupStateStore(noBackupFs).read().folder?.treeUri }" in main.getValue("androidApp/src/main/kotlin/app/fl/App.kt"))
        // After a repair without the index, this says whether the old set goes on or a new one starts.
        assertTrue("driveNow = { AutoBackupStateStore(noBackupFs).read().drive?.deleting == false }" in main.getValue("androidApp/src/main/kotlin/app/fl/App.kt"))
    }
}

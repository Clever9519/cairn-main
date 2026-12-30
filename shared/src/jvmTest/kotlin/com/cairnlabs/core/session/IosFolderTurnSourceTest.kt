package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner 2026-12-29: the copy to the folder never runs while another vault is open, nor as that one locks. `FolderTurnTest` shows it with real vaults on wiring of its
 * own (`FolderIphone`); here the app's is read as text, since the JVM can't run it.
 */
class IosFolderTurnSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val backups = code(ios.resolve("backup/auto/IosBackups.kt"))
    private val host = code(ios.resolve("IosAppHost.kt"))
    private val folder = code(ios.resolve("backup/auto/IosBackupFolder.kt"))

    private fun String.inOrder(vararg parts: String) {
        var at = 0
        for (part in parts) {
            val found = indexOf(part, at)
            assertTrue(found >= 0, "\"$part\" is not there, or not in its place")
            at = found + part.length
        }
    }

    @Test
    fun theFoldersRunnerAsksWhoseTurnItIs() {
        val runner = backups.substringAfter("val runner: IosBackupRunner = IosBackupRunner(").substringBefore("\n    )\n")
        assertTrue("mayRun = { inBackgroundTime -> turn.mayRun(inBackgroundTime) }" in runner)
        assertTrue("private val turn = BackupTurn(openNow = { openNow() }, owns = { sets.owns(it) })" in backups)
        assertEquals(1, Regex("backups\\.openNow = \\{ lock\\.manager\\.vault \\}").findAll(host).count())
    }

    /** Before the lock manager has the vault, and so before a screen has it; and before the set lets go of the one that locks. */
    @Test
    fun aVaultThatOpensStopsTheRunFirstAndOneThatLocksIsLookedAtFirst() {
        host.substringAfter("override fun vaultReady(vault: UnlockedVaultV2) {").inOrder("backups.folderMakesWay()", "lock.unlocked(vault)")
        assertEquals(1, Regex("\\block\\.unlocked\\(").findAll(host).count(), "every vault comes in by vaultReady")
        assertTrue("fun folderMakesWay() = runner.vaultOpened()" in backups)
        backups.substringAfter("fun beforeLock(vault: UnlockedVaultV2) {").inOrder("turn.locking(vault)", "sets.sealAtLock(vault)", "worker {", "sets.locked(vault)", "runner.ifDue()")
        // Whose it is, is known only then.
        backups.substringAfter("fun afterUnlock(vault: UnlockedVaultV2) {").inOrder("sets.afterUnlock(vault)", "runner.ifDue()")
    }

    /** A stop reaches into a file and into every single step, so nothing goes on until the end of a large video. */
    @Test
    fun aStopReachesIntoAFile() {
        assertTrue("if (stop()) throw" in folder.substringAfter("private fun goOn()").substringBefore("}"))
        assertTrue("goOn()" in folder.substringAfter("private fun <T> guarded(").substringBefore("block()"))
        assertTrue("goOn()" in folder.substringAfter("private fun write(full: String").substringBefore("source.readFully("))
        folder.substringAfter("override fun rename(").inOrder("coordinated(", "goOn()", "move(", "syncFolder(")
        folder.substringAfter("override fun writeSynced(").inOrder("write(part, source)", "goOn()", "move(part, full)", "catch (e: Throwable)", "unlink(part)")
        assertTrue("interrupt = { writing?.interrupt() }" in backups)
    }

    /** `FolderSettingsLeftTest` shows what the rule does; here that the app asks it for every folder, iCloud Drive's too, before the folder is touched. */
    @Test
    fun aFolderIsTriedOnlyInAVaultThatMayHaveOne() {
        val made = host.substringAfter("override fun newAutoBackup(").substringBefore("AutoBackupModel(vault, backups.sets, backups.states, platform, worker, main)")
        assertTrue(Regex("override fun probe\\(.*?\\): Boolean =\\s+com\\.cairnlabs\\.core\\.backup\\.auto\\.mayTurnAFolderOn\\(vault, backups\\.sets\\.standing\\(vault\\), backups\\.states\\.readIfIntact\\(\\)\\) && toFolder\\.probe\\(folder\\)").containsMatchIn(made))
        assertEquals(1, Regex("[^\\w]AutoBackupModel\\(vault").findAll(host).count(), "one page model, and it asks")
    }

    /** It is known in memory only: no file, no page and no notice says that a copy waits. */
    @Test
    fun nothingSaysThatACopyWaits() {
        val turn = code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/backup/auto/BackupTurn.kt"))
        for (kept in listOf("VaultFileSystem", "states", "write", "UserDefaults", "\"")) assertTrue(kept !in turn, kept)
        val uses = root.resolve("shared/src").walk().filter { it.extension == "kt" && "Test" !in it.path && Regex("\\bBackupTurn\\(|\\bturn\\.(mayRun|locking)\\(").containsMatchIn(code(it)) }.map { it.name }.toSet()
        assertEquals(setOf("IosBackups.kt", "BackupTurn.kt"), uses)
    }
}

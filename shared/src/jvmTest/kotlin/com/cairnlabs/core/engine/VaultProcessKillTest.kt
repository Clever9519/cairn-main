package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.hostDirectorySync
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * docs/VAULT_FORMAT.md §9, with a real process: a child JVM performs an add or
 * a delete on real files and is stopped by `Runtime.halt` just before step N,
 * so no `finally`, no close and no shutdown hook runs, as when Android kills
 * the app. The parent then opens the vault from disk and checks it, for every
 * N. ([VaultCrashTest] covers more operations, in-process.)
 *
 * What this cannot show is a power cut: the OS still flushes its cache after
 * the process dies. Spec §9 accepts losing the last rename on power loss, and
 * the in-process tests already cover a rename that never happened.
 */
class VaultProcessKillTest {

    private val roots = mutableListOf<File>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun cleanUp() = roots.forEach { it.deleteRecursively() }

    private fun tempDir(): File = Files.createTempDirectory("vaultkill").toFile().also { roots += it }

    private fun killAtEveryStep(base: File, op: String, arg: String, check: (File, String) -> Unit) {
        val counted = tempDir().also { base.copyRecursively(it) }
        val counter = CrashingFileSystem(JavaVaultFileSystem(counted, hostDirectorySync))
        CrashChild.perform(counter, op, arg)
        val steps = counter.steps
        assertTrue(steps > 0)
        println("P4.2 process kill: $op takes $steps steps; killing before each")
        for (step in 1..steps) {
            val dir = tempDir().also { base.copyRecursively(it) }
            val exit = runChild(dir, op, step, arg)
            assertEquals(CrashChild.HALTED, exit, "the child died at step $step of $steps")
            check(dir, "$op killed before step $step of $steps")
        }
    }

    private fun runChild(dir: File, op: String, step: Int, arg: String): Int {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(
            java, "-cp", System.getProperty("java.class.path"),
            CrashChild::class.java.name, dir.path, op, step.toString(), arg,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(120, TimeUnit.SECONDS)) { "child timed out" }
        val exit = process.exitValue()
        check(exit == CrashChild.HALTED || exit == 0) { "child failed ($exit): $output" }
        return exit
    }

    @Test
    fun processKilledDuringAdd() {
        val base = tempDir()
        val existing = content(1_000, seed = 3)
        val existingItem = TestVaults.create(JavaVaultFileSystem(base, hostDirectorySync)).use { it.addItem(photo(), source(existing), null) }
        val outcomes = mutableSetOf<Int>()
        killAtEveryStep(base, "add", "-") { dir, where ->
            val fs = JavaVaultFileSystem(dir, hostDirectorySync)
            val names = fs.list("vault/files").map { it.removeSuffix(".blob") }
            val expected = names.associateWith { if (it == existingItem.id.toHex()) existing else CrashChild.addContent }
            val thumbs = (names - existingItem.id.toHex()).associateWith { CrashChild.addThumbnail }
            outcomes += CrashChecks.recoverAndCheck(fs, expected, thumbs, where).size
        }
        assertEquals(setOf(1, 2), outcomes)
    }

    @Test
    fun processKilledDuringDelete() {
        val base = tempDir()
        val bytes = content(70_000)
        val item = TestVaults.create(JavaVaultFileSystem(base, hostDirectorySync)).use { it.addItem(photo(), source(bytes), content(500)) }
        val outcomes = mutableSetOf<Int>()
        killAtEveryStep(base, "delete", item.id.toHex()) { dir, where ->
            outcomes += CrashChecks.recoverAndCheck(
                JavaVaultFileSystem(dir, hostDirectorySync),
                mapOf(item.id.toHex() to bytes),
                mapOf(item.id.toHex() to content(500)),
                where,
            ).size
        }
        assertEquals(setOf(0, 1), outcomes)
    }
    @Test
    fun processKilledDuringRestore() {
        val original = tempDir()
        val bytes = content(70_000)
        val thumb = content(800, seed = 6)
        val backupFile = File(tempDir(), "b.vault")
        val item = TestVaults.create(JavaVaultFileSystem(original, hostDirectorySync)).use { vault ->
            val item = vault.addItem(photo(), source(bytes), thumb)
            com.cairnlabs.core.io.StreamSink(java.io.FileOutputStream(backupFile)).use { vault.exportBackup(it, createdAt = 0); it.sync() }
            item
        }
        val empty = tempDir()
        val outcomes = mutableSetOf<Boolean>()
        killAtEveryStep(empty, "restore", backupFile.path) { dir, where ->
            val fs = JavaVaultFileSystem(dir, hostDirectorySync)
            VaultStore(fs).launchSweep()
            val exists = VaultStore(fs).exists()
            outcomes += exists
            if (exists) {
                CrashChecks.recoverAndCheck(
                    fs, mapOf(item.id.toHex() to bytes), mapOf(item.id.toHex() to thumb), where,
                    open = { VaultStore(it).openWithPattern(CrashChild.restorePattern, CrashChild.restorePhone) },
                )
            } else {
                assertTrue(!fs.exists("vault.new"), "$where: nothing half-made after the sweep")
            }
        }
        // The rename into place is followed only by the sync of filesDir
        // (spec §9), so a kill before that last step leaves a whole vault and
        // a kill before any earlier step leaves none. An unkilled run must
        // leave a whole one.
        assertEquals(setOf(false, true), outcomes)
        val dir = tempDir()
        assertEquals(0, runChild(dir, "restore", Int.MAX_VALUE, backupFile.path))
        CrashChecks.recoverAndCheck(
            JavaVaultFileSystem(dir, hostDirectorySync), mapOf(item.id.toHex() to bytes), mapOf(item.id.toHex() to thumb), "no kill",
            open = { VaultStore(it).openWithPattern(CrashChild.restorePattern, CrashChild.restorePhone) },
        )
    }
}


/** The child process for [VaultProcessKillTest]. */
object CrashChild {
    const val HALTED = 77

    val addContent: ByteArray get() = content(140_000)
    val addThumbnail: ByteArray get() = content(2_000, seed = 5)

    val restorePattern = byteArrayOf(4, 5, 6, 7)
    internal val restorePhone = FakeHardwareSecret(ByteArray(32) { 60 })

    fun perform(fs: com.cairnlabs.core.io.VaultFileSystem, op: String, arg: String) {
        if (op == "restore") {
            com.cairnlabs.core.io.ChannelSource(java.io.FileInputStream(arg).channel).use { backup ->
                TestVaults.phrase().use { phrase ->
                    VaultStore(fs).restoreFromBackup(backup, phrase, restorePattern, restorePhone, TestVaults.PARAMETERS).vault.close()
                }
            }
            return
        }
        TestVaults.open(fs).use { vault ->
            when (op) {
                "add" -> vault.addItem(photo(), source(addContent), addThumbnail)
                "delete" -> vault.deleteItem(ObjectId.of(hexToBytes(arg)))
                else -> error("unknown op $op")
            }
        }
    }

    private fun hexToBytes(hex: String) = ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    @JvmStatic
    fun main(args: Array<String>) {
        val (dir, op, step, arg) = args
        VaultCrypto.initialize()
        val fs = CrashingFileSystem(JavaVaultFileSystem(File(dir), hostDirectorySync), step.toInt()) {
            Runtime.getRuntime().halt(HALTED)
            error("unreachable")
        }
        perform(fs, op, arg)
    }
}

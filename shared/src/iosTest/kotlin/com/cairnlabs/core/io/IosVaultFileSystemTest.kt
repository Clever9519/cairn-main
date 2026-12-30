package com.cairnlabs.core.io

import com.cairnlabs.core.format.IosClock
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The same contract as Android's, on the iPhone's own file calls. The simulator does not enforce file protection. */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
internal class IosVaultFileSystemTest : VaultFileSystemContract() {

    private val roots = mutableListOf<String>()

    override fun newFileSystem(): VaultFileSystem = make()

    private fun make(): IosVaultFileSystem {
        val root = NSTemporaryDirectory().trimEnd('/') + "/vaultfs-" + NSUUID().UUIDString
        roots += root
        return IosVaultFileSystem(root)
    }

    override fun modifiedTimeOf(fs: VaultFileSystem, path: String): Long? {
        val found = NSFileManager.defaultManager.attributesOfItemAtPath("${roots.last()}/$path", null)
        return (found?.get(NSFileModificationDate) as? NSDate)?.let { (it.timeIntervalSince1970 * 1000).toLong() }
    }

    @AfterTest
    fun cleanUp() {
        for (root in roots) NSFileManager.defaultManager.removeItemAtPath(root, null)
    }

    @Test
    fun refusesPathsThatEscapeTheRoot() {
        val fs = make()
        for (bad in listOf("../x", "/abs", "a/../b", "a//b", "", "a/./b")) {
            assertFailsWith<IllegalArgumentException>(bad) { fs.exists(bad) }
        }
    }

    @Test
    fun emptyFilesWorkAndReplacedFilesKeepTheBackupMark() {
        val fs = make()
        fs.createDirectories("vault/tmp")
        fs.writeDurably("vault/tmp/f", byteArrayOf())
        assertContentEquals(byteArrayOf(), fs.readBytes("vault/tmp/f"))
        fs.writeDurably("vault/f", byteArrayOf(1))
        fs.rename("vault/tmp/f", "vault/f")
        for (path in listOf("vault", "vault/tmp", "vault/f")) assertTrue(fs.isKeptOutOfSystemBackup(path), path)
        assertTrue(fs.keepOutOfSystemBackup())
    }

    @Test
    fun theClockRunsForward() {
        val first = IosClock.sinceBootMs()
        assertTrue(first > 0)
        assertTrue(IosClock.sinceBootMs() >= first)
        assertTrue(IosClock.asleepMs() >= 0)
    }
}

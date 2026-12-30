package com.cairnlabs.core.io

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.AfterTest

/**
 * The [VaultFileSystemContract] on real app-private storage (ext4 or f2fs), so
 * fsync, atomic rename and mtime setting are proven on a phone and not only
 * on the desktop's filesystem.
 */
internal class AndroidFileSystemContractTest : VaultFileSystemContract() {

    private val base = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "fs-contract")
    private var counter = 0

    override fun newFileSystem(): VaultFileSystem {
        val root = File(base, "run${counter++}")
        root.deleteRecursively()
        root.mkdirs()
        return JavaVaultFileSystem(root, OsDirectorySync)
    }

    override fun modifiedTimeOf(fs: VaultFileSystem, path: String): Long? =
        File(base, "run${counter - 1}/$path").takeIf { it.exists() }?.lastModified()

    @AfterTest
    fun cleanUp() {
        base.deleteRecursively()
    }
}

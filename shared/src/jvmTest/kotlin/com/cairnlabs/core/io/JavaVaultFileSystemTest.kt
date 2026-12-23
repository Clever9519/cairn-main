package com.cairnlabs.core.io

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

internal class JavaVaultFileSystemTest : VaultFileSystemContract() {

    private val roots = mutableListOf<File>()

    override fun newFileSystem(): VaultFileSystem {
        val root = Files.createTempDirectory("vaultfs").toFile()
        roots += root
        return JavaVaultFileSystem(root, hostDirectorySync)
    }

    override fun modifiedTimeOf(fs: VaultFileSystem, path: String): Long? =
        File(roots.last(), path).takeIf { it.exists() }?.lastModified()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    @Test
    fun refusesPathsThatEscapeTheRoot() {
        val fs = newFileSystem()
        for (bad in listOf("../x", "/abs", "a/../b", "a//b", "", "a/./b")) {
            assertFailsWith<IllegalArgumentException>(bad) { fs.exists(bad) }
        }
    }
}

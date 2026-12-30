package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** P14.7a: which engine opens a folder is told by its file names, not a header byte. */
class VaultFolderTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun anEmptyDiskHasNoVault() = assertEquals(VaultFolder.NONE, VaultFolder.detect(MemoryFileSystem()))

    @Test
    fun aV1VaultIsV1() {
        val fs = MemoryFileSystem().also { TestVaults.create(it).close() }
        assertEquals(VaultFolder.V1, VaultFolder.detect(fs))
    }

    @Test
    fun aV2VaultIsV2EvenWithItsHeaderDamaged() {
        val fs = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs))
        fs.overwriteDurably("vault/vault.hdr", 0, ByteArray(64))
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs))
    }

    @Test
    fun anotherFolderCanBeAsked() {
        val fs = MemoryFileSystem().also { TestVaultsV2.create(it).close() }
        fs.rename("vault", VaultEraser.UPGRADE)
        assertEquals(VaultFolder.NONE, VaultFolder.detect(fs))
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs, VaultEraser.UPGRADE))
    }
}

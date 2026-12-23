package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** P16.5: renaming a file in the vault. */
class FileItemsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val bytes = TestVaults.content(70_000)

    private fun file(name: String) = NewItem(
        ManifestItem.MEDIA_FILE, "application/pdf", createdAt = 1_600_000_000_000, addedAt = 1_700_000_000_000, originalName = name,
    )

    @Test
    fun renameChangesOnlyTheName() {
        TestVaults.create(MemoryFileSystem()).use { vault ->
            val item = vault.addItem(file("old.pdf"), TestVaults.source(bytes), null)
            val before = vault.manifest.generation
            vault.renameItem(item.id, "new.pdf")
            val after = vault.manifest.items.single()
            assertEquals("new.pdf", after.originalName)
            assertEquals(item.plaintextSize, after.plaintextSize)
            assertEquals(item.copy(originalName = "new.pdf"), after)
            assertEquals(before + 1, vault.manifest.generation)
            assertContentEquals(bytes, TestVaults.readAll(vault, after))
        }
    }

    @Test
    fun renameAnUnknownItemThrows() {
        TestVaults.create(MemoryFileSystem()).use { vault ->
            assertFailsWith<ItemNotFoundException> { vault.renameItem(ObjectId.random(), "x.pdf") }
        }
    }

    @Test
    fun aRenameSurvivesReopening() {
        val fs = MemoryFileSystem()
        val id = TestVaults.create(fs).use { vault ->
            val item = vault.addItem(file("old.pdf"), TestVaults.source(bytes), null)
            vault.renameItem(item.id, "Passport scan.pdf")
            item.id
        }
        TestVaults.open(fs).use { vault ->
            assertEquals("Passport scan.pdf", vault.manifest.items.single { it.id == id }.originalName)
        }
    }
}

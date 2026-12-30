package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 4's done-when (docs/ROADMAP.md): add, read, list and delete 500
 * items. In memory so `./gradlew check` stays fast; `Vault500DeviceTest` does
 * the same on a phone's real storage and times it. Killing the process
 * mid-write is `VaultProcessKillTest`'s.
 */
class Vault500Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun fiveHundredItemsAddReadListAndDelete() {
        val fs = MemoryFileSystem()
        val random = Random(500)
        val contents = HashMap<ObjectId, ByteArray>()
        val thumbs = HashMap<ObjectId, ByteArray>()

        TestVaults.create(fs).use { vault ->
            repeat(500) { i ->
                val bytes = content(random.nextInt(0, 3_000), seed = i)
                val thumb = if (i % 2 == 0) content(200, seed = i + 1) else null
                val item = vault.addItem(photo(addedAt = 1_700_000_000_000 + i), source(bytes), thumb)
                contents[item.id] = bytes
                thumb?.let { thumbs[item.id] = it }
                if (i == 249) {
                    assertEquals(250, vault.manifest.items.size)
                }
            }
            assertEquals(500, vault.manifest.items.size)
            assertEquals(501, vault.manifest.generation, "one commit per add")
        }

        // List and read, after a reopen.
        TestVaults.open(fs).use { vault ->
            val items = vault.manifest.items
            assertEquals(contents.keys, items.map { it.id }.toSet())
            assertEquals(items.map { it.addedAt }.sorted(), items.map { it.addedAt }, "kept in the order added")
            for (item in items) {
                assertContentEquals(contents.getValue(item.id), TestVaults.readAll(vault, item))
                val want = thumbs[item.id]
                if (want == null) assertNull(vault.readThumbnail(item.id)) else assertContentEquals(want, vault.readThumbnail(item.id))
            }
            assertEquals(500, fs.list("vault/files").size)
            assertEquals(250, fs.list("vault/thumbs").size)
        }

        // Delete every one, in a random order, reopening halfway.
        val order = contents.keys.shuffled(random)
        TestVaults.open(fs).use { vault -> order.take(250).forEach { vault.deleteItem(it) } }
        TestVaults.open(fs).use { vault ->
            assertEquals(250, vault.manifest.items.size)
            for (item in vault.manifest.items) assertContentEquals(contents.getValue(item.id), TestVaults.readAll(vault, item))
            order.drop(250).forEach { vault.deleteItem(it) }
        }
        TestVaults.open(fs).use { vault ->
            assertTrue(vault.manifest.items.isEmpty())
            assertEquals(0, vault.sweepOrphans(), "nothing was left behind")
        }
        assertTrue(fs.list("vault/files").isEmpty())
        assertTrue(fs.list("vault/thumbs").isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())
    }
}

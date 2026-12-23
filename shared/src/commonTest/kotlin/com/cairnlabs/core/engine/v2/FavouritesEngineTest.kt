package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P16.3a: the batch favourite call, and a favourite and a note through Recently deleted. */
class FavouritesEngineTest {

    private val now = 1_800_000_000_000L

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun add(v: UnlockedVaultV2, seed: Int) = v.addItem(photo(), source(content(60, seed)), null)
    private fun item(v: UnlockedVaultV2, i: ItemV2) = v.manifest.items.single { it.id == i.id }

    @Test
    fun batchSetsAllInOneCommit() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1); val b = add(v, 2); val c = add(v, 3)
            val gen = v.manifest.generation
            v.setFavourite(listOf(a.id, b.id), true)
            assertEquals(gen + 1, v.manifest.generation)
            assertTrue(v.items.filter { it.id in setOf(a.id, b.id) }.all { it.favourite })
            assertFalse(item(v, c).favourite)
        }
    }

    @Test
    fun batchClears() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            v.setFavourite(listOf(a.id), true)
            v.setFavourite(listOf(a.id), false)
            assertFalse(item(v, a).favourite)
        }
    }

    @Test
    fun unknownIdCommitsNothing() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            val gen = v.manifest.generation
            assertFailsWith<ItemNotFoundException> { v.setFavourite(listOf(a.id, ObjectId.random()), true) }
            assertEquals(gen, v.manifest.generation)
            assertFalse(item(v, a).favourite)
        }
    }

    @Test
    fun favouriteAndNoteSurviveRecentlyDeletedAndRestore() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = add(v, 1)
            v.setFavourite(listOf(a.id), true)
            v.setCaption(a.id, "pier")
            v.moveToRecentlyDeleted(listOf(a.id), now)
            v.restore(listOf(a.id))
            assertTrue(item(v, a).favourite)
            assertEquals("pier", item(v, a).caption)
        }
    }
}

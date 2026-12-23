package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P14.7a: the grid's and the viewer's caches on a v2 vault (v1's P4.4, P6.3). */
class ThumbnailsV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun aPlaceholderHasNoEntryAndAPictureDoes() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val withPicture = v.addItem(photo(), source(content(5_000)), content(3_000, 2))
            val placeholder = v.addItem(TestVaultsV2.note(), source(content(100)), null)
            val cache = v.thumbnailBytes()
            assertContentEquals(content(3_000, 2), cache.use(withPicture.id) { it.copyOf() })
            assertNull(cache.use(placeholder.id) { it })
            assertEquals(1, cache.count)
        }
    }

    @Test
    fun lockingWipesEveryCachedValue() {
        val v = TestVaultsV2.create(MemoryFileSystem())
        val item = v.addItem(photo(), source(content(5_000)), content(3_000, 2))
        val cache = v.thumbnailBytes()
        var held: ByteArray? = null
        cache.use(item.id) { held = it }
        v.lock()
        assertTrue(held!!.all { it == 0.toByte() }, "the cached bytes were wiped")
        assertFailsWith<VaultLockedException> { cache.use(item.id) { it } }
        assertFailsWith<VaultLockedException> { v.thumbnailBytes() }
    }

    @Test
    fun deletingOrReplacingAnItemDropsItsEntry() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = v.addItem(photo(), source(content(5_000)), content(3_000, 2))
            val b = v.addItem(photo(), source(content(5_000)), content(3_000, 3))
            val cache = v.thumbnailBytes()
            cache.use(a.id) {}
            cache.use(b.id) {}
            v.deleteForGood(a.id)
            v.setThumbnail(b.id, content(2_000, 4))
            assertEquals(0, cache.count)
            assertContentEquals(content(2_000, 4), cache.use(b.id) { it.copyOf() })
        }
    }

    @Test
    fun decodedItemsLoadWholeItems() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val item = v.addItem(photo(), source(content(40_000, 6)), null)
            val decoded = v.decodedItems<ByteArray>(1_000_000, { it.size.toLong() }, VaultCrypto::wipe) { vault, entry -> TestVaultsV2.readAll(vault, entry) }
            assertContentEquals(content(40_000, 6), decoded.use(item.id) { it.copyOf() })
        }
    }
}

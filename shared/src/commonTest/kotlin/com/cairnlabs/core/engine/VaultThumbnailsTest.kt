package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * P4.4: the vault's thumbnail caches, wiped on lock. Tests break the "do not
 * keep the value" rule on purpose, to look at the array after the wipe.
 */
class VaultThumbnailsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val fs = MemoryFileSystem()

    private fun vaultWith(vararg thumbs: ByteArray?): Pair<UnlockedVault, List<ManifestItem>> {
        val vault = TestVaults.create(fs)
        val items = thumbs.mapIndexed { i, thumb -> vault.addItem(photo(addedAt = 1_700_000_000_000 + i), source(content(100, seed = i)), thumb) }
        return vault to items
    }

    private fun thumbPath(item: ManifestItem) = "vault/thumbs/${item.thumbId!!.toHex()}.thumb"

    private fun ByteArray.isZero() = all { it == 0.toByte() }

    @Test
    fun aMissDecryptsAndAHitDoesNotTouchTheDisk() {
        val thumb = content(5_000, seed = 9)
        val (vault, items) = vaultWith(thumb)
        vault.thumbnailBytes().use { cache ->
            assertContentEquals(thumb, cache.use(items[0].id) { it.copyOf() })
            assertEquals(1, cache.count)
            assertEquals(5_000, cache.sizeBytes)

            fs.delete(thumbPath(items[0])) // behind the vault's back: only a hit can still succeed
            assertContentEquals(thumb, cache.use(items[0].id) { it.copyOf() })
        }
        vault.lock()
    }

    @Test
    fun anItemWithNoThumbnailGivesNullAndCachesNothing() {
        val (vault, items) = vaultWith(null)
        val cache = vault.thumbnailBytes()
        var ran = false
        assertNull(cache.use(items[0].id) { ran = true })
        assertFalse(ran)
        assertEquals(0, cache.count)
        vault.lock()
    }

    @Test
    fun anUnknownItemIsNotFound() {
        val (vault, _) = vaultWith()
        val cache = vault.thumbnailBytes()
        assertFailsWith<ItemNotFoundException> { cache.use(ObjectId.of(ByteArray(16) { 3 })) { } }
        vault.lock()
    }

    @Test
    fun lockWipesEveryCachedThumbnailInEveryCache() {
        val (vault, items) = vaultWith(content(3_000, seed = 1), content(4_000, seed = 2))
        val first = vault.thumbnailBytes()
        val second = vault.thumbnailBytes()
        val kept = mutableListOf<ByteArray>()
        for (item in items) {
            first.use(item.id) { kept += it }
            second.use(item.id) { kept += it }
        }
        assertTrue(kept.none { it.isZero() })

        vault.lock()

        assertTrue(kept.all { it.isZero() }, "every cached array is zeros after lock()")
        assertEquals(0, first.count)
        assertEquals(0, second.sizeBytes)
        assertFailsWith<VaultLockedException> { first.use(items[0].id) { } }
        assertFailsWith<VaultLockedException> { vault.thumbnailBytes() }
        first.close() // harmless after lock
    }

    @Test
    fun lockFromInsideABlockWipesAfterTheBlock() {
        val (vault, items) = vaultWith(content(2_000))
        val cache = vault.thumbnailBytes()
        var kept: ByteArray? = null
        cache.use(items[0].id) { bytes ->
            kept = bytes
            vault.lock() // must not deadlock
            assertFalse(bytes.isZero(), "not wiped under its reader")
        }
        assertTrue(kept!!.isZero())
    }

    @Test
    fun deleteWipesThatItemsEntryOnly() {
        val (vault, items) = vaultWith(content(2_000, seed = 1), content(2_000, seed = 2))
        val cache = vault.thumbnailBytes()
        val deleted = cache.use(items[0].id) { it }!!
        val other = cache.use(items[1].id) { it }!!

        vault.deleteItem(items[0].id)

        assertTrue(deleted.isZero())
        assertFalse(other.isZero())
        assertEquals(1, cache.count)
        assertFailsWith<ItemNotFoundException> { cache.use(items[0].id) { } }
        vault.lock()
    }

    @Test
    fun decodedValuesAreCachedAndTheDecryptedBytesWipedAtOnce() {
        val thumb = content(1_000, seed = 4)
        val (vault, items) = vaultWith(thumb)
        val decrypted = mutableListOf<ByteArray>()
        val wiped = mutableListOf<IntArray>()
        val cache = vault.thumbnails(
            maxBytes = 1L shl 20,
            sizeOf = { it.size * 4L },
            wipe = { it.fill(0); wiped += it },
            decode = { bytes -> decrypted += bytes; IntArray(bytes.size) { i -> bytes[i].toInt() } },
        )
        val pixels = cache.use(items[0].id) { it }!!
        assertSame(pixels, cache.use(items[0].id) { it })

        assertEquals(1, decrypted.size, "decoded once")
        assertTrue(decrypted[0].isZero(), "the decrypted bytes are wiped once decoded")
        assertEquals(thumb.map { it.toInt() }, pixels.toList())
        assertEquals(4_000, cache.sizeBytes)

        vault.lock()
        assertEquals(listOf(pixels), wiped)
        assertTrue(pixels.all { it == 0 })
    }

    @Test
    fun aFailingDecodeWipesTheBytesAndCachesNothing() {
        val (vault, items) = vaultWith(content(1_000))
        val seen = mutableListOf<ByteArray>()
        val cache = vault.thumbnails<String>(1L shl 20, { 1L }, { }) { bytes -> seen += bytes; error("not an image") }
        assertFailsWith<IllegalStateException> { cache.use(items[0].id) { } }
        assertTrue(seen.single().isZero())
        assertEquals(0, cache.count)
        vault.lock()
    }

    @Test
    fun aDamagedThumbnailFailsAndCachesNothing() {
        val (vault, items) = vaultWith(content(1_000))
        val path = thumbPath(items[0])
        fs.overwriteDurably(path, fs.size(path) - 1, byteArrayOf((fs.readBytes(path).last() + 1).toByte()))
        val cache = vault.thumbnailBytes()
        assertFails { cache.use(items[0].id) { } }
        assertFails { cache.use(items[0].id) { } }
        assertEquals(0, cache.count)
        vault.lock()
    }

    @Test
    fun readingThumbnailsWritesNothing() {
        val (vault, items) = vaultWith(content(1_000, seed = 1), content(1_000, seed = 2), null)
        val before = fs.allFiles().associateWith { fs.readBytes(it).toList() to fs.modifiedTime(it) }
        vault.thumbnailBytes(maxBytes = 1_500).use { cache ->
            repeat(3) { for (item in items) cache.use(item.id) { } } // with evictions
            cache.clear()
            for (item in items) cache.use(item.id) { }
        }
        val after = fs.allFiles().associateWith { fs.readBytes(it).toList() to fs.modifiedTime(it) }
        assertEquals(before, after)
        vault.lock()
    }

    @Test
    fun closingOneCacheWipesItAndLeavesTheVaultAndOtherCachesAlone() {
        val (vault, items) = vaultWith(content(1_000))
        val closing = vault.thumbnailBytes()
        val staying = vault.thumbnailBytes()
        val gone = closing.use(items[0].id) { it }!!
        val kept = staying.use(items[0].id) { it }!!

        closing.close()

        assertTrue(gone.isZero())
        assertFalse(kept.isZero())
        assertFalse(vault.isLocked)
        assertFailsWith<IllegalStateException> { closing.use(items[0].id) { } }
        vault.lock()
        assertTrue(kept.isZero())
    }

    @Test
    fun theDefaultBudgetHoldsAtLeast256FullSizeThumbnails() {
        assertEquals(256L * 64 * 1024, UnlockedVault.DEFAULT_THUMBNAIL_CACHE_BYTES)
        val (vault, _) = vaultWith()
        assertEquals(UnlockedVault.DEFAULT_THUMBNAIL_CACHE_BYTES, vault.thumbnailBytes().maxBytes)
        vault.lock()
    }

    // ---- leaseIfCached (P22 B2) -----------------------------------------------------

    @Test
    fun onlyAThumbnailAlreadyDecryptedIsLeasedAtOnce() {
        val (vault, items) = vaultWith(content(2_000))
        val cache = vault.thumbnailBytes()
        assertNull(cache.leaseIfCached(items[0].id), "a miss decrypts nothing")
        assertEquals(0, cache.count)
        val bytes = cache.use(items[0].id) { it }!!
        fs.delete(thumbPath(items[0])) // only the cache can answer now
        cache.leaseIfCached(items[0].id)!!.use { assertSame(bytes, it.value) }
        vault.lock()
    }

    @Test
    fun lockWipesACachedLeaseAtOnceAndNothingIsLeasedAfter() {
        val (vault, items) = vaultWith(content(2_000))
        var wipes = 0
        val cache = vault.thumbnails(1L shl 20, { it.size.toLong() }, { it.fill(0); wipes++ }) { it.copyOf() }
        cache.use(items[0].id) { }
        val lease = cache.leaseIfCached(items[0].id)!!
        assertFalse(lease.value.isZero())
        vault.lock()
        assertTrue(lease.value.isZero(), "wiped while still leased")
        assertNull(cache.leaseIfCached(items[0].id), "locked")
        lease.close()
        assertEquals(1, wipes)
    }
}

package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P22 B2: one thumbnail cache for each open vault, with real vaults and their real caches. */
class KeptThumbnailsTest {

    /** What `AndroidThumbnailSource` is, over the decrypted bytes: no decoder here. */
    private class BytesSource(vault: UnlockedVaultV2) : ThumbnailSource<ByteArray> {
        private val cache = vault.thumbnailBytes()
        var closes = 0
        override fun lease(id: ObjectId): ThumbnailLease<ByteArray>? = cache.lease(id)
        override fun leaseIfCached(id: ObjectId): ThumbnailLease<ByteArray>? = cache.leaseIfCached(id)
        override fun clear() = cache.clear()
        override fun close() {
            closes++
            cache.close()
        }
    }

    private val made = mutableListOf<BytesSource>()
    private val kept = KeptThumbnails<UnlockedVaultV2, ByteArray> { vault -> BytesSource(vault).also { made += it } }
    private val vaults = mutableListOf<UnlockedVaultV2>()
    private val thumb = AppVaults.content(300, seed = 3)

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun tearDown() = vaults.forEach { it.close() }

    private fun vaultWithOne(): Pair<UnlockedVaultV2, ItemV2> {
        val vault = AppVaults.create(MemoryFileSystem()).also { vaults += it }
        val item = vault.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = 1, width = 10, height = 10),
            AppVaults.source(AppVaults.content(500, 1)),
            thumb,
        )
        return vault to item
    }

    private fun gallery(vault: UnlockedVaultV2) =
        GalleryModel(vault, kept.borrow(vault), { it() }, { it() }, { _, _ -> false }, HashSet(), now = { 1L })

    /** Loads [id] the way a tile does, and gives the lease straight back. */
    private fun show(model: GalleryModel<ByteArray>, id: ObjectId) {
        var got: ThumbnailLease<ByteArray>? = null
        model.requestThumbnail(id) { got = it }
        assertNotNull(got).close()
    }

    @Test
    fun aGalleryBuiltAgainFindsTheThumbnailsStillThere() {
        val (vault, item) = vaultWithOne()
        val first = gallery(vault)
        assertNull(first.cachedThumbnail(item.id), "nothing yet")
        show(first, item.id)
        first.dispose() // a Vault page opened
        assertNull(first.cachedThumbnail(item.id), "a disposed gallery gives nothing out")

        val second = gallery(vault)
        second.cachedThumbnail(item.id).let { lease ->
            assertContentEquals(thumb, assertNotNull(lease).value)
            lease.close()
        }
        assertEquals(1, made.size, "one source for the vault")
        assertEquals(0, made.single().closes)
    }

    @Test
    fun aLockWipesThemAndForgettingDropsTheSource() {
        val (vault, item) = vaultWithOne()
        val model = gallery(vault)
        show(model, item.id)
        val held = assertNotNull(model.cachedThumbnail(item.id))
        vault.lock()
        kept.forget() // what the host's lock listener does
        assertTrue(held.value.all { it == 0.toByte() }, "wiped by the lock")
        assertNull(model.cachedThumbnail(item.id))
        assertNull(made.single().leaseIfCached(item.id))
        held.close()
    }

    @Test
    fun anotherVaultNeverSeesTheFirstOnes() {
        val (first, item) = vaultWithOne()
        show(gallery(first), item.id)
        val (decoy, _) = vaultWithOne()
        val model = gallery(decoy) // even with no forget in between
        assertEquals(2, made.size)
        assertEquals(1, made[0].closes, "the first vault's cache is closed, so wiped")
        assertNull(made[0].leaseIfCached(item.id))
        assertNull(model.cachedThumbnail(item.id))
    }

    @Test
    fun afterAForgetEvenTheSameVaultGetsANewSource() {
        val (vault, _) = vaultWithOne()
        kept.borrow(vault)
        kept.forget()
        kept.borrow(vault)
        assertEquals(2, made.size)
    }

    @Test
    fun memoryPressureReachesTheCacheWithNoGallery() {
        val (vault, item) = vaultWithOne()
        val model = gallery(vault)
        show(model, item.id)
        model.dispose()
        kept.trim()
        assertNull(made.single().leaseIfCached(item.id))
        kept.forget()
        kept.trim() // nothing to reach: harmless
    }

    @Test
    fun recentlyDeletedGivesCachedOnesUntilItIsGoneOrTheVaultLocks() {
        val (vault, item) = vaultWithOne()
        fun model() = RecentlyDeletedModel(vault, BytesSource(vault), { it() }, { it() }, now = { 1L })
        vault.moveToRecentlyDeleted(listOf(item.id), 1L)
        val gone = model()
        assertNull(gone.cachedThumbnail(item.id))
        gone.requestThumbnail(item.id) { it?.close() }
        assertNotNull(gone.cachedThumbnail(item.id)).close()
        gone.dispose()
        assertNull(gone.cachedThumbnail(item.id))

        val locked = model()
        locked.requestThumbnail(item.id) { it?.close() }
        vault.lock()
        assertNull(locked.cachedThumbnail(item.id))
    }
}

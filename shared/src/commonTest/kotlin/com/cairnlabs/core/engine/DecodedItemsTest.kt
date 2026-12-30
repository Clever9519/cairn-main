package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** P6.3: the viewer's decoded photos follow the thumbnail cache's rules. */
class DecodedItemsTest {

    private lateinit var vault: UnlockedVault
    private val wiped = mutableListOf<ByteArray>()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = TestVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** "Decodes" an item by decrypting it whole: the value is the plaintext itself. */
    private fun cache(maxBytes: Long = 0) = vault.decodedItems(
        maxBytes = maxBytes,
        sizeOf = { it.size.toLong() },
        wipe = { wiped += it; VaultCrypto.wipe(it) },
        load = { v, item ->
            v.openItem(item.id).use { opened ->
                val out = ByteArray(opened.reader.plaintextLength.toInt())
                var at = 0
                opened.reader.readAll(ByteSink { b, o, n -> b.copyInto(out, at, o, o + n); at += n })
                out
            }
        },
    )

    @Test
    fun aLeasedPhotoIsTheItemsContentAndItIsWipedWhenTheLeaseCloses() {
        val content = TestVaults.content(150_000)
        val item = vault.addItem(TestVaults.photo(), TestVaults.source(content), null)
        val photos = cache()
        val lease = photos.lease(item.id)!!
        assertContentEquals(content, lease.value)
        lease.close()
        assertEquals(1, wiped.size, "nothing is kept once the viewer lets go (maxBytes 0)")
        assertTrue(wiped[0].all { it == 0.toByte() })
    }

    @Test
    fun lockingWipesEveryLeasedPhotoAtOnce() {
        val a = vault.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(70_000, 1)), null)
        val b = vault.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(70_000, 2)), null)
        val photos = cache()
        val la = photos.lease(a.id)!!
        val lb = photos.lease(b.id)!!
        vault.lock()
        assertEquals(2, wiped.size, "both wiped without waiting for the leases")
        assertTrue(la.value.all { it == 0.toByte() } && lb.value.all { it == 0.toByte() })
        la.close()
        lb.close()
        assertEquals(2, wiped.size, "closing afterwards does not wipe twice")
    }

    @Test
    fun deletingAnItemDropsItsDecodedPhoto() {
        val item = vault.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(10_000)), null)
        val photos = cache(maxBytes = 1_000_000)
        photos.lease(item.id)!!.close()
        assertEquals(1, photos.count, "kept while it fits")
        vault.deleteItem(item.id)
        assertEquals(0, photos.count)
        assertEquals(1, wiped.size)
    }

    @Test
    fun anItemThatIsNotThereThrows() {
        val photos = cache()
        val item = vault.addItem(TestVaults.photo(), TestVaults.source(ByteArray(10)), null)
        vault.deleteItem(item.id)
        assertFailsWith<ItemNotFoundException> { photos.lease(item.id) }
    }

    @Test
    fun noCacheCanBeMadeOnceLocked() {
        vault.lock()
        assertFailsWith<VaultLockedException> { cache() }
    }
}

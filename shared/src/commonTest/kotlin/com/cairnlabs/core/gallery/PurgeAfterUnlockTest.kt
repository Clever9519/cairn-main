package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P16.2e: the 30-day purge runs once the gallery is on screen (and when the
 * Recently deleted screen opens), never inside the unlock, and never while a
 * duress erase is due.
 */
class PurgeAfterUnlockTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L
    private val duressPin = "1111".encodeToByteArray()
    private val decoyPin = "3333".encodeToByteArray()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun photo(v: UnlockedVaultV2, seed: Int) =
        v.addItem(TestVaultsV2.photo(addedAt = seed.toLong()), TestVaultsV2.source(TestVaultsV2.content(60, seed)), null)

    private val noThumbnails = object : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    private fun gallery(v: UnlockedVaultV2) = GalleryModel(v, noThumbnails, { it() }, { it() }, { _, _ -> false }, now = { now })

    @Test
    fun theGalleryStartingPurgesWhatIsOlderThanThirtyDaysAndNothingElse() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val old = photo(v, 1)
            val recent = photo(v, 2)
            val live = photo(v, 3)
            v.moveToRecentlyDeleted(listOf(old.id), now - 31 * day)
            v.moveToRecentlyDeleted(listOf(recent.id), now - 29 * day)
            val m = gallery(v)
            assertEquals(listOf(live.id), m.items.map { it.id })
            m.purgeExpired()
            assertEquals(listOf(recent.id), v.recentlyDeleted.map { it.id }, "31 days is gone, 29 days stays")
            assertEquals(listOf(live.id), v.items.map { it.id })
        }
    }

    @Test
    fun theRecentlyDeletedScreenOpeningPurgesAndShowsTheRest() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val old = photo(v, 1)
            val recent = photo(v, 2)
            v.moveToRecentlyDeleted(listOf(old.id), now - 31 * day)
            v.moveToRecentlyDeleted(listOf(recent.id), now - 2 * day)
            val m = RecentlyDeletedModel(v, noThumbnails, { it() }, { it() }, now = { now })
            assertEquals(2, m.items.size)
            m.start()
            assertEquals(listOf(recent.id), m.items.map { it.id })
            assertEquals(1, v.manifest.items.size)
        }
    }

    @Test
    fun nothingIsPurgedWhileADuressEraseIsDue() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, TestVaultsV2.hardware) }
            v.setDuressSecret(duressPin, TestVaultsV2.hardware)
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            val old = photo(v, 1)
            v.moveToRecentlyDeleted(listOf(old.id), now - 31 * day)
        }
        TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.duressEraseDue)
            gallery(v).purgeExpired()
            assertEquals(1, v.recentlyDeleted.size, "the erase has its own turn first")
        }
    }

    @Test
    fun aLockedVaultIsLeftAloneWithoutAnError() {
        val v = TestVaultsV2.create(MemoryFileSystem())
        val old = photo(v, 1)
        v.moveToRecentlyDeleted(listOf(old.id), now - 31 * day)
        val m = gallery(v)
        v.close()
        m.purgeExpired()
    }
}

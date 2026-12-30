package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P16.2b: the days left, and what the Recently deleted screen does (restore, delete now, empty). */
class RecentlyDeletedTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private lateinit var vault: UnlockedVaultV2
    private val source = FakeSource()

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(seed: Int, media: Long = ItemV2.MEDIA_PHOTO): ItemV2 =
        vault.addItem(
            NewItemV2(media, "image/jpeg", createdAt = seed.toLong(), addedAt = seed.toLong(), width = 10, height = 10),
            AppVaults.source(AppVaults.content(500 * seed, seed)),
            AppVaults.content(300, seed),
        )

    private fun model() = RecentlyDeletedModel(vault, source, { it() }, { it() }, now = { now })

    @Test
    fun daysLeftIsThirtyOnTheDayOfDeletionAndOneOnTheLastDay() {
        assertEquals(30, RecentlyDeleted.daysLeft(now, now))
        assertEquals(30, RecentlyDeleted.daysLeft(now - day + 1, now))
        assertEquals(29, RecentlyDeleted.daysLeft(now - day - 1, now))
        assertEquals(2, RecentlyDeleted.daysLeft(now - 28 * day - 1, now))
        assertEquals(1, RecentlyDeleted.daysLeft(now - 29 * day - 1, now))
        assertEquals(1, RecentlyDeleted.daysLeft(now - 30 * day + 1, now))
    }

    @Test
    fun daysLeftIsNeverBelowOneOrAboveThirty() {
        assertEquals(1, RecentlyDeleted.daysLeft(now - 30 * day, now), "due, not yet purged")
        assertEquals(1, RecentlyDeleted.daysLeft(now - 90 * day, now))
        assertEquals(30, RecentlyDeleted.daysLeft(now + 5 * day, now), "the clock moved back")
    }

    @Test
    fun theModelListsWhatIsInRecentlyDeletedNewestFirst() {
        val a = add(1)
        val b = add(2)
        add(3)
        vault.moveToRecentlyDeleted(listOf(a.id), now - day)
        vault.moveToRecentlyDeleted(listOf(b.id), now)
        assertEquals(listOf(b.id, a.id), model().items.map { it.id })
    }

    @Test
    fun totalBytesIsTheContainersOfTheDeletedItems() {
        val a = add(1)
        val b = add(2)
        val live = add(3)
        vault.moveToRecentlyDeleted(listOf(a.id, b.id), now)
        val expected = listOf(a, b).sumOf { ContainerV2.containerSize(ItemKind.BLOB, it.plaintextSize) + ContainerV2.containerSize(ItemKind.THUMBNAIL, 0) }
        assertEquals(expected, model().totalBytes)
        assertTrue(live.plaintextSize > 0)
    }

    @Test
    fun restoreBringsTheSelectionBackAndClearsIt() {
        val a = add(1)
        val b = add(2)
        vault.moveToRecentlyDeleted(listOf(a.id, b.id), now)
        val m = model()
        m.toggle(a.id)
        var ok: Boolean? = null
        m.restoreSelected { ok = it }
        assertEquals(true, ok)
        assertEquals(listOf(b.id), m.items.map { it.id })
        assertEquals(emptySet(), m.selection)
        assertEquals(listOf(a.id), vault.items.map { it.id })
    }

    @Test
    fun deleteNowDestroysTheSelectionAndCountsFailures() {
        val a = add(1)
        val b = add(2)
        vault.moveToRecentlyDeleted(listOf(a.id, b.id), now)
        val m = model()
        m.toggle(a.id)
        m.toggle(b.id)
        vault.deleteForGood(b.id) // gone behind the screen's back: its delete fails
        var ok: Boolean? = null
        m.deleteNowSelected { ok = it }
        assertEquals(false, ok)
        assertEquals(1, m.failures)
        assertTrue(vault.manifest.items.isEmpty(), "the other one still went")
        assertEquals(emptyList(), m.items)
        assertEquals(emptySet(), m.selection)
    }

    @Test
    fun aFailedRestoreIsReportedUntilDismissed() {
        val a = add(1)
        vault.moveToRecentlyDeleted(listOf(a.id), now)
        val m = model()
        vault.deleteForGood(a.id) // the purge took it while the viewer was open, say
        var ok: Boolean? = null
        m.restore(listOf(a.id)) { ok = it }
        assertEquals(false, ok)
        assertEquals(1, m.failures, "the viewer shows this over itself")
        m.dismissFailures()
        assertEquals(0, m.failures)
    }

    @Test
    fun emptyDeletesEverythingInRecentlyDeletedAndNothingElse() {
        val a = add(1)
        val b = add(2)
        val live = add(3)
        vault.moveToRecentlyDeleted(listOf(a.id, b.id), now)
        val m = model()
        var ok: Boolean? = null
        m.empty { ok = it }
        assertEquals(true, ok)
        assertEquals(emptyList(), m.items)
        assertEquals(0L, m.totalBytes)
        assertEquals(listOf(live.id), vault.manifest.items.map { it.id })
    }

    @Test
    fun anItemRestoredBehindTheScreenDropsOutOfTheSelectionOnRefresh() {
        val a = add(1)
        vault.moveToRecentlyDeleted(listOf(a.id), now)
        val m = model()
        m.toggle(a.id)
        vault.restore(listOf(a.id))
        m.refresh()
        assertEquals(emptySet(), m.selection)
        assertEquals(emptyList(), m.items)
    }

    @Test
    fun theViewerPagesOnlyThroughPhotosAndVideosNewestFirst() {
        val photo = add(1)
        val video = add(2, ItemV2.MEDIA_VIDEO)
        val note = add(3, ItemV2.MEDIA_NOTE)
        vault.moveToRecentlyDeleted(listOf(photo.id), now - day)
        vault.moveToRecentlyDeleted(listOf(video.id), now)
        vault.moveToRecentlyDeleted(listOf(note.id), now)
        assertEquals(listOf(video.id, photo.id), model().viewable.map { it.id })
    }

    @Test
    fun leasesThumbnailsLikeTheGalleryDoes() {
        val a = add(1)
        vault.moveToRecentlyDeleted(listOf(a.id), now)
        var got: String? = null
        model().requestThumbnail(a.id) { got = it?.value }
        assertEquals("thumb-${a.id.toHex()}", got)
    }

    private class FakeSource : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String> = object : ThumbnailLease<String> {
            override val value = "thumb-${id.toHex()}"
            override fun close() {}
        }

        override fun clear() {}
        override fun close() {}
    }
}

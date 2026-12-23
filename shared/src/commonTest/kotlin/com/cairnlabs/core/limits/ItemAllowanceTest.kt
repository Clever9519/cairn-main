package com.cairnlabs.core.limits

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.history.UnlockHistory
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.pro.ProGate
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.ui.StorageKind
import com.cairnlabs.core.ui.storageParts
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [count] small items of one kind, straight into the engine (which is never limited). */
internal fun UnlockedVaultV2.fill(mediaType: Long, count: Int): List<ItemV2> = List(count) {
    val mime = when (mediaType) {
        ItemV2.MEDIA_VIDEO -> "video/mp4"
        ItemV2.MEDIA_FILE -> "application/pdf"
        ItemV2.MEDIA_AUDIO -> "audio/mp4"
        else -> "image/jpeg"
    }
    val name = if (mediaType == ItemV2.MEDIA_FILE) "f.pdf" else ""
    addItem(NewItemV2(mediaType, mime, createdAt = 1, addedAt = 1, originalName = name), TestVaultsV2.source(byteArrayOf(1, 2, 3)), null)
}

/** The free limits over [vault], as the app builds them. */
internal fun freeAllowance(vault: UnlockedVaultV2, status: () -> ProStatus = { ProStatus.Free }): ItemAllowance =
    ItemAllowance(ProGate(status)) { if (vault.isLocked) emptyList() else vault.items }

/** Phase 11 §4.1: what counts, how many are left, and that Pro and the trial lift it all. */
class ItemAllowanceTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun <T> vault(block: (UnlockedVaultV2) -> T): T = TestVaultsV2.create(MemoryFileSystem()).use(block)

    @Test
    fun theCountersShowPastEightyPercentOfALimitAndNeverWithPro() = vault { v ->
        val allowance = freeAllowance(v)
        v.fill(ItemV2.MEDIA_PHOTO, 80)
        v.fill(ItemV2.MEDIA_VIDEO, 8)
        val kinds = listOf(LimitKind.PHOTOS, LimitKind.VIDEOS)
        assertEquals(emptyList(), allowance.nearLimit(kinds), "80 % itself is not past it")
        v.fill(ItemV2.MEDIA_PHOTO, 12)
        assertEquals(listOf("92 of 100 photos"), allowance.nearLimit(kinds))
        v.fill(ItemV2.MEDIA_VIDEO, 1)
        assertEquals(listOf("92 of 100 photos", "9 of 10 videos"), allowance.nearLimit(kinds))
        v.fill(ItemV2.MEDIA_FILE, 17)
        assertEquals(listOf("17 of 20 files"), allowance.nearLimit(listOf(LimitKind.FILES)))
        assertEquals(emptyList(), ItemAllowance(ProGate { ProStatus.Pro }) { v.items }.nearLimit(kinds))
        assertEquals(emptyList(), ItemAllowance(ProGate { ProStatus.Trial(1) }) { v.items }.nearLimit(kinds))
    }

    @Test
    fun theLimitsAreAHundredPhotosTenVideosAndTwentyFiles() {
        assertEquals(100, LimitKind.PHOTOS.free)
        assertEquals(10, LimitKind.VIDEOS.free)
        assertEquals(20, LimitKind.FILES.free)
        assertNull(LimitKind.of(ItemV2.MEDIA_AUDIO))
        assertNull(LimitKind.of(ItemV2.MEDIA_NOTE))
    }

    @Test
    fun exactlyTheLimitIsAllowedAndOneMoreIsRefused() {
        for ((type, kind) in listOf(ItemV2.MEDIA_PHOTO to LimitKind.PHOTOS, ItemV2.MEDIA_VIDEO to LimitKind.VIDEOS, ItemV2.MEDIA_FILE to LimitKind.FILES)) {
            vault { v ->
                val allowance = freeAllowance(v)
                v.fill(type, kind.free - 1)
                assertEquals(1, allowance.allowance(kind), "$kind")
                assertTrue(allowance.check(kind), "$kind: the last one")
                assertNull(allowance.refused)
                v.fill(type, 1)
                assertEquals(0, allowance.allowance(kind), "$kind")
                assertFalse(allowance.takes(type))
                assertFalse(allowance.check(kind), "$kind: one more")
                assertEquals(kind, allowance.refused)
                allowance.dismiss()
                assertNull(allowance.refused)
                // An area may hold more (the trial ended, a restore): nothing is taken away, and none is left.
                v.fill(type, 2)
                assertEquals(0, allowance.allowance(kind))
            }
        }
    }

    @Test
    fun proAndTheTrialHaveNoLimitAndPendingAndFreeDo() = vault { v ->
        v.fill(ItemV2.MEDIA_VIDEO, 10)
        var status: ProStatus = ProStatus.Pro
        val allowance = freeAllowance(v) { status }
        assertTrue(allowance.unlimited)
        assertEquals(Int.MAX_VALUE, allowance.allowance(LimitKind.VIDEOS))
        status = ProStatus.Trial(1)
        assertTrue(allowance.check(LimitKind.VIDEOS))
        status = ProStatus.Pending
        assertFalse(allowance.check(LimitKind.VIDEOS))
        status = ProStatus.Free
        assertFalse(allowance.check(LimitKind.VIDEOS))
    }

    @Test
    fun recentlyDeletedAndHiddenItemsAudioAndNotesDoNotCount() = vault { v ->
        val photos = v.fill(ItemV2.MEDIA_PHOTO, 3)
        v.moveToRecentlyDeleted(listOf(photos[0].id), 5)
        v.fill(ItemV2.MEDIA_AUDIO, 2)
        v.addItem(TestVaultsV2.note(), TestVaultsV2.source(byteArrayOf(1)), null)
        UnlockHistory.afterUnlock(v, 1_700_000_000_000, true)
        assertTrue(v.manifest.items.any { it.isHistoryItem }, "there is a hidden item to leave out")
        val allowance = freeAllowance(v)
        assertEquals(98, allowance.allowance(LimitKind.PHOTOS))
        assertEquals(10, allowance.allowance(LimitKind.VIDEOS))
        assertEquals(20, allowance.allowance(LimitKind.FILES))
    }

    @Test
    fun theStoragePageAndTheLimitCountTheSame() = vault { v ->
        val photos = v.fill(ItemV2.MEDIA_PHOTO, 4)
        v.fill(ItemV2.MEDIA_VIDEO, 2)
        v.fill(ItemV2.MEDIA_FILE, 3)
        v.moveToRecentlyDeleted(listOf(photos[0].id), 5)
        val model = StorageModel(v, MemoryFileSystem(), worker = { it() }, main = { it() }, now = { 1 })
        model.load()
        val report = model.report!!
        val allowance = freeAllowance(v)
        assertEquals(100 - report.photos, allowance.allowance(LimitKind.PHOTOS))
        assertEquals(10 - report.videos, allowance.allowance(LimitKind.VIDEOS))
        assertEquals(20 - report.files, allowance.allowance(LimitKind.FILES))

        fun detail(limited: Boolean, kind: StorageKind) = storageParts(report, limited).single { it.kind == kind }.detail
        assertEquals("3 of 100 photos", detail(true, StorageKind.PHOTOS))
        assertEquals("2 of 10 videos", detail(true, StorageKind.VIDEOS))
        assertEquals("3 of 20 files", detail(true, StorageKind.FILES))
        assertEquals("3 photos", detail(false, StorageKind.PHOTOS))
        val over = report.copy(videos = 12)
        assertEquals("12 videos · free limit 10", storageParts(over, true).single { it.kind == StorageKind.VIDEOS }.detail)
    }

    @Test
    fun theRealVaultAndTheDecoyCountOnlyTheirOwn() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.fill(ItemV2.MEDIA_FILE, 20)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
            assertEquals(0, freeAllowance(v).allowance(LimitKind.FILES))
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { decoy ->
            assertEquals(20, freeAllowance(decoy).allowance(LimitKind.FILES))
            decoy.fill(ItemV2.MEDIA_FILE, 5)
            assertEquals(15, freeAllowance(decoy).allowance(LimitKind.FILES))
        }
        TestVaultsV2.open(fs).use { assertEquals(0, freeAllowance(it).allowance(LimitKind.FILES)) }
    }

    @Test
    fun anAddUnderWayHoldsItsPlaceUntilItLandsOrFails() = vault { v ->
        v.fill(ItemV2.MEDIA_VIDEO, 9)
        val allowance = freeAllowance(v)
        val release = allowance.reserve(LimitKind.VIDEOS)
        assertEquals(0, allowance.allowance(LimitKind.VIDEOS))
        assertEquals(100, allowance.allowance(LimitKind.PHOTOS))
        release()
        release()
        assertEquals(1, allowance.allowance(LimitKind.VIDEOS))
    }
}

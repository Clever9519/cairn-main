package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.storage.StorageReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P21.8a: what the restyled Storage, Recently deleted and backup pages say and sort. */
class StorageBackupPagesTest {

    private fun report(
        photos: Int = 0,
        photoBytes: Long = 0,
        videos: Int = 0,
        videoBytes: Long = 0,
        others: Int = 0,
        recentlyDeleted: Int = 0,
        deletedBytes: Long = 0,
    ) = StorageReport(
        photos = photos, photoBytes = photoBytes, videos = videos, videoBytes = videoBytes,
        others = others, otherBytes = others * 10L,
        recentlyDeleted = recentlyDeleted, recentlyDeletedBytes = deletedBytes,
        thumbnailBytes = 500, onDisk = 10_000, free = 20_000,
    )

    @Test
    fun theLegendHasEveryKindAndLeavesOutTheEmptyExtras() {
        val kinds = storageParts(report(photos = 2, photoBytes = 100)).map { it.kind }
        assertEquals(
            // P26.7 (M11): what the rows leave of the total is "Encryption and index", last.
            listOf(StorageKind.PHOTOS, StorageKind.VIDEOS, StorageKind.RECORDINGS, StorageKind.NOTES, StorageKind.FILES, StorageKind.THUMBNAILS, StorageKind.OVERHEAD),
            kinds,
        )
        val all = storageParts(report(others = 1, recentlyDeleted = 3, deletedBytes = 30))
        assertEquals(listOf(StorageKind.OTHER, StorageKind.DELETED, StorageKind.THUMBNAILS, StorageKind.OVERHEAD), all.takeLast(4).map { it.kind })
        assertEquals("3 items", all.single { it.kind == StorageKind.DELETED }.detail)
        assertEquals("1 item", all.single { it.kind == StorageKind.OTHER }.detail)
        assertNull(all.single { it.kind == StorageKind.THUMBNAILS }.detail)
    }

    @Test
    fun theBarShowsWhatTakesRoomByItsShareAndNeverThumbnails() {
        val bar = storageBar(storageParts(report(photos = 1, photoBytes = 750, videos = 1, videoBytes = 250)))
        assertEquals(listOf(StorageKind.PHOTOS to 0.75f, StorageKind.VIDEOS to 0.25f), bar)
        assertEquals(emptyList(), storageBar(storageParts(report())), "an empty vault has an empty bar")
    }

    @Test
    fun aTinyKindStaysVisibleOnTheBar() {
        val bar = storageBar(storageParts(report(photos = 1, photoBytes = 1, videos = 1, videoBytes = 1_000_000)))
        assertEquals(MIN_BAR_SHARE, bar.single { it.first == StorageKind.PHOTOS }.second)
    }

    @Test
    fun theLineUnderTheTotalCountsItemsAndWhatWaits() {
        assertEquals("1 item · Recently deleted is empty", storageItemsLine(report(photos = 1)))
        assertEquals(
            "4 items · 2 in Recently deleted",
            storageItemsLine(report(photos = 2, videos = 1, others = 1, recentlyDeleted = 2)),
        )
    }

    @Test
    fun theRowsAndTheUndoBarCountInWords() {
        assertEquals("Nothing waiting", recentlyDeletedLine(0, 0))
        assertEquals("2 items, 3 KB", recentlyDeletedLine(2, 3_072))
        assertEquals("1 copy moved to Recently deleted", movedCopiesText(1))
        assertEquals("14 copies moved to Recently deleted", movedCopiesText(14))
        assertEquals("1 item · Press and hold to select", deletedCountLine(1))
        assertEquals("1 item is deleted for good. This cannot be undone.", emptyRecentlyDeletedText(1))
        assertEquals("5 items are deleted for good. This cannot be undone.", emptyRecentlyDeletedText(5))
        // P21.R: "Delete now" on one selected item no longer says "They".
        assertEquals("It is deleted for good. This cannot be undone.", deleteNowText(1))
        assertEquals("They are deleted for good. This cannot be undone.", deleteNowText(3))
    }

    @Test
    fun aTilesTimeTurnsRoseInItsLastThreeDays() {
        assertTrue(deletedSoon(1))
        assertTrue(deletedSoon(3))
        assertFalse(deletedSoon(4))
        assertFalse(deletedSoon(30))
    }

    @Test
    fun deletedTilesGrowWithLargeTextUpToAPoint() {
        assertEquals(108f, deletedTileMin(0.85f))
        assertEquals(108f, deletedTileMin(1f))
        assertEquals(162f, deletedTileMin(1.5f))
        assertEquals(162f, deletedTileMin(2f))
    }

    @Test
    fun theBackupWordsMatchTheApp() {
        // No charging rule.
        for (mobile in listOf(true, false)) assertFalse("charg" in driveNetworkLine(mobile).lowercase())
        assertTrue("up to 3 minutes" in GOOGLE_WAIT_DETAIL, "rule 5: 180 s")
    }

    @Test
    fun theAutomaticBackupChoicesSayWhatTheyDo() {
        assertNull(intervalNote(BackupInterval.DAILY))
        assertNull(intervalNote(BackupInterval.WEEKLY))
        assertNull(intervalNote(BackupInterval.MONTHLY))
        assertEquals("Never (only when you tap Back up now)", intervalNote(BackupInterval.NEVER))
        assertEquals("On Wi-Fi only, unless you allow mobile data.", driveNetworkLine(false))
        assertEquals("On Wi-Fi and on mobile data, as you chose.", driveNetworkLine(true))
    }
}

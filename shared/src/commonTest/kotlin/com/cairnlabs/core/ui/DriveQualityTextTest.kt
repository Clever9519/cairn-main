package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveStanding
import com.cairnlabs.core.engine.v2.DriveCount
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.quality.LevelSize
import com.cairnlabs.core.quality.PhotoQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.18: the wording of "Photo quality on Drive" and of the Backup page's lines, and what may not be said while photos wait. */
class DriveQualityTextTest {
    private val now = 1_800_000_000_000L
    private val done = now - 7_200_000L

    @Test
    fun theButtonOfEachUse() {
        assertEquals("Continue", qualityButton(PhotoQuality.HIGH, QualityUse.TURN_ON))
        assertEquals("Back up now", qualityButton(PhotoQuality.HIGH, QualityUse.BACK_UP_NOW))
        assertEquals("Use High quality", qualityButton(PhotoQuality.HIGH, QualityUse.CHANGE))
    }

    @Test
    fun theLinesUnderTheRows() {
        assertEquals(
            listOf("Drive keeps every photo exactly as it is.", "Videos, recordings, PDFs and other files always go as they are."),
            qualityNotes(PhotoQuality.ORIGINAL, QualityUse.TURN_ON),
        )
        assertEquals(
            listOf(
                "If you lose this phone, Drive gives back these smaller photos, not the originals.",
                "Videos, recordings, PDFs and other files always go as they are.",
                "Motion photos keep the picture, not the short clip. Choose Original to keep clips.",
                "This is for new photos. Photos already on Drive stay as they are.",
            ),
            qualityNotes(PhotoQuality.SAVER, QualityUse.CHANGE),
        )
    }

    @Test
    fun aRowSaysSizeAndPixelsOrThatItGoesAsItIs() {
        val photo = ItemV2(
            ObjectId.of(ByteArray(16) { 1 }), ObjectId.of(ByteArray(16) { 2 }), ItemV2.MEDIA_PHOTO, "image/jpeg",
            plaintextSize = 3L shl 20, createdAt = 1, addedAt = 1, width = 4000, height = 3000,
        )
        assertEquals("3.0 MB · 4000 × 3000", qualityRowLine(PhotoQuality.ORIGINAL, photo, null))
        assertEquals("Working it out…", qualityRowLine(PhotoQuality.HIGH, photo, null))
        assertEquals("1.0 MB · 2048 × 1536 · 66% smaller", qualityRowLine(PhotoQuality.SAVER, photo, LevelSize(1L shl 20, 2048, 1536, false)))
        // Under 1%, or not smaller at all: no saving is said.
        assertEquals("3.0 MB · 4000 × 3000", qualityRowLine(PhotoQuality.HIGH, photo, LevelSize((3L shl 20) - 100, 4000, 3000, false)))
        assertEquals("3.0 MB · Goes as it is", qualityRowLine(PhotoQuality.HIGH, photo, LevelSize(3L shl 20, 4000, 3000, true)))
    }

    @Test
    fun theCountOverTheGrid() {
        assertEquals("1 photo", photoCountLine(1))
        assertEquals("0 photos", photoCountLine(0))
        assertEquals("999 photos", photoCountLine(999))
        assertEquals("1,234 photos", photoCountLine(1234))
        assertEquals("1,000,000 photos", photoCountLine(1_000_000))
    }

    @Test
    fun theLevelInUse() = assertEquals("Photos on Drive: High quality", photosOnDriveLine(PhotoQuality.HIGH))

    @Test
    fun nothingSaysEverythingIsBackedUpWhilePhotosWait() {
        val drive = DriveDestinationState("someone@example.com", itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
        val view = BackupPageView(known = true, state = AutoBackupState(BackupInterval.AFTER_CHANGES, null, drive), now = now, wordsSaved = true, qualityRow = true)
        assertEquals(RingKind.SAFE, backupRing(view).kind)
        val waiting = view.copy(driveStanding = DriveStanding(DriveCount(12, 13)), changes = BackupChanges(syncs = true))
        assertEquals(RingKind.BEHIND, backupRing(waiting).kind)
        assertTrue(backupRing(waiting).part < 1f)
        assertEquals("Not everything is backed up yet", backupRing(waiting).title)
        assertEquals("12 of 13 items on Drive. 1 to go.", backupRing(waiting).line)

        val header = VaultHeader(items = 12, lastBackup = "Last backup today", autoBackup = "Google Drive", wordsSaved = true, backedUp = true)
        assertTrue(vaultStatus(header).sealed)
        for (status in listOf(vaultStatus(header.copy(driveLeft = 1)), vaultStatus(header.copy(driveLeft = 1), backupRing(waiting)))) {
            assertFalse(status.sealed)
            assertEquals("Not everything is backed up yet", status.headline)
        }
    }

    @Test
    fun thePhotosLineStandsUnderBackUpNowWhileDriveIsOn() {
        val drive = DriveDestinationState("someone@example.com")
        val view = BackupPageView(known = true, state = AutoBackupState(BackupInterval.AFTER_CHANGES, null, drive), now = now, wordsSaved = true, qualityRow = true)
        val parts = backupParts(view)
        assertEquals(parts.indexOf(BackupPart.BACK_UP_NOW) + 1, parts.indexOf(BackupPart.PHOTOS_ON_DRIVE))
        assertFalse(BackupPart.PHOTOS_ON_DRIVE in backupParts(view.copy(qualityRow = false)))
    }
}

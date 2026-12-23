package com.cairnlabs.core.backup

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.AreaSettings
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P10.4: when the backup reminder is due, and the words for it. */
class BackupReminderTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun item(addedAt: Long) = ItemV2(
        id = ObjectId.of(ByteArray(16) { (addedAt + it).toByte() }), thumbId = ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg", plaintextSize = 10,
        createdAt = addedAt, addedAt = addedAt, width = 0, height = 0, durationMs = 0,
        albumIds = emptyList(), modifiedOnImport = false,
    )

    @Test fun offNeverDue() = assertFalse(BackupReminder.due(0, 0, listOf(item(addedAt = now - 400 * day)), now))

    @Test fun emptyVaultNeverDue() = assertFalse(BackupReminder.due(0, 30, emptyList(), now))

    @Test fun neverBackedUpAfterGrace() {
        assertFalse(BackupReminder.due(0, 30, listOf(item(addedAt = now - 3 * day + 1)), now))
        assertTrue(BackupReminder.due(0, 30, listOf(item(addedAt = now - 3 * day)), now))
    }

    @Test fun oldBackupWithNewItemsDue() {
        val last = now - 30 * day
        assertTrue(BackupReminder.due(last, 30, listOf(item(addedAt = last + 1)), now))
        assertFalse(BackupReminder.due(last + 1, 30, listOf(item(addedAt = last + 2)), now), "1 ms short")
    }

    @Test fun nothingAddedSinceNeverDue() = // Review Focus 1
        assertFalse(BackupReminder.due(now - 400 * day, 30, listOf(item(addedAt = now - 401 * day)), now))

    @Test fun futureBackupNotDue() = // Review Focus 2
        assertFalse(BackupReminder.due(now + day, 7, listOf(item(addedAt = now)), now))

    @Test fun texts() {
        assertEquals("Never backed up", BackupReminder.lastBackupText(0, now))
        assertEquals("Last backup today", BackupReminder.lastBackupText(now - day + 1, now))
        assertEquals("Last backup yesterday", BackupReminder.lastBackupText(now - day, now))
        assertEquals("Last backup 12 days ago", BackupReminder.lastBackupText(now - 12 * day, now))
        assertEquals("Last backup today", BackupReminder.lastBackupText(now + 5 * day, now)) // Review Focus 2
    }

    @Test fun labels() {
        assertEquals(
            listOf("Off", "After a week", "After 2 weeks", "After a month", "After 3 months"),
            BackupReminder.CHOICES.map(BackupReminder::choiceLabel),
        )
        assertEquals("After 45 days", BackupReminder.choiceLabel(45))
    }

    @Test fun withDaysKeepsTheRest() {
        val camera = ByteArray(AreaSettings.CAMERA_BYTES) { 1 }
        val out = BackupReminder.withDays(AreaSettings(camera = camera, gallerySort = 2, galleryFilter = 3), 14)
        assertContentEquals(camera, out.camera)
        assertEquals(2, out.gallerySort)
        assertEquals(3, out.galleryFilter)
        assertEquals(14, out.backupReminderDays)
        assertEquals(7, BackupReminder.withDays(null, 7).backupReminderDays)
    }

    @Test fun turnOnByDefaultOnlyWhenOff() {
        val vault = AppVaults.create(MemoryFileSystem())
        try {
            BackupReminder.turnOnByDefault(vault)
            assertEquals(30, vault.manifest.areaSettings!!.backupReminderDays)
            vault.setAreaSettings(BackupReminder.withDays(vault.manifest.areaSettings, 7))
            val gen = vault.manifest.generation
            BackupReminder.turnOnByDefault(vault)
            assertEquals(7, vault.manifest.areaSettings!!.backupReminderDays)
            assertEquals(gen, vault.manifest.generation, "nothing was committed")
        } finally {
            vault.close()
        }
    }
}

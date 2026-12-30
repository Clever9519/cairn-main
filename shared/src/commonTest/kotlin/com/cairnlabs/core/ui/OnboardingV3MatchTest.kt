package com.cairnlabs.core.ui

import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P21.33: the Onboarding v3 board's words and rows, as built. */
class OnboardingV3MatchTest {

    @Test
    fun theSpareKeyPageAndItsQuestions() {
        assertEquals("Your 12 recovery words", SpareKeyText.TITLE)
        assertEquals("Later", SpareKeyText.LATER)
        assertTrue("PIN" in SpareKeyText.body("PIN"))
        assertTrue("pattern" in SpareKeyText.skipBody("pattern"))
        assertTrue("Settings › Encrypted backup" in SpareKeyText.skipBody("PIN"))
        assertTrue("file you chose" in SpareKeyText.keepBodyFile("PIN"))
        assertTrue("on paper" in SpareKeyText.keepBodyPaper("PIN"))
        // P24.7: under a pattern the keep-or-remove sheet never says PIN.
        listOf(SpareKeyText.keepBodyFile("pattern"), SpareKeyText.keepBodyPaper("pattern"), SpareKeyText.keepDetail("pattern"))
            .forEach { assertTrue("PIN" !in it && "pattern" in it, it) }
        assertTrue("can't be undone" in SpareKeyText.CANT_UNDO)
    }

    @Test
    fun creatingTicksThreeLinesInOrder() {
        assertEquals(listOf("Making your key", "Locking it in your phone's secure chip", "Sealing your vault"), CREATING_TASKS)
        assertEquals("Your pattern is set", keySetText(UnlockKind.PATTERN))
        assertEquals("Your PIN is set", keySetText(UnlockKind.PIN))
    }

    @Test
    fun everythingsBackCountsByKindAndSaysWhatWasLeftOut() {
        val s = RestoredSummary(photosAndVideos = 3, files = 2, audio = 1, notes = 0, skipped = 0)
        assertEquals(listOf("Photos and videos" to 3, "Files and doc scans" to 2, "Audio" to 1), restoredRows(s), "P27.6: a kind with none is not listed")
        assertEquals(emptyList(), restoredRows(RestoredSummary(0, 0, 0, 0, 0)))
        assertEquals("The vault is empty.", RESTORED_EMPTY)
        assertEquals("Not in backups: a decoy vault and a duress PIN. Set them up again in Settings › Disguise and decoy.", RESTORED_NOT_IN_BACKUPS)
        assertEquals("Every item was checked.", restoredBody(0))
        assertTrue("1 could not be restored" in restoredBody(1))
        assertTrue("2 could not be restored" in restoredBody(2))
        assertTrue("Unlock and lock" in RESTORED_FINGERPRINT)
        assertEquals("Backup from 3 Dec 2026.", restoredFrom("3 Dec 2026"), "P12.3b K8")
        assertEquals(0L, RestoredSummary(0, 0, 0, 0, 0).backupCreatedAt, "no date: the line is left out")
    }

    @Test
    fun theSummaryReadsTheRestoredVault() {
        com.cairnlabs.core.crypto.VaultCrypto.initialize()
        val vault = AppVaults.create(MemoryFileSystem())
        try {
            val s = restoredSummary(vault, skipped = 4)
            assertEquals(vault.items.size, s.photosAndVideos + s.files + s.audio + s.notes + vault.items.count {
                it.mediaType !in setOf(
                    com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO,
                    com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE, com.cairnlabs.core.format.v2.ItemV2.MEDIA_AUDIO,
                    com.cairnlabs.core.format.v2.ItemV2.MEDIA_NOTE,
                )
            })
            assertEquals(4, s.skipped)
        } finally {
            vault.lock()
        }
    }
}

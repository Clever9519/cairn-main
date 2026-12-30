package com.cairnlabs.core.ui

import com.cairnlabs.core.protection.LockedShortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P23.5, P23.6: the words of the shortcuts page, its sheet, Get started and the empty screens (the prototype's). */
class ShortcutsAndGuideTextTest {

    @Test
    fun theSetupShortcutSheet() {
        // P24.5: the prototype's sheet after the Private camera page; the P23.5 page after setup is gone.
        assertEquals("Add Camera to your home screen", SetupShortcutText.TITLE)
        assertEquals("One tap opens the camera, without unlocking your vault.", SetupShortcutText.BODY)
        assertEquals(
            listOf(
                "Photos, videos and scans go straight into your vault",
                "They never show up in your gallery",
                "Your vault stays locked the whole time",
            ),
            SetupShortcutText.TICKS,
        )
        assertEquals("It starts working once your vault is set up.", SetupShortcutText.NOTE)
        assertEquals("Add Camera to home screen", SetupShortcutText.ADD)
        assertEquals("Skip", SetupShortcutText.SKIP)
        // P23.9: home-screen icons do not show on a locked phone, so nothing says they do.
        val said = listOf(SetupShortcutText.TITLE, SetupShortcutText.BODY, SetupShortcutText.NOTE, ShortcutText.ADDED_BODY) + SetupShortcutText.TICKS
        assertEquals(emptyList(), said.filter { "lock screen" in it.lowercase() || "record" in it.lowercase() })
        assertEquals("256-bit encryption, on this phone", ENCRYPTION_CHIP)
        // Offered after How it works, which shows the camera, wherever the value pages put it.
        assertEquals(ValueScene.HOW, VALUE_PAGES[SHORTCUT_AFTER_PAGE].scene)
    }

    @Test
    fun getStartedsButtonsSayWhatTheyDo() {
        // P32.16: a verb for each task, in the order they are shown.
        assertEquals(listOf("Save", "Take", "Scan", "Open", "Add", "Turn on"), com.cairnlabs.core.guide.GuideTask.shown(smart = true).map(::goLabel))
    }

    @Test
    fun theShortcutSheetFollowsTheSecondPage() {
        assertEquals(null, VALUE_PAGES[0].proof)
        assertEquals(1, SHORTCUT_AFTER_PAGE, "the sheet follows How it works, the second of three")
    }

    @Test
    fun theOfflineVaultRowIsTrueToRuleThree() {
        assertEquals("Offline Vault", OfflineVaultText.TITLE)
        assertEquals("Goes online only for Google Drive, Google Play and the Smart search downloads.", OfflineVaultText.DETAIL)
        assertEquals(4, OfflineVaultText.LINES.size)
        assertTrue("while Drive backup is on" in OfflineVaultText.LINES[0])
        assertEquals("Smart search: to download each part once, when you turn it on. Nothing of yours is sent.", OfflineVaultText.LINES[2])
        assertTrue(OfflineVaultText.LINES[3].startsWith("Nothing else."))
        // Billing is not the owner's switch, so Play is never said to be optional.
        assertFalse(OfflineVaultText.LINES[1].lowercase().contains("if "), OfflineVaultText.LINES[1])
        assertTrue("usage logs" in OfflineVaultText.LINES[1])
    }

    @Test
    fun theAddedSheet() {
        assertEquals("Shortcut added to your home screen", ShortcutText.ADDED_TITLE)
        assertEquals(
            listOf(
                "Take a photo or video, or scan a document, straight into your vault",
                "Scan a document or ID, straight into your vault",
                "Record a voice note, straight into your vault",
            ),
            LockedShortcut.entries.map { it.addedDetail },
        )
    }

    @Test
    fun getStartedAndTheEmptyScreens() {
        assertEquals("Get started", GET_STARTED)
        assertEquals("2 of 6", guideCount(2, 6))
        assertEquals("All six steps are done.", allSetDetail(6))
        assertEquals("All five steps are done.", allSetDetail(5))
        assertEquals("Nothing in this album yet", EMPTY_ALBUM_TITLE)
        assertEquals("Add files or scan a document.", EMPTY_FOLDER_BODY)
    }
}

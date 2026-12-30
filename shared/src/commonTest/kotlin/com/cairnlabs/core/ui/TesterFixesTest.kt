package com.cairnlabs.core.ui

import com.cairnlabs.core.FirstCameraEnd
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.noticeOn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.1: the testers' small fixes. */
class TesterFixesTest {

    @Test
    fun theFirstCamerasNoteShowsOnPhotosOnly() {
        for (end in FirstCameraEnd.entries) {
            assertEquals(end.note, noticeOn(VaultTab.PHOTOS, end.note))
            for (tab in VaultTab.entries - VaultTab.PHOTOS) assertNull(noticeOn(tab, end.note), tab.name)
        }
        for (tab in VaultTab.entries) assertEquals("Another note.", noticeOn(tab, "Another note."), tab.name)
    }

    @Test
    fun fourKIsExplainedOnlyWhereTheCameraOffersIt() {
        assertTrue("4K" in videoQualityHint(VideoQuality.entries.toSet())!!)
        assertFalse("4K" in videoQualityHint(emptySet())!!)
        assertNull(videoQualityHint(setOf(VideoQuality.HD, VideoQuality.FHD)))
    }

    @Test
    fun theWordsAreThem() {
        assertTrue(SpareKeyText.skipBody("PIN").startsWith("Without them, "))
    }

    @Test
    fun helpAndPrivacyIsTheLastGroupInEveryArea() {
        for (privacy in listOf(true, false)) assertEquals(VaultGroup.HELP, vaultGroups(backup = true, storage = true, privacy = privacy).last())
        val text = PrivacyPolicyText.sections.flatMap { listOf(it.heading) + it.paragraphs }
        assertTrue(text.none { '[' in it || ']' in it }, "no placeholders left")
    }
}

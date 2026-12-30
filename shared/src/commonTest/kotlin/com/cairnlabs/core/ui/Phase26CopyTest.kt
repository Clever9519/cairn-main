package com.cairnlabs.core.ui

import com.cairnlabs.core.guide.GuideTask
import com.cairnlabs.core.pro.ProPaywall
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.DuressStatus
import com.cairnlabs.core.protection.ProtectionModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P26.1: the audit's copy and naming fixes (docs/UI_UX_AUDIT_2026-12-05.md). */
class Phase26CopyTest {

    @Test
    fun theWordsHaveOneName() {
        assertEquals("Save your recovery words", GuideTask.WORDS.title)
        assertEquals("Recovery words", SpareKeyText.EYEBROW)
        assertEquals("Your 12 recovery words", SpareKeyText.TITLE)
        assertEquals("Skip saving your recovery words?", SpareKeyText.SKIP_TITLE)
        assertTrue("save them later" in SpareKeyText.skipBody("PIN"))
    }

    @Test
    fun thePinLineNoLongerSaysNobodyCanReset() {
        val line = setupEntryBody(SecretPurpose.SETUP, confirming = false, pattern = false)
        assertTrue("recovery words" in line && "reset" !in line, line)
    }

    @Test
    fun theValuePagesAreTheWebsitesWords() {
        assertEquals(
            listOf(
                "The camera that never touches your gallery.",
                "Private from the moment you press the shutter.",
                "Lose your phone, not your photos.",
            ),
            VALUE_PAGES.map { it.title },
        )
        assertEquals(
            "A private camera and document scanner. What you shoot or scan goes straight into a vault only you can open.",
            VALUE_PAGES[0].body,
        )
        assertEquals("Your gallery is the least private place on your phone. So Cairn skips it.", VALUE_PAGES[1].body)
        assertTrue(VALUE_PAGES[2].body.endsWith("Your 12 words bring it all back."))
    }

    @Test
    fun theShareLineIsSingularAndSaysWhatSmallerSizesDrop() {
        assertEquals(
            "Sent exactly as stored, with its location, camera details and date. Smaller sizes are new copies without them.",
            SHARE_PROMISE,
        )
    }

    @Test
    fun aboutSecurityHasNoInternetRow() {
        assertFalse(aboutRows(null).any { it.first == "Internet" })
    }

    @Test
    fun decoyAndIconValuesRead() {
        assertEquals("Not set up", ProtectionModel(DecoyStatus.NONE, DuressStatus.NEEDS_DECOY).decoyStatusText)
        assertTrue(ProtectionModel(DecoyStatus.NONE, DuressStatus.NEEDS_DECOY).decoyDetail.endsWith("opens a different vault."))
    }

    @Test
    fun gateAndTrialCopyCarryNoPrice() {
        assertEquals("Duress unlock is part of Pro.", proFeatureText(com.cairnlabs.core.pro.ProFeature.DURESS_PIN))
        assertEquals(
            "Pro has no limits on photos, videos and files.",
            proFeatureText(com.cairnlabs.core.pro.ProFeature.UNLIMITED_ITEMS),
        )
        assertEquals("Your trial ends tomorrow. Keep Pro: one payment, no subscription.", LAST_DAY_CARD_TEXT)
        assertFalse('$' in LAST_DAY_CARD_TEXT, "no price outside the paywall (D6, rule 3)")
    }
}

/** P26.3: the Storage nudge, from half of a free limit. */
class Phase26StorageNudgeTest {
    private fun report(photos: Int = 0, videos: Int = 0, files: Int = 0) = com.cairnlabs.core.storage.StorageReport(
        photos = photos, photoBytes = 0, videos = videos, videoBytes = 0, files = files,
        others = 0, otherBytes = 0, thumbnailBytes = 0, onDisk = 0, free = 0,
    )

    @Test
    fun theNudgeStartsAtHalfAFreeLimit() {
        assertEquals(null, storageNudge(report(photos = 49, videos = 4, files = 9)))
        assertEquals("50 of 100 photos", storageNudge(report(photos = 50)))
        assertEquals("92 of 100 photos · 9 of 10 videos", storageNudge(report(photos = 92, videos = 9)))
        assertEquals("120 photos", storageNudge(report(photos = 120)), "over the limit, no \"of\"")
    }
}

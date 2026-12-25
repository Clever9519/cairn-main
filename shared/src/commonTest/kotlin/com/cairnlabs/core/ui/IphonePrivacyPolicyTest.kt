package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.22 item 14: the iPhone's own policy says what this app does and nothing of Android's; the mail carries only its subject. */
class IphonePrivacyPolicyTest {
    private fun text(covers: Boolean) =
        IphonePrivacyPolicyText.sections(covers).joinToString("\n") { (listOf(it.heading) + it.paragraphs).joinToString("\n") }

    @Test
    fun itNamesNothingThisAppHasNot() {
        for (covers in listOf(true, false)) {
            val said = text(covers).lowercase()
            for (other in listOf(
                // Build 22: Google is named for Drive backup now; nothing else of Google's.
                "android", "google play", "play billing", "play store", "keystore", "fingerprint", "intruder", "gallery", "uninstall", "clear its data",
                "blocked screenshots", "blocks screenshots", "cairn pro ", "upi", "://", "—", "[", "]", "bring everything back",
            )) {
                assertFalse(other in said, other)
            }
        }
    }

    @Test
    fun itSaysWhatMattersOnIphone() {
        val said = text(false)
        for (fact in listOf(
            "Secure Enclave", "Keychain", "Face ID", "Touch ID", "a folder you choose", "iCloud Drive", "photo library", "libsodium",
            "only for Google Drive backup", "drive.appdata", "Google's own page in Apple's secure sheet", "sells nothing", "iOS does not let an app block screenshots",
            "Apple does not promise", "If you delete Cairn, the vault on that iPhone is deleted", "Motion sensors", SUPPORT_EMAIL,
        )) {
            assertTrue(fact in said, fact)
        }
        assertEquals("Effective date: 24 December 2026", IphonePrivacyPolicyText.EFFECTIVE)
    }

    @Test
    fun aRecordingIsSaidToBeCoveredOnlyWhereItIs() {
        assertTrue("and while the screen is recorded, mirrored or shared." in text(true))
        assertFalse("does not cover" in text(true))
        assertTrue("does not cover them while the screen is recorded, mirrored or shared" in text(false))
    }

    @Test
    fun itHasAndroidsSectionsInAndroidsOrder() {
        val iphone = IphonePrivacyPolicyText.sections(false)
        assertEquals(PrivacyPolicyText.sections.size, iphone.size)
        assertTrue(iphone.all { it.paragraphs.isNotEmpty() && it.paragraphs.none(String::isBlank) })
        for (same in listOf("In short", "Who we are", "Permissions", "Backup", "Website and iPhone waitlist", "Children", "Your rights", "Contact")) {
            assertEquals(PrivacyPolicyText.sections.indexOfFirst { it.heading == same }, iphone.indexOfFirst { it.heading == same }, same)
        }
    }

    @Test
    fun theMailCarriesOnlyTheAddressAndTheSubject() {
        assertEquals("mailto:$SUPPORT_EMAIL?subject=Cairn", supportMailAddress())
        assertEquals("1.0 (18)", VaultWords.versionLine("1.0", "18"))
        assertEquals("1.0", VaultWords.versionLine("1.0", ""))
        assertEquals(
            listOf("Help and Privacy", "Email Us", "Opens your mail app", "Privacy Policy", "Version", "The policy opens inside the app. No web page is opened."),
            with(VaultWords) { listOf(HELP, EMAIL_US, EMAIL_US_DETAIL, PRIVACY_POLICY, VERSION, POLICY_NOTE) },
        )
    }
}

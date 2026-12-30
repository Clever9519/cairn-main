package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.IOS_DRIVE_SYNC
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Owner, 2026-12-30: texts about Google Drive only where Drive is switched on, "Forgot PIN"'s line, and the restore's title. */
class IphoneDriveTextsTest {
    private val pages = IphoneFirstRunWords.ONBOARDING.flatMap { it.rows }
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun swift(path: String) = root.resolve("iosApp/Cairn/$path").readText()

    @Test
    fun theWelcomeNamesACloudBackupOnlyWithDriveOn() {
        val off = pages.map { IphoneDriveTexts.welcomeRow(it, drive = false) }
        assertTrue(off.any { it.title == "Works in Airplane Mode" && it.line == "Online only for Smart Search downloads, if you turn them on" })
        assertTrue(off.none { "cloud" in it.line || "Drive" in it.line })
        assertEquals(pages.map { listOf(it.symbol, it.title) }, off.map { listOf(it.symbol, it.title) }, "only that line differs")
        assertEquals(1, pages.zip(off).count { (a, b) -> a.line != b.line })
        assertEquals(pages, pages.map { IphoneDriveTexts.welcomeRow(it, drive = true) }, "with Drive on, as it was")
    }

    @Test
    fun oneSwitchForDriveAndItsTexts() {
        assertEquals(IOS_DRIVE_SYNC, IphoneDriveTexts.SHOWN)
        val auth = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/backup/drive/IosDriveAuth.kt").readText()
        assertTrue("val clientId: String? = if (!IOS_DRIVE_SYNC) null else" in auth, "off, nothing of Drive exists")
        val page = swift("Vault/BackupPage.swift")
        assertTrue("if IphoneDriveTexts.shared.SHOWN || backup.driveOn {\n                Toggle(" in page)
        assertTrue("if IphoneDriveTexts.shared.SHOWN {\n                section(V.ABOUT_DRIVE" in page)
        assertTrue("OnboardingRowView(row: IphoneDriveTexts.shared.welcomeRow(row: row))" in swift("Screens/SetupView.swift"))
    }

    private fun policy(drive: Boolean) = IphonePrivacyPolicyText.sections(coversRecording = false, drive = drive).flatMap { it.paragraphs }

    /** Owner's words of 2026-12-30: GitHub by name, no "once", and nothing of Google while Drive is off. */
    @Test
    fun thePolicySaysWhatThisBuildDoes() {
        val off = policy(drive = false)
        val on = policy(drive = true)
        for (text in off) assertFalse("Google" in text || "drive.appdata" in text || Regex("(?<!iCloud )Drive").containsMatchIn(text), text)
        for (both in listOf(
            "Smart Search: when you turn on one of its parts, Cairn downloads that part's model over an encrypted connection from GitHub, a company that belongs to Microsoft. " +
                "Like any website, GitHub sees your iPhone's internet address, and which file was asked for. Apart from that, nothing about you or your photos is sent. " +
                "Cairn checks the file before using it. The model stays on your iPhone, is not in your backups, and can be removed in Vault > Smart Search. " +
                "It is downloaded again only when you ask, for example after you removed it or when an update of Cairn needs a newer one.",
            "The folder can be on your iPhone, in iCloud Drive or in another company's app. If you choose a folder in iCloud Drive or another cloud service, that service uploads " +
                "the encrypted copy, not Cairn, and stores it under its own privacy policy.",
        )) assertTrue(both in off && both in on, both)
        for (only in listOf(
            "Internet: only to download the models for the parts of Smart Search you turn on.",
            "Backup: optional, encrypted before it is written to a folder you choose.",
            "Network: Cairn reads whether the iPhone is on Wi-Fi or mobile data, so a Smart Search download asks before it uses mobile data. It connects to nothing for this.",
            "To delete a folder backup, delete its file or folder in the Files app. Turning automatic backup off leaves the copy in the folder.",
        )) assertTrue(only in off && only !in on, only)
        for (only in listOf(
            "Internet: only for Google Drive backup, while it is on and while you turn it on, and to download the models for the parts of Smart Search you turn on.",
            "Network: Cairn reads whether the iPhone is on Wi-Fi or mobile data, so a Smart Search download asks before it uses mobile data, and so Google Drive backup can wait for Wi-Fi. It connects to nothing for this.",
        )) assertTrue(only in on && only !in off, only)
        assertTrue(off.any { it.endsWith("with automatic backup on, the name and place of your backup folder and when it was last used.") })
        assertEquals(on.size - 1, off.size, "only Drive's own paragraph goes")
        assertTrue((on + off).none { "once from Cairn's model host" in it })
    }

    @Test
    fun offlineVaultNamesDriveOnlyWithIt() {
        assertEquals(
            "Cairn works without the internet. It connects only to GitHub, to download the models for the parts of Smart Search you turn on. No account of ours, no ads, no analytics.",
            VaultWords.OFFLINE_DETAIL_NO_DRIVE,
        )
        assertEquals(if (IOS_DRIVE_SYNC) VaultWords.OFFLINE_DETAIL else VaultWords.OFFLINE_DETAIL_NO_DRIVE, IphoneDriveTexts.offlineDetail)
        assertTrue("line: IphoneDriveTexts.shared.offlineDetail" in swift("Vault/SettingsPages.swift"))
        assertTrue("drive = false)" in root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosHelp.kt").readText())
    }

    @Test
    fun howBackupsWorkNamesNoDriveWithoutThatPart() {
        for (text in listOf(VaultWords.BACKUP_NOTE, VaultWords.AUTOMATIC_NOTE, VaultWords.BY_HAND_NOTE, VaultWords.RESTORE_BODY, VaultWords.HOW_BACKUPS_WORK_LINE)) {
            assertFalse("Google" in text || "Drive" in text, text)
        }
    }

    @Test
    fun everythingIsBackOnlyWhereNothingIsMissing() {
        fun said(skipped: Int, notAllRead: Boolean = false) = RestoredSummary(3, 2, 1, 0, skipped, notAllRead = notAllRead).let { IphoneRestored.title(it) to IphoneRestored.whole(it) }
        assertEquals("Everything's back." to true, said(0))
        for (missing in listOf(said(1), said(40), said(0, notAllRead = true), said(2, notAllRead = true))) assertEquals("Not everything came back." to false, missing)
        val page = swift("Screens/Recovery.swift").substringAfter("struct RestoredView: View").substringBefore("private struct RestoredSign")
        assertTrue("RestoredSign(whole: IphoneRestored.shared.whole(summary: summary))" in page && "PageTitle(text: IphoneRestored.shared.title(summary: summary))" in page)
        assertFalse("RESTORED_TITLE" in page)
        assertTrue("whole ? \"checkmark.circle.fill\" : \"exclamationmark.triangle.fill\"" in swift("Screens/Recovery.swift"))
    }

    @Test
    fun forgotPinSaysToHaveTheWordsReady() {
        assertEquals("Have your 12 words in front of you. Leaving Cairn clears what you've typed.", VaultWords.WORDS_IN_FRONT)
        assertTrue("note: session.reason == RepairReason.forgot ? V.WORDS_IN_FRONT : nil," in swift("Screens/Recovery.swift").substringAfter("private struct RepairSteps"))
    }
}

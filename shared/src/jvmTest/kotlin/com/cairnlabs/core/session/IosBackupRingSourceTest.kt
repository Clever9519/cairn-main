package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.22 items 13 and 14 on iPhone, read as text: one source for ring and card, and Email Us gives nothing away. */
class IosBackupRingSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(path: String): String {
        val noBlock = ios.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    @Test
    fun theCardIsMadeFromTheRingAndFromNothingElse() {
        val tab = code("session/IosVaultTab.kt")
        assertEquals(1, Regex("iphoneBackupCard\\(backup\\.top\\)").findAll(tab).count())
        for (own in listOf("vaultStatus(", "lastBackupAt", "folderFails", "folderLine")) assertFalse(own in tab, own)
        val top = code("session/IosBackup.kt").substringAfter("val top: IphoneBackupTop").substringBefore("fun runMain()")
        assertTrue("if (!open) return IphoneBackupTop.GONE" in top)
        // The open area's own words, changes and file: never the phone's, which another area may own (T5).
        assertTrue("backupPageView(auto, now, vault.wordsSaved, changes = backupChanges(vault, now))" in top)
        assertTrue("vault.manifest.lastBackupAt" in top)
        assertFalse("host.lastAutoBackupAt" in top || "backups." in top)
    }

    /** The vault is not observed: without this the ring would go on saying "Backed up" after an item came in. */
    @Test
    fun anItemAddedWhileThePageShowsDrawsTheRingAnew() {
        val backup = code("session/IosBackup.kt")
        assertTrue("private var seen by mutableStateOf(backupChanges(vault, host.nowMillis()))" in backup)
        assertTrue("seen" in backup.substringAfter("fun watched()").substringBefore("return null"))
        assertTrue("seen = backupChanges(vault, host.nowMillis())" in backup.substringAfter("fun refresh()").substringBefore("fun left()"))
    }

    @Test
    fun emailUsBeginsNoGraceAndReadsNothing() {
        val open = code("IosAppHost.kt").substringAfter("internal fun openMail(").substringBefore("override fun nowMillis")
        assertTrue("supportMailAddress()" in open && "openURL(" in open)
        for (banned in listOf("grace", "canOpenURL", "openVault", "appVersion", "UIDevice")) assertFalse(open.contains(banned, ignoreCase = true), banned)
        val help = code("session/IosHelp.kt")
        assertTrue("UIPasteboard.generalPasteboard.string = SUPPORT_EMAIL" in help)
        assertEquals(1, help.split("UIPasteboard.generalPasteboard").size - 1, "only the address is ever copied")
        assertTrue("sections(coversRecording = COVER_WHILE_RECORDING)" in help, "the policy says what this build does")
        for (banned in listOf("UnlockedVaultV2", "openVault", "manifest", "grace")) assertFalse(banned in help, banned)
    }

    private fun swift(path: String): String {
        val noBlock = root.resolve("iosApp/Cairn/$path").readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    @Test
    fun thePageAndTheCardReadTheSharedValuesOncePerDrawing() {
        val page = swift("Vault/BackupPage.swift")
        assertEquals(1, Regex("\\bbackup\\.top\\b").findAll(page).count())
        assertTrue("let top: IphoneBackupTop = backup.top" in page.substringAfter("var body: some View {").substringBefore("List {"))
        assertTrue(".disabled(grey)" in page && "automatic(grey: top.switchesGrey)" in page)
        val vault = swift("Vault/VaultScreen.swift")
        assertEquals(1, Regex("\\btab\\.card\\b").findAll(vault).count())
        assertTrue("case .help: HelpPage(gallery: gallery, box: box)" in vault.substringAfter("func destination("))
    }

    @Test
    fun thePolicyIsReadInTheAppAndNothingIsOpened() {
        val help = swift("Vault/HelpPage.swift")
        assertTrue(".sheet(isPresented: \$reading)" in help)
        for (banned in listOf("openURL", "URL(", "Link(", "SafariView", "SFSafariViewController", "UIApplication", "AttributedString", "LocalizedStringKey", "markdown")) {
            assertFalse(banned in help, banned)
        }
        assertEquals(1, help.split("help.emailUs()").size - 1)
    }
}

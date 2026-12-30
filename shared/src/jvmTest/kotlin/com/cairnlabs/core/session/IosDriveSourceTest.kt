package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Build 22 (P33.14b): Google Drive backup on iPhone, read as text (Kotlin/Native and Apple's frameworks do not run on a PC).
 * - Rule 3: the Drive client opens connections (and, since 2026-12-25, the model downloader's `IosModelHttp`:
 *   IosModelSourceTest); it refuses anything but https to Google's Drive host, or, for the sign-in's own transport,
 *   exactly Google's token and revoke addresses. No proxy, no redirect, no cache, no cookies.
 * - Owner, 2026-12-24 ("the feature is called automatic backup"): sign in once; the renewal key in the Keychain, this
 *   device only, readable after the first unlock; nothing pops up when Google refuses it, the page offers Reconnect.
 */
class IosDriveSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val transport = code(ios.resolve("backup/drive/net/IosDriveTransport.kt"))
    private val auth = code(ios.resolve("backup/drive/IosDriveAuth.kt"))
    private val backups = code(ios.resolve("backup/auto/IosBackups.kt"))
    private val host = code(ios.resolve("IosAppHost.kt"))

    /**
     * The iPhone's network build check (CLAUDE.md rule 3 on iPhone): of our own code, only the Drive client and the
     * model downloader's connection (third exception, Owner 2026-12-25) open a connection, and no Swift does.
     */
    @Test
    fun onlyTheDriveClientAndTheModelDownloaderOpenConnections() {
        val kotlin = (ios.walkTopDown() + root.resolve("shared/src/iosLogic/kotlin").walkTopDown()).filter { it.isFile && it.extension == "kt" }.toList()
        val opening = kotlin.filter { f -> listOf("NSURLSession", "NSURLConnection", "CFStream", "nw_connection", "socket(", "URLSession").any { it in code(f) } }
        assertEquals(listOf("IosDriveTransport.kt", "IosModelHttp.kt"), opening.map { it.name }.sorted())
        val swift = root.resolve("iosApp").walkTopDown().filter { it.isFile && it.extension == "swift" }.toList()
        for (f in swift) for (banned in listOf("URLSession", "WKWebView", "SFSafariViewController", "NWConnection")) assertFalse(banned in code(f), "${f.name}: $banned")
    }

    @Test
    fun theTransportGoesOnlyWhereItIsAllowed() {
        val send = transport.substringAfter("override fun send(").substringBefore("private class NoRedirects")
        assertTrue(send.indexOf("if (!allowed(address)) throw IllegalStateException(NETWORK_REFUSED)") in 0 until send.indexOf("NSURL.URLWithString"))
        assertTrue("class IosDriveTransport(private val allowed: (String) -> Boolean = ::isDriveUrl)" in transport)
        assertTrue("ephemeralSessionConfiguration" in send && "connectionProxyDictionary = emptyMap<Any?, Any?>()" in send)
        assertTrue("URLCache = null" in send && "HTTPCookieStorage = null" in send && "URLCredentialStorage = null" in send)
        assertTrue("check(!NSThread.isMainThread)" in send)
        assertTrue(") = completionHandler(null)" in transport, "a redirect is refused: the 3xx comes back")
        assertFalse("println" in transport || "NSLog" in transport)
        // A failure carries nothing of Apple's error, which can hold the address.
        assertTrue("throw NetworkException(Exception(\"request failed\"))" in send)
    }

    @Test
    fun theSignInAsksForLittleAndKeepsTheKeyOnThisIphone() {
        assertTrue("private const val SCOPES = \"https://www.googleapis.com/auth/drive.appdata email\"" in auth)
        assertTrue("internal fun isGoogleSignInUrl(url: String): Boolean = url == TOKEN_URL || url == REVOKE_URL" in auth)
        assertTrue("IosDriveTransport(allowed = ::isGoogleSignInUrl)" in auth)
        assertTrue("\"code_challenge_method\" to \"S256\"" in auth && "items[\"state\"] != state" in auth, "PKCE and the state check")
        assertTrue("session.prefersEphemeralWebBrowserSession = true" in auth)
        assertTrue("KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK" in auth && "KeychainCodes.ACCOUNT_DRIVE_REFRESH" in auth)
        assertTrue("stored.fill(0)" in auth && "bytes.fill(0)" in auth, "the key's bytes are wiped after use")
        // Refused by Google: SIGNED_OUT, which the page shows as Reconnect. Nothing opens Google's page by itself.
        assertTrue("throw DestinationException(Problem.SIGNED_OUT)" in auth)
        assertEquals(1, Regex("ASWebAuthenticationSession\\(").findAll(auth).count())
        assertTrue("val release = if (withGrace) grace() else" in auth, "rule 5: Google's screens under the account grace, except a restore with no vault")
        assertTrue("com.cairnlabs.core.session.GraceKind.GOOGLE_ACCOUNT" in host)
    }

    @Test
    fun drivesRunsKeepAndroidsRules() {
        val copy = backups.substringAfter("private fun copyToDrive(").substringBefore("val sets = BackupSets(")
        assertTrue("!state.driveOnMobileData && !net.unmetered" in copy, "Wi-Fi only unless mobile data is allowed")
        assertTrue("runCatching { states.read().drive != null }.getOrDefault(false)" in backups, "the Drive gate: only while Drive backup is on")
        assertTrue("request.requiresNetworkConnectivity = true" in backups)
        assertTrue("driveRunner.cancel()" in backups.substringAfter("beforeForget = {"), "an erase stops Drive's run too")
        assertTrue("backups.driveRunner.cancel()" in host.substringAfter("override fun erase(): Boolean {"))
        val plist = root.resolve("iosApp/Cairn/Info.plist").readText()
        assertTrue("<string>\$(PRODUCT_BUNDLE_IDENTIFIER).drive</string>" in plist)
        assertTrue("<key>CairnGoogleClientID</key>\n\t<string>\$(GOOGLE_IOS_CLIENT_ID)</string>" in plist)
        assertTrue("GOOGLE_IOS_CLIENT_ID: \"\"" in root.resolve("iosApp/project.yml").readText(), "empty until Owner's client ID")
    }

    @Test
    fun thePageReconnectsQuietly() {
        val page = code(root.resolve("iosApp/Cairn/Vault/BackupPage.swift"))
        assertTrue("Button(V.DRIVE_RECONNECT) { backup.reconnectDrive() }" in page)
        assertTrue("Button(V.CONTINUE) { backup.confirmDrive() }" in page, "Google's page opens only from Continue")
        assertTrue(".disabled(grey || (!backup.driveSetUp && !backup.driveOn))" in page)
        assertFalse("authorize" in page)
    }

    /** Build 22 overnight: restore from Google Drive on a new iPhone, as Android's P10.9 / P35.20. */
    @Test
    fun aNewIphoneRestoresFromDrive() {
        val restore = host.substringAfter("newRestoreFlow").substringBefore("private fun connectDriveForRestore")
        assertTrue("permit = restorePermit" in restore)
        assertTrue("connectDrive = ::connectDriveForRestore" in restore)
        assertTrue("canRestoreFromDrive = backups.auth.configured" in restore)
        assertTrue("onJoinedDriveSet" in restore && "sharesSet = true" in restore)
        // No vault yet, so no grace; the sets go through the restore's gate.
        val connect = host.substringAfter("private fun connectDriveForRestore")
        assertTrue("withGrace = false" in connect.substringBefore("\n    }\n"))
        assertTrue("restoreGate(" in backups && "fun restoreSets(" in backups)
        assertTrue("if (withGrace) grace() else" in auth)
        val swift = code(root.resolve("iosApp/Cairn/Screens/Recovery.swift"))
        for (needed in listOf("session.canRestoreFromDrive", "session.chooseDrive()", "RestoreStep.chooseSet", "RestoreStep.otherPhones",
            "session.replaceOthers(replace: false)", "session.replaceOthers(replace: true)", "session.backToStart()", "session.downloadLine")) {
            assertTrue(needed in swift, needed)
        }
        assertFalse("not offered on iPhone yet" in swift)
    }
}

package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-29: "Find it" is hidden and blocked on iPhone. The host and Swift, read as text (neither runs on a PC): the
 * host says there is none and makes no flow, no route or text of the iPhone names it, and taking a vault back has one way in,
 * which goes through that host. What people see is in `FindItIsHiddenTest`. Android keeps it.
 */
class FindItSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val src = root.resolve("shared/src")

    private fun code(file: File): String =
        file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    private fun files(dir: File, ending: String): Map<String, String> =
        dir.walkTopDown().filter { it.isFile && it.extension == ending }.associate { it.relativeTo(root).path to code(it) }.also { assertTrue(it.isNotEmpty(), "$dir") }

    private val iphone = files(src.resolve("iosMain"), "kt") + files(src.resolve("iosLogic"), "kt")
    private val shared = files(src.resolve("commonMain"), "kt")
    private val swift = files(root.resolve("iosApp"), "swift")

    private fun using(texts: Map<String, String>, what: String) =
        texts.flatMap { (name, text) -> Regex(what).findAll(text).map { name.substringAfterLast('/') } }

    @Test
    fun theIphonesHostHasNoneAndMakesNone() {
        val host = iphone.getValue("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt")
        assertTrue("override val findsLostDecoy: Boolean get() = false\n" in host)
        assertTrue(Regex("override fun newDecoyFind\\(vault: UnlockedVaultV2\\): com\\.cairnlabs\\.core\\.protection\\.DecoyFindFlow\\? = null\\n").containsMatchIn(host))
        assertEquals(1, Regex("DecoyFindFlow").findAll(host).count(), "only the answer's type")
        val nav = shared.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt")
        assertTrue("override val findsLostDecoy get() = host.findsLostDecoy\n" in nav, "the navigation hears it")
    }

    @Test
    fun noOtherWayLeadsThere() {
        // The engine's call is made by the flow, the flow by a host, the session from the host's flow.
        assertEquals(listOf("DecoyFindFlow.kt", "DecoysV2.kt"), (using(shared, "\\badoptDecoy\\(") + using(iphone, "\\badoptDecoy\\(")).sorted())
        assertEquals(listOf("DecoyFindFlow.kt"), using(shared, "\\bDecoyFindFlow\\(") + using(iphone, "\\bDecoyFindFlow\\("))
        assertEquals(listOf("AppHost.kt", "FirstRunSessions.kt", "VaultApp.kt"), using(shared, "\\bnewDecoyFind\\(").sorted())
        assertEquals(listOf("IosAppHost.kt"), using(iphone, "\\bnewDecoyFind\\("))
        assertEquals(listOf("FirstRunSessions.kt", "VaultSessions.kt"), (using(shared, "\\bDecoyFindSession\\(") + using(iphone, "\\bDecoyFindSession\\(")).sorted())
        assertTrue("host.openVault()?.let { host.newDecoyFind(it) }?.let { DecoyFindSession(it, hooks, shuffle) }" in
            shared.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/firstrun/FirstRunSessions.kt"))
        // The Compose page leaves at once with no flow, and its page is only ever set by the row.
        val app = shared.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").substringAfter("private fun DecoyFind(").substringBefore("@Composable")
        assertTrue(app.indexOf("if (flow == null)") in 0 until app.indexOf("DecoyFindScreen("))
        assertEquals(emptyList(), using(iphone, "DECOY_FIND"))
        assertEquals(emptyList(), using(shared, "(page = |openPage\\()Page\\.DECOY_FIND"))
        // No "start again" either.
        assertEquals(listOf("DecoysV2.kt"), using(shared, "\\bclaimAllAreas\\(") + using(iphone, "\\bclaimAllAreas\\("))
    }

    @Test
    fun theRowNeverOffersIt() {
        val tab = iphone.getValue("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosVaultTab.kt")
        assertTrue("private fun coercion() = ProtectionModel.of(vault.manifest, kind = kind)\n" in tab)
        assertEquals(1, Regex("ProtectionModel\\.of\\(").findAll(tab).count())
        assertTrue("DecoyStatus.CANT, DecoyStatus.MAY_BE_LOST -> null" in tab)
        assertFalse("\"find\"" in tab)
        assertEquals(emptyList(), using(iphone, "decoyMayBeLost|childrenMayBeLost"))
    }

    /** Its page stays in Swift, unused, for the day it may come back: nothing names it but itself. */
    @Test
    fun swiftHasNoRouteAndNoWordOfIt() {
        assertEquals(emptyList(), using(swift, "decoyFind\\b|\"find\"|newDecoyFind|adoptDecoy|DecoyFindFlow|DECOY_FIND"))
        assertEquals(listOf("SecretPages.swift"), using(swift, "\\bDecoyFindPage\\b"), "declared, never shown")
        assertEquals(listOf("SecretPages.swift"), using(swift, "\\bopenDecoyFind\\("))
        assertEquals(listOf("SecretPages.swift", "SecretPages.swift"), using(swift, "\\bDecoyFindSteps\\b"))
        assertTrue("openDecoyFind(" in swift.getValue("iosApp/Cairn/Vault/SecretPages.swift").substringAfter("struct DecoyFindPage").substringBefore("struct DecoyFindSteps"))
        // Nor in a text file of the app.
        val texts = root.resolve("iosApp").walkTopDown().filter { it.extension in setOf("strings", "xcstrings", "plist") }.toList()
        for (f in texts) assertFalse(Regex("find (it|my decoy|your decoy)", RegexOption.IGNORE_CASE).containsMatchIn(f.readText()), f.name)
    }

    @Test
    fun androidKeepsIt() {
        val android = code(src.resolve("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
        assertFalse("findsLostDecoy" in android)
        assertTrue("override fun newDecoyFind(vault: UnlockedVaultV2): com.cairnlabs.core.protection.DecoyFindFlow =" in android)
        assertTrue("val findsLostDecoy: Boolean get() = true\n" in shared.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/AppHost.kt"))
    }
}

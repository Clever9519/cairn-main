package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.1: search and "Email us", read as text (neither a screen nor an intent can run on a JVM). */
class TesterFixesSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val src = root.resolve("shared/src")

    private fun text(path: String) = src.resolve(path).readText().replace("\r\n", "\n")
    private fun ui(name: String) = text("commonMain/kotlin/com/cairnlabs/core/ui/$name")

    @Test
    fun everySearchableTabHasTheFixedFieldAndShowsOnlyResults() {
        for (name in listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt")) {
            val screen = ui(name)
            assertTrue(Regex("""SearchTopBar\(search, onLock, onLockdown, originKey = EmberKeys\.search\([^()]+\)\) else LargeFlexibleTopAppBar\(""").containsMatchIn(screen), "$name: a solid bar, not a title that fades")
            assertFalse("SearchField(" in screen, "$name: the field is only in that bar")
            assertTrue("aboveKeyboard(searching)" in screen, "$name: results end above the keyboard")
            assertTrue("listBottom(searching, " in screen, name)
            assertTrue("!searching" in screen, "$name: nothing else while searching")
        }
        for (name in listOf("AudioScreens.kt", "NoteScreens.kt")) assertTrue("if (!searching) tabs(" in ui(name), "$name: no tab bar over the results")
        for (name in listOf("GalleryScreen.kt", "FileScreens.kt")) assertTrue("!selecting && !searching" in ui(name), "$name: no tab bar over the results")
        assertTrue("visible = camera && !searching" in ui("GalleryScreen.kt"), "no floating buttons")
        assertTrue("val showGetStarted = getStarted != null && !selecting && !searching" in ui("GalleryScreen.kt"))
    }

    @Test
    fun theAddressIsWrittenOnce() {
        val uses = src.walk().filter { it.isFile && it.extension == "kt" && "Test" !in it.invariantSeparatorsPath.substringAfter("shared/src/") }
            .sumOf { it.readText().split(SUPPORT_EMAIL).size - 1 }
        assertEquals(1, uses)
    }

    @Test
    fun emailUsBeginsNoGraceAndSendsOnlyTheAddressAndSubject() {
        val host = text("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val body = host.substringAfter("override fun emailUs(): Boolean {").substringBefore("\n    }\n")
        assertFalse(body.contains("grace", ignoreCase = true))
        assertEquals(listOf("EXTRA_EMAIL", "EXTRA_SUBJECT"), Regex("EXTRA_[A-Z_]+").findAll(body).map { it.value }.toList())
        assertFalse("openVault" in body)
        assertFalse("openVault" in ui("HelpPrivacy.kt"), "the same in a decoy: nothing here reads the vault")
    }
}

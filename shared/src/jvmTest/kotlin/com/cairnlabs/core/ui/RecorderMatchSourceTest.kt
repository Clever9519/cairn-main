package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P32.4: the recorder opened from the Record shortcut looks as the vault's own recorder, apart from what P23.4 and
 * P26.6 chose (no name, note or star; the locked line; the Saved page).
 */
class RecorderMatchSourceTest {

    /** Line endings vary with the checkout; the patterns below use \n. */
    private fun File.text(): String = readText().replace("\r\n", "\n")

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private val record = root.resolve("androidApp/src/main/kotlin/app/fl/RecordCapture.kt").text()

    @Test
    fun bothRecordersDrawTheSameScreen() {
        val locked = ui.resolve("LockedRecorderScreen.kt").text()
        assertTrue("RecorderScreen(model, " in locked && "locked = true)" in locked, "the vault's recorder screen, not a copy")
        val vaultApp = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").text()
        assertTrue("com.cairnlabs.core.ui.RecorderScreen(" in vaultApp)
        // One recorder screen in the app.
        val defs = ui.walk().filter { it.extension == "kt" }.count { "fun RecorderScreen(" in it.text() }
        assertEquals(1, defs)
    }

    @Test
    fun theShortcutRecorderTakesTheVaultsThemeAndFont() {
        val vaultApp = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").text()
        assertTrue("VaultTheme(dark = dark, font = host.brandFont)" in vaultApp && "val dark = isSystemInDarkTheme()" in vaultApp)
        val theme = ui.resolve("LockedRecorderScreen.kt").text().substringAfter("fun LockedRecorderTheme(").substringBefore("\n}")
        assertTrue("val dark = isSystemInDarkTheme()" in theme, "follows the phone's light or dark setting")
        assertTrue("SideEffect { lightBars(!dark) }" in theme, "bar icons match the theme")
        assertTrue("VaultTheme(dark = dark, font = font" in theme)
        assertTrue("LockedRecorderTheme(\n                font = app.host.brandFont," in record, "the bundled Inter, as the vault")
        val bars = record.substringAfter("lightBars = { light ->").substringBefore("},")
        assertTrue("isAppearanceLightStatusBars = light" in bars && "isAppearanceLightNavigationBars = light" in bars)
        assertFalse("VaultTheme(dark = true)" in record, "no longer always dark")
        assertFalse("isAppearanceLightStatusBars = false" in record)
    }

    @Test
    fun theLockedRecorderAlwaysSaysItIsLockedAndOffersNoNameNoteOrStar() {
        val audio = ui.resolve("AudioScreens.kt").text()
        val screen = audio.substringAfter("fun RecorderScreen(").substringBefore("internal const val RECORDER_TITLE")
        assertTrue("if (locked) {\n                        LockedRecorderBadge()" in screen, "shown whenever locked, active or not")
        assertTrue("if (active && !locked) {\n                        RecordingNameField(" in screen, "no name or note")
        assertTrue("if (active && !locked) {\n                        VaultIconButton(" in screen, "no star")
        val badge = audio.substringAfter("private fun LockedRecorderBadge()").take(600)
        assertTrue("VaultIcons.Lock" in badge && "LockedRecorderText.BADGE" in badge)
    }

    @Test
    fun theWindowStaysSecureAndLocked() {
        // Rules 4–6 unchanged: a LockedWindow (FLAG_SECURE first, the vault behind locked), recording into the inbox.
        assertTrue("class RecordCapture : LockedWindow()" in record)
        assertTrue("RecordingDraft.inInbox(" in record)
        val window = root.resolve("androidApp/src/main/kotlin/app/fl/LockedWindow.kt").text()
        assertTrue("drawBehindSystemBars(alwaysDark = true)" in window, "the locked camera's windows stay dark")
    }
}

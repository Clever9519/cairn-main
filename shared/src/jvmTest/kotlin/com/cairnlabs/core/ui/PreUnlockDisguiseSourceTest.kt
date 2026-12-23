package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P21 review, question 24: the screens shown before an unlock take their name from [AppLook], so a disguise holds
 * there, and the fingerprint prompt carries no app name.
 */
class PreUnlockDisguiseSourceTest {

    private val shared: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src")

    private fun source(path: String): String = shared.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun unlockAndWelcomeNeverPrintTheFixedAppName() {
        for (f in listOf("commonMain/kotlin/com/cairnlabs/core/ui/UnlockScreens.kt", "commonMain/kotlin/com/cairnlabs/core/ui/SetupScreens.kt")) {
            val text = source(f)
            assertFalse(text.contains("VAULT_APP_NAME"), "$f must name the app through AppLook")
            assertTrue(text.contains("look.name"), "$f shows the look's name")
            assertTrue(text.contains("look.showCat"), "$f draws the cat only for the app's own look")
        }
    }

    /** P24.R and P31: setup's pieces (the value pages' words and pictures, the pad cat) hold the disguise too. */
    @Test
    fun setupPiecesTakeTheLook() {
        val setup = source("commonMain/kotlin/com/cairnlabs/core/ui/SetupScreens.kt")
        assertTrue(setup.contains("if (setup && look.showCat) {"), "the pad's cat only for the app's own look")
        assertTrue(setup.contains("valueBody(p.body, look)"), "the value pages' words take the look's name")
        assertTrue(setup.contains("valueBody(step.title, look)") && setup.contains("valueBody(step.line, look)"))
        assertTrue(setup.contains("HeroScene(time, still = !animationsOn(), cat = look.showCat, name = look.name,"))
        assertTrue(setup.contains("BackupScene(t, cat = look.showCat,"))
        assertTrue(setup.contains("HowArt.entries[i],\n                            t,\n                            look.showCat,"))
        assertTrue(setup.contains("if (look.showCat) {\n                    HowSideCat("))
        // The PIN capture carries the app's name and cat.
        val hero = source("commonMain/kotlin/com/cairnlabs/core/ui/onboarding/HeroScene.kt")
        val pane = hero.substringAfter("private fun DrawScope.pinPane(").substringBefore("private fun DrawScope.shutter(")
        assertTrue(pane.contains("ClipOp.Difference) { picture(capture,"), "under a disguise the strip is never drawn")
        assertEquals(1, Regex("OnbImage[.]UNLOCK").findAll(hero).count(), "the capture is drawn nowhere else")
        assertTrue(setup.contains("ValuePageContent(pager, i, look, compact, pageHeight)"))
        assertTrue(setup.contains("purpose = SecretPurpose.SETUP, look = look)"))
    }

    @Test
    fun theFingerprintPromptUsesTheNamelessTitle() {
        val text = source("androidMain/kotlin/com/cairnlabs/core/unlock/AndroidFingerprint.kt")
        assertFalse(text.contains("VAULT_APP_NAME"))
        assertTrue(text.contains("title = FINGERPRINT_PROMPT_TITLE"))
    }

    @Test
    fun bothScreensAreGivenTheLookFromThePhone() {
        val app = source("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")
        assertTrue(Regex("""look = look,""").containsMatchIn(app), "the unlock screen gets the look")
        assertTrue(app.contains("look = remember(host) { appLookOf(host) }"), "the setup screen gets the look")
    }
}

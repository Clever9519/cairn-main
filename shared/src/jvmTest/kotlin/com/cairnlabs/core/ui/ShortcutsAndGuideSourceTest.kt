package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P23.5, P23.6: wiring that only the Android host and the root composable hold, read from the source. */
class ShortcutsAndGuideSourceTest {

    private fun source(path: String) = File("src/$path").readText().replace("\r\n", "\n")

    private val host = source("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
    private val app = source("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")

    @Test
    fun newVaultsAndNewDecoysGetTheStarterFolders() {
        val setup = host.substringAfter("override fun newSetupFlow").substringBefore("override fun newUnlockFlow")
        val decoy = host.substringAfter("override fun newDecoySetup").substringBefore("override fun deleteDecoy")
        assertTrue("starterFoldersAt = ::nowMillis" in setup)
        assertTrue("starterFoldersAt = ::nowMillis" in decoy)
    }

    /**
     * P24.5: the post-setup shortcuts page is gone; the shortcut is offered on setup's sheet. P24.R (Owner 2026-12-04):
     * free during the trial, Pro after: setup's sheet is not offered once Pro has ended, and Get started's Add asks for
     * Pro then (Get started can outlive the trial), as Vault settings does.
     */
    @Test
    fun theShortcutIsOfferedBeforeTheVaultAndIsProAfterTheTrial() {
        assertFalse("OfferShortcuts" in app || "ShortcutsScreen" in app || "nav.shortcuts" in app)
        val add = app.substringAfter("com.cairnlabs.core.guide.GuideTask.SHORTCUTS ->").substringBefore("com.cairnlabs.core.guide.GuideTask.BACKUP")
        assertTrue("if (host.proAllows(com.cairnlabs.core.pro.ProFeature.CAPTURE_WHILE_LOCKED))" in add)
        assertTrue("guideNeedsPro = true" in add)
        assertTrue("if (guideNeedsPro)" in app)
        val setup = host.substringAfter("override fun newSetupFlow").substringBefore("override fun newUnlockFlow")
        assertTrue("shortcutControl = cameraWhileLocked" in setup)
        assertTrue("proEnded = ::proHasEnded" in setup)
        assertTrue(setup.indexOf("captureWhileLockedOff()") < setup.indexOf("shortcutControl"), "turned off as the flow is made, before any Add")
        val nav = source("commonMain/kotlin/com/cairnlabs/core/AppNav.kt") // P33.7
        assertTrue("firstShotProof = false" in nav.substringAfter("class HomeNav").substringAfter("fun locked()").substringBefore("\n    }"), "the proof line goes with a lock")
    }

    /** Owner 2026-12-27: the sixth step is done once the introduction or Smart search's page was open, from anywhere. */
    @Test
    fun smartSearchsStepIsTickedByItsPagesAndCountedOnlyWhereItIs() {
        assertTrue("SmartSeen(host)" in app.substringAfter("Page.SMART_INTRO -> {").substringBefore("SmartIntroPage("))
        assertTrue("if (smartShowing) SmartSeen(host)" in app)
        assertTrue("GuideTask.shown(host.smartSearchAvailable)" in app)
        for (file in listOf(app, source("commonMain/kotlin/com/cairnlabs/core/ui/GetStarted.kt"))) assertFalse("GuideTask.entries" in file, "every place counts what is shown")
    }

    @Test
    fun noGraceIsTakenForTheLaunchersQuestion() {
        // Rule 5: if the question counted as leaving the app, the vault would lock. Nothing holds it open.
        val android = source("androidMain/kotlin/com/cairnlabs/core/protection/AndroidCameraWhileLocked.kt")
        assertFalse("Grace" in android)
        assertFalse("Grace" in source("commonMain/kotlin/com/cairnlabs/core/protection/ShortcutPinFlow.kt"))
    }

    /** P23.9: the switch is a component's state, which outlives a vault; the erases turn it off, and every new vault until it exists. */
    @Test
    fun captureWhileLockedIsOffAfterAnEraseAndInEveryNewVault() {
        assertTrue("runCatching { androidCameraWhileLocked.set(false) }" in host)
        val setup = host.substringAfter("override fun newSetupFlow").substringBefore("override fun newUnlockFlow")
        assertTrue("captureWhileLockedOff()" in setup, "a new vault")
        val restore = host.substringAfter("override fun newRestoreFlow").substringBefore("restorePermit")
        assertTrue("captureWhileLockedOff()" in restore, "a restored vault")
        // P12.2 (Owner 2026-12-08): on again once the restored vault exists, by RestoreFlow, as SetupFlow does.
        val restoreFlow = host.substringAfter("override fun newRestoreFlow").substringBefore("private val restorePermit")
        assertTrue("shortcutControl = cameraWhileLocked" in restoreFlow)
        assertTrue("onErasing = { captureWhileLockedOff() }" in host, "the duress erase")
        val eraser = host.substringAfter("fun androidVaultEraser(").substringBefore("\n    })")
        assertTrue("AndroidCameraWhileLocked(context).set(false)" in eraser, "the auto-wipe, and one finished at launch")
        assertTrue("androidVaultEraser(appContext, files)" in host)
        assertTrue("androidVaultEraser(this, files)" in File("../androidApp/src/main/kotlin/app/fl/App.kt").readText())
    }

    /** P23.9: Camera and Record from Settings; Camera alone from setup's sheet (P24.5) and Get started. */
    @Test
    fun scanIsOfferedNowhere() {
        assertTrue("for (kind in com.cairnlabs.core.protection.LockedShortcut.OFFERED)" in source("commonMain/kotlin/com/cairnlabs/core/ui/SettingsScreens.kt"))
        assertTrue("flow.start(listOf(com.cairnlabs.core.protection.LockedShortcut.CAPTURE))" in app, "Get started")
        assertTrue("shortcutPins?.start(listOf(LockedShortcut.CAPTURE))" in source("commonMain/kotlin/com/cairnlabs/core/setup/SetupFlow.kt"), "onboarding")
    }

    @Test
    fun turningOnForShortcutsAsksNoTileQuestion() {
        val android = source("androidMain/kotlin/com/cairnlabs/core/protection/AndroidCameraWhileLocked.kt")
        val turnOn = android.substringAfter("override fun turnOnForShortcuts()").substringBefore("\n")
        assertTrue("control.set(true)" in turnOn)
        assertFalse("askToAddTile" in turnOn)
    }
}

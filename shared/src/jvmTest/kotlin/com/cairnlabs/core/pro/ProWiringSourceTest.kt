package com.cairnlabs.core.pro

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P11.1c: the Android wiring no JVM test can run, held by its source. */
class ProWiringSourceTest {

    private val android: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core")

    // P25.3: line endings made one, so a checkout with CRLF (Windows worktrees) reads like CI's LF one.
    private fun source(path: String) = android.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun theThreeTrialHooksAndTheMinuteClockAreWired() {
        val host = source("AndroidAppHost.kt")
        assertEquals(2, Regex("""startTrial = pro::startTrial""").findAll(host).count(), "setup and restore")
        assertTrue("onVaultOpened = pro::vaultOpened" in host)
        assertTrue("pro.unlocked()" in host)
    }

    @Test
    fun theLockDriverCountsNeitherStartNorStopOfAnUncountedActivity() {
        val driver = source("session/AndroidLockDriver.kt")
        assertTrue("count.started(uncounted(activity))" in driver)
        assertTrue("count.stopped(uncounted(activity)," in driver)
        assertTrue("activity.javaClass.name in PLAY_PROXY_ACTIVITIES" in driver)
    }

    @Test
    fun billingGetsNothingAboutTheOwnerAndTakesPendingPurchases() {
        val billing = source("pro/PlayBilling.kt")
        assertFalse("setObfuscatedAccountId" in billing)
        assertFalse("setObfuscatedProfileId" in billing)
        assertTrue("enableOneTimeProducts()" in billing)
        assertTrue("enableAutoServiceReconnection()" in billing)
    }

    @Test
    fun billingIsUsedInOneFileOnly() {
        val users = android.walkTopDown().filter { it.extension == "kt" && "com.android.billingclient.api." in it.readText() }
            .map { it.name }.toSet()
        assertEquals(setOf("PlayBilling.kt"), users)
    }

    private val root: File = File(System.getProperty("vault.testvectors")!!).parentFile

    @Test
    fun theLockedChecksReadWhetherProHasEnded() {
        val host = source("AndroidAppHost.kt")
        assertTrue("proEnded = ::proHasEnded" in host, "the intruder photo and the history note")
        assertTrue("val canSave = !proHasEnded()" in host && "lockedShare.arrived(ready, canSave)" in host, "save while locked")
        // P23.3: the camera and the scanner share LockedWindow's gate.
        val window = root.resolve("androidApp/src/main/kotlin/app/fl/LockedWindow.kt").readText().replace("\r\n", "\n")
        val check = window.indexOf("AndroidPro.hasEnded(this)")
        assertTrue(window.indexOf("app.lock.lockNow()") in 0 until check, "a vault behind a grace is locked first")
        assertTrue(check < window.indexOf("watchScreen()\n        open()"), "before any camera")
        assertTrue("Main::class.java" in window, "the unlock screen instead")
        assertTrue("class Capture : LockedWindow()" in root.resolve("androidApp/src/main/kotlin/app/fl/Capture.kt").readText())
        // The tile and the shortcut both open Capture, so its one check covers them.
        assertTrue("AndroidCameraWhileLocked.LOCKED_CAMERA" in root.resolve("shared/src/androidMain/kotlin/app/fl/CaptureTile.kt").readText())
    }

    @Test
    fun everyUnlockRunsTheDowngradeBeforeTheVaultIsHandedOver() {
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText() // P33.7
        val opened = app.substringAfter("fun opened(vault: UnlockedVaultV2").substringBefore("fun upgrade(")
        assertTrue(opened.indexOf("host.proDowngrade()") in 0 until opened.indexOf("host.vaultReady(vault)"))
    }

    /** P27.7 (S4): neither Pro moment is a line of the unlock notice; both are cards, set once at the unlock. */
    @Test
    fun theTrialsLastDayAndTheTurnedOffFeaturesAreCardsNotNoticeLines() {
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText() // P33.7
        val opened = app.substringAfter("fun opened(vault: UnlockedVaultV2").substringBefore("fun upgrade(")
        assertTrue("proCards.set(lastDay = trial?.lastDay == true" in opened)
        assertFalse("proOff, trial" in opened, "the downgrade lines are not joined into the notice")
        assertFalse("trial?.card" in opened)
        // The once-only calls are still made exactly once, at the unlock.
        assertEquals(1, Regex("host[.]proDowngrade[(][)]").findAll(opened).count())
        assertEquals(1, Regex("proAtUnlock[(][)]").findAll(opened).count())
        assertTrue("override fun proAtUnlock() = host.proPaywall?.atUnlock()" in app, "the paywall's own, once")
        assertTrue("proCards.clear()" in app.substringAfter("fun locked() {").substringBefore("\n    }"), "a lock clears the cards")
    }

    /** P27.7 (S16): turning the switch on never asks the phone to add the tile; only the row's tap does. */
    @Test
    fun theTileQuestionIsAskedOnlyFromItsRow() {
        val android = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/protection/AndroidCameraWhileLocked.kt").readText()
        val set = android.substringAfter("override fun set(on: Boolean)").substringBefore("override fun canAddTile")
        assertFalse("askToAddTile" in set)
        assertTrue("override fun addTile() = askToAddTile()" in android)
        assertEquals(2, Regex("askToAddTile[(][)]").findAll(android).count(), "its definition, and addTile")
    }

    @Test
    fun everyTurnOnPointAsks() {
        val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
        val settings = ui.resolve("ui/SettingsScreens.kt").readText()
        assertEquals(3, Regex("""withPro\(ProFeature\.CAPTURE_WHILE_LOCKED""").findAll(settings).count(), "the switch, Add to home screen and Add to Quick Settings")
        assertTrue("n != 0 && !proAllows(ProFeature.INTRUDER_PHOTO)" in settings)
        val app = ui.resolve("VaultApp.kt").readText()
        assertTrue("it && !host.proAllows(com.cairnlabs.core.pro.ProFeature.UNLOCK_HISTORY)" in app)
        assertTrue("host.proAllows(com.cairnlabs.core.pro.ProFeature.DISGUISE)" in app)
        assertTrue("proAllows = host::proAllows" in app)
        assertTrue("disguiseNeedsPro(picked, allowsDisguise())" in ui.resolve("ui/DisguiseScreens.kt").readText())
    }

    /**
     * P23.1: setting up a decoy or a duress PIN, and changing the duress PIN, ask. Nothing else about them does:
     * opening, erasing, finding, deleting and removing one already set up never depend on Pro.
     */
    @Test
    fun onlyTheDecoyAndDuressSetupAndChangeAsk() {
        val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
        val app = ui.resolve("VaultApp.kt").readText()
        assertEquals(1, Regex("""proAllows\(com\.cairnlabs\.core\.pro\.ProFeature\.DECOY\)""").findAll(app).count(), "setup")
        assertEquals(2, Regex("""proAllows\(com\.cairnlabs\.core\.pro\.ProFeature\.DURESS_PIN\)""").findAll(app).count(), "setup and change")
        val screens = ui.resolve("ui/ProtectionScreens.kt").readText()
        assertTrue("if (allowsSetup()) flow.begin() else needsPro = true" in screens)
        assertTrue("if (allowsChange()) onChange() else needsPro = true" in screens)
        assertEquals(2, Regex("""allowsSetup\(\)""").findAll(screens).count(), "the two setups")
        assertEquals(1, Regex("""allowsChange\(\)""").findAll(screens).count())
        val settings = ui.resolve("ui/SettingsScreens.kt").readText()
        // P26.4 (H2): the Disguise and decoy page carries one Pro banner instead of a tag on every row.
        assertTrue("ProBanner(" in settings.substringAfter("VaultGroup.PRIVACY -> GroupPage(group, grouped = false)"))
    }

    /** Plan §6.1 and P23.1: the decoy's and duress's own code knows nothing of Pro; only the screens' buttons ask. */
    @Test
    fun theDecoyAndDuressCodeNeverAsksAboutPro() {
        val common = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
        val files = common.walkTopDown().filter { it.extension == "kt" && Regex("Decoy|Duress|Lockdown|Coercion").containsMatchIn(it.name) }.toList()
        assertTrue(files.size >= 3, "found ${files.map { it.name }}")
        for (f in files) assertFalse("com.cairnlabs.core.pro." in f.readText(), f.name)
    }

    /** P11.3c: one Pro sheet, opened from every gate; the store is held by the sheet, never by a screen. */
    @Test
    fun everyGateOpensTheOneProSheet() {
        val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
        fun text(path: String) = ui.resolve(path).readText()
        val app = text("VaultApp.kt")
        assertTrue("ProReason.Limit(it)" in app, "a refused add")
        assertTrue("ProReason.Feature(com.cairnlabs.core.pro.ProFeature.UNLOCK_HISTORY)" in app)
        assertTrue("ProReason.TrialEnded" in app && "host.proPaywall?.atUnlock()" in text("AppNav.kt"))
        assertTrue("ProReason.Feature(it)" in text("ui/SettingsScreens.kt"))
        assertTrue("ProReason.Feature(com.cairnlabs.core.pro.ProFeature.DISGUISE)" in text("ui/DisguiseScreens.kt"))
        for (screen in listOf("ui/GalleryScreen.kt", "ui/FileScreens.kt")) {
            assertTrue("ProSheet(ProReason.None)" in text(screen) && "getProAction(import, onGetPro)" in text(screen), screen)
        }
        val openers = ui.walkTopDown().filter { it.extension == "kt" && "openPaywall" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("ProStatus.kt", "ProPaywall.kt", "PlayPurchases.kt"), openers)
        assertTrue("override val proPaywall" in source("AndroidAppHost.kt"))
    }

    /** P23.7: only the Cairn Pro row's sheet carries the offer, and the address is written once. */
    @Test
    fun theOfferIsOpenedFromTheProRowAloneAndTheAddressIsOneConstant() {
        val common = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
        val sources = common.walkTopDown().filter { it.extension == "kt" }.toList()
        // P26.3 (C1): the offer sits behind "Get Pro for free" (P32.7) on the paywall alone.
        assertEquals(listOf("ProSheet.kt"), sources.filter { "OtherWaysSheet {" in it.readText() }.map { it.name })
        assertTrue(sources.none { "proPage" in it.readText() })
        assertEquals(1, sources.sumOf { Regex("cairn.support").findAll(it.readText()).count() })
    }

    /** P11.4: the pretend Play is the debug build's alone. The release build check reads its R8 map as well. */
    @Test
    fun onlyTheDebugBuildHasAPretendStore() {
        val fake = Regex("FakePlay|FakePurchaseStore|FakeBilling|fakeplay")
        val shipped = (root.resolve("shared/src").listFiles().orEmpty().filter { it.name.endsWith("Main") } +
            root.resolve("androidApp/src/main") + root.resolve("androidApp/src/release"))
        val users = shipped.flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" && fake.containsMatchIn(it.readText()) }.toList() }
        assertEquals(emptyList(), users.map { it.name })

        val app = root.resolve("androidApp/src")
        assertTrue("billingLink = billingLinkFactory(this)" in app.resolve("main/kotlin/app/fl/App.kt").readText())
        assertTrue("BillingLinkFactory? = null\n" in app.resolve("release/kotlin/app/fl/StoreBuild.kt").readText().replace("\r", ""))
        assertTrue("FakePlayLink(" in app.resolve("debug/kotlin/app/fl/StoreBuild.kt").readText())
        assertTrue("billingLink?.invoke(context.applicationContext, activity) ?: PlayBilling(context, activity)" in source("pro/AndroidPro.kt"))
    }
}

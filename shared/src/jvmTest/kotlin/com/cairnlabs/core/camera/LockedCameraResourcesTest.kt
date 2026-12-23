package com.cairnlabs.core.camera

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * P17.2: the source manifest gives the locked camera no more than it may have (the merged release manifest has
 * the same checks in `androidApp/build.gradle.kts`, task `verify<Variant>ManifestLockedCamera`, wired into `check`).
 */
class LockedCameraResourcesTest {

    private val app: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("androidApp/src/main")
    private val android = "http://schemas.android.com/apk/res/android"

    private fun application(): Element {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = f.newDocumentBuilder().parse(app.resolve("AndroidManifest.xml")).documentElement
        return root.kids("application").single()
    }

    private fun Element.attr(name: String): String? = getAttributeNS(android, name).takeIf { it.isNotEmpty() }

    private fun Element.kids(tag: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    @Test
    fun theLockedCameraIsReachableOnlyFromTheAppItselfAndShowsOverTheLockScreen() {
        val camera = application().kids("activity").single { it.attr("name") == "app.fl.Capture" }
        assertEquals("false", camera.attr("exported"), "only the app's own tile and shortcut start it")
        assertTrue(camera.kids("intent-filter").isEmpty(), "no launcher entry, no share target")
        assertEquals("true", camera.attr("showWhenLocked"))
        assertEquals("true", camera.attr("excludeFromRecents"))
        assertEquals("false", camera.attr("resizeableActivity"))
        assertTrue(camera.attr("launchMode") in setOf("singleTask", "singleInstance"), "review M6: a task of its own")
        val main = application().kids("activity").single { it.attr("name") == "app.fl.Main" }
        assertNotEquals(main.attr("taskAffinity"), camera.attr("taskAffinity"), "never in the vault's task")
        assertTrue(!camera.attr("taskAffinity").isNullOrBlank())
        assertTrue(application().kids("activity-alias").none { it.attr("targetActivity") == "app.fl.Capture" })
    }

    /** Plan E1: the tile cannot be added until "Camera while locked" is on; its component state is the switch. */
    /**
     * P12.3b 4.2: a fold, split screen or a pop-up window changes the smallest width; without it in `configChanges`
     * every activity is recreated and loses its screen state (setup's words on screen start over).
     */
    @Test
    fun everyActivityThatHandlesSizeChangesAlsoHandlesTheSmallestWidth() {
        val handling = application().kids("activity").filter { it.attr("configChanges")?.contains("screenSize") == true }
        assertEquals(4, handling.size, "the four activities")
        for (a in handling) {
            assertTrue("smallestScreenSize" in a.attr("configChanges")!!.split('|'), "${a.attr("name")}")
        }
    }

    @Test
    fun theCaptureTileIsDisabledAtInstallAndBoundOnlyByTheSystem() {
        val tile = application().kids("service").single { it.attr("name") == "app.fl.CaptureTile" }
        assertEquals("false", tile.attr("enabled"))
        assertEquals("true", tile.attr("exported"))
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.attr("permission"))
        val actions = tile.kids("intent-filter").flatMap { f -> f.kids("action").mapNotNull { it.attr("name") } }
        assertEquals(listOf("android.service.quicksettings.action.QS_TILE"), actions)
        assertEquals("@string/capture_label", tile.attr("label"))
    }

    /** The tile's and the shortcut's name is "Capture" whatever the disguise (P15.4): one string, and the code's word. */
    @Test
    fun theLabelIsCaptureAndTheIconsExist() {
        val res = app.parentFile.parentFile.parentFile.resolve("shared/src/androidMain/res")
        val strings = res.resolve("values/capture.xml").readText()
        assertTrue("<string name=\"capture_label\">${com.cairnlabs.core.protection.CameraWhileLocked.LABEL}</string>" in strings)
        for (name in listOf("capture_tile", "capture_shortcut", "capture_shortcut_foreground")) {
            assertTrue(res.resolve("drawable/$name.xml").isFile, name)
        }
    }

    // ---- P23.3: the locked scanner and its shortcut ----

    private val root: File get() = app.parentFile.parentFile.parentFile

    @Test
    fun theLockedScannerHasTheLockedCamerasShape() {
        val scanner = application().kids("activity").single { it.attr("name") == "app.fl.ScanCapture" }
        assertEquals("false", scanner.attr("exported"), "only the app's own shortcut starts it")
        assertTrue(scanner.kids("intent-filter").isEmpty(), "no launcher entry, no share target")
        assertEquals("true", scanner.attr("showWhenLocked"))
        assertEquals("true", scanner.attr("excludeFromRecents"))
        assertEquals("false", scanner.attr("resizeableActivity"))
        assertTrue(scanner.attr("launchMode") in setOf("singleTask", "singleInstance"))
        val main = application().kids("activity").single { it.attr("name") == "app.fl.Main" }
        assertNotEquals(main.attr("taskAffinity"), scanner.attr("taskAffinity"), "never in the vault's task")
        assertTrue(!scanner.attr("taskAffinity").isNullOrBlank())
        assertTrue(application().kids("activity-alias").none { it.attr("targetActivity") == "app.fl.ScanCapture" })
        val gradle = root.resolve("androidApp/build.gradle.kts").readText()
        assertTrue("lockedCamera.set(\"app.fl.ScanCapture\")" in gradle, "the merged manifest is checked too")
        assertTrue("\"verifyReleaseManifestLockedScanner\"" in gradle, "and the check runs in `check`")
    }

    @Test
    fun theScanShortcutsIconExists() {
        val res = root.resolve("shared/src/androidMain/res")
        for (name in listOf("scan_shortcut", "scan_shortcut_foreground")) assertTrue(res.resolve("drawable/$name.xml").isFile, name)
    }

    /** Every shortcut hangs from the launcher entry that is on now, so it works under each disguise (P15.4). */
    @Test
    fun everyShortcutHangsFromTheEnabledDisguiseAndFollowsTheOneSwitch() {
        val src = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/protection/AndroidCameraWhileLocked.kt").readText()
        assertTrue("AndroidDisguise(appContext).current()" in src)
        assertTrue(".setActivity(launcher())" in src)
        assertTrue("LockedShortcut.OFFERED.map(::shortcutInfo)" in src, "added together")
        assertTrue("manager.removeDynamicShortcuts(ids - offeredIds.toSet())" in src, "P23.9: the Scan entry of before leaves the long-press menu")
        assertTrue("manager.removeDynamicShortcuts(ids)" in src && "manager.disableShortcuts(ids" in src, "removed together, pinned copies disabled")
        assertTrue("requestPinShortcut(shortcutInfo(shortcut)" in src, "Add to home screen, for each")
        assertTrue("ours().all { it.activity == launcher() }" in src, "a disguise switch is repaired")
        val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
        assertTrue("host.androidCameraWhileLocked.repair()" in main)
    }

    /** Rules 4 and 5: FLAG_SECURE before any content; the gate; the vault behind locked; leaving ends it. */
    @Test
    fun theLockedWindowsAreSecureGatedAndEndOnLeaving() {
        val window = root.resolve("androidApp/src/main/kotlin/app/fl/LockedWindow.kt").readText()
        val secure = window.indexOf("window.setFlags(WindowManager.LayoutParams.FLAG_SECURE")
        assertTrue(secure in 0 until window.indexOf("super.onCreate(savedInstanceState)"), "FLAG_SECURE before any content")
        assertTrue("AndroidCameraWhileLocked(this).isOn()" in window)
        assertTrue("AndroidPro.hasEnded(this)" in window)
        assertTrue("app.lock.lockNow()" in window)
        assertTrue("Intent.ACTION_SCREEN_OFF" in window && "endAndFinish()" in window)
        assertTrue("LEAVE_GRACE_MS = 60_000L" in window, "no wait longer than rule 5's share-sheet grace")
        val scanOnly = root.resolve("androidApp/src/main/kotlin/app/fl/ScanCapture.kt").readText()
        assertTrue("class ScanCapture : Capture()" in scanOnly)
        assertTrue("model?.selectScan()" in scanOnly, "a Scan icon from before P23.9 opens the camera in Scan mode")
        // P23.9: the scanner is the locked camera's own, so the one Camera shortcut reaches Scan.
        val scan = root.resolve("androidApp/src/main/kotlin/app/fl/Capture.kt").readText()
        assertTrue("locked.newModel(newScan())" in scan && "scan = scan," in scan, "the camera offers Scan")
        assertTrue("InboxScanStore(InboxWriterV2(app.files))" in scan, "sealed into the locked inbox")
        assertFalse("allowance =" in scan.substringAfter("ScanModel(").substringBefore("scan = made"), "never counted against the free limits")
        assertTrue("override fun waitsOnLeave(): Boolean = shareOut" in scan, "only the share sheet holds the session")
        assertTrue("shareCopy?.let(::deleteCopy)" in scan.substringAfter("override fun endSession()"), "the copy goes with the session")
        // Review: a share still waiting (the phone's unlock never answered) is answered at the end, so its files are wiped.
        val end = scan.substringAfter("override fun endSession()").substringBefore("scan?.end()")
        assertTrue("answer(ScanModel.SHARE_FAILED)" in end, "a pending share is answered before the scan ends")
        assertTrue("val done = pendingDone ?: return" in scan, "answered once only")
    }

    /** Plan §3: the switch off: the unlock screen, then the vault's own scanner. (Pro ended asks for Pro, P24.5.) */
    @Test
    fun theGateOffOpensTheUnlockScreenThenTheScanner() {
        val scan = root.resolve("androidApp/src/main/kotlin/app/fl/ScanCapture.kt").readText()
        val refused = scan.substringAfter("override fun refused(").substringBefore("override fun opened(")
        assertTrue("Intent(this, Main::class.java)" in refused && "Main.EXTRA_SCAN_AFTER_UNLOCK, true" in refused)
        val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
        assertTrue("host.scanAfterUnlock = true" in main)
        assertTrue("host.scanAfterUnlock = false" in main, "left without unlocking: forgotten")
        val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("scanAfterUnlock = false" in host.substringAfter("lock.manager.addLockListener {").substringBefore("}"), "a lock forgets it too")
        // P33.7: what follows an unlock is in the shared navigation model.
        val nav = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText()
        val effect = nav.substringAfter("if (host.takeScanAfterUnlock())").substringBefore("}")
        assertTrue("FirstAction.SCAN" in effect, "the vault's scanner, once unlocked")
    }

    /**
     * P24.5 (plan F3.4, F6 q. C): Pro ended does not refuse the window: it opens asking for Pro and takes nothing; the
     * locked windows read the local `pro` file only and never connect to billing (rule 3); Open the app leads to the
     * unlock and the Pro sheet for "Capture while locked".
     */
    @Test
    fun proEndedAsksForProAndTheLockedWindowsNeverTouchBilling() {
        val dir = root.resolve("androidApp/src/main/kotlin/app/fl")
        val window = dir.resolve("LockedWindow.kt").readText()
        val gate = window.substringAfter("final override fun onCreate(").substringBefore("protected var proEnded")
        assertTrue("if (!switchOn) {" in gate && "refused()" in gate, "only the switch refuses")
        assertTrue(gate.indexOf("proEnded = com.cairnlabs.core.pro.AndroidPro.hasEnded(this)") < gate.indexOf("open()"))
        assertTrue("Main.EXTRA_PRO_AFTER_UNLOCK, true" in window.substringAfter("protected fun openAppForPro()"))
        assertTrue("endAndFinish()" in window.substringAfter("protected fun openAppForPro()"), "the session ends first")
        val capture = dir.resolve("Capture.kt").readText()
        assertTrue("val start = locked.start(proEnded)" in capture && "onOpenApp = ::openAppForPro" in capture)
        assertTrue("if (start == LockedCameraStart.READY) locked.newModel(newScan()) else null" in capture, "no camera without Pro")
        val record = dir.resolve("RecordCapture.kt").readText()
        assertTrue("lockedStart(vaultExists = inbox.vaultExists(), proEnded = proEnded, available = inbox.available())" in record)
        assertTrue("onOpenApp = ::openAppForPro" in record)
        assertTrue("if (start == LockedCameraStart.READY) {" in record, "no microphone without Pro")
        val billing = listOf("BillingClient", "billing", "ProModel", "proPaywall", "PurchaseStore", "checkpoint(")
        for (name in listOf("LockedWindow.kt", "Capture.kt", "ScanCapture.kt", "RecordCapture.kt")) {
            val src = dir.resolve(name).readText()
            assertEquals(emptyList(), billing.filter { it in src }, "$name never reaches billing")
        }
        val main = dir.resolve("Main.kt").readText()
        assertTrue("host.proAfterUnlock = true" in main && "host.proAfterUnlock = false" in main)
        val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("proAfterUnlock = false" in host.substringAfter("lock.manager.addLockListener {").substringBefore("}"), "a lock forgets it")
        val vaultApp = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        val nav = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText() // P33.7
        assertTrue("askCapturePro = host.takeProAfterUnlock() && !askTrialEnd" in nav)
        assertTrue("ProFeature.CAPTURE_WHILE_LOCKED" in vaultApp.substringAfter("if (app.captureProDue)").substringBefore("app::captureProAnswered"))
        // The trial's end leaves the switch on.
        val downgrade = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/pro/ProDowngrade.kt").readText()
        assertFalse("CameraWhileLocked" in downgrade.substringAfter("object ProDowngrade"))
    }

    // ---- P23.4: the locked recorder and its shortcut ----

    @Test
    fun theLockedRecorderHasTheLockedCamerasShape() {
        val recorder = application().kids("activity").single { it.attr("name") == "app.fl.RecordCapture" }
        assertEquals("false", recorder.attr("exported"), "only the app's own shortcut starts it")
        assertTrue(recorder.kids("intent-filter").isEmpty(), "no launcher entry, no share target")
        assertEquals("true", recorder.attr("showWhenLocked"))
        assertEquals("true", recorder.attr("excludeFromRecents"))
        assertEquals("false", recorder.attr("resizeableActivity"))
        assertTrue(recorder.attr("launchMode") in setOf("singleTask", "singleInstance"))
        val main = application().kids("activity").single { it.attr("name") == "app.fl.Main" }
        assertNotEquals(main.attr("taskAffinity"), recorder.attr("taskAffinity"), "never in the vault's task")
        assertTrue(!recorder.attr("taskAffinity").isNullOrBlank())
        val scanner = application().kids("activity").single { it.attr("name") == "app.fl.ScanCapture" }
        assertNotEquals(scanner.attr("taskAffinity"), recorder.attr("taskAffinity"), "a task of its own")
        assertTrue(application().kids("activity-alias").none { it.attr("targetActivity") == "app.fl.RecordCapture" })
        val gradle = root.resolve("androidApp/build.gradle.kts").readText()
        assertTrue("lockedCamera.set(\"app.fl.RecordCapture\")" in gradle, "the merged manifest is checked too")
        assertTrue("\"verifyReleaseManifestLockedRecorder\"" in gradle, "and the check runs in `check`")
        val res = root.resolve("shared/src/androidMain/res")
        for (name in listOf("record_shortcut", "record_shortcut_foreground")) assertTrue(res.resolve("drawable/$name.xml").isFile, name)
        assertEquals("app.fl.RecordCapture", com.cairnlabs.core.protection.LockedShortcut.RECORD.activity)
    }

    /** Plan §4: encrypted as it records into the inbox, opened and sealed on vault-io, sealed when the window is left. */
    @Test
    fun theLockedRecorderRecordsIntoTheInboxAndSealsOnLeaving() {
        val src = root.resolve("androidApp/src/main/kotlin/app/fl/RecordCapture.kt").readText()
        assertTrue("class RecordCapture : LockedWindow()" in src, "FLAG_SECURE, the gate, the vault behind locked, leaving ends it")
        assertTrue("RecordingDraft.inInbox(inbox.begin(), serially = { seal -> onVaultIo(seal) })" in src)
        assertTrue("mutableStateOf(app.launchSwept)" in src && "ready = swept.value" in src, "the recorder shows (and records) only after the launch sweep")
        assertFalse(".get(" in src.substringBefore("private fun onVaultIo"), "the main thread never waits for vault-io")
        assertTrue("AndroidAudioCapture(applicationContext)" in src)
        val app = root.resolve("androidApp/src/main/kotlin/app/fl/App.kt").readText()
        assertTrue("launchSwept = true" in app.substringAfter("housekeeping.atLaunch()").take(120), "set once the sweep has run")
        assertTrue("recorder?.finish { }" in src.substringAfter("override fun endSession()"), "leaving stops and seals")
        assertFalse("waitsOnLeave" in src, "nothing holds the session when it is left")
        assertFalse("FileOutputStream" in src || "File(" in src, "it writes no file of its own")
        assertTrue("if (phoneLocked() || pendingPermission != null) return onResult(false)" in src, "no prompt behind the lock screen")
        val refused = src.substringAfter("override fun refused(").substringBefore("override fun open()")
        assertTrue("Intent(this, Main::class.java)" in refused && "Main.EXTRA_RECORD_AFTER_UNLOCK, true" in refused)
        val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
        assertTrue("host.recordAfterUnlock = true" in main)
        assertTrue("host.recordAfterUnlock = false" in main, "left without unlocking: forgotten")
        val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        assertTrue("recordAfterUnlock = false" in host.substringAfter("lock.manager.addLockListener {").substringBefore("}"), "a lock forgets it too")
        val vaultApp = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        val nav = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText() // P33.7
        assertTrue("FirstAction.RECORD" in nav.substringAfter("if (host.takeRecordAfterUnlock())").substringBefore("}"), "the vault's recorder, once unlocked")
        assertTrue("FirstAction.RECORD -> recording = true" in vaultApp)
    }
}

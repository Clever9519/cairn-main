package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.GraceToken
import com.cairnlabs.core.session.LockManager
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * CLAUDE.md rule 5, while a video is saved (approved by Owner 2026-12-28): the 60 s start again only when the owner has opened the app again, never by
 * themselves or from a notification; they end as soon as the video is saved; and nothing of the vault shows in the recent apps or on the lock screen meanwhile.
 * The host's own lines are repeated here, and [theHostDoesTheSame] holds them to it.
 */
class LeftAgainWhileSavingTest {
    private var time = 0L
    private var asleep = 0L
    private lateinit var vault: UnlockedVaultV2
    private lateinit var m: LockManager
    private var saving = 0
    private var grace: GraceToken? = null

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        begin()
    }

    /** An open vault with [videos] under way. The idle lock is long: it is held off while a video is saved, and not what is tested. */
    private fun begin(videos: Int = 1) {
        time = 0; asleep = 0; grace = null; saving = videos
        vault = AppVaults.create(MemoryFileSystem())
        m = LockManager(clock = { time }, background = { }, idleTimeoutMs = 10_000_000, asleepMs = { asleep })
        m.addBackgroundListener {
            if (saving > 0 && (grace == null || m.openedAgain)) {
                val before = grace
                grace = m.beginGrace(GraceKind.CAMERA, sealsFirst = true)
                before?.release()
            }
        }
        m.unlocked(vault)
    }

    private fun saved() {
        saving--
        if (saving == 0) { grace?.release(); grace = null }
    }

    private fun home() { m.onOwnerLeaves(); m.onBackground() }

    /** A call, an alarm: the app is covered, and nobody left it. */
    private fun covered() = m.onBackground()

    private fun back() { m.onForeground(); m.onResumed() }

    /** Locks at [ms] after now and not a moment before. */
    private fun assertLocksAfter(ms: Long, why: String) {
        val from = time
        if (ms > 0) {
            assertEquals(from + ms, m.nextDeadlineMs(), why)
            time = from + ms - 1
            m.onDeadline()
            assertFalse(vault.isLocked, "$why: too early")
        }
        time = from + ms
        m.onDeadline()
        assertTrue(vault.isLocked, "$why: too late")
    }

    // ---- Only when the owner opens the app again -----------------------------------------------------------------

    @Test
    fun eachTimeTheOwnerOpenedItAgainTheNextLeavingHasItsOwn60Seconds() {
        home()
        repeat(5) {
            time += 50_000
            m.onDeadline()
            back()
            time += 200_000 // in the vault, longer than the 60 s: they lock nothing there
            m.onDeadline()
            assertFalse(vault.isLocked)
            home()
        }
        assertLocksAfter(60_000, "never more than 60 s away at once")
    }

    @Test
    fun theyDoNotStartAgainByThemselves() {
        home()
        for (at in listOf(1_000L, 30_000L, 59_999L)) {
            time = at
            m.onDeadline()
            assertEquals(60_000, m.nextDeadlineMs())
            assertFalse(m.openedAgain)
        }
        time = 60_000
        m.onDeadline()
        assertTrue(vault.isLocked)
    }

    /** A call covers the app and ends: the app is in front again, and nobody opened it. */
    @Test
    fun aReturnThatNobodyAskedForGivesNoNew60Seconds() {
        covered()
        time = 20_000
        back()
        time = 30_000
        home()
        assertLocksAfter(30_000, "counted from the first time")
        begin()
        covered()
        time = 20_000
        back()
        time = 90_000
        home()
        assertTrue(vault.isLocked, "they were over")
    }

    /** The share sheet, a picker: the app comes back when that ends, whoever ended it. */
    @Test
    fun norDoesTheEndOfAScreenThatTheAppOpened() {
        val sheet = m.beginGrace(GraceKind.SHARE_SHEET)
        home() // Android tells of the app's own screens as of the owner's leaving
        time = 10_000
        back()
        sheet.release()
        time = 20_000
        home()
        assertLocksAfter(40_000, "counted from the first time")
    }

    /** A tap in another app, as on a notification of it, or a share: before or after the app is in front, as Android has it. */
    @Test
    fun norDoesATapOutsideTheApp() {
        for (first in listOf(true, false)) {
            begin()
            home()
            time = 20_000
            if (first) m.onOpenedFromOutside()
            back()
            if (!first) m.onOpenedFromOutside()
            time = 30_000
            home()
            assertLocksAfter(30_000, "opened from outside, told first: $first")
        }
        // Opened by its icon the time after, it counts again.
        begin()
        home(); time = 10_000; m.onOpenedFromOutside(); back()
        time = 20_000; home(); time = 30_000; back()
        time = 40_000; home()
        assertLocksAfter(60_000, "the owner opened it since")
    }

    /** The power button is as it was: 60 s from there, also for an owner who comes back, waits, or leaves again. */
    @Test
    fun afterThePowerButtonTheyDoNotStartAgain() {
        for (heard in listOf(true, false)) {
            begin()
            covered()
            if (heard) m.onScreenOff() else asleep += 5_000
            time = 10_000
            back()
            m.onUserInteraction()
            time = 20_000
            home()
            assertLocksAfter(40_000, "60 s after the power button, heard $heard")
        }
        // Left with Home, and the screen off after that.
        begin()
        home(); time = 5_000; m.onScreenOff(); time = 10_000; back(); time = 20_000; home()
        assertLocksAfter(40_000, "60 s after the leaving")
        // The power button after the owner had opened the app again: 60 s from there, however long ago the first leaving was, in either order of what Android tells.
        for (away in listOf(10_000L, 300_000L)) for (screenFirst in listOf(true, false)) {
            begin()
            home(); time = 5_000; back(); time = away
            if (screenFirst) m.onScreenOff()
            m.onDeadline()
            covered()
            if (!screenFirst) m.onScreenOff()
            assertFalse(vault.isLocked, "$away $screenFirst")
            assertLocksAfter(60_000, "60 s after the power button, $away, screen first $screenFirst")
        }
    }

    // ---- They end as soon as the video is saved ----------------------------------------------------------------------

    @Test
    fun theyEndAsSoonAsTheVideoIsSaved() {
        home(); time = 40_000; back(); time = 50_000; home()
        time = 55_000
        saved()
        assertTrue(vault.isLocked, "saved after 5 s away, locked at that moment")
        // Two videos: with the last one.
        begin(videos = 2)
        home(); time = 40_000; back(); time = 50_000; home()
        saved()
        assertFalse(vault.isLocked)
        saved()
        assertTrue(vault.isLocked)
        // Saved while the owner is in the vault: leaving locks at once, as ever.
        begin()
        home(); time = 5_000; back()
        saved()
        assertFalse(vault.isLocked)
        home()
        assertTrue(vault.isLocked)
    }

    // ---- What the phone's side has to do -----------------------------------------------------------------------------

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private fun code(path: String) = root.resolve(path).readText().replace("\r\n", "\n")
    private val main = code("androidApp/src/main/kotlin/app/fl/Main.kt")
    private val androidCode: Map<String, String> = listOf("shared/src/androidMain", "androidApp/src/main").flatMap { dir ->
        root.resolve(dir).walkTopDown().filter { it.extension == "kt" }.map { it.name to it.readText().replace("\r\n", "\n") }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.joinToString("\n") }

    @Test
    fun theHostDoesTheSame() {
        val host = code("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val left = host.substringAfter("lock.manager.addBackgroundListener {").substringBefore("finishRecording()")
        assertTrue("if (recordingsInFlight > 0 && (finishGrace == null || lock.manager.openedAgain)) {\n                val before = finishGrace\n" in left)
        assertTrue("keepAwake()\n                before?.release()\n            }" in left)
        assertEquals(1, Regex("sealsFirst = true").findAll(host).count(), "the 60 s begin nowhere else")
        val driver = code("shared/src/androidMain/kotlin/com/cairnlabs/core/session/AndroidLockDriver.kt")
        assertTrue("if (!uncounted(activity)) manager.onResumed()" in driver)
        assertTrue("override fun onUserLeaveHint() {\n        super.onUserLeaveHint()\n        (application as App).lock.ownerLeaves()\n    }" in main)
        val note = main.substringAfter("private fun noteOpening(").substringBefore("\n    }")
        assertTrue("Intent.ACTION_MAIN && intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)) return\n        (application as App).lock.openedFromOutside()" in note)
        assertTrue("super.onNewIntent(intent)\n        noteOpening(intent)" in main && "if (savedInstanceState == null) noteOpening(intent)" in main)
    }

    /** The app has one notification, for a backup. A tap on it opens nothing, so no notification can give new 60 s. Nothing tells of a video being saved. */
    @Test
    fun noNotificationOpensTheApp() {
        val posting = androidCode.filterValues { "Notification.Builder(" in it || "NotificationCompat" in it }
        assertEquals(setOf("BackupWorker.kt"), posting.keys)
        for ((name, text) in androidCode) for (word in listOf("setContentIntent", "setFullScreenIntent", "addAction(", "setDeleteIntent")) assertFalse(word in text, "$name: $word")
    }

    /** Recent apps: a blank window, set before there is any content and never taken off. Lock screen: the vault's window never shows over it, nor turns the screen on. */
    @Test
    fun nothingOfTheVaultShowsInRecentAppsOrOnTheLockScreen() {
        val onCreate = main.substringAfter("override fun onCreate(")
        val secure = onCreate.indexOf("WindowManager.LayoutParams.FLAG_SECURE,")
        assertTrue(secure in 0 until onCreate.indexOf("super.onCreate("))
        assertTrue(onCreate.indexOf("setRecentsScreenshotEnabled(false)") in 0 until onCreate.indexOf("super.onCreate("))
        for ((name, text) in androidCode) for (word in listOf("clearFlags(WindowManager.LayoutParams.FLAG_SECURE", "setRecentsScreenshotEnabled(true)", "setTurnScreenOn", "FLAG_TURN_SCREEN_ON", "ACQUIRE_CAUSES_WAKEUP")) {
            assertFalse(word in text, "$name: $word")
        }
        val shown = androidCode.filterValues { "setShowWhenLocked(" in it || "FLAG_SHOW_WHEN_LOCKED" in it }.keys
        assertEquals(setOf("LockedWindow.kt"), shown, "only the locked camera, recorder and scanner, which show nothing of the vault")
        val manifest = code("androidApp/src/main/AndroidManifest.xml")
        val vaultWindow = manifest.substringAfter("android:name=\"app.fl.Main\"").substringBefore("/>")
        assertFalse("showWhenLocked" in vaultWindow || "turnScreenOn" in vaultWindow)
        // The processor is kept awake, never the screen.
        val host = androidCode.getValue("AndroidAppHost.kt")
        assertEquals(1, Regex("newWakeLock\\(").findAll(host).count())
        assertTrue("newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, " in host)
    }
}

package com.cairnlabs.core.review

import com.cairnlabs.core.LateNotices
import com.cairnlabs.core.VIDEO_LOST_BY_LOCK
import com.cairnlabs.core.VIDEO_NOT_SAVED
import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CameraSaved
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.RecordingEvents
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.GraceKind
import com.cairnlabs.core.session.GraceToken
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.session.WhileSaving
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Fix 6 (3e456778): what the new line says, and when it is not said. The host's wiring is repeated here line by line (AndroidAppHost.kt:176-182, 1771-1778, 1894-1916). */
class ReviewCameraTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private var time = 0L
    private lateinit var vault: UnlockedVaultV2
    private lateinit var manager: LockManager
    private var events: RecordingEvents? = null
    private var done: ((CameraSaved?) -> Unit)? = null
    private var inFlight = 0
    private var grace: GraceToken? = null
    private val said = mutableListOf<String>()
    private var screenOn = false
    private val whileSaving = WhileSaving({ val h = manager.holdIdle(); ({ h.release() }) }) { screenOn = it }

    private inner class Engine : CameraEngine {
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {}
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun setMode(mode: CaptureMode) {}
        override fun setTorch(on: Boolean) {}
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean { this@ReviewCameraTest.events = events; return true }
        override fun stopRecording() {}
        override fun release() {}
    }

    private fun settled() {
        inFlight = (inFlight - 1).coerceAtLeast(0)
        if (inFlight == 0) { grace?.release(); grace = null }
    }

    private fun start(idleMinutes: Int = 1): CameraModel {
        time = 0; inFlight = 0; grace = null; said.clear()
        vault = AppVaults.create(MemoryFileSystem())
        manager = LockManager(clock = { time }, background = { }, idleTimeoutMs = idleMinutes * 60_000L)
        manager.addBackgroundListener { if (inFlight > 0 && (grace == null || manager.openedAgain)) { val before = grace; grace = manager.beginGrace(GraceKind.CAMERA, sealsFirst = true); before?.release() } }
        manager.unlocked(vault)
        val allowed = object : CameraPermission {
            override fun granted() = true
            override fun request(onResult: (Boolean) -> Unit) = onResult(true)
            override fun openSettings() {}
        }
        lateinit var opened: CameraEvents
        val m = CameraModel(
            permission = allowed, hasLens = { true }, newEngine = { _, e -> opened = e; Engine() }, microphone = allowed,
            saveVideo = { _, _, _, d -> val ended = whileSaving.begin(); done = { r -> ended(); d(r); settled() } },
            recordingStarted = { inFlight++ },
            holdIdle = { val h = manager.holdIdle(); ({ h.release() }) },
            keepScreenOn = whileSaving::screen,
            clock = { 1L },
        )
        m.onVideoLost = { if (vault.isLocked) said += "lost" } // VaultApp.kt:2200
        m.start(); opened.onOpened(); m.selectMode(CaptureMode.VIDEO); m.record()
        return m
    }

    /** "Stay in the vault until it is done." The owner does just that and watches "Saving video". */
    @Test
    fun aVideoIsNotLostWhileTheOwnerStaysInTheVaultAndWaits() {
        val m = start()
        time = 1_200_000 // 20 minutes; the recording holds the idle lock off
        manager.onDeadline()
        assertTrue(manager.isUnlocked)
        manager.onUserInteraction() // the tap on Stop
        events!!.onDuration(1_200_000)
        events!!.onFinished("rec/a.mp4")
        assertNotNull(m.videoSaving, "it is being saved, and the screen says so")
        time += 60_000
        manager.onDeadline()
        assertFalse(vault.isLocked, "the vault locked by itself while the owner waited in it: the video is deleted")
        assertTrue(screenOn, "nor may the screen go off")
        m.release() // the camera is closed, and the owner waits on another page
        time += 600_000
        manager.onDeadline()
        assertFalse(vault.isLocked)
        assertTrue(screenOn)
        done!!(null)
        assertFalse(screenOn)
        manager.onDeadline()
        assertTrue(vault.isLocked, "the idle lock is back once nothing is being saved")
    }

    /** The host's own lines, which these tests repeat. */
    @Test
    fun theHostHoldsTheVaultWhileItSavesAVideo() {
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        val save = host.substringAfter("override fun newCamera(").substringAfter("saveVideo = {").substringBefore("recordingStarted = ")
        assertTrue("val savingEnded = whileSaving.begin()\n                vaultIo.execute {" in save && "mainHandler.post {\n                        savingEnded()\n" in save)
        assertEquals(1, Regex("keepScreenOn\\?\\.invoke\\(").findAll(host).count(), "every page asks through it")
    }

    /** A save that ends does not let the screen go off under a recording that runs, nor the other way round. */
    @Test
    fun theScreenStaysOnForWhoeverStillNeedsIt() {
        var on = false
        val w = WhileSaving({ {} }) { on = it }
        val first = w.begin()
        val second = w.begin()
        w.screen(true)
        first()
        first()
        assertTrue(on)
        w.screen(false)
        assertTrue(on, "the second is still being saved")
        w.screen(true)
        second()
        assertTrue(on, "the page still wants it")
        w.screen(false)
        assertFalse(on)
    }

    /** Home, and back in the vault 5 seconds later. The owner waits there and touches nothing. */
    @Test
    fun aVideoIsNotLostOnceTheOwnerIsBackInTheVault() {
        val m = start(idleMinutes = 10)
        manager.onUserInteraction()
        events!!.onDuration(1_200_000)
        events!!.onFinished("rec/a.mp4")
        time += 1_000
        m.release()
        manager.onBackground()
        time += 5_000
        manager.onForeground()
        time += 55_000
        manager.onDeadline()
        assertFalse(vault.isLocked, "60 s after the app was left the vault locks, although the owner is back in it since 55 s")
    }

    /** Suspected 1: Home, back after 40 seconds, and Home again 15 seconds later. The second time away has its own 60 seconds, and no more. */
    @Test
    fun aVideoIsNotLostWhenTheAppIsLeftTwice() {
        val m = start(idleMinutes = 10)
        events!!.onDuration(1_200_000)
        events!!.onFinished("rec/a.mp4")
        m.release()
        manager.onOwnerLeaves()
        manager.onBackground()
        time += 40_000
        manager.onForeground()
        time += 15_000
        manager.onOwnerLeaves()
        manager.onBackground()
        val left = time
        time = left + 59_000
        manager.onDeadline()
        assertFalse(vault.isLocked, "locked 5 s after it was left the second time: the 60 s were counted from the first")
        time = left + 60_000
        manager.onDeadline()
        assertTrue(vault.isLocked, "never more than 60 s away from the app")
    }

    /** The save fails while the vault is still open (a full phone, a read error), after the app was left: leaving it always closes the camera (VaultApp.kt:2150-2154). */
    @Test
    fun aVideoThatFailsBeforeTheLockIsSaidToo() {
        val app = File("src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("it.onVideoLost = { if (vault.isLocked) onNotice(VIDEO_LOST_BY_LOCK) }" in app, "the wiring this test repeats")
        assertTrue("it.onVideoNotSaved = { if (!vault.isLocked && (!cameraOpen || it.gone)) onNotice(VIDEO_NOT_SAVED) }" in app)
        // P33.7: said by the navigation that both phones share.
        val nav = File("src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText()
        assertTrue("if (lateNotices.showsNow(from, host.openArea(), text)) notice = lateNotices.asShown(from, text, up = notice)" in nav)
        assertTrue("lateNotices.lockedOver(notice)\n        notice = null" in nav)
        val m = start()
        val late = LateNotices()
        var notice: String? = null
        manager.addLockListener { late.lockedOver(notice); notice = null }
        m.onVideoNotSaved = { if (!vault.isLocked && late.showsNow(vault.area, vault.area, VIDEO_NOT_SAVED)) notice = late.asShown(vault.area, VIDEO_NOT_SAVED, notice) }
        events!!.onDuration(600_000)
        events!!.onFinished("rec/a.mp4")
        m.release()
        manager.onBackground()
        time += 10_000
        done!!(null)
        assertTrue(vault.isLocked, "the vault locks right after")
        assertEquals(null, notice)
        assertEquals(null, late.take(vault.area + 1), "a decoy says nothing of it")
        assertEquals("Your last video could not be saved, so it was deleted.", late.take(vault.area), "the video is deleted, its camera screen is gone, and nobody says so")
        assertEquals(null, late.take(vault.area))
        // With the app open and the camera closed it is said at once, and not again once it was closed.
        assertEquals(VIDEO_NOT_SAVED, late.asShown(vault.area, VIDEO_NOT_SAVED, up = null))
        late.lockedOver(null)
        assertEquals(null, late.take(vault.area))
    }

    /** Two videos under way: the second is recorded with the camera opened again while the first is still being saved. */
    @Test
    fun twoLostVideosAreNotSaidAsOne() {
        val late = LateNotices()
        repeat(2) { late.showsNow(0, null, VIDEO_LOST_BY_LOCK) }
        assertEquals(
            "The vault locked before your last 2 videos were saved, so they were deleted. A long video takes a while to save. Stay in the vault until they are done.",
            late.take(0), "two videos were deleted, the owner hears of \"your last video\"",
        )
        late.showsNow(0, null, VIDEO_NOT_SAVED); late.showsNow(0, null, VIDEO_LOST_BY_LOCK); late.showsNow(0, null, VIDEO_NOT_SAVED)
        assertEquals("Your last 2 videos could not be saved, so they were deleted.\n$VIDEO_LOST_BY_LOCK", late.take(0))
    }

    /** The same two while the vault is open and no camera is: the line that is up says how many, and a lock over it keeps the number. */
    @Test
    fun twoThatFailWhileTheVaultIsOpenAreNotSaidAsOne() {
        val late = LateNotices()
        var notice: String? = late.asShown(3, "Something else.", up = null)
        notice = late.asShown(3, VIDEO_NOT_SAVED, notice)
        assertEquals("Your last video could not be saved, so it was deleted.", notice)
        notice = late.asShown(3, VIDEO_NOT_SAVED, notice)
        assertEquals("Your last 2 videos could not be saved, so they were deleted.", notice)
        late.lockedOver(notice)
        assertEquals(null, late.take(7), "a decoy says nothing of it")
        assertEquals("Your last 2 videos could not be saved, so they were deleted.", late.take(3))
        // Closed by the owner, or something else said since: the next one is one.
        late.asShown(3, VIDEO_NOT_SAVED, up = null)
        assertEquals(VIDEO_NOT_SAVED, late.asShown(3, VIDEO_NOT_SAVED, up = null))
        assertEquals("Something else.", late.asShown(3, "Something else.", up = VIDEO_NOT_SAVED))
        assertEquals(VIDEO_NOT_SAVED, late.asShown(3, VIDEO_NOT_SAVED, up = "Something else."))
    }

    /** The first video fails while the owner has the camera open again: only the first camera knew of it, and its screen is gone. */
    @Test
    fun aVideoThatFailsWhileANewCameraIsOpenIsSaidToo() {
        val first = start()
        var cameraOpen = true
        var notSaved = 0
        first.onVideoNotSaved = { if (!vault.isLocked && (!cameraOpen || first.gone)) notSaved++ }
        events!!.onDuration(600_000)
        events!!.onFinished("rec/a.mp4")
        assertFalse(first.gone)
        first.release()
        assertTrue(first.gone)
        done!!(null)
        assertEquals(1, notSaved, "a new camera is open, and it says nothing of the first one's video")
        // While its own camera is still up, that one says it on its screen.
        val second = start()
        second.onVideoNotSaved = { if (!vault.isLocked && (!cameraOpen || second.gone)) notSaved++ }
        events!!.onDuration(600_000)
        events!!.onFinished("rec/b.mp4")
        done!!(null)
        assertEquals(1, notSaved)
        assertEquals(1, second.failed)
        cameraOpen = false
    }
}

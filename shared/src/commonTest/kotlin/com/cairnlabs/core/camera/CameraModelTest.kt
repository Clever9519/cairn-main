package com.cairnlabs.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P7.1: the camera screen's permission flow, lens switching and release. */
class CameraModelTest {

    private var granted = false
    private var pendingRequest: ((Boolean) -> Unit)? = null
    private var requests = 0
    private var settingsOpened = 0
    private val lenses = mutableSetOf(Lens.BACK, Lens.FRONT)

    private inner class FakeEngine(val lens: Lens, val events: CameraEvents) : CameraEngine {
        var released = 0
        var flashMode: FlashMode? = null
        val focus = mutableListOf<Pair<Float, Float>>()
        val shots = ArrayDeque<Pair<(ByteArray) -> Unit, () -> Unit>>()
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) { shots.addLast(onJpeg to onFailed) }
        override fun setFlash(mode: FlashMode) { flashMode = mode }
        override fun focusAt(x: Float, y: Float) { focus += x to y }
        override fun release() { released++ }
    }

    private val engines = mutableListOf<FakeEngine>()

    private val permission = object : CameraPermission {
        override fun granted() = granted
        override fun request(onResult: (Boolean) -> Unit) { requests++; pendingRequest = onResult }
        override fun openSettings() { settingsOpened++ }
    }

    private fun model() = CameraModel(permission, hasLens = { it in lenses }, newEngine = { lens, events ->
        FakeEngine(lens, events).also { engines += it }
    })

    private fun answer(yes: Boolean) {
        granted = yes
        pendingRequest!!.invoke(yes)
        pendingRequest = null
    }

    @Test
    fun withPermissionTheBackCameraOpensAtOnce() {
        granted = true
        val m = model()
        m.start()
        assertEquals(0, requests, "no prompt when already allowed")
        assertEquals(CameraStatus.OPENING, m.status)
        assertEquals(Lens.BACK, engines.single().lens)
        engines.single().events.onPreviewSize(1080, 1440)
        engines.single().events.onOpened()
        assertEquals(CameraStatus.PREVIEWING, m.status)
        assertEquals(1080, m.previewWidth)
        assertEquals(1440, m.previewHeight)
    }

    /** P36.16: the camera waits for its page to grow; a tap on the shutter meanwhile opens it and is not lost. */
    @Test
    fun aShutterTapWhileTheCameraIsHeldIsTakenWhenItOpens() {
        granted = true
        val m = model()
        m.holdStart()
        assertTrue(engines.isEmpty(), "not opened while the page grows")
        m.shutter()
        assertEquals(1, engines.size, "the tap opens it at once")
        val engine = engines.single()
        assertTrue(engine.shots.isEmpty())
        engine.events.onOpened()
        assertEquals(1, engine.shots.size)
    }

    @Test
    fun theShutterStaysLiveUntilThePreviewIsThere() {
        granted = true
        val m = model()
        m.holdStart()
        m.start()
        assertEquals(CameraStatus.OPENING, m.status)
        assertTrue(m.takesEarlyTap)
        m.shutter()
        m.shutter()
        engines.single().events.onOpened()
        assertFalse(m.takesEarlyTap)
        assertEquals(1, engines.single().shots.size, "two early taps are one photo")
    }

    @Test
    fun anEarlyTapIsForgottenWhenTheCameraIsRefused() {
        val m = model()
        m.holdStart()
        m.shutter()
        answer(false)
        assertEquals(CameraStatus.DENIED, m.status)
        granted = true
        m.retry()
        engines.single().events.onOpened()
        assertTrue(engines.single().shots.isEmpty(), "Try again takes no photo by itself")
    }

    @Test
    fun aHeldCameraWithNoTapTakesNothing() {
        granted = true
        val m = model()
        m.holdStart()
        m.start()
        assertFalse(m.held)
        engines.single().events.onOpened()
        assertTrue(engines.single().shots.isEmpty())
    }

    @Test
    fun withoutPermissionItAsksAndOpensOnYes() {
        val m = model()
        m.start()
        assertEquals(CameraStatus.ASKING, m.status)
        assertTrue(engines.isEmpty(), "no camera before the answer")
        answer(true)
        assertEquals(CameraStatus.OPENING, m.status)
        assertEquals(1, engines.size)
    }

    @Test
    fun aRefusalShowsAsSuchAndTryAgainAsksAgain() {
        val m = model()
        m.start()
        answer(false)
        assertEquals(CameraStatus.DENIED, m.status)
        assertTrue(engines.isEmpty())
        m.openSettings()
        assertEquals(1, settingsOpened)
        m.retry()
        assertEquals(2, requests)
        answer(true)
        assertEquals(1, engines.size)
    }

    @Test
    fun anAnswerAfterCloseOpensNothing() {
        val m = model()
        m.start()
        m.release()
        answer(true)
        assertTrue(engines.isEmpty())
    }

    @Test
    fun switchingReleasesTheOldCameraFirst() {
        granted = true
        val m = model()
        m.start()
        val back = engines.single()
        m.switchLens()
        assertEquals(1, back.released)
        assertEquals(Lens.FRONT, m.lens)
        assertEquals(Lens.FRONT, engines.last().lens)
        assertEquals(CameraStatus.OPENING, m.status)
        back.events.onOpened()
        assertEquals(CameraStatus.OPENING, m.status, "the old camera's late events are ignored")
    }

    @Test
    fun aPhoneWithOnlyAFrontCameraUsesItAndCannotSwitch() {
        lenses.remove(Lens.BACK)
        granted = true
        val m = model()
        m.start()
        assertEquals(Lens.FRONT, engines.single().lens)
        assertFalse(m.canSwitch)
        m.switchLens()
        assertEquals(1, engines.size)
    }

    @Test
    fun aPhoneWithNoCameraSaysSo() {
        lenses.clear()
        granted = true
        val m = model()
        m.start()
        assertEquals(CameraStatus.NO_CAMERA, m.status)
        assertTrue(engines.isEmpty())
    }

    @Test
    fun anErrorReleasesTheCameraAndTryAgainReopens() {
        granted = true
        val m = model()
        m.start()
        val first = engines.single()
        first.events.onError()
        assertEquals(CameraStatus.ERROR, m.status)
        assertEquals(1, first.released)
        assertNull(m.engine)
        m.retry()
        assertEquals(2, engines.size)
    }

    @Test
    fun releaseClosesTheCameraOnceAndForAll() {
        granted = true
        val m = model()
        m.start()
        m.release()
        assertEquals(1, engines.single().released)
        assertNull(m.engine)
        m.start()
        m.switchLens()
        assertEquals(1, engines.size, "nothing opens after release")
    }
}

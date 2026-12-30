package com.cairnlabs.core.viewer

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P6.4: playback state, the idle hold and the screen, with a fake player. */
class VideoModelTest {

    private val item = ItemV2(
        id = ObjectId.random { Random(1).nextBytes(it) },
        thumbId = ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = ItemV2.MEDIA_VIDEO,
        mimeType = "video/mp4",
        plaintextSize = 1000,
        createdAt = 0,
        addedAt = 1,
        width = 640,
        height = 360,
        durationMs = 3000,
        albumIds = emptyList(),
        modifiedOnImport = false,
    )

    private inner class FakeEngine(val events: VideoEvents) : VideoEngine {
        val seeks = mutableListOf<Pair<Long, Boolean>>()
        var released = false
        var playCalls = 0
        override var positionMs = 0L
        override fun play() { playCalls++ }
        override fun pause() = events.onPlayingChanged(false)
        override fun seekTo(positionMs: Long, exact: Boolean) { seeks += positionMs to exact; this.positionMs = positionMs }
        override fun release() { released = true }
    }

    private val engines = mutableListOf<FakeEngine>()
    private var holds = 0
    private var resumes = 0
    private val screen = mutableListOf<Boolean>()

    private fun model() = VideoModel(
        item,
        newEngine = { events -> FakeEngine(events).also { engines += it } },
        holdIdle = { holds++; ({ resumes++ }) },
        keepScreenOn = { screen += it },
    )

    private fun VideoModel.startPlaying(): FakeEngine {
        play()
        val e = engines.last()
        e.events.onReady(3000)
        e.events.onPlayingChanged(true)
        return e
    }

    /** Its file is only in the backup: it plays by itself once it is here, if that is still wanted. */
    @Test
    fun aVideoThatIsStillOnItsWayPlaysOnceItIsHere() {
        val m = model()
        var away = true
        m.waits = { away }
        m.play()
        assertTrue(m.wanted && engines.isEmpty() && m.state == VideoState.IDLE)
        m.arrived()
        assertTrue(engines.isEmpty(), "not yet")
        away = false
        m.arrived()
        assertEquals(1, engines.single().playCalls)
        assertFalse(m.wanted)
        m.arrived()
        assertEquals(1, engines.single().playCalls)

        // Pause, a second tap and leaving take the wish back.
        for (change in listOf<(VideoModel) -> Unit>({ it.pause() }, { it.toggle() }, { it.release() })) {
            val n = model()
            away = true
            n.waits = { away }
            n.play()
            change(n)
            away = false
            n.arrived()
            assertEquals(VideoState.IDLE, n.state)
        }
        assertEquals(1, engines.size)
    }

    @Test
    fun nothingExistsUntilPlayIsPressed() {
        val m = model()
        assertEquals(VideoState.IDLE, m.state)
        assertTrue(engines.isEmpty(), "no autoplay, and no player before it is needed")
        assertEquals(3000, m.durationMs, "the manifest's length shows before playing")
    }

    @Test
    fun playingHoldsTheIdleLockAndKeepsTheScreenOnPausingGivesThemBack() {
        val m = model()
        m.play()
        assertEquals(VideoState.LOADING, m.state)
        engines.last().events.onReady(3100)
        assertEquals(VideoState.READY, m.state)
        engines.last().events.onPlayingChanged(true)
        assertEquals(VideoState.PLAYING, m.state)
        assertEquals(1, holds)
        assertEquals(listOf(true), screen)
        m.pause()
        assertEquals(VideoState.READY, m.state)
        assertEquals(1, resumes)
        assertEquals(listOf(true, false), screen)
        assertEquals(3100, m.durationMs, "the player's length wins")
    }

    @Test
    fun theEndGivesTheHoldBackAndPlayStartsOver() {
        val m = model()
        val e = m.startPlaying()
        e.events.onEnded()
        assertEquals(VideoState.ENDED, m.state)
        assertEquals(1, resumes)
        m.play()
        assertEquals(0L to true, e.seeks.last(), "from the start")
        assertEquals(2, e.playCalls)
        assertEquals(1, engines.size, "the same player")
    }

    @Test
    fun releaseFreesThePlayerAndTheHold() {
        val m = model()
        val e = m.startPlaying()
        m.release()
        assertTrue(e.released)
        assertNull(m.engine)
        assertEquals(VideoState.IDLE, m.state)
        assertEquals(1, resumes)
        assertEquals(false, screen.last())
        m.release()
        assertEquals(1, resumes, "idempotent")
    }

    @Test
    fun aReleasedPlayersLateEventsAreIgnored() {
        val m = model()
        val e = m.startPlaying()
        m.release()
        e.events.onPlayingChanged(true)
        assertEquals(VideoState.IDLE, m.state)
        assertEquals(1, holds, "no new hold from a dead player")
    }

    @Test
    fun anErrorShowsAsSuchAndPlayDoesNothingMore() {
        val m = model()
        val e = m.startPlaying()
        e.events.onError()
        assertEquals(VideoState.ERROR, m.state)
        assertTrue(e.released)
        assertEquals(1, resumes)
        m.play()
        assertEquals(1, engines.size)
    }

    @Test
    fun draggingTheBarSeeksToKeyframesAndLettingGoSeeksExactly() {
        val m = model()
        val e = m.startPlaying()
        m.scrub(1000)
        m.scrub(1500)
        assertEquals(1500, m.positionMs(), "the bar follows the finger")
        m.scrubEnd()
        assertEquals(listOf(1000L to false, 1500L to false, 1500L to true), e.seeks)
        assertNull(m.scrubbingTo)
        m.scrub(99_999)
        assertEquals(3000, m.scrubbingTo, "kept within the video")
    }

    @Test
    fun seekingBackAfterTheEndMakesItPlayableAgain() {
        val m = model()
        val e = m.startPlaying()
        e.events.onEnded()
        m.scrub(500)
        m.scrubEnd()
        assertEquals(VideoState.READY, m.state)
        assertFalse(m.playing)
    }

    @Test
    fun swipingBackAfterAReleaseMakesANewPlayer() {
        val m = model()
        m.startPlaying()
        m.release()
        m.play()
        assertEquals(2, engines.size)
        assertEquals(VideoState.LOADING, m.state)
    }
}

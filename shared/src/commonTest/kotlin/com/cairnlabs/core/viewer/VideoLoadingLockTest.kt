package com.cairnlabs.core.viewer

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.session.LockReason
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Step 6 (Owner, 2026-12-27): "when video is buffering let it wait until it loads". The real [LockManager] and a real vault, with a clock that the test turns. */
class VideoLoadingLockTest {

    private var now = 1_000_000L
    private val locks = mutableListOf<Pair<LockReason, Long>>()
    private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
    private var loaded = 0L
    private val screen = mutableListOf<Boolean>()
    private lateinit var lock: LockManager
    private lateinit var player: Player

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

    /** Tells things in the order of Media3 (ExoVideoEngine): a wait begins before "not playing" and ends after "playing". */
    private class Player(val events: VideoEvents) : VideoEngine {
        var pauses = 0
        override var positionMs = 0L
        override fun play() = Unit
        override fun pause() { pauses++; events.onPlayingChanged(false); events.onWaiting(false) }
        override fun seekTo(positionMs: Long, exact: Boolean) { this.positionMs = positionMs }
        override fun release() = Unit
        fun waits() { events.onWaiting(true); events.onPlayingChanged(false) }
        fun plays() { events.onReady(3000); events.onPlayingChanged(true); events.onWaiting(false) }
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        val fs = MemoryFileSystem()
        AppVaults.create(fs).close()
        lock = LockManager(clock = { now }, background = { it() }, onLocked = {}, idleTimeoutMs = IDLE, graceMs = 60_000, googleGraceMs = 180_000, asleepMs = { 0L })
        lock.addLockListener { locks += it to now }
        lock.unlocked(AppVaults.open(fs))
    }

    private fun video(watch: Boolean = true) = VideoModel(
        item,
        newEngine = { events -> Player(events).also { player = it } },
        holdIdle = { val hold = lock.holdIdle(); ({ hold.release() }) },
        keepScreenOn = { screen += it },
        loading = if (watch) LoadWatch(loaded = { loaded }, later = { ms, task -> tasks += now + ms to task }) else null,
    ).also { it.play() }

    /** Turns the clock second by second, as the main thread lives it: the tasks that are due, then the lock's own look. */
    private fun pass(seconds: Int, bytesASecond: Long = 0) = repeat(seconds) {
        now += 1000
        loaded += bytesASecond
        val due = tasks.filter { it.first <= now }
        tasks -= due.toSet()
        due.forEach { it.second() }
        lock.onDeadline()
    }

    private fun lockedAfter(since: Long) = locks.map { it.first to (it.second - since) / 1000 }

    @Test
    fun aVideoThatLoadsIsWaitedForHoweverLongItTakes() {
        video()
        player.waits()
        pass(3600, bytesASecond = 100)
        assertEquals(emptyList(), locks, "an hour of loading, with no touch")
        assertEquals(listOf(true), screen, "one hold, and the screen stays on")
        player.plays()
        pass(600)
        assertEquals(emptyList(), locks, "then it plays")
        assertEquals(listOf(true), screen, "nothing was let go of between the two")
    }

    @Test
    fun aVideoThatStopsToLoadDoesNotLockTheVaultInBetween() {
        video()
        player.plays()
        pass(600)
        repeat(20) {
            player.waits()
            lock.onDeadline()
            pass(20, bytesASecond = 1)
            player.plays()
            lock.onDeadline()
            pass(20)
        }
        assertEquals(emptyList(), locks)
        assertEquals(listOf(true), screen)
    }

    @Test
    fun withNothingComingItLocksAfterOneMoreMinute() {
        video()
        player.plays()
        pass(600)
        val since = now
        player.waits()
        pass(59)
        assertEquals(emptyList(), locks, "still within the minute")
        pass(600)
        assertEquals(listOf(LockReason.IDLE to 60L), lockedAfter(since), "the last touch was long ago")
        assertEquals(listOf(true, false), screen)
    }

    @Test
    fun afterThatMinuteTheIdleTimeCountsFromTheLastTouchAsAlways() {
        video()
        player.waits()
        pass(50)
        val touch = now
        lock.onUserInteraction()
        pass(600)
        assertEquals(listOf(LockReason.IDLE to IDLE / 1000), lockedAfter(touch))
    }

    @Test
    fun whatComesBeginsTheMinuteAnew() {
        video()
        player.waits()
        pass(200, bytesASecond = 1)
        repeat(10) {
            pass(50)
            loaded++
        }
        assertEquals(emptyList(), locks, "a little, every 50 seconds")
        val since = now
        pass(600)
        val (reason, after) = lockedAfter(since).single()
        assertEquals(LockReason.IDLE, reason)
        assertTrue(after in 60..65, "a minute after the last of it, give or take one look: $after")
    }

    @Test
    fun internetThatComesBackBeforeTheLockHoldsItAgain() {
        lock.idleTimeoutMs = 300_000
        video()
        player.waits()
        pass(120)
        assertEquals(listOf(true, false), screen, "nothing came for a minute")
        pass(1200, bytesASecond = 100)
        assertEquals(emptyList(), locks)
        assertEquals(listOf(true, false, true), screen)
    }

    @Test
    fun everyOtherLockLocksAtOnceWhileItLoads() {
        for ((reason, act) in listOf<Pair<LockReason, LockManager.() -> Unit>>(
            LockReason.BACKGROUND to { onBackground() },
            LockReason.MANUAL to { lockNow() },
            LockReason.LOCKDOWN to { lockdownNow() },
        )) {
            setUp()
            locks.clear()
            video()
            player.waits()
            pass(30, bytesASecond = 100)
            val since = now
            lock.act()
            assertEquals(listOf(reason to 0L), lockedAfter(since))
        }
    }

    @Test
    fun aWaitThatIsOverHoldsNothing() {
        val ends = mapOf<String, (VideoModel) -> Unit>(
            "paused" to { it.toggle() },
            "ended" to { player.events.onEnded() },
            "failed" to { player.events.onError() },
            "closed" to { it.release() },
        )
        for ((how, end) in ends) {
            setUp()
            locks.clear()
            screen.clear()
            val m = video()
            player.waits()
            assertTrue(m.waiting)
            pass(300, bytesASecond = 100)
            end(m)
            assertFalse(m.waiting, how)
            assertEquals(listOf(true, false), screen, how)
            pass(1, bytesASecond = 100)
            assertEquals(listOf(LockReason.IDLE), locks.map { it.first }, "$how: the last touch was long ago")
            pass(30, bytesASecond = 100)
            assertEquals(listOf(true, false), screen, "$how: an old look holds nothing again")
            assertEquals(0, tasks.size, "$how: nobody looks any more")
        }
    }

    @Test
    fun aTapPausesAVideoThatWaits() {
        val m = video()
        player.waits()
        m.toggle()
        assertEquals(1, player.pauses)
        assertFalse(m.waiting)
    }

    @Test
    fun withoutAWatchAWaitHoldsNothing() {
        video(watch = false)
        player.waits()
        assertEquals(emptyList(), screen)
        pass(120)
        assertEquals(listOf(LockReason.IDLE), locks.map { it.first })
    }

    private companion object { const val IDLE = 120_000L }
}

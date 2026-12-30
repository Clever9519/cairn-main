package com.cairnlabs.core.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.v2.ItemV2

/** A platform video player for one item (P6.4). Main thread. */
interface VideoEngine {
    fun play()
    fun pause()

    /** [exact]: to the frame (letting go of the seek bar); otherwise the nearest keyframe (dragging it). */
    fun seekTo(positionMs: Long, exact: Boolean)
    val positionMs: Long

    /** Playback speed, 1 for normal (P18.1's player offers 0.75 to 2). */
    fun setSpeed(speed: Float) {}

    /** Stops, frees the decoder and closes the item. Idempotent. */
    fun release()
}

/** What the engine reports, on the main thread. */
interface VideoEvents {
    fun onReady(durationMs: Long)
    fun onVideoSize(width: Int, height: Int)
    fun onPlayingChanged(playing: Boolean)
    fun onEnded()
    fun onError()

    /** Step 6: a video that still arrives from the backup should play, and waits for a piece of it. Never for one that is on the phone. */
    fun onWaiting(waiting: Boolean) {}
}

/**
 * Step 6 (Owner, 2026-12-27): while a video loads, the idle lock waits. **Only as long as something comes:** after [quietMs] without a new byte, as with no internet,
 * it counts again, so that a phone left alone does not stay open. [loaded]: how much of the video is here. [later] runs a task on the main thread after some milliseconds.
 */
class LoadWatch(val loaded: () -> Long, val later: (millis: Long, task: () -> Unit) -> Unit, val quietMs: Long = QUIET_MS, val lookMs: Long = 5_000) {
    companion object {
        /** Not in Owner's words, which are of a video that loads: suggested to them, and the one number to change. */
        const val QUIET_MS = 60_000L
    }
}

enum class VideoState { IDLE, LOADING, READY, PLAYING, ENDED, ERROR }

/**
 * One video page's playback (P6.4), apart from the composables and the
 * platform player so the JVM tests reach it. Main thread.
 *
 * - **Nothing plays until [play]** (decision 3): no player exists before.
 * - **While playing, the idle lock is held and the screen kept on**
 *   (decision 4); pausing, the end, an error or [release] gives both back.
 *   So it is while a video that still arrives loads ([LoadWatch], step 6).
 * - **[release] frees the player**: on a swipe away, when the viewer closes,
 *   and so on a lock, which ends the screen.
 */
class VideoModel(
    val item: ItemV2,
    private val newEngine: (VideoEvents) -> VideoEngine,
    /** Pauses the idle lock; returns the function that resumes it. */
    private val holdIdle: () -> (() -> Unit),
    private val keepScreenOn: (Boolean) -> Unit,
    /** Null: a wait holds nothing. */
    private val loading: LoadWatch? = null,
) {
    /** Whether the item's file is still only in the backup ([com.cairnlabs.core.ui.CloudParts]): nothing can play then. Never, unless the app says otherwise. */
    var waits: () -> Boolean = { false }

    /** [play] was asked for while it [waits]; [arrived] does it. */
    var wanted by mutableStateOf(false)
        private set

    /** The file is here. */
    fun arrived() {
        if (wanted && !waits()) play()
    }

    var state by mutableStateOf(VideoState.IDLE)
        private set
    var durationMs by mutableLongStateOf(item.durationMs)
        private set
    var videoWidth by mutableIntStateOf(item.width.toInt())
        private set
    var videoHeight by mutableIntStateOf(item.height.toInt())
        private set

    /** Where the seek bar is held while it is dragged, else null. */
    var scrubbingTo by mutableStateOf<Long?>(null)
        private set

    /** Playback speed (P18.1); kept for the next player too. */
    var playbackSpeed by mutableStateOf(1f)
        private set

    /** The platform player while one exists; the screen attaches its surface to it. */
    var engine: VideoEngine? by mutableStateOf(null)
        private set

    private var release: (() -> Unit)? = null

    /** Step 6: it should play and waits for a piece that still loads. For the screen; [state] stays as it was. */
    var waiting by mutableStateOf(false)
        private set

    /** Whether [waiting] holds the idle lock: something came within [LoadWatch.quietMs]. */
    private var loads = false

    /** Which wait is watched; one that is over has another number. */
    private var watched = 0

    private val events = object : VideoEvents {
        override fun onReady(durationMs: Long) {
            if (durationMs > 0) this@VideoModel.durationMs = durationMs
            if (state == VideoState.LOADING) state = VideoState.READY
        }

        override fun onVideoSize(width: Int, height: Int) {
            if (width > 0 && height > 0) {
                videoWidth = width
                videoHeight = height
            }
        }

        override fun onPlayingChanged(playing: Boolean) {
            if (engine == null) return
            if (playing) {
                state = VideoState.PLAYING
            } else if (state == VideoState.PLAYING) {
                state = VideoState.READY
            }
            hold()
        }

        override fun onEnded() {
            if (engine == null) return
            state = VideoState.ENDED
            waits(false)
        }

        override fun onWaiting(waiting: Boolean) {
            if (engine != null) waits(waiting)
        }

        override fun onError() {
            engine?.release()
            engine = null
            state = VideoState.ERROR
            waits(false)
        }
    }

    val playing: Boolean get() = state == VideoState.PLAYING

    fun play() {
        if (state == VideoState.ERROR) return
        wanted = waits()
        if (wanted) return
        val e = engine ?: newEngine(events).also {
            engine = it
            state = VideoState.LOADING
            if (playbackSpeed != 1f) it.setSpeed(playbackSpeed)
        }
        if (state == VideoState.ENDED) {
            e.seekTo(0, exact = true)
            state = VideoState.READY
        }
        e.play()
    }

    fun pause() {
        wanted = false
        engine?.pause()
    }

    fun toggle() = if (playing || wanted || waiting) pause() else play()

    fun changeSpeed(value: Float) {
        playbackSpeed = value
        engine?.setSpeed(value)
    }

    /** Back or forward by [deltaMs] (P18.1's 10 s buttons), within the item. */
    fun skip(deltaMs: Long) {
        val e = engine ?: return
        val at = (e.positionMs + deltaMs).coerceIn(0, durationMs.coerceAtLeast(0))
        if (state == VideoState.ENDED && at < durationMs) state = VideoState.READY
        e.seekTo(at, exact = true)
    }

    /** Jumps to [positionMs] at once (a tap on the waveform). */
    fun seek(positionMs: Long) {
        scrub(positionMs)
        scrubEnd()
    }

    /** Where playback is now, or where the seek bar is being dragged. */
    fun positionMs(): Long = scrubbingTo ?: engine?.positionMs ?: 0

    /** Dragging the seek bar: keyframe seeks, so frames follow the finger. */
    fun scrub(positionMs: Long) {
        val at = positionMs.coerceIn(0, durationMs.coerceAtLeast(0))
        scrubbingTo = at
        engine?.seekTo(at, exact = false)
    }

    /** Letting go: an exact seek to where the bar was left. */
    fun scrubEnd() {
        val at = scrubbingTo ?: return
        scrubbingTo = null
        if (state == VideoState.ENDED && at < durationMs) state = VideoState.READY
        engine?.seekTo(at, exact = true)
    }

    fun release() {
        wanted = false
        engine?.release()
        engine = null
        scrubbingTo = null
        if (state != VideoState.ERROR) state = VideoState.IDLE
        waits(false)
    }

    private fun waits(now: Boolean) {
        if (now != waiting) {
            waiting = now
            watched++
            loads = now && loading != null
            if (loads) look(watched, loading!!.loaded(), 0)
        }
        hold()
    }

    /** [last] was here at the last look, and nothing new came for [quiet] milliseconds. Goes on until the wait is over: what comes later holds again. */
    private fun look(wait: Int, last: Long, quiet: Long) {
        val watch = loading ?: return
        watch.later(watch.lookMs) {
            if (wait != watched) return@later
            val here = watch.loaded()
            val still = if (here != last) 0 else quiet + watch.lookMs
            loads = still < watch.quietMs
            hold()
            look(wait, here, still)
        }
    }

    private fun hold() = holding(state == VideoState.PLAYING || loads)

    private fun holding(on: Boolean) {
        if (on && release == null) {
            release = holdIdle()
            keepScreenOn(true)
        } else if (!on && release != null) {
            release?.invoke()
            release = null
            keepScreenOn(false)
        }
    }
}

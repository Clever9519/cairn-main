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
}

enum class VideoState { IDLE, LOADING, READY, PLAYING, ENDED, ERROR }

/**
 * One video page's playback (P6.4), apart from the composables and the
 * platform player so the JVM tests reach it. Main thread.
 *
 * - **Nothing plays until [play]** (decision 3): no player exists before.
 * - **While playing, the idle lock is held and the screen kept on**
 *   (decision 4); pausing, the end, an error or [release] gives both back.
 * - **[release] frees the player**: on a swipe away, when the viewer closes,
 *   and so on a lock, which ends the screen.
 */
class VideoModel(
    val item: ItemV2,
    private val newEngine: (VideoEvents) -> VideoEngine,
    /** Pauses the idle lock; returns the function that resumes it. */
    private val holdIdle: () -> (() -> Unit),
    private val keepScreenOn: (Boolean) -> Unit,
) {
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
            holding(playing)
        }

        override fun onEnded() {
            if (engine == null) return
            state = VideoState.ENDED
            holding(false)
        }

        override fun onError() {
            engine?.release()
            engine = null
            state = VideoState.ERROR
            holding(false)
        }
    }

    val playing: Boolean get() = state == VideoState.PLAYING

    fun play() {
        if (state == VideoState.ERROR) return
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
        engine?.pause()
    }

    fun toggle() = if (playing) pause() else play()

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
        engine?.release()
        engine = null
        scrubbingTo = null
        if (state != VideoState.ERROR) state = VideoState.IDLE
        holding(false)
    }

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

package com.cairnlabs.core.viewer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.view.SurfaceView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.extractor.DefaultExtractorsFactory
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.media.DecryptingReader

/**
 * Media3 ExoPlayer for one vault video (P6.4), or a sound recording (P18.1). Create and use on the main
 * thread; events arrive there too.
 *
 * - **It reads the item through [VaultDataSource]**, one decrypted 64 KiB
 *   chunk at a time; nothing touches the disk (decision 2).
 * - **Its buffer is small** (about 15 s ahead, at most 16 MB), because what
 *   the player copies into its own memory cannot be wiped by the app.
 * - **No bandwidth meter**: Media3's default one watches the network, which an
 *   offline vault has no business doing (its permission is removed).
 * - Audio focus is taken while playing, and playback pauses if headphones
 *   are unplugged.
 */
@UnstableApi
class ExoVideoEngine(
    context: Context,
    vault: UnlockedVaultV2,
    id: ObjectId,
    private val events: VideoEvents,
) : VideoEngine {

    private val reader = SharedReader(vault, id)
    private var released = false

    /** True once [release] has run; the app then stops listing this player (P8.8). */
    val isReleased: Boolean get() = released

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, START_BUFFER_MS)
                .setTargetBufferBytes(MAX_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build(),
        )
        .setBandwidthMeter(NoBandwidthMeter)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        // The track's own size, so the screen lays out right before the first frame.
                        player.videoFormat?.let { f ->
                            val turned = f.rotationDegrees % 180 != 0
                            val w = if (turned) f.height else f.width
                            val h = if (turned) f.width else f.height
                            events.onVideoSize((w * f.pixelWidthHeightRatio).toInt(), h)
                        }
                        events.onReady(player.duration.takeIf { it != C.TIME_UNSET } ?: 0)
                    }
                    Player.STATE_ENDED -> events.onEnded()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = events.onPlayingChanged(isPlaying)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                // Rotation is already applied to these on API 21+.
                events.onVideoSize((videoSize.width * videoSize.pixelWidthHeightRatio).toInt(), videoSize.height)
            }

            override fun onPlayerError(error: PlaybackException) = events.onError()
        })
        // P18.1: a recording is raw AAC (ADTS), which has no index; seeking in it assumes a
        // constant bit rate, as the recorder makes. This changes nothing for MP4 videos.
        val extractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
        val source = ProgressiveMediaSource.Factory({ VaultDataSource(reader) }, extractors)
            .createMediaSource(MediaItem.fromUri(Uri.parse("vault://item")))
        player.setMediaSource(source)
        player.prepare()
    }

    override fun play() {
        if (!released) player.play()
    }

    override fun pause() {
        if (!released) player.pause()
    }

    override fun seekTo(positionMs: Long, exact: Boolean) {
        if (released) return
        player.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
        player.seekTo(positionMs)
    }

    override val positionMs: Long get() = if (released) 0 else player.currentPosition

    override fun setSpeed(speed: Float) {
        if (!released) player.setPlaybackSpeed(speed)
    }

    fun attach(view: SurfaceView) {
        if (!released) player.setVideoSurfaceView(view)
    }

    fun detach(view: SurfaceView) {
        if (!released) player.clearVideoSurfaceView(view)
    }

    override fun release() {
        if (released) return
        released = true
        player.release()
        reader.close()
    }

    private companion object {
        const val MIN_BUFFER_MS = 5_000
        const val MAX_BUFFER_MS = 15_000
        const val START_BUFFER_MS = 1_000
        const val MAX_BUFFER_BYTES = 16 * 1024 * 1024
    }
}

/**
 * One [DecryptingReader] for a playback, opened on first use (on the
 * player's loading thread) and shared by every [VaultDataSource] the player
 * makes, so a seek reopens nothing. Closing it ends every read.
 */
@UnstableApi
internal class SharedReader(private val vault: UnlockedVaultV2, private val id: ObjectId) {
    private var reader: DecryptingReader? = null
    private var closed = false

    @Synchronized
    fun get(): DecryptingReader {
        check(!closed) { "closed" }
        return reader ?: DecryptingReader(vault.openItem(id)).also { reader = it }
    }

    @Synchronized
    fun close() {
        closed = true
        runCatching { reader?.close() }
        reader = null
    }
}

/**
 * A Media3 [DataSource] over a vault item (P6.4 decision 2): each read
 * decrypts from the item's 64 KiB chunks through [DecryptingReader]. Any
 * failure, a lock included (the vault closes the item), ends the read with an
 * error.
 */
@UnstableApi
internal class VaultDataSource(private val shared: SharedReader) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val size = try {
            shared.get().size
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        uri = dataSpec.uri
        position = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, size - position) else size - position
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = try {
            shared.get().readAt(position, buffer, offset, minOf(length.toLong(), remaining).toInt())
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** A bandwidth meter that measures nothing and watches no network. */
@UnstableApi
private object NoBandwidthMeter : BandwidthMeter {
    override fun getBitrateEstimate(): Long = 0
    override fun getTransferListener(): TransferListener? = null
    override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) {}
    override fun removeEventListener(eventListener: BandwidthMeter.EventListener) {}
}

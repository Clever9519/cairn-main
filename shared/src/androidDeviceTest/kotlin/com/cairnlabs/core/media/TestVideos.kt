package com.cairnlabs.core.media

import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** Short videos made on the phone for device tests, so nothing is downloaded. */
object TestVideos {

    /**
     * A short H.264 MP4 of solid colours. With [location], Android's own muxer
     * tags it (`MediaMuxer.setLocation`), as the camera app does.
     */
    fun encode(
        file: File,
        width: Int,
        height: Int,
        seconds: Int,
        location: Pair<Float, Float>? = null,
        /** Adds a silent AAC track, so playback goes through a real audio path (P6.4). */
        withAudio: Boolean = false,
    ) {
        val audio = if (withAudio) silentAac(seconds) else null
        val fps = 10
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        location?.let { (lat, lon) -> muxer.setLocation(lat, lon) }
        var track = -1
        var firstVideoUs = -1L
        val info = MediaCodec.BufferInfo()

        fun drain(endOfStream: Boolean) {
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(encoder.outputFormat)
                        val audioTrack = audio?.let { muxer.addTrack(it.first) }
                        muxer.start()
                        if (audio != null && audioTrack != null) {
                            for ((bytes, sample) in audio.second) muxer.writeSampleData(audioTrack, java.nio.ByteBuffer.wrap(bytes), sample)
                        }
                    }
                    index >= 0 -> {
                        val buffer = encoder.getOutputBuffer(index)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        // Surface input is stamped with the phone's uptime; start the video at 0, like the audio.
                        if (info.size > 0 && firstVideoUs < 0) firstVideoUs = info.presentationTimeUs
                        if (info.size > 0) info.presentationTimeUs -= firstVideoUs
                        if (info.size > 0 && track >= 0) muxer.writeSampleData(track, buffer, info)
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        repeat(seconds * fps) { frame ->
            val canvas = surface.lockHardwareCanvas()
            canvas.drawColor(colors[(frame / fps) % colors.size])
            surface.unlockCanvasAndPost(canvas)
            drain(endOfStream = false)
            Thread.sleep(1000L / fps)
        }
        encoder.signalEndOfInputStream()
        drain(endOfStream = true)
        encoder.stop()
        encoder.release()
        surface.release()
        muxer.stop()
        muxer.release()
    }

    /** [seconds] of silence encoded as AAC: its format and its samples, in order. */
    private fun silentAac(seconds: Int): Pair<MediaFormat, List<Pair<ByteArray, MediaCodec.BufferInfo>>> {
        val rate = 44_100
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val samples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        var outputFormat: MediaFormat? = null
        val totalFrames = rate.toLong() * seconds
        var fed = 0L
        var inputDone = false
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index)!!
                    buffer.clear()
                    val frames = minOf((buffer.capacity() / 2).toLong(), totalFrames - fed).toInt()
                    val time = fed * 1_000_000 / rate
                    if (frames <= 0) {
                        codec.queueInputBuffer(index, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        buffer.put(ByteArray(frames * 2))
                        codec.queueInputBuffer(index, 0, frames * 2, time, 0)
                        fed += frames
                    }
                }
            }
            val out = codec.dequeueOutputBuffer(info, 10_000)
            when {
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                out >= 0 -> {
                    val buffer = codec.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val bytes = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.get(bytes)
                        val copy = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()) }
                        samples += bytes to copy
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
        codec.stop()
        codec.release()
        return requireNotNull(outputFormat) { "the AAC encoder gave no format" } to samples
    }
}

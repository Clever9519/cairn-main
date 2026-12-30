package com.cairnlabs.core.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * [AudioCapture] on Android (P18.1): `AudioRecord` for the microphone,
 * `MediaCodec` for AAC-LC, mono, 48 kHz, 96 kbit/s, and each encoded frame
 * handed out with its ADTS header. The phone's own noise suppressor and
 * automatic gain control are switched on where it has them. No library, no
 * file: the frames go to [AudioCaptureEvents.onAudio] and nowhere else.
 *
 * One thread per recording, "vault-audio", does everything: reading, encoding,
 * pausing (the microphone is let go while paused, so the phone's privacy dot
 * goes out) and the drain at the end. The PCM and frame buffers are wiped when
 * it ends.
 */
class AndroidAudioCapture(private val context: Context) : AudioCapture {

    @Volatile private var stopRequested = false
    @Volatile private var paused = false
    private var thread: Thread? = null

    override fun start(events: AudioCaptureEvents): Boolean {
        if (thread != null) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return false
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, SAMPLE_RATE * BYTES_PER_SAMPLE / 2), // half a second of room
            )
        } catch (_: Exception) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, Adts.CHANNELS).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, READ_BYTES * 2)
                }
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        } catch (_: Exception) {
            record.release()
            return false
        }
        val effects = listOfNotNull(
            if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull() else null,
            if (AutomaticGainControl.isAvailable()) runCatching { AutomaticGainControl.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull() else null,
        )
        try {
            record.startRecording()
        } catch (_: Exception) {
            effects.forEach { runCatching { it.release() } }
            record.release()
            runCatching { codec.stop() }
            codec.release()
            return false
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            effects.forEach { runCatching { it.release() } }
            record.release()
            runCatching { codec.stop() }
            codec.release()
            return false // another app holds the microphone
        }
        thread = Thread({ run(record, codec, effects, events) }, "vault-audio").also { it.start() }
        return true
    }

    override fun pause() {
        paused = true
    }

    override fun resume() {
        paused = false
    }

    override fun stop() {
        stopRequested = true
    }

    private fun run(record: AudioRecord, codec: MediaCodec, effects: List<android.media.audiofx.AudioEffect>, events: AudioCaptureEvents) {
        val pcm = ByteArray(READ_BYTES)
        val frame = ByteArray(MAX_FRAME_BYTES)
        val info = MediaCodec.BufferInfo()
        var samples = 0L
        var levelSamples = 0
        var levelSum = 0.0
        var micOn = true
        // Sound that was handed over is good whatever happens next, unless it could not be written.
        var frames = 0L
        val out = object : AudioCaptureEvents by events {
            override fun onAudio(bytes: ByteArray, offset: Int, length: Int) {
                try {
                    events.onAudio(bytes, offset, length)
                } catch (e: Exception) {
                    throw NotTaken(e)
                }
                frames++
            }
        }
        var early = false
        var failed = false
        try {
            early = !worked { while (!stopRequested) {
                if (paused) {
                    if (micOn) {
                        record.stop()
                        micOn = false
                    }
                    Thread.sleep(PAUSE_POLL_MS)
                    continue
                }
                if (!micOn) {
                    record.startRecording()
                    micOn = true
                }
                val n = record.read(pcm, 0, pcm.size)
                check(n >= 0) { "the microphone was taken away" }
                if (n == 0) continue
                // Loudness: RMS over 50 ms windows, on a 60 dB scale.
                var i = 0
                while (i + 1 < n) {
                    val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                    levelSum += s * s
                    levelSamples++
                    if (levelSamples == LEVEL_WINDOW) {
                        val rms = sqrt(levelSum / levelSamples)
                        val db = if (rms < 1) -60.0 else 20 * log10(rms / 32768.0)
                        events.onLevel(((db + 60) / 60).toFloat().coerceIn(0f, 1f), (samples + i / 2) * 1000 / SAMPLE_RATE)
                        levelSum = 0.0
                        levelSamples = 0
                    }
                    i += 2
                }
                queue(codec, pcm, n, samples, info, frame, out)
                samples += n / BYTES_PER_SAMPLE
                drain(codec, info, frame, out, untilEnd = false)
            } }
            // Also after an error: the encoder may still hold the last moments.
            val drained = worked {
                queueEnd(codec, samples, info, frame, out)
                drain(codec, info, frame, out, untilEnd = true)
            }
            early = early || !drained
        } catch (_: NotTaken) {
            failed = true // a lock (the vault draft refuses the next frame), or no room to write it
        } finally {
            pcm.fill(0)
            frame.fill(0)
            runCatching { if (micOn) record.stop() }
            effects.forEach { runCatching { it.release() } }
            record.release()
            runCatching { codec.stop() }
            codec.release()
        }
        if (early && !failed) events.onStoppedEarly()
        // What the encoder kept to itself when it failed is not in the recording.
        val length = if (early) minOf(samples, frames * SAMPLES_PER_FRAME) else samples
        events.onEnded(length * 1000 / SAMPLE_RATE, failed)
    }

    /** What was recorded could not be written ([AudioCaptureEvents.onAudio] threw): nothing of it can be kept. */
    private class NotTaken(cause: Exception) : Exception(cause)

    /** Runs [block]; false when the microphone or the encoder failed in it. */
    private inline fun worked(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: NotTaken) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * Feeds [length] bytes of PCM to the encoder. While it has no room, what it
     * has made is handed out first, so the two never wait on each other.
     */
    private fun queue(codec: MediaCodec, pcm: ByteArray, length: Int, samplesBefore: Long, info: MediaCodec.BufferInfo, frame: ByteArray, events: AudioCaptureEvents) {
        var offset = 0
        var tries = 0
        while (offset < length) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) {
                if (++tries > END_TRIES) throw IllegalStateException("the encoder stopped taking sound")
                drain(codec, info, frame, events, untilEnd = false)
                continue
            }
            tries = 0
            val buffer = codec.getInputBuffer(index) ?: throw IllegalStateException("no input buffer")
            buffer.clear()
            val take = minOf(length - offset, buffer.remaining())
            buffer.put(pcm, offset, take)
            codec.queueInputBuffer(index, 0, take, ptsOf(samplesBefore + offset / BYTES_PER_SAMPLE), 0)
            offset += take
        }
    }

    /** Tells the encoder the sound has ended, handing out frames while it waits for room. */
    private fun queueEnd(codec: MediaCodec, samples: Long, info: MediaCodec.BufferInfo, frame: ByteArray, events: AudioCaptureEvents) {
        repeat(END_TRIES) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, ptsOf(samples), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
            drain(codec, info, frame, events, untilEnd = false)
        }
        throw IllegalStateException("the encoder did not take the end of the sound")
    }

    private fun ptsOf(samples: Long) = samples * 1_000_000L / SAMPLE_RATE

    /** Hands out every frame the encoder has ready; with [untilEnd], until its end of stream. */
    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, frame: ByteArray, events: AudioCaptureEvents, untilEnd: Boolean) {
        var idleTries = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEnd || ++idleTries > END_TRIES) return
                continue
            }
            if (index < 0) continue // format or buffers changed: nothing to hand out
            val buffer = codec.getOutputBuffer(index)
            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (buffer != null && !config && info.size > 0) {
                val size = minOf(info.size, frame.size - Adts.HEADER_BYTES)
                buffer.position(info.offset)
                buffer.get(frame, Adts.HEADER_BYTES, size)
                Adts.header(size, frame)
                try {
                    events.onAudio(frame, 0, size + Adts.HEADER_BYTES)
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
            } else {
                codec.releaseOutputBuffer(index, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private companion object {
        const val SAMPLE_RATE = Adts.SAMPLE_RATE
        const val BYTES_PER_SAMPLE = 2
        const val BIT_RATE = 96_000

        /** AAC-LC. */
        const val SAMPLES_PER_FRAME = 1024

        /** 20 ms of PCM per read. */
        const val READ_BYTES = SAMPLE_RATE / 50 * BYTES_PER_SAMPLE

        /** 50 ms: twenty loudness readings a second. */
        const val LEVEL_WINDOW = SAMPLE_RATE / 20

        /** An AAC frame at 96 kbit/s is about 512 bytes; ADTS allows 8191. */
        const val MAX_FRAME_BYTES = 8191

        const val TIMEOUT_US = 10_000L
        const val END_TRIES = 100
        const val PAUSE_POLL_MS = 20L
    }
}

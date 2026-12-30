package com.cairnlabs.core.smart.speech

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.cairnlabs.core.media.DecryptingReader
import com.cairnlabs.core.smart.SmartFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A recording's sound for speech to text, decoded in memory as it is read and turned into 16 kHz mono ([Resampler]);
 * never a file (rule 6). The item is decrypted chunk by chunk as the decoder asks ([DecryptingReader]), so a long
 * recording is never whole in memory. The app's own recordings are AAC in ADTS frames (P18.1): their frames go straight
 * to the phone's AAC decoder. Anything else goes through [MediaExtractor] over the same reader ([MediaDataSource]).
 * Every buffer of ours is zero-filled after use, and the decoder's output buffers before they go back to it.
 */
class AndroidAudioPcm private constructor(
    private val reader: DecryptingReader,
    private val codec: MediaCodec,
    private val input: Input,
    rate: Int,
) : PcmSource {
    /** Compressed samples, one at a time, into the decoder's buffer. */
    internal interface Input {
        /** The next sample's length and time in microseconds, or null at the end. */
        fun next(into: ByteBuffer): Pair<Int, Long>?
        fun close() {}
    }

    private var resampler = Resampler(rate)
    private var pushed = false
    private var channels = 1
    private var floatPcm = false
    private var inputEnded = false
    private var done = false
    private val info = MediaCodec.BufferInfo()
    private var mono = FloatArray(0)
    private var raw = ByteArray(0)
    private var idle = 0

    override fun read(into: FloatArray, offset: Int, length: Int): Int {
        while (true) {
            val n = resampler.take(into, offset, length)
            if (n > 0 || done) return n
            step()
        }
    }

    private fun step() {
        var moved = false
        if (!inputEnded) {
            val i = codec.dequeueInputBuffer(TIMEOUT_US)
            if (i >= 0) {
                val buffer = codec.getInputBuffer(i) ?: error("no input buffer")
                buffer.clear()
                val sample = input.next(buffer)
                if (sample == null) {
                    codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEnded = true
                } else {
                    codec.queueInputBuffer(i, 0, sample.first, sample.second, 0)
                }
                moved = true
            }
        }
        val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
        if (o >= 0) {
            moved = true
            val buffer = codec.getOutputBuffer(o)
            if (buffer != null && info.size > 0) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                take(buffer)
                wipe(buffer)
            }
            codec.releaseOutputBuffer(o, false)
            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                resampler.finish()
                done = true
            }
        } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            moved = true
            val format = codec.outputFormat
            channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceIn(1, 8)
            floatPcm = format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
            val rate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
            // HE-AAC reports its real rate only here; once sound has gone through, the rate stays.
            if (rate in 1000..768_000 && !pushed) resampler = Resampler(rate)
        }
        idle = if (moved) 0 else idle + 1
        check(idle < MAX_IDLE_STEPS) { "the decoder stopped" }
    }

    /** The decoder's PCM in [buffer], interleaved, as mono floats into the resampler. */
    private fun take(buffer: ByteBuffer) {
        val bytes = buffer.remaining()
        if (raw.size < bytes) {
            raw.fill(0)
            raw = ByteArray(bytes)
        }
        buffer.get(raw, 0, bytes)
        val width = if (floatPcm) 4 else 2
        val frames = bytes / (width * channels)
        if (mono.size < frames) {
            mono.fill(0f)
            mono = FloatArray(frames)
        }
        val b = ByteBuffer.wrap(raw, 0, bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) s += if (floatPcm) b.getFloat() else b.getShort() / 32768f
            mono[f] = s / channels
        }
        resampler.push(mono, 0, frames)
        pushed = true
        raw.fill(0, 0, bytes)
        mono.fill(0f, 0, frames)
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { input.close() }
        runCatching { reader.close() }
        resampler.wipe()
        raw.fill(0)
        mono.fill(0f)
    }

    /** The app's own recordings: ADTS frames read one after the other, their headers left out. */
    private class AdtsInput(private val reader: DecryptingReader, private val rate: Int) : Input {
        private var at = 0L
        private var frames = 0L
        private val header = ByteArray(9)
        private val frame = ByteArray(8192)

        override fun next(into: ByteBuffer): Pair<Int, Long>? {
            if (at + 7 > reader.size || !readFully(at, header, 7)) return null
            val length = com.cairnlabs.core.audio.Adts.frameLength(header)
            val headerBytes = if ((header[1].toInt() and 1) == 1) 7 else 9
            if (length <= headerBytes || at + length > reader.size) return null
            val payload = length - headerBytes
            if (payload > into.remaining() || !readFully(at + headerBytes, frame, payload)) return null
            into.put(frame, 0, payload)
            frame.fill(0, 0, payload)
            at += length
            return payload to (frames++ * 1024L * 1_000_000L / rate)
        }

        private fun readFully(from: Long, into: ByteArray, n: Int): Boolean {
            var got = 0
            while (got < n) {
                val r = reader.readAt(from + got, into, got, n - got)
                if (r <= 0) return false
                got += r
            }
            return true
        }

        override fun close() {
            header.fill(0)
            frame.fill(0)
        }
    }

    /** Any other sound file, through the phone's own extractor reading the decrypting reader. */
    private class ExtractorInput(private val extractor: MediaExtractor) : Input {
        override fun next(into: ByteBuffer): Pair<Int, Long>? {
            val n = extractor.readSampleData(into, 0)
            if (n < 0) return null
            val time = extractor.sampleTime.coerceAtLeast(0)
            extractor.advance()
            return n to time
        }

        override fun close() = extractor.release()
    }

    private class VaultSource(private val reader: DecryptingReader) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= reader.size) return -1
            if (size <= 0) return 0
            return reader.readAt(position, buffer, offset, size)
        }

        override fun getSize(): Long = reader.size

        override fun close() {}
    }

    companion object {
        private const val TIMEOUT_US = 10_000L

        /** About twenty seconds of a decoder that neither takes nor gives anything. */
        private const val MAX_IDLE_STEPS = 1_000

        private val ADTS_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        private fun MediaFormat.intOr(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback

        private fun wipe(buffer: ByteBuffer) = runCatching {
            buffer.clear()
            while (buffer.hasRemaining()) buffer.put(0)
        }

        /** [file]'s sound, ready to read; null when the phone cannot decode it. A lock closes the file under it. Worker thread. */
        fun open(file: SmartFile): PcmSource? {
            val reader = DecryptingReader(file.open())
            try {
                adts(reader)?.let { return it }
                return extracted(reader) ?: run { reader.close(); null }
            } catch (e: Exception) {
                runCatching { reader.close() }
                if (e is com.cairnlabs.core.engine.VaultLockedException) throw e
                return null
            }
        }

        /** The AAC decoder set up from the first ADTS header (its AudioSpecificConfig as `csd-0`), or null if it is not ADTS. */
        private fun adts(reader: DecryptingReader): PcmSource? {
            val h = ByteArray(7)
            if (reader.size < 7 || reader.readAt(0, h, 0, 7) != 7 || com.cairnlabs.core.audio.Adts.frameLength(h) < 7) return null
            val objectType = ((h[2].toInt() shr 6) and 3) + 1
            val frequency = (h[2].toInt() shr 2) and 0xF
            val channelConfig = ((h[2].toInt() and 1) shl 2) or ((h[3].toInt() shr 6) and 3)
            if (frequency >= ADTS_RATES.size || channelConfig == 0) return null
            val rate = ADTS_RATES[frequency]
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channelConfig)
            val csd = byteArrayOf(((objectType shl 3) or (frequency shr 1)).toByte(), (((frequency and 1) shl 7) or (channelConfig shl 3)).toByte())
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
            } catch (e: Exception) {
                codec.release()
                throw e
            }
            return AndroidAudioPcm(reader, codec, AdtsInput(reader, rate), rate)
        }

        private fun extracted(reader: DecryptingReader): PcmSource? {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(VaultSource(reader))
                val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                    ?: run { extractor.release(); return null }
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val rate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
                if (rate !in 1000..768_000) {
                    extractor.release()
                    return null
                }
                val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                } catch (e: Exception) {
                    codec.release()
                    throw e
                }
                return AndroidAudioPcm(reader, codec, ExtractorInput(extractor), rate)
            } catch (e: Exception) {
                runCatching { extractor.release() }
                throw e
            }
        }
    }
}

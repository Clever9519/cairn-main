package com.cairnlabs.core.audio

/**
 * The microphone and the AAC encoder (P18.1), on the platform's own thread.
 * Android: `AudioRecord` and `MediaCodec`, with the phone's noise suppressor
 * and automatic gain control where it has them.
 *
 * Everything it produces goes to [AudioCaptureEvents.onAudio] as it is made:
 * AAC frames, each with its 7-byte ADTS header (docs/VAULT_FORMAT.md §4). It
 * writes no file.
 */
interface AudioCapture {
    /**
     * Starts recording. False, with nothing started, if the microphone or the
     * encoder would not start (no permission, or another app holds the
     * microphone). [events] are called on the capture thread.
     */
    fun start(events: AudioCaptureEvents): Boolean

    /** Stops taking sound in, and lets go of the microphone, until [resume]. The length stops growing. */
    fun pause()

    fun resume()

    /**
     * Ends the recording: the encoder is drained, then [AudioCaptureEvents.onEnded]
     * is called once, on the capture thread. Harmless after it has ended.
     */
    fun stop()
}

/** What a recording reports, all on the capture thread. */
interface AudioCaptureEvents {
    /**
     * The next ADTS frames. Throwing here (a lock: the vault draft refuses)
     * ends the recording as failed.
     */
    fun onAudio(bytes: ByteArray, offset: Int, length: Int)

    /** About twenty times a second while recording: the loudness 0..1 and the length so far. */
    fun onLevel(level: Float, durationMs: Long)

    /**
     * At most once, right before [onEnded]: the microphone or the encoder gave up by itself. The sound until then is whole and was handed over, so
     * [onEnded] follows with `failed = false` and its length.
     */
    fun onStoppedEarly() {}

    /** Exactly once. [durationMs] is the exact length encoded; [failed] if what was recorded cannot be kept (a write was refused). */
    fun onEnded(durationMs: Long, failed: Boolean)
}

/** ADTS framing for AAC-LC (ISO/IEC 13818-7): the 7-byte header before each raw frame. */
object Adts {
    const val HEADER_BYTES = 7
    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 1

    /** Sampling frequency index 3 is 48 kHz. */
    private const val FREQUENCY_INDEX = 3

    /** AAC-LC is object type 2; ADTS stores it minus one. */
    private const val PROFILE = 1

    /** Writes the header for a raw frame of [payloadBytes] into [into] at [at]. */
    fun header(payloadBytes: Int, into: ByteArray, at: Int = 0) {
        val frame = payloadBytes + HEADER_BYTES
        require(frame < (1 shl 13)) { "an ADTS frame is at most 8191 bytes" }
        into[at] = 0xFF.toByte()
        into[at + 1] = 0xF1.toByte() // sync, MPEG-4, layer 0, no CRC
        into[at + 2] = ((PROFILE shl 6) or (FREQUENCY_INDEX shl 2) or (CHANNELS shr 2)).toByte()
        into[at + 3] = (((CHANNELS and 3) shl 6) or (frame shr 11)).toByte()
        into[at + 4] = ((frame shr 3) and 0xFF).toByte()
        into[at + 5] = (((frame and 7) shl 5) or 0x1F).toByte() // buffer fullness 0x7FF: variable
        into[at + 6] = 0xFC.toByte() // ...fullness, one raw block
    }

    /** The frame length a header at [at] declares, header included, or -1 if it is not an ADTS header. */
    fun frameLength(bytes: ByteArray, at: Int = 0): Int {
        if (at + HEADER_BYTES > bytes.size) return -1
        if (bytes[at] != 0xFF.toByte() || (bytes[at + 1].toInt() and 0xF6) != 0xF0) return -1
        return ((bytes[at + 3].toInt() and 3) shl 11) or ((bytes[at + 4].toInt() and 0xFF) shl 3) or ((bytes[at + 5].toInt() and 0xFF) shr 5)
    }
}

/** A platform with no microphone, and the JVM tests' default: nothing ever starts. */
object NoAudioCapture : AudioCapture {
    override fun start(events: AudioCaptureEvents): Boolean = false
    override fun pause() {}
    override fun resume() {}
    override fun stop() {}
}

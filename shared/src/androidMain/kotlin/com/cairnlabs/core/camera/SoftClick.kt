package com.cairnlabs.core.camera

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The camera's own shutter cue when camera sounds are on (FEEDBACK 2026-11-17: the system's was
 * too loud and too long): a 35 ms tick made here, so there is no sound file and no new library.
 * Main thread. Where the law requires the shutter sound, the system's sound is used instead.
 */
internal class SoftClick(private val volume: Float = VOLUME) {
    private var track: AudioTrack? = null

    fun play() {
        runCatching {
            val t = track ?: build().also { track = it }
            t.stop()
            t.setPlaybackHeadPosition(0)
            t.play()
        }
    }

    fun release() {
        runCatching { track?.release() }
        track = null
    }

    private fun build(): AudioTrack {
        val pcm = samples()
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(pcm, 0, pcm.size)
        t.setVolume(volume)
        return t
    }

    companion object {
        const val RATE = 22_050
        const val DURATION_MS = 35
        const val VOLUME = 0.35f

        /** A short sine tick at 1.6 kHz that dies away quickly. */
        fun samples(): ShortArray {
            val n = RATE * DURATION_MS / 1000
            return ShortArray(n) { i ->
                val t = i.toDouble() / RATE
                val fade = exp(-t * 140.0)
                (sin(2 * PI * 1_600.0 * t) * fade * Short.MAX_VALUE * 0.8).toInt().toShort()
            }
        }
    }
}

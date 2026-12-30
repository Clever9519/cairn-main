package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.IosHeldData
import platform.Foundation.NSData

/**
 * P33.12: one recording's sound for Apple's player, whole and **in memory, never a decrypted file** (rule 6 on iPhone).
 * SwiftUI gives [data] to `AVAudioPlayer`. The vault's lock ends it at once ([state] 3). Main thread.
 */
class IosSound internal constructor(
    vault: UnlockedVaultV2,
    item: ItemV2,
    worker: (() -> Unit) -> Unit,
    main: (() -> Unit) -> Unit,
    private val holdIdle: () -> (() -> Unit),
    /** Closed: a due timer may delete the recording again. */
    private val letGo: () -> Unit,
) {
    private var held: IosHeldData? = null
    private var closed = false
    private var releaseIdle: (() -> Unit)? = null

    /** 0 getting ready, 1 ready, 2 it cannot be played here, 3 over (closed or locked). */
    var state by mutableStateOf(0)
        private set

    val data: NSData? get() = held?.data

    /** What the player is told the bytes are: "public.aac-audio" for the vault's own recordings, which have no header of their own. */
    val typeHint: String? = when (item.mimeType.substringBefore(';').trim().lowercase()) {
        "audio/aac", "audio/aac-adts", "audio/x-aac" -> "public.aac-audio"
        "audio/mpeg", "audio/mp3" -> "public.mp3"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "com.apple.m4a-audio"
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "com.microsoft.waveform-audio"
        "audio/flac", "audio/x-flac" -> "org.xiph.flac"
        else -> null
    }

    init {
        if (item.plaintextSize > MAX_BYTES) {
            state = 2
        } else {
            worker {
                val got = runCatching { IosHeldData.of(vault, item) }.getOrNull()
                main {
                    when {
                        closed -> got?.close()
                        got == null -> state = 2
                        else -> {
                            held = got
                            state = 1
                            got.onGone { main { if (!closed) over() } }
                        }
                    }
                }
            }
        }
    }

    fun watched(): Any? {
        state
        return null
    }

    /** While it plays, the idle lock waits (the screen may turn off as usual, which locks the vault). */
    fun playing(on: Boolean) {
        if (on && !closed) {
            if (releaseIdle == null) releaseIdle = holdIdle()
        } else {
            releaseIdle?.invoke()
            releaseIdle = null
        }
    }

    private fun over() {
        playing(false)
        state = 3
    }

    fun close() {
        if (closed) return
        over()
        closed = true
        letGo()
        held?.close()
        held = null
    }

    private companion object {
        /** Half an hour of uncompressed stereo; anything larger is opened in another app. */
        const val MAX_BYTES = 350L shl 20
    }
}

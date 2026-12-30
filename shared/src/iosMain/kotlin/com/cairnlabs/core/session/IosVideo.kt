package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.DecryptingReader
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference

/**
 * P33.10b: one video's bytes for Apple's player, **from memory, never from a decrypted file** (rule 6 on iPhone). The
 * SwiftUI video page gives `AVPlayer` a URL of its own scheme and answers each of the player's requests with [read]
 * (an `AVAssetResourceLoaderDelegate`), so the video is decrypted chunk by chunk as it plays, as `ExoVideoEngine`'s
 * data source does on Android. The vault's lock closes the item under it, after which every [read] returns null and the
 * player stops; Swift closes this when the page goes.
 *
 * [read] and [length] run on the player's loading queue (one serial queue); the rest on the main thread.
 */
class IosVideo internal constructor(
    private val vault: UnlockedVaultV2,
    private val item: ItemV2,
    private val holdIdle: () -> (() -> Unit),
    private val keepScreenOn: (Boolean) -> Unit,
) {
    private val reader = AtomicReference<DecryptingReader?>(null)
    private val closed = AtomicInt(0)
    private var releaseIdle: (() -> Unit)? = null

    /** Apple's player plays MP4, MOV and 3GP; MKV and WebM it cannot, so the page says so and offers Share. */
    val canPlay: Boolean = item.mimeType.substringBefore(';').trim().lowercase() in PLAYABLE

    /** The type Apple's player is told the bytes are. */
    val contentType: String = when (item.mimeType.substringBefore(';').trim().lowercase()) {
        "video/quicktime" -> "com.apple.quicktime-movie"
        "video/3gpp" -> "public.3gpp"
        "video/3gpp2" -> "public.3gpp2"
        "video/x-m4v" -> "com.apple.m4v-video"
        else -> "public.mpeg-4"
    }

    /** The URL the page hands the player: its own scheme, so the player asks the page for every byte. */
    val url: String = "cairn-video://item/${item.id.toHex()}.mp4"

    private fun open(): DecryptingReader? {
        if (closed.value != 0 || vault.isLocked) return null
        reader.value?.let { return it }
        val opened = runCatching { DecryptingReader(vault.openItem(item.id)) }.getOrNull() ?: return null
        if (!reader.compareAndSet(null, opened)) {
            runCatching { opened.close() }
            return reader.value
        }
        if (closed.value != 0) {
            runCatching { opened.close() }
            return null
        }
        return opened
    }

    /** The video's length in bytes, or -1 if it cannot be read (the vault locked). Loading queue. */
    fun length(): Long = open()?.size ?: -1L

    /**
     * Up to [count] bytes from [offset], or null at the end, after [close] or once the vault locked. The bytes are copied
     * once into the `NSData` the player takes; the app cannot wipe the player's copies (spec §6.4). Loading queue.
     */
    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    fun read(offset: Long, count: Int): NSData? {
        val source = open() ?: return null
        if (count <= 0 || offset < 0 || offset >= source.size) return null
        val want = minOf(count.toLong(), source.size - offset).toInt()
        val buffer = ByteArray(want)
        return try {
            var filled = 0
            while (filled < want) {
                val n = source.readAt(offset + filled, buffer, filled, want - filled)
                if (n <= 0) break
                filled += n
            }
            if (filled <= 0) {
                null
            } else {
                buffer.usePinned { NSData.create(bytes = it.addressOf(0), length = filled.convert()) }
            }
        } catch (e: Exception) {
            // The item was closed under the player (a lock) or the page went.
            null
        } finally {
            VaultCrypto.wipe(buffer)
        }
    }

    /** The player started or stopped: while it plays, the idle lock waits and the screen stays on. Main thread. */
    fun playing(on: Boolean) {
        if (on && closed.value == 0) {
            if (releaseIdle == null) {
                releaseIdle = holdIdle()
                keepScreenOn(true)
            }
        } else {
            releaseIdle?.let {
                releaseIdle = null
                it()
                keepScreenOn(false)
            }
        }
    }

    /** The page went: the idle lock and the screen are given back and the item is closed. Idempotent. Main thread. */
    fun close() {
        if (!closed.compareAndSet(0, 1)) return
        playing(false)
        reader.getAndSet(null)?.let { runCatching { it.close() } }
    }

    private companion object {
        val PLAYABLE = setOf("video/mp4", "video/quicktime", "video/3gpp", "video/3gpp2", "video/x-m4v")
    }
}

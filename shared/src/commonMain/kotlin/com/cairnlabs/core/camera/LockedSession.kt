package com.cairnlabs.core.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.VaultCrypto

/**
 * The locked camera's own previews (P17.2, plan E2, as Owner changed it on 2026-11-19): what was taken
 * **since the locked camera opened**, held in memory only, for its last-shot thumbnail and its small viewer.
 *
 * - **Nothing here comes from the inbox or the vault.** Each preview is handed in by the saver that just
 *   sealed it ([InboxSavers]), as copies; the session holds no file system and no key, and cannot read
 *   anything back.
 * - **Memory caps:** the newest [maxFull] photos keep their full JPEG for the viewer, and together at most
 *   [maxFullBytes]; older ones keep only their thumbnail. At most [maxPreviews] previews are kept; past
 *   that the oldest goes. Every capture is in the inbox whatever this keeps. Whatever is dropped is wiped.
 * - **A video's preview is its still frame** (its thumbnail), never playback.
 * - **[end] wipes every byte** and the session stays ended: anything handed in afterwards (a recording
 *   still being sealed when the camera was left) is wiped at once and not kept. Opening the camera again
 *   starts a new, empty session.
 *
 * Main thread.
 */
class LockedSession(
    private val maxFull: Int = MAX_FULL_PHOTOS,
    private val maxFullBytes: Long = MAX_FULL_BYTES,
    private val maxPreviews: Int = MAX_PREVIEWS,
) {
    /** One capture of this session. Its arrays are the session's; they are wiped when it lets go of them. */
    class Preview internal constructor(
        /** 1 for the session's first capture, then 2, … ; stable, for the screen's keys. */
        val serial: Int,
        val isVideo: Boolean,
        thumbnail: ByteArray?,
        full: ByteArray?,
    ) {
        /** The square JPEG thumbnail, or null if none could be made (the screen draws a placeholder). */
        var thumbnail: ByteArray? = thumbnail
            internal set

        /** The photo's JPEG, while it is among the newest kept whole; null for a video and for older photos. */
        var full: ByteArray? = full
            internal set

        internal fun wipe() {
            thumbnail?.let(VaultCrypto::wipe)
            full?.let(VaultCrypto::wipe)
            thumbnail = null
            full = null
        }

        internal fun dropFull() {
            full?.let(VaultCrypto::wipe)
            full = null
        }
    }

    /** This session's captures, oldest first. Replaced as a whole on every change, so the screen redraws. */
    var previews: List<Preview> by mutableStateOf(emptyList())
        private set

    /** The newest capture, for the corner thumbnail; null before the first. */
    val latest: Preview? get() = previews.lastOrNull()

    /** Read from the decoder's thread too (the Android side erases a bitmap decoded after the end). */
    @kotlin.concurrent.Volatile
    var ended: Boolean = false
        private set

    private var serials = 0

    /**
     * A photo was sealed: [jpeg] and [thumbnail] become the session's (it wipes them when it lets go).
     * After [end], both are wiped at once.
     */
    fun addPhoto(jpeg: ByteArray?, thumbnail: ByteArray?) = add(isVideo = false, thumbnail, jpeg)

    /** A recording was sealed: its still frame becomes the session's. After [end], it is wiped at once. */
    fun addVideo(thumbnail: ByteArray?) = add(isVideo = true, thumbnail, null)

    private fun add(isVideo: Boolean, thumbnail: ByteArray?, full: ByteArray?) {
        if (ended) {
            thumbnail?.let(VaultCrypto::wipe)
            full?.let(VaultCrypto::wipe)
            return
        }
        val list = previews.toMutableList()
        list += Preview(++serials, isVideo, thumbnail, full)
        while (list.size > maxPreviews) list.removeAt(0).wipe()
        // The newest photos keep their JPEG, within both caps: walk from the newest back, and from the first
        // that does not fit, every older one keeps only its thumbnail.
        var kept = 0
        var bytes = 0L
        var room = true
        for (p in list.asReversed()) {
            val f = p.full ?: continue
            if (room && kept < maxFull && bytes + f.size <= maxFullBytes) {
                kept++
                bytes += f.size
            } else {
                room = false
                p.dropFull()
            }
        }
        previews = list
    }

    /** Closed, left or the screen turned off: every preview byte is wiped, and nothing more is kept. */
    fun end() {
        if (ended) return
        ended = true
        val all = previews
        previews = emptyList()
        for (p in all) p.wipe()
    }

    companion object {
        /** Plan E2: the newest 20 photos keep their full picture. */
        const val MAX_FULL_PHOTOS = 20

        /**
         * And at most this much of them in all (ruling, P17.2): a 50-megapixel photo is over 10 MB, so 20 could pass
         * the app's memory limit on some phones. 64 MiB keeps the newest few whole whatever the camera's size.
         */
        const val MAX_FULL_BYTES = 64L shl 20

        /** Plan E2: at most 200 previews in a session. */
        const val MAX_PREVIEWS = 200
    }
}

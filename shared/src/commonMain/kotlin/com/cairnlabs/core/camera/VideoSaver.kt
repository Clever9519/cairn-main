package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem

/** What the platform reads from a finished recording: its thumbnail, size after rotation and length. */
class VideoFacts(val thumbnail: ByteArray?, val width: Long, val height: Long, val durationMs: Long)

/**
 * Puts a finished recording into the vault (P7.3 decision 2), then deletes
 * its temp file, whatever happens. Worker thread.
 *
 * The file streams into [UnlockedVaultV2.addItem] 64 KiB at a time; only the
 * chunk being encrypted is in memory. It is deleted, not overwritten first:
 * on flash an overwrite does not reliably reach the old blocks (spec §14).
 *
 * Location: the vault's own recording ([save]) is the app's own, and CameraX
 * writes none unless asked, so it is not scanned; an MP4 that would not parse
 * should not cost the owner the video. A video from the phone's camera app
 * ([savePhoneCameraVideo]) may carry location, and is kept as received (P21.21).
 */
class VideoSaver(
    /** The file system holding the temp file: `rec/` in `noBackupFilesDir`, or `capture/` in `filesDir` (P8.7). */
    private val temp: VaultFileSystem,
    /** Reads the thumbnail and details from the file at this path in [temp], or null if it will not decode. */
    private val describe: (String) -> VideoFacts?,
    private val now: () -> Long,
) {
    /**
     * [onProgress] gets 0..1 as the file is encrypted, from the worker thread. [mimeType]: CameraX writes MP4; the
     * iPhone's camera (P33.11) writes a QuickTime movie.
     */
    fun save(vault: UnlockedVaultV2, path: String, startedAt: Long, mimeType: String = "video/mp4", onProgress: (Float) -> Unit = {}): ItemV2 =
        withRecording(temp, path, describe, onProgress) { facts, content ->
            vault.addItem(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_VIDEO,
                    mimeType = mimeType,
                    createdAt = startedAt,
                    addedAt = now(),
                    width = facts?.width ?: 0,
                    height = facts?.height ?: 0,
                    durationMs = facts?.durationMs ?: 0,
                    // Spec §8.3 field 25 (review M3): the vault's own camera, as the locked camera writes it.
                    source = ItemV2.SOURCE_VAULT_CAMERA,
                ),
                content,
                facts?.thumbnail,
            )
        }

    /**
     * A video the phone's own camera app recorded into its temp file in
     * `capture/` (P8.7). It can be gigabytes, so it is never read into
     * memory: its type comes from its first bytes, and the file streams into
     * the vault as received, location and all (P21.21). The temp
     * file is deleted when this returns, whatever happens.
     *
     * Refused, by throwing: anything that is not a video the vault knows
     * ([NotAVideoException]). A lock while saving throws
     * [com.cairnlabs.core.engine.VaultLockedException] and nothing is kept.
     *
     * The capture time is when it is stored, as for a phone-camera photo: the
     * camera app does not say when the recording began.
     */
    fun savePhoneCameraVideo(vault: UnlockedVaultV2, path: String, onProgress: (Float) -> Unit = {}): ItemV2 {
        var facts: VideoFacts? = null
        try {
            return temp.openRead(path).use { file ->
                val head = ByteArray(minOf(SNIFF_BYTES.toLong(), file.size).toInt())
                file.readFully(0, head, 0, head.size)
                val guess = MediaSniffer.sniff(head)
                if (guess.mediaType != ItemV2.MEDIA_VIDEO) throw NotAVideoException()
                facts = runCatching { describe(path) }.getOrNull()
                val taken = now()
                vault.addItem(
                    NewItemV2(
                        mediaType = ItemV2.MEDIA_VIDEO,
                        mimeType = guess.mimeType,
                        createdAt = taken,
                        addedAt = taken,
                        width = facts?.width ?: 0,
                        height = facts?.height ?: 0,
                        durationMs = facts?.durationMs ?: 0,
                        modifiedOnImport = false,
                        source = ItemV2.SOURCE_PHONE_CAMERA,
                    ),
                    streaming(file, onProgress),
                    facts?.thumbnail,
                )
            }
        } finally {
            runCatching { temp.delete(path) }
            facts?.thumbnail?.let(VaultCrypto::wipe)
        }
    }

    private companion object {
        /** Enough for [MediaSniffer]: an ISO file names its brand in its first 12 bytes. */
        const val SNIFF_BYTES = 32
    }
}

/** What the phone's camera app wrote is not a video the vault knows (P8.7). The message is fixed. */
class NotAVideoException : Exception("not a video")

/**
 * What every recording of the vault's own camera goes through before it is sealed, with the vault
 * open ([VideoSaver.save], P7.3) or locked ([InboxSavers.saveVideoLocked], P17.2), so the two cannot
 * drift apart: its thumbnail, size and length from [describe] (or unknown, if it will not decode),
 * then [use] seals the file as a stream, 64 KiB at a time, with [onProgress] at each whole percent.
 *
 * Not scanned for location: the app's own recording carries none (CameraX writes none unless asked).
 * The temp file at [path] in [temp] is deleted and the thumbnail wiped when this returns or throws.
 */
internal fun <T> withRecording(
    temp: VaultFileSystem,
    path: String,
    describe: (String) -> VideoFacts?,
    onProgress: (Float) -> Unit,
    use: (facts: VideoFacts?, content: ByteSource) -> T,
): T {
    var facts: VideoFacts? = null
    try {
        facts = runCatching { describe(path) }.getOrNull()
        return temp.openRead(path).use { file -> use(facts, streaming(file, onProgress)) }
    } finally {
        runCatching { temp.delete(path) }
        facts?.thumbnail?.let(VaultCrypto::wipe)
    }
}

/** [file] from its start to its end, reporting each whole percent passed. */
internal fun streaming(file: FileSource, onProgress: (Float) -> Unit): ByteSource {
    val size = file.size
    var position = 0L
    var lastReported = -1
    return ByteSource { into ->
        if (position >= size) return@ByteSource -1
        val n = minOf(into.size.toLong(), size - position).toInt()
        file.readFully(position, into, 0, n)
        position += n
        val percent = (position * 100 / size.coerceAtLeast(1)).toInt()
        if (percent != lastReported) {
            lastReported = percent
            onProgress(percent / 100f)
        }
        n
    }
}

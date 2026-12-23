package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.VaultFileSystem

/**
 * What a locked save hands back (P17.2): the capture's id in `inbox/`, and **copies the caller owns
 * and wipes**, for the locked camera's own session previews (plan E2): the thumbnail, and for a photo
 * when asked, the JPEG as it was sealed. Nothing here is ever read back from the inbox.
 */
class LockedCapture(val id: ObjectId, val thumbnail: ByteArray?, val jpeg: ByteArray?)

/**
 * The locked camera's savers (P17.2, Camera while locked): a photo or a recording is sealed into the
 * locked inbox ([InboxWriterV2], spec §14.2) **with no key and no unlock**. Worker thread.
 *
 * They go through the same steps as the open vault's [PhotoSaver] and [VideoSaver]
 * ([withCameraPhoto], [withRecording]), stored as the camera took them (P21.21), with one difference:
 * the capture is kind 2 (§6.2), `source` 1 (the vault's own camera); the fold-in at the next unlock
 * makes it a normal item (§14.4).
 *
 * The JPEG is wiped and the recording's temp file deleted after the save, or after a failure.
 * [InboxWriterV2.save] throws [com.cairnlabs.core.engine.v2.InboxUnavailableException] when there is no
 * `inbox.pub`; nothing is written then.
 *
 * Reads only `vault.hdr` and `inbox.pub` of the vault (the writer's), and the temp file.
 */
class InboxSavers(
    private val describePhoto: (ByteArray) -> PhotoFacts,
    /** The file system holding recordings: `rec/` in `noBackupFilesDir` (rule 6). */
    private val temp: VaultFileSystem,
    private val describeVideo: (String) -> VideoFacts?,
    private val now: () -> Long,
) {
    /**
     * Seals one photo from the locked camera. [jpeg] is wiped when this returns, whatever happens.
     * With [keepPreview], [LockedCapture.jpeg] is a copy of the photo exactly as sealed (as the camera took it, P21.21).
     * [source] and [createdAt] are the vault camera's and now, unless the caller says (the intruder photo, P17.4: `source` 7, and
     * a capture time chosen first so the unlock history can link to it). [key] seals to that public key instead of reading `inbox.pub` now.
     */
    fun savePhotoLocked(
        writer: InboxWriterV2,
        jpeg: ByteArray,
        keepPreview: Boolean = false,
        source: Long = ItemV2.SOURCE_VAULT_CAMERA,
        createdAt: Long? = null,
        key: ByteArray? = null,
    ): LockedCapture =
        withCameraPhoto(jpeg, describePhoto) { sealed, facts, content ->
            // Review M8: the preview is the very stream sealed, copied as it passes.
            val tee = if (keepPreview) Tee(content, sealed.size) else null
            try {
                val id = writer.save(
                    InboxCapture(
                        mediaType = ItemV2.MEDIA_PHOTO,
                        mimeType = "image/jpeg",
                        source = source,
                        createdAt = createdAt ?: now(),
                        width = facts?.width ?: 0,
                        height = facts?.height ?: 0,
                    ),
                    tee ?: content,
                    facts?.thumbnail,
                    key,
                )
                LockedCapture(id, facts?.thumbnail?.copyOf(), tee?.take())
            } finally {
                tee?.wipe()
            }
        }

    /**
     * Seals one finished recording at [recPath] in [temp], then deletes the file, whatever happens.
     * [onProgress] gets 0..1 as it is encrypted, from the worker thread.
     */
    fun saveVideoLocked(writer: InboxWriterV2, recPath: String, startedAt: Long, onProgress: (Float) -> Unit = {}): LockedCapture =
        withRecording(temp, recPath, describeVideo, onProgress) { facts, content ->
            val id = writer.save(
                InboxCapture(
                    mediaType = ItemV2.MEDIA_VIDEO,
                    mimeType = "video/mp4",
                    source = ItemV2.SOURCE_VAULT_CAMERA,
                    createdAt = startedAt,
                    width = facts?.width ?: 0,
                    height = facts?.height ?: 0,
                    durationMs = facts?.durationMs ?: 0,
                ),
                content,
                facts?.thumbnail,
            )
            LockedCapture(id, facts?.thumbnail?.copyOf(), null)
        }

    companion object {
        /** Wipes what a [LockedCapture] holds, for a caller that does not keep it. */
        fun wipe(capture: LockedCapture) {
            capture.thumbnail?.let(VaultCrypto::wipe)
            capture.jpeg?.let(VaultCrypto::wipe)
        }
    }
}

/** Copies what passes through [source] into memory (P17.2, review M8): the locked camera's preview of a photo as sealed. */
private class Tee(private val source: ByteSource, expected: Int) : ByteSource {
    private var buffer = ByteArray(expected.coerceAtLeast(1))
    private var size = 0

    override fun read(into: ByteArray): Int {
        val n = source.read(into)
        if (n > 0) {
            if (size + n > buffer.size) {
                val grown = buffer.copyOf(maxOf(size + n, buffer.size * 2))
                VaultCrypto.wipe(buffer)
                buffer = grown
            }
            into.copyInto(buffer, size, 0, n)
            size += n
        }
        return n
    }

    /** What passed, as a new array the caller owns. */
    fun take(): ByteArray = buffer.copyOf(size)

    fun wipe() = VaultCrypto.wipe(buffer)
}

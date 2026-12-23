package com.cairnlabs.core.imports

import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.LocationRemover
import com.cairnlabs.core.media.MadeThumbnail
import com.cairnlabs.core.media.MediaDetails

/**
 * A picked or shared item for [ItemPipeline]'s tests (P17.3): [bytes] as a provider would hand them over, with
 * the thumbnail and details a decoder would make. Streams in uneven reads, as a content URI may.
 */
internal class FakeImportSource(
    private val bytes: ByteArray?,
    private val name: String? = null,
    private val type: String? = null,
    private val modified: Long? = null,
    private val pages: Int = 0,
    /** What the decoder makes: a fresh array each time, so a wipe can be seen. Null: it will not decode. */
    private val thumbnail: (() -> ByteArray)? = { ByteArray(500) { 3 } },
    private val details: MediaDetails = MediaDetails(width = 4000, height = 3000, durationMs = 0, createdAt = 1_600_000_000_000),
    /** False: the second open fails (a provider that went away). */
    private val opens: Boolean = true,
    /** False: not a regular file, so location cannot be checked. */
    private val seekable: Boolean = true,
    /** False: the provider cannot tell its size (a pipe). */
    private val sized: Boolean = true,
    /** The size the photo picker names for the picked file. */
    private val pickedSize: Long? = null,
    /** Called before each read of the stream, with the bytes read so far (a test's hook). */
    private val onRead: (Long) -> Unit = {},
) : ImportSource {
    /** Every thumbnail handed out, to check each is wiped. */
    val made = mutableListOf<ByteArray>()
    var streamed = 0
        private set

    override fun displayName(): String? = name
    override fun declaredType(): String? = type
    override fun lastModified(): Long? = modified
    override fun head(count: Int): ByteArray? = bytes?.copyOf(minOf(count, bytes.size))

    override fun thumbnail(video: Boolean): MadeThumbnail? =
        thumbnail?.let { MadeThumbnail(it().also { t -> made += t }, details) }

    override fun planLocation(mimeType: String): LocationPlan? {
        val b = bytes ?: return null
        if (!seekable) throw com.cairnlabs.core.media.LocationNotRemovedException("not a regular file")
        return LocationRemover.plan(mimeType, MemorySource(b))
    }

    override fun pdfPages(): Int = pages.also { pdfReads++ }

    var pdfReads = 0
        private set

    override fun size(): Long? = if (sized) bytes?.size?.toLong() else null

    override fun pickedSize(): Long? = pickedSize

    override fun stream(use: (ByteSource) -> Unit): Boolean {
        val b = bytes ?: return false
        if (!opens) return false
        streamed++
        var at = 0
        var step = 0
        use(
            ByteSource { into ->
                onRead(at.toLong())
                if (at >= b.size) return@ByteSource -1
                val n = minOf(into.size, b.size - at, 7_000 + (step++ % 3) * 1_000)
                b.copyInto(into, 0, at, at + n)
                at += n
                n
            },
        )
        return true
    }
}

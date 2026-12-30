package com.cairnlabs.core.scan

import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource

/**
 * The locked scanner's store (P23.3): a scan is sealed into the locked inbox ([InboxWriterV2], VAULT_FORMAT §14.2)
 * **with no key and no unlock**, as the locked camera's photos are ([com.cairnlabs.core.camera.InboxSavers]), and folds
 * into the vault at the next unlock (§14.4) as a normal item with `source` 5 (scanner).
 *
 * - A PDF is one capture of `media_type` 4 (file), named as the Save page says. The inbox's payload has no
 *   `page_count`; the app reads it from the PDF right after the fold-in ([com.cairnlabs.core.imports.AfterFoldIn]).
 * - As photos, each page is one capture of `media_type` 1, with its thumbnail: a JPEG, or (P34) a grey PNG for B&W.
 * - No folders: nothing of the vault can be read here, so a locked scan lands at the top of Files.
 *
 * Reads only `vault.hdr` and `inbox.pub` (the writer's). [InboxWriterV2.save] throws
 * [com.cairnlabs.core.engine.v2.InboxUnavailableException] when there is no `inbox.pub`; nothing is written then.
 */
class InboxScanStore(private val writer: InboxWriterV2) : ScanStore {
    /** No vault is open, so none can lock under the scan; leaving the scanner ends the scan itself. */
    override val closed: Boolean get() = false

    override val locked: Boolean get() = true

    override fun fileFolders(): List<Album> = emptyList()

    override fun createFolder(name: String, at: Long): Album = throw UnsupportedOperationException("no folders while locked")

    override fun decodePhoto(platform: ScanPlatform, item: ItemV2): ScanImage? = null

    override fun savePdf(pdf: WipingByteSink, pages: Int, name: String, at: Long): ScanStored {
        writer.save(
            InboxCapture(
                mediaType = ItemV2.MEDIA_FILE,
                mimeType = ScanModel.PDF_MIME,
                source = ItemV2.SOURCE_SCANNER,
                createdAt = at,
                originalName = name,
            ),
            pdf.source(),
            null,
        )
        return ScanStored(null, name, pdf.size)
    }

    override fun savePhoto(photo: ScanPhoto, name: String, takenAt: Long): ScanStored {
        var at = 0
        writer.save(
            InboxCapture(
                mediaType = ItemV2.MEDIA_PHOTO,
                // P34: a B&W page is a grey PNG; §14.2 names no MIME list, so the payload says which.
                mimeType = photo.mimeType,
                source = ItemV2.SOURCE_SCANNER,
                createdAt = takenAt,
                width = photo.width,
                height = photo.height,
                originalName = name,
            ),
            ByteSource { into ->
                if (at >= photo.jpeg.size) return@ByteSource -1
                val n = minOf(into.size, photo.jpeg.size - at)
                photo.jpeg.copyInto(into, 0, at, at + n)
                at += n
                n
            },
            photo.thumbnail,
        )
        return ScanStored(null, name, photo.jpeg.size.toLong())
    }
}

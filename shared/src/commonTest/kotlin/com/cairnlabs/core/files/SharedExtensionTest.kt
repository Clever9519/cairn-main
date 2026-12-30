package com.cairnlabs.core.files

import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals

/** P21.22: a photo, video or recording leaves the vault (shared or saved to the device) with its own type's extension. */
class SharedExtensionTest {

    @Test
    fun eachKnownTypeKeepsItsOwnExtension() {
        val expected = mapOf(
            "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/tiff" to "tif",
            "image/heic" to "heic", "image/heif" to "heif", "image/avif" to "avif",
            "video/mp4" to "mp4", "video/quicktime" to "mov", "video/3gpp" to "3gp", "video/x-matroska" to "mkv", "video/webm" to "webm",
            "audio/aac" to "aac", "audio/mpeg" to "mp3", "application/pdf" to "pdf",
        )
        for ((mime, ext) in expected) assertEquals(ext, sharedExtension(mime), mime)
        assertEquals("jpg", sharedExtension("Image/JPEG; q=1"))
        assertEquals("bin", sharedExtension("video/x-unknown"))
    }

    @Test
    fun anUnnamedPhotoOrVideoIsNamedByItsKind() {
        com.cairnlabs.core.crypto.VaultCrypto.initialize()
        AppVaults.create(com.cairnlabs.core.io.MemoryFileSystem()).use { v ->
            val photo = v.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(10)), null)
            val video = v.addItem(AppVaults.photo().copy(mediaType = ItemV2.MEDIA_VIDEO, mimeType = "video/x-matroska"), AppVaults.source(AppVaults.content(10)), null)
            assertEquals("photo", mediaExportName(photo))
            assertEquals("video", mediaExportName(video))
        }
    }
}

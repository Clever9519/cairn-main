package com.cairnlabs.core.format

/**
 * Guesses an item's media type and MIME type from its first bytes, for an
 * item whose manifest entry is gone and that a repair adopts back (spec §7.4).
 * Photo and video formats the camera writes or the photo picker can hand over
 * are recognised (P21.20: MKV and WebM too, from their EBML signature), and a PDF; anything else is kept as a file of type
 * `application/octet-stream`, so its content is never lost, though the viewer
 * may not show it. A caller that wants only photos and videos (the photo
 * picker, the camera) checks `mediaType` and refuses a file.
 */
object MediaSniffer {

    const val UNKNOWN_MIME = "application/octet-stream"

    data class Guess(val mediaType: Long, val mimeType: String)

    fun sniff(head: ByteArray): Guess {
        fun at(offset: Int, vararg expected: Int) =
            head.size >= offset + expected.size &&
                expected.indices.all { (head[offset + it].toInt() and 0xFF) == expected[it] }
        fun ascii(offset: Int, text: String) = at(offset, *text.map { it.code }.toIntArray())

        val photo = ManifestItem.MEDIA_PHOTO
        val video = ManifestItem.MEDIA_VIDEO
        return when {
            at(0, 0xFF, 0xD8, 0xFF) -> Guess(photo, "image/jpeg")
            at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> Guess(photo, "image/png")
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> Guess(photo, "image/gif")
            ascii(0, "RIFF") && ascii(8, "WEBP") -> Guess(photo, "image/webp")
            at(0, 0x49, 0x49, 0x2A, 0x00) || at(0, 0x4D, 0x4D, 0x00, 0x2A) -> Guess(photo, "image/tiff")
            ascii(0, "%PDF-") -> Guess(ManifestItem.MEDIA_FILE, "application/pdf")
            ascii(4, "ftyp") && head.size >= 12 -> isoBrand(head.copyOfRange(8, 12).decodeToString())
            // P21.20: Matroska (MKV) and WebM share the EBML signature; the DocType inside the header tells them apart.
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> if (contains(head, "webm")) Guess(video, "video/webm") else Guess(video, "video/x-matroska")
            else -> Guess(ManifestItem.MEDIA_FILE, UNKNOWN_MIME)
        }
    }

    /** Whether [text] appears anywhere in [head], as ASCII. */
    private fun contains(head: ByteArray, text: String): Boolean {
        val t = text.encodeToByteArray()
        return (0..head.size - t.size).any { i -> t.indices.all { head[i + it] == t[it] } }
    }

    /** ISO base media files (HEIF, AVIF, MP4, QuickTime, 3GP) say what they are in their major brand. */
    private fun isoBrand(brand: String): Guess = when (brand) {
        "heic", "heix", "heim", "heis" -> Guess(ManifestItem.MEDIA_PHOTO, "image/heic")
        "hevc", "hevx", "hevm", "hevs" -> Guess(ManifestItem.MEDIA_PHOTO, "image/heic-sequence")
        "mif1", "msf1" -> Guess(ManifestItem.MEDIA_PHOTO, "image/heif")
        "avif", "avis" -> Guess(ManifestItem.MEDIA_PHOTO, "image/avif")
        "qt  " -> Guess(ManifestItem.MEDIA_VIDEO, "video/quicktime")
        "3gp4", "3gp5", "3gp6", "3gp7", "3g2a" -> Guess(ManifestItem.MEDIA_VIDEO, "video/3gpp")
        else -> Guess(ManifestItem.MEDIA_VIDEO, "video/mp4") // isom, mp41, mp42, avc1, M4V, dash and the rest
    }
}

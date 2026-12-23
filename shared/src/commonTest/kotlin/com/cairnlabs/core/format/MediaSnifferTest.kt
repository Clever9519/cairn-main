package com.cairnlabs.core.format

import kotlin.test.Test
import kotlin.test.assertEquals

class MediaSnifferTest {

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun iso(brand: String) = bytes(0, 0, 0, 0x18) + "ftyp$brand".encodeToByteArray() + ByteArray(8)
    private fun guess(head: ByteArray) = MediaSniffer.sniff(head).let { it.mediaType to it.mimeType }

    private val photo = ManifestItem.MEDIA_PHOTO
    private val video = ManifestItem.MEDIA_VIDEO
    private val file = ManifestItem.MEDIA_FILE

    @Test
    fun recognisesWhatTheCameraAndPickerProduce() {
        assertEquals(photo to "image/jpeg", guess(bytes(0xFF, 0xD8, 0xFF, 0xE1)))
        assertEquals(photo to "image/png", guess(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals(photo to "image/gif", guess("GIF89a".encodeToByteArray()))
        assertEquals(photo to "image/webp", guess("RIFF".encodeToByteArray() + ByteArray(4) + "WEBP".encodeToByteArray()))
        assertEquals(photo to "image/tiff", guess(bytes(0x49, 0x49, 0x2A, 0x00)))
        assertEquals(photo to "image/heic", guess(iso("heic")))
        assertEquals(photo to "image/heif", guess(iso("mif1")))
        assertEquals(photo to "image/avif", guess(iso("avif")))
        assertEquals(video to "video/mp4", guess(iso("isom")))
        assertEquals(video to "video/mp4", guess(iso("mp42")))
        assertEquals(video to "video/quicktime", guess(iso("qt  ")))
        assertEquals(video to "video/3gpp", guess(iso("3gp5")))
    }

    @Test
    fun aPdfIsAFile() {
        assertEquals(file to "application/pdf", guess("%PDF-1.7".encodeToByteArray()))
    }

    @Test
    fun unknownBytesAreAFile() {
        assertEquals(file to MediaSniffer.UNKNOWN_MIME, guess(ByteArray(32)))
    }

    @Test
    fun anythingElseIsKeptAsAnUnknownFile() {
        assertEquals(file to MediaSniffer.UNKNOWN_MIME, guess(ByteArray(0)))
        assertEquals(file to MediaSniffer.UNKNOWN_MIME, guess(bytes(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)))
        assertEquals(file to MediaSniffer.UNKNOWN_MIME, guess(bytes(0xFF, 0xD8))) // too short to tell
    }
}

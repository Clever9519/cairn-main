package com.cairnlabs.core.engine.v2

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/DESIGN_CLOUD_1.md, part F: the readers that need a phone to run, read as text. */
class BackupOnlyReadersSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String = root.resolve("shared/src/$path").readText().replace("\r\n", "\n")

    private fun part(path: String, from: String, to: String): String {
        val text = code(path)
        assertTrue(from in text, "$path: $from")
        return text.substringAfter(from).also { assertTrue(to in it, "$path: $to") }.substringBefore(to)
    }

    @Test
    fun noMissingPreviewIsMadeForAnItemThatIsAway() {
        val body = part("androidMain/kotlin/com/cairnlabs/core/media/MissingThumbnails.kt", "fun regenerate(vault: UnlockedVaultV2, item: ItemV2", "private fun decryptWhole")
        val guard = body.indexOf("if (item.id in vault.awayItems()) return false")
        assertTrue(guard >= 0 && guard < body.indexOf("vault.openItem") && guard < body.indexOf("decryptWhole"))
    }

    @Test
    fun thePhotoQualityPageReadsTheVaultWithoutWhatIsAway() {
        assertTrue("photos = { com.cairnlabs.core.quality.qualityPhotos(vault) }," in code("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt"))
    }

    /** Nothing between the opening and the caller turns the typed answer into something else, and nothing is replaced here. */
    @Test
    fun theAndroidReadersPassTheTypedAnswerOn() {
        for ((path, from, to) in listOf(
            Triple("androidMain/kotlin/com/cairnlabs/core/share/AndroidShare.kt", "fun toJpeg(", "internal fun sampleFor"),
            Triple("androidMain/kotlin/com/cairnlabs/core/edit/AndroidPhotoRenderer.kt", "fun renderJpeg(", "private fun decodeRegion"),
            Triple("androidMain/kotlin/com/cairnlabs/core/viewer/AndroidPhotos.kt", "fun decode(vault", "fun decodeBytes"),
        )) {
            val body = part(path, from, to)
            assertTrue("vault.openItem(item.id).use" in body, path)
            assertFalse("catch" in body.substringBefore("buffer.flip()"), path)
        }
        val scan = part("androidMain/kotlin/com/cairnlabs/core/scan/AndroidScanPlatform.kt", "fun decodePhotoAt(", "internal fun sampleFor")
        assertTrue("catch (_: OutOfMemoryError)" in scan)
        assertFalse(Regex("""catch \(\w+: (Exception|Throwable)\)""").containsMatchIn(scan))
        // The PDF reader opens before its own try, so the answer goes out as it is and nothing is left open.
        assertTrue("val opened = vault.openItem(item.id)\n            var memory" in code("androidMain/kotlin/com/cairnlabs/core/files/AndroidPdfDocument.kt"))
        // The video ends in the player's read error, with no reader kept.
        val video = code("androidMain/kotlin/com/cairnlabs/core/viewer/ExoVideoEngine.kt")
        assertTrue("return reader ?: DecryptingReader(vault.openItem(id)).also { reader = it }" in video)
        assertTrue("throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)" in video)
    }
}

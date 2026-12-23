package com.cairnlabs.core.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P32.3: the scanner's picker asks for photos only, in order, and a picked photo never reaches a file. */
class ScanGallerySourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
    private val reader = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/scan/ScanGalleryReader.kt").readText()
    private val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()

    @Test
    fun thePickerIsPhotosOnlyOrderedAndCappedAtTheRoom() {
        val contract = main.substringAfter("private class ScanPhotos")
        assertTrue("PickVisualMedia.ImageOnly" in contract)
        assertTrue(".setOrderedSelection(true)" in contract)
        assertTrue("PickMultipleVisualMedia(input.coerceAtMost(MAX))" in contract)
        assertFalse("ImageAndVideo" in contract)
    }

    @Test
    fun aPickedPhotoIsReadIntoMemoryOnly() {
        for (word in listOf("FileOutputStream", "File(", "cacheDir", "filesDir", "MediaStore", "openOutputStream", "createTempFile")) {
            assertFalse(word in reader, word)
        }
        assertTrue("WipingBuffer()" in reader)
        assertTrue("VaultCrypto.wipe(chunk)" in reader)
        assertTrue("isNotThePicked(" in reader, "P35.30: an older photo in the picked one's place is no page")
    }

    @Test
    fun theScanPickerRunsUnderThePhotoPickersGrace() {
        val gallery = host.substringAfter("private val scanGallery").substringBefore("fun onScanPicked")
        assertTrue("GraceKind.PHOTO_PICKER" in gallery)
        val result = host.substringAfter("fun onScanPicked").substringBefore("override fun newCamera")
        assertTrue("scanPickGrace?.release()" in result)
        assertTrue("PickResult.Locked" in result)
    }
}

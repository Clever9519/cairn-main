package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Cover tool on iPhone cannot run on the JVM; this holds how `IosImages.edit` puts it into the picture: written over
 * the drawn pixels before the JPEG and its thumbnail are made of them, and nothing else is written with them.
 */
class IosCoverToolSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val images = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/media/IosImages.kt").readText()

    @Test
    fun coversAreInTheStoredPictureAndItsThumbnail() {
        val edit = images.substringAfter("    fun edit(").substringBefore("private const val EDIT_QUALITY")
        val drawn = edit.indexOf("CGContextDrawImage(context")
        val covered = edit.indexOf("if (covers.isNotEmpty()) cover(context, outW, outH, covers)")
        val made = edit.indexOf("CGBitmapContextCreateImage(context)")
        assertTrue(drawn in 0 until covered && covered < made, "covers go on after the photo, before the image is made")
        assertTrue("encodeJpeg(result, EDIT_QUALITY)" in edit && "squareJpeg(result)" in edit)
        for (banned in listOf("encodeJpeg(upright", "encodeJpeg(cut", "squareJpeg(upright", "squareJpeg(cut", "CGImageDestinationAddImageFromSource")) {
            assertFalse(banned in edit, banned)
        }
        val cover = images.substringAfter("private fun cover(context").substringBefore("    /** P33.10b")
        assertTrue("checkNotNull(CGBitmapContextGetData(context))" in cover && "CoverPixels.draw(" in cover)
    }

    /** The editor's boxes reach the renderer, and nothing renders without them. */
    @Test
    fun theRendererPassesTheCoversOn() {
        val host = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt").readText()
        val renderer = host.substringAfter("override fun newPhotoEdit(").substringAfter("renderer = {").substringBefore("worker = worker")
        assertTrue("covers ->" in renderer)
        val calls = Regex("IosImages\\.edit\\(([^)]*)\\)").findAll(renderer).map { it.groupValues[1] }.toList()
        assertTrue(calls.isNotEmpty() && calls.all { "covers" in it }, "every save hands the covers on: $calls")
    }
}

package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.media.IosImages
import com.cairnlabs.core.scan.ScanArgb
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.CoreML.MLModel
import platform.CoreML.compileModelAtURL
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfFile
import platform.posix.getenv
import platform.posix.memcpy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Text reading's Mac half (2026-12-29): Core ML itself, on the simulator, reads thirteen made-up pictures, one a camera's
 * JPEG on its side and one a scanned PDF page, and must give the very lines Android's files gave for them
 * (`testvectors/ios-text/`). The PC cannot run Core ML. They are easy ones: the README there says which were left out, and
 * that a difference can also come from Android's rounding, which the iPhone's network leaves out, or from half precision.
 *
 * The model is not in the repository. `tools/text_model_fetch.sh` puts it in `build/text-model` first; without it the
 * reading test says [NOT_CHECKED] and stops, so that a run without the model is never taken for a check of it.
 * The simulator works on the processor alone: the Neural Engine is checked on a real iPhone.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class TextReadingIosTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val root: String get() = requireNotNull(getenv("VAULT_TESTVECTORS")?.toKString()) { "VAULT_TESTVECTORS is not set" }

    private fun bytes(path: String): ByteArray {
        val data = requireNotNull(NSData.dataWithContentsOfFile(path)) { "missing $path" }
        return ByteArray(data.length.toInt()).also { out -> if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    }

    /** The package fetched for this test, compiled; null when it was not fetched. */
    private fun compiled(name: String): NSURL? {
        val folder = "$root/../build/text-model/$name.mlpackage"
        if (!NSFileManager.defaultManager.fileExistsAtPath(folder)) return null
        return assertNotNull(MLModel.compileModelAtURL(NSURL.fileURLWithPath(folder, isDirectory = true), error = null), "$name did not compile")
    }

    @Test
    fun coreMlReadsAndroidsWords() {
        val finder = compiled(IosTextNetworks.FINDER)
        val reader = compiled(IosTextNetworks.READER)
        if (finder == null || reader == null) {
            println(NOT_CHECKED)
            return
        }
        val models = assertNotNull(IosTextNetworks.open(finder, reader), "the networks did not load")
        assertEquals(18_708, models.characters.size)
        val pages = PageReader(models)
        val wrong = ArrayList<String>()
        var count = 0
        for (name in bytes("$root/ios-text/pictures.txt").decodeToString().lines().filter { it.isNotBlank() }) {
            val want = bytes("$root/ios-text/${name.substringBeforeLast('.')}.txt").decodeToString().lines().filter { it.isNotEmpty() }
            val got = pages.read(assertNotNull(picture(name), name)).map { it.text.decodeToString() }
            count += want.size
            val same = want.size == got.size && want.indices.all { want[it] == got[it] }
            println("text reading $name: ${want.size} lines, ${if (same) "all the same" else "NOT the same"}")
            if (!same) wrong += "$name\n  Android: $want\n  Core ML: $got"
        }
        models.close()
        assertTrue(count > 100, "lines were compared")
        // Said before the test fails, so that it is in the log whatever else goes wrong.
        if (wrong.isNotEmpty()) println("TEXT-MODEL-DIFFERENT: ${wrong.size} pictures\n${wrong.joinToString("\n")}")
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
        println("TEXT-MODEL-CHECKED: $count lines the same as Android's")
    }

    /** As text reading gets it: a photo turned and shrunk by Apple's decoder, a PDF page drawn. */
    private fun picture(name: String): ScanArgb? {
        val file = bytes("$root/ios-text/$name")
        if (!name.endsWith(".pdf")) return IosImages.argb(file, PageReader.READ_SIDE)
        return IosPdfPictures.open(file) { true }?.use { it.page(0, PageReader.READ_SIDE) }
    }

    // ---- PDF pages (no model needed) ----

    /** One page of [w] x [h] points with a black square at its top left, turned by [turn]. */
    private fun pdf(w: Int, h: Int, turn: Int, crop: String = ""): ByteArray {
        val draw = "0 0 0 rg 0 ${h - 50} 50 50 re f"
        val parts = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] $crop /Rotate $turn /Contents 4 0 R /Resources << >> >>",
            "<< /Length ${draw.length} >>\nstream\n$draw\nendstream",
        )
        val out = StringBuilder("%PDF-1.4\n")
        val at = parts.mapIndexed { i, p -> out.length.also { out.append("${i + 1} 0 obj\n$p\nendobj\n") } }
        val table = out.length
        out.append("xref\n0 ${parts.size + 1}\n0000000000 65535 f \n")
        at.forEach { out.append("${it.toString().padStart(10, '0')} 00000 n \n") }
        out.append("trailer\n<< /Size ${parts.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }

    private fun ScanArgb.dark(x: Int, y: Int) = (px[y * width + x] and 0xFF) < 128

    @Test
    fun aPdfPageIsDrawnWholeOnWhiteAndTurnedAsItSays() {
        // The square's corner of the picture, clockwise from the top left as the page turns.
        for ((turn, right, bottom) in listOf(Triple(0, false, false), Triple(90, true, false), Triple(180, true, true), Triple(270, false, true))) {
            val pages = assertNotNull(IosPdfPictures.open(pdf(200, 400, turn)) { true })
            assertEquals(1, pages.pageCount)
            val page = assertNotNull(pages.page(0, 800))
            assertEquals(if (turn % 180 == 0) 400 to 800 else 800 to 400, page.width to page.height)
            for (r in listOf(false, true)) for (b in listOf(false, true)) {
                val x = if (r) page.width - 20 else 20
                val y = if (b) page.height - 20 else 20
                assertEquals(r == right && b == bottom, page.dark(x, y), "turn $turn, right $r, bottom $b")
            }
            assertNull(pages.page(1, 800))
            assertEquals(0, pages.badPages)
            pages.close()
            assertNull(pages.page(0, 800), "closed")
            assertEquals(0, pages.pageCount)
        }
        // Only the crop box: the right half has no square.
        val half = assertNotNull(IosPdfPictures.open(pdf(200, 400, 0, "/CropBox [100 0 200 400]")) { true })
        val page = assertNotNull(half.page(0, 800))
        assertEquals(200 to 800, page.width to page.height)
        assertFalse(page.dark(20, 20))
        half.close()
    }

    @Test
    fun whatIsNoPdfGivesNothing() {
        assertNull(IosPdfPictures.open(ByteArray(0)) { true })
        assertNull(IosPdfPictures.open("not a pdf".encodeToByteArray()) { true })
    }

    private companion object {
        const val NOT_CHECKED = "TEXT-MODEL-NOT-CHECKED: no model in build/text-model"
    }
}

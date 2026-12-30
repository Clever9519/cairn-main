package com.cairnlabs.core.session

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Text reading on iPhone (2026-12-29), read as text (Core ML and Core Graphics cannot run on a PC): what it decodes and
 * reads stays in memory and is zeroed (iPhone rule 6), nothing is logged or fetched, and it keeps Android's model id.
 */
class IosTextReadingSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String = root.resolve("shared/src/$path").readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    private val networks = code("iosMain/kotlin/com/cairnlabs/core/smart/text/IosOcrModels.kt")
    private val pdf = code("iosMain/kotlin/com/cairnlabs/core/smart/text/IosPdfPictures.kt")
    private val coreMl = code("iosMain/kotlin/com/cairnlabs/core/smart/IosCoreMl.kt")
    private val rooms = code("iosLogic/kotlin/com/cairnlabs/core/smart/text/RoomOcrModels.kt")

    @Test
    fun nothingLeavesMemory() {
        for (text in listOf(networks, pdf, rooms)) {
            for (banned in listOf("println", "NSLog", "writeTo", "NSFileManager", "NSTemporaryDirectory", "NSURLSession", "NSUserDefaults", "fopen", "Vision", "onnxruntime")) {
                assertFalse(banned in text, banned)
            }
        }
        // The PDF is opened from memory, never by an address.
        assertFalse("NSURL" in pdf || "CGPDFDocumentCreateWithURL" in pdf || "CFURL" in pdf)
    }

    @Test
    fun picturesAndWordsAreZeroed() {
        assertTrue(Regex("finally \\{\\s*scores\\.fill\\(0f\\)").containsMatchIn(networks))
        assertTrue(Regex("finally \\{\\s*rgba\\.fill\\(0\\)").containsMatchIn(pdf))
        // The PDF's copy is zeroed before it is freed, on both ways out.
        assertEquals(2, Regex("memset\\((data|memory), 0,").findAll(pdf).count())
        for (at in Regex("free\\((data|memory)\\)").findAll(pdf)) {
            assertTrue("memset(${at.groupValues[1]}, 0," in pdf.substring(0, at.range.first).takeLast(160), "wiped before ${at.value}")
        }
    }

    @Test
    fun aPageIsDrawnOnAThreadOfItsOwn() {
        // OwnThreadPdfTest holds the rules; here only that Core Graphics is reached no other way.
        assertTrue("OwnThreadPdf.open(pdf, { CgPaper.of(pdf) }, left, Threads, unlocked)" in pdf)
        assertTrue(Regex("NSThread \\{ autoreleasepool \\{ block\\(\\) \\} \\}").containsMatchIn(pdf))
        assertTrue("private class CgPaper(" in pdf)
        for (call in listOf("CGPDFDocumentCreateWithProvider(", "CGContextDrawPDFPage(")) {
            assertEquals(1, Regex(Regex.escape(call)).findAll(pdf).count(), call)
            assertTrue(pdf.indexOf(call) > pdf.indexOf("class CgPaper("), call)
        }
    }

    @Test
    fun anOutputInAPixelBufferIsLockedReadByRowsAndZeroed() {
        val read = coreMl.substringAfter("private fun readPixels(").substringBefore("fun read(")
        val steps = listOf("CVPixelBufferLockBaseAddress(pixels, 0u)", "CoreMlLayout.pixelStrides(", "CoreMlLayout.cOrder(", "memset(base, 0, (rowBytes * height)", "CVPixelBufferUnlockBaseAddress(pixels, 0u)").map { read.indexOf(it) }
        assertTrue(steps.all { it >= 0 } && steps == steps.sorted(), "$steps")
        assertFalse("objectAtIndexedSubscript" in read)
    }

    @Test
    fun itKeepsAndroidsModelId() {
        assertFalse("modelId" in networks, "never an id of iPhone's own")
        assertTrue("const val FINDER = \"TextFind\"" in networks && "const val READER = \"TextRead\"" in networks)
    }

    @Test
    fun theFilesToFetchForTheMacTestAreNamedOnce() {
        val lines = root.resolve("tools/text_model_fetch.sh").readText().substringAfter("<<'LIST'\n").substringBefore("\nLIST").lines()
        assertEquals(
            listOf("TextFind", "TextRead").flatMap { n -> listOf("Manifest.json", "model.mlmodel", "weight.bin").map { "$n.$it" } },
            lines.map { it.substringBefore(' ') },
        )
        for (line in lines) assertTrue(Regex("\\S+ [1-9][0-9]+ [0-9a-f]{64}").matches(line), line)
        // Where this computer keeps them, they are those files.
        val made = root.resolve("build/for-nimbus/text-model").takeIf { it.isDirectory } ?: return
        for ((name, bytes, sha) in lines.map { it.split(' ') }) {
            val file = made.resolve(name).readBytes()
            assertEquals(bytes.toInt(), file.size, name)
            assertEquals(sha, MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }, name)
        }
    }

    @Test
    fun androidsWordsForTheMacTestAreAllThere() {
        val folder = root.resolve("testvectors/ios-text")
        val names = folder.resolve("pictures.txt").readLines().filter { it.isNotBlank() }
        assertEquals(13, names.toSet().size)
        assertTrue(names.containsAll(listOf("square-1.png", "photo-1.jpg", "scan-1.pdf")), "a large square, a turned JPEG, a PDF page")
        assertEquals(273, names.sumOf { n -> folder.resolve("${n.substringBeforeLast('.')}.txt").readLines().count { it.isNotEmpty() } })
        for (n in names) assertTrue(folder.resolve(n).length() > 0, n)
        // The JPEG lies on its side: big-endian or little-endian EXIF, orientation (0x0112) 6.
        val head = folder.resolve("photo-1.jpg").readBytes().copyOf(200).map { it.toInt() and 0xFF }
        fun has(vararg b: Int) = head.windowed(b.size).any { it == b.toList() }
        assertTrue(has(0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6) || has(0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0))
        // A difference is said in the log before the test fails.
        val mac = root.resolve("shared/src/iosTest/kotlin/com/cairnlabs/core/smart/text/TextReadingIosTest.kt").readText()
        assertTrue(mac.indexOf("println(\"TEXT-MODEL-DIFFERENT: ") in 1 until mac.indexOf("assertTrue(wrong.isEmpty()"))
    }
}

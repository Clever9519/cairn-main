package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.6: the iPhone host behind today's Compose screens and its platform pieces, read as text (UIKit cannot run on a
 * PC; the iPhone checks are in docs/ios/CHECKS.md).
 * - Nothing of it is public: Swift reaches it only through `IosStartup.contentController()`.
 * - A picked photo is held in memory only, never in a file (rule 6 on iPhone); the picker gets no photo library
 *   (rule 3 on iPhone); the restore reads the picked file or folder where it is and never writes there.
 * - Opening in another app writes no copy until P33.15; Share writes its copies only for Apple's share sheet (P33.10b).
 */
class IosAppHostSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    /** Kotlin without comments (`/* */` and `//`). */
    private fun code(path: String): String {
        val noBlock = iosMain.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val files = listOf("IosAppHost.kt", "imports/IosPickers.kt", "media/IosImages.kt", "media/IosVaultPictures.kt", "backup/IosPickedBackups.kt", "media/IosPhotoTiming.kt")

    @Test
    fun nothingIsPublic() {
        val topLevel = Regex("^(?:@[\\w.:]+(?:\\([^)]*\\))?\\s+)*(?!private|internal)(?:data |sealed |abstract |open )?(class|object|interface|fun|val|var)\\s+(\\w+)")
        val found = files.flatMap { path -> code(path).lines().mapNotNull { line -> topLevel.find(line)?.let { "$path: ${it.groupValues[2]}" } } }
        assertEquals(emptyList(), found)
    }

    @Test
    fun aPickedPhotoStaysInMemory() {
        val pickers = code("imports/IosPickers.kt")
        assertTrue("loadDataRepresentationForTypeIdentifier" in pickers)
        for (banned in listOf("loadFileRepresentation", "loadInPlaceFileRepresentation", "PHPhotoLibrary", "NSTemporaryDirectory",
            "writeToFile", "writeToURL", "createFileAtPath")) {
            assertFalse(banned in pickers, banned)
        }
        // The copy it reads from is zeroed after every import, whatever happened.
        val importer = pickers.substringAfter("object IosMediaImporter")
        assertTrue(Regex("finally \\{\\s*source\\.wipe\\(\\)").containsMatchIn(importer))
        for (path in listOf("media/IosImages.kt", "media/IosVaultPictures.kt")) {
            val text = code(path)
            for (banned in listOf("NSTemporaryDirectory", "writeToFile", "writeToURL", "createFileAtPath", "CGImageDestinationCreateWithURL")) {
                assertFalse(banned in text, "$path: $banned")
            }
        }
    }

    @Test
    fun theRestoreReadsWhereTheBackupIsAndWritesNothingThere() {
        val pickers = code("imports/IosPickers.kt")
        assertTrue("asCopy = false" in pickers)
        val backups = code("backup/IosPickedBackups.kt")
        val folder = backups.substringAfter("class IosReadFolder").substringBefore("private fun readOnly()")
        for (write in listOf("openWrite", "writeDurably", "overwriteDurably", "rename", "syncDirectory", "delete", "deleteRecursively",
            "createDirectories", "setModifiedTime")) {
            assertTrue(Regex("override fun $write\\([^)]*\\)[^=\\n]*= readOnly\\(\\)").containsMatchIn(folder), write)
        }
        for (banned in listOf("O_RDWR", "O_WRONLY", "O_CREAT", "pwrite")) assertFalse(banned in backups, banned)
    }

    @Test
    fun sharingWritesItsCopiesOnlyThroughTheShareSheet() {
        // P33.10b, P33.12: Share and "Open in Another App" write copies in share/ for Apple's share sheet, and only then.
        val host = code("IosAppHost.kt")
        val share = host.substringAfter("com.cairnlabs.core.share.ShareModel(").substringBefore("\n        )")
        assertTrue("files = if (shareSheet != null) files else NoWrites(files)" in share)
        assertTrue("launcher = shareSheet ?: noShare" in share)
        val openIn = host.substringAfter("com.cairnlabs.core.share.OpenInAppModel(").substringBefore("\n        )")
        assertTrue("files = if (shareSheet != null) files else NoWrites(files)" in openIn)
        assertTrue("launcher = shareSheet ?: noShare" in openIn)
        assertTrue(Regex("override fun launch\\(.*\\): Boolean = false").containsMatchIn(host))
    }

    /**
     * The iPhone 12's first run (P33.6): the photo picker's answer was dropped by comparing references, and "+" stayed
     * dead until a restart. A picker's answer is taken whatever object it comes with, and a picker no longer on screen
     * never blocks the next. Face ID waits for its button, so the pad is always there.
     */
    @Test
    fun pickersNeverStayStuckAndFaceIdWaitsForItsButton() {
        val pickers = code("imports/IosPickers.kt")
        assertFalse("open ===" in pickers || "open !==" in pickers)
        assertEquals(2, Regex("presentingViewController == null").findAll(pickers).count())
        val faceId = code("unlock/IosFaceId.kt")
        assertTrue(Regex("override val promptsAtOpen: Boolean get\\(\\) = false").containsMatchIn(faceId))
    }

    /** Build 5 on the iPhone 12: a mutable bitmap is copied whole at every draw, so photos came slowly and zoom stalled. */
    @Test
    fun decodedPicturesAreImmutable() {
        val images = code("media/IosImages.kt")
        assertTrue(Regex("drawInto\\(bitmap, image, width, height\\)\\s*\\}[\\s\\S]*?bitmap\\.setImmutable\\(\\)").containsMatchIn(images))
    }

    @Test
    fun photosAreDrawnStraightIntoSkiasMemory() {
        // Builds 5 and 6: a 12 MP photo's pixels went through `readBytes`, a byte-by-byte copy that took seconds in a
        // Debug build, so the viewer stayed on the square thumbnail. Now Core Graphics draws into the bitmap's own pixels.
        val images = code("media/IosImages.kt")
        val toSkia = images.substringAfter("fun toSkia(", "").substringBefore("private fun drawInto(")
        assertTrue("allocPixels(" in toSkia)
        assertFalse("drawn(" in toSkia)
        assertTrue("peekPixels()" in images.substringAfter("private fun drawInto("))
        assertTrue("bitmap.erase(0)" in images.substringAfter("private fun drawInto("))
        // No photo-sized copy byte by byte anywhere in the photo path.
        for (path in listOf("media/IosImages.kt", "imports/IosPickers.kt", "media/IosVaultPictures.kt")) {
            assertFalse(".readBytes(" in code(path), path)
        }
    }

    @Test
    fun noGraceForApplesPickers() {
        // Rule 5 on iPhone: pickers open on top of the app and need none. P33.10b: the share sheet takes one, P33.12: also when
        // it hands one file to another app (60 s both). P33.11: so
        // does a recording the camera is finishing, which is sealed first and then the vault locks; nothing else.
        for (path in files) {
            val text = code(path)
            val graces = Regex("beginGrace\\(([^)]*)\\)").findAll(text).map { it.groupValues[1] }.toList()
            if (path == "IosAppHost.kt") {
                assertEquals(
                    // Build 22 (P33.14b): Google's sign-in page for Drive, rule 5's 180 s account grace, as on Android.
                    listOf(
                        "com.cairnlabs.core.session.GraceKind.OPEN_IN_APP", "com.cairnlabs.core.session.GraceKind.SHARE_SHEET",
                        "com.cairnlabs.core.session.GraceKind.GOOGLE_ACCOUNT", "com.cairnlabs.core.session.GraceKind.CAMERA, sealsFirst = true",
                    ),
                    graces,
                    path,
                )
            } else {
                assertTrue(graces.isEmpty(), path)
            }
        }
    }
}

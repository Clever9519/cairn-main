package com.cairnlabs.core.sandbox

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sandboxed decoding (private gallery): the decoding process is isolated and private, indexing decodes only there, and
 * the lock ends it. The process itself can only be seen working on a phone (TEST_PLAN).
 */
class DecodeSandboxSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    @Test
    fun theServiceIsIsolatedAndNotExported() {
        val manifest = text("androidApp/src/main/AndroidManifest.xml")
        val service = manifest.substringAfter("android:name=\"app.fl.ImageWork\"").substringBefore("/>")
        assertTrue("android:isolatedProcess=\"true\"" in service)
        assertTrue("android:exported=\"false\"" in service)
        assertTrue("android:process=\":img\"" in service)
        assertFalse("intent-filter" in service)
    }

    @Test
    fun indexingDecodesInTheSandboxAndTheLockEndsIt() {
        val host = text("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val pixels = host.substringAfter("private fun picturePixels(").substringBefore("\n\n")
        assertTrue("decodeSandbox.pixels(" in pixels)
        assertFalse("AndroidPhotos.decode(" in pixels, "never in the app's own process")
        val lockListener = host.substringAfter("lock.manager.addLockListener {").substringBefore("\n        }")
        assertTrue("decodeSandbox.end()" in lockListener)
    }

    /** Review 9.3 and F1 (2026-12-25): a picture that hangs is ended after 20 s, and the sandbox is told the opened file's size. */
    @Test
    fun aPictureHasADeadlineAndItsOwnFilesSize() {
        val sandbox = text("shared/src/androidMain/kotlin/com/cairnlabs/core/sandbox/DecodeSandbox.kt")
        val pixels = sandbox.substringAfter("private fun pixels(").substringBefore("class PdfPage(")
        assertTrue("val deadline = Deadline(service)" in pixels.substringBefore("SandboxProtocol.DECODE"), "from before the call")
        assertTrue("deadline.close()" in pixels.substringAfter("return readPixels("), "until the pixels are read")
        assertTrue("const val TIMEOUT_MS = 20_000L" in sandbox)
        assertTrue("pixels(file.size, longEdge)" in sandbox && "plaintextSize" !in sandbox, "never the index's size of another file")
        // The call's data holds copies of the pipes' ends: gone before the pixels are read, or an ended process is waited for.
        val call = sandbox.substringAfter("private fun call(").substringBefore("\n    }\n")
        assertTrue("service.transact(code, data, reply, 0)" in call && "data.recycle()" in call.substringAfter("finally"))
    }

    @Test
    fun theServiceWritesNoFileAndZeroesWhatItHeld() {
        val service = text("androidApp/src/main/kotlin/app/fl/ImageWork.kt")
        for (word in listOf("FileOutputStream", "openFileOutput", "cacheDir", "filesDir", "MediaStore")) assertFalse(word in service, word)
        assertTrue("bytes.fill(0)" in service && "px.fill(0)" in service)
        assertTrue("Process.killProcess(Process.myPid())" in service)
    }
}

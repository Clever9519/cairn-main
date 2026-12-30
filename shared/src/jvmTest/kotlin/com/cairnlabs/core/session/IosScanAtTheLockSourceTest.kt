package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Final review, finding 5: a scan is wiped inside the lock ([AtTheLockTest]), and so is what the camera held of the vault. Read as text: Kotlin/Native is not run on a PC. */
class IosScanAtTheLockSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code(ios.resolve("IosAppHost.kt")) }

    private fun bridge(file: String, name: String) =
        code(ios.resolve("session/$file")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    @Test
    fun aScanAndItsVaultPhotosGoInsideTheLock() {
        val made = host.substringAfter("override fun newScan(").substringBefore("internal var scanUsedPhotos")
        assertTrue("com.cairnlabs.core.session.atTheLock(::addLockListener, it::end)" in made)
        assertTrue("offered = emptyMap()" in bridge("IosScan.kt", "IosScan").substringAfter("internal fun close() {").substringBefore("\n    }"))
        assertTrue(Regex("if \\(closed\\) return\\s+closed = true\\s+unlisten\\(\\)").containsMatchIn(bridge("IosCamera.kt", "IosCamera").substringAfter("fun close() {")))
        val camera = bridge("IosCamera.kt", "IosCamera")
        assertTrue("scan.close()" in camera.substringAfter("fun close() {"))
        assertTrue("gallery?.locked()" in camera.substringAfter("host.addLockListener {").substringBefore("}"))
    }
}

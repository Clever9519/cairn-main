package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** P22 B2: the host's wiring of the kept thumbnail cache, which no JVM test can run. */
class ThumbnailWiringSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val host = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText().replace("\r\n", "\n")

    @Test
    fun theGalleryBorrowsTheKeptCache() {
        assertTrue("thumbnails = gridThumbnails.borrow(vault)" in host.substringAfter("override fun newGallery(").substringBefore("override val incoming"))
    }

    /** P36.18: a page that shows photos to choose from leaves the app its own gallery, and its pictures do not wait behind the copies it compares. */
    @Test
    fun thePageOfPhotoQualityTakesNothingOver() {
        assertTrue("override fun newThumbnails(vault: UnlockedVaultV2) = makeGallery(vault)\n" in host)
        assertTrue(Regex("""\bgallery = it\b""").findAll(host).count() == 1)
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("host.newThumbnails(vault)" in app.substringAfter("fun driveQualitySource("))
        assertTrue(Regex("""host\.newGallery\(""").findAll(app).count() == 1)
        val quality = host.substringAfter("override fun photoAtQuality(").substringBefore("override fun showJpeg(")
        assertTrue("qualityIo.execute {" in quality && "vaultIo" !in quality && "vault.driveCopyGuard.exclusive {" in quality)
    }

    @Test
    fun theLockListenerDropsIt() {
        assertTrue("gridThumbnails.forget()" in host.substringAfter("lock.manager.addLockListener {").substringBefore("override val background"))
    }

    @Test
    fun memoryPressureTrimsIt() {
        assertTrue("gridThumbnails.trim()" in host.substringAfter("fun trimMemory() {").substringBefore("\n    }"))
    }

    /** It is made before the `init` block whose lock listener uses it. */
    @Test
    fun itExistsBeforeTheListenersAreAdded() {
        val made = host.indexOf("private val gridThumbnails")
        assertTrue(made in 0 until host.indexOf("lock.manager.addLockListener {"))
    }
}

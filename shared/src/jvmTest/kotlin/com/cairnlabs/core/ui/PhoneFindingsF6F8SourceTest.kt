package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** P21 phone checks F6–F8: the wiring that a logic test cannot reach. */
class PhoneFindingsF6F8SourceTest {

    private val shared: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src")

    private fun source(path: String): String = shared.resolve(path).readText()

    @Test
    fun theModeStripScrollsToTheChosenMode() {
        val camera = source("commonMain/kotlin/com/cairnlabs/core/ui/CameraScreen.kt")
        // P22.9, the track: it starts on the chosen mode, is placed by it, and follows a new choice.
        assertTrue(camera.contains("val shown = remember(labels) { Animatable(chosen.toFloat()) }"))
        assertTrue(camera.contains("trackCentre(places.centres, dragged ?: shown.value)"))
        assertTrue(camera.contains("shown.animateTo(chosen.toFloat(), move) else shown.snapTo(chosen.toFloat())"))
    }

    @Test
    fun aCutShortPhoneCameraShotIsSaidAtUnlock() {
        val app = source("commonMain/kotlin/com/cairnlabs/core/AppNav.kt") // P33.7: the unlock's steps moved there
        assertTrue(app.contains("if (host.takePhoneCameraCutShort()) PHONE_CAMERA_CUT_SHORT"))
        val android = source("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        // The launch sweep's sign, and a result arriving in a new process (P21.16): either one.
        val take = android.substringAfter("override fun takePhoneCameraCutShort(): Boolean {").substringBefore("return swept || lost")
        assertTrue("phoneCameraCutShort()" in take)
        assertTrue("phoneCamera.takeResultLost()" in take)
        assertTrue("return swept || lost" in android)
        val launch = shared.parentFile.parentFile.resolve("androidApp/src/main/kotlin/app/fl/App.kt").readText()
        assertTrue(launch.contains("phoneCameraCutShort = housekeeping::takePhoneCameraCutShort"))
    }

    @Test
    fun theEmptyVaultShowsGetStarted() {
        val gallery = source("commonMain/kotlin/com/cairnlabs/core/ui/GalleryScreen.kt")
        // P23.6: Get started took the recovery-words card's place above the cat.
        // P26.2 (L13): on an empty tab it starts folded, as the pill.
        assertTrue(gallery.contains("getStarted = getStarted?.let { state ->"))
        assertTrue(gallery.contains("GetStartedCard(state.withOpen(expanded) { expanded = !expanded })"))
        assertTrue(gallery.contains("getStarted?.invoke()"))
    }
}

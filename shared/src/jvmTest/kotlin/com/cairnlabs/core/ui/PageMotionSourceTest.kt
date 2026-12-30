package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P22 B5, read as text: pages slide and the gallery arrives without anything waiting on them or a lock waiting for them. */
class PageMotionSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(path: String) = main.resolve(path).readText().replace("\r\n", "\n")

    @Test
    fun theUnlockedAppIsWrappedInTheArrivalAndEachPageInTheSlide() {
        val app = text("VaultApp.kt")
        assertEquals(1, app.split("UnlockArrival {").size - 1)
        assertTrue("PageSlide(slide)" in app && "pageSlide(trail.last, page)" in app)
    }

    @Test
    fun theFirstFrameAndTheDuressStepWaitForNothing() {
        val app = text("VaultApp.kt")
        assertTrue("withFrameNanos { }\n        host.galleryShown(vault)" in app, "galleryShown still follows the first frame")
        val motion = text("ui/PageMotion.kt")
        assertTrue("galleryShown" !in motion.replace(Regex("/[*].*?[*]/", RegexOption.DOT_MATCHES_ALL), ""), "the arrival never calls the duress step")
    }

    @Test
    fun nothingLeavesAnimatedAndTheSlideReadsTheMotionSetting() {
        val motion = text("ui/PageMotion.kt").replace(Regex("/[*].*?[*]/", RegexOption.DOT_MATCHES_ALL), "")
        assertTrue("animationsOn()" in motion)
        // P32.14: the gallery's arrival after every unlock takes `move`, like the pages; nothing here takes `hero`.
        assertTrue("VaultMotion.move" in motion && "VaultMotion.hero" !in motion)
        assertTrue("AnimatedContent" !in motion && "AnimatedVisibility" !in motion && "Crossfade" !in motion, "an exit would keep a page alive after a lock")
    }
}

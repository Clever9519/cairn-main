package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P22.3: the viewer's zoom wiring read as text (gestures cannot run on a JVM). */
class ZoomWiringSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    private fun code(name: String): String =
        ui.resolve(name).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    @Test
    fun theViewerNoLongerLocksItsPagerOrUsesTransformable() {
        val viewer = code("ViewerScreen.kt")
        assertFalse("userScrollEnabled" in viewer, "a zoomed picture at its edge hands the swipe to the pager")
        assertFalse("transformable" in viewer)
        assertTrue("ZoomableImage(" in viewer)
        assertTrue("zoomed" in viewer, "kept for B4")
    }

    @Test
    fun theHandlerSettlesWithTheVaultSpringAndStopsOnATouch() {
        val g = code("ZoomGestures.kt")
        assertTrue("awaitEachGesture" in g)
        assertTrue("VaultMotion.settle" in g)
        assertTrue("splineBasedDecay" in g)
        assertTrue("state.stop()" in g, "a touch stops what is moving the picture")
        assertTrue("animationsOn()" in g, "Remove animations jumps to the end")
        assertFalse("rememberTransformableState" in g)
    }

    @Test
    fun theMotionIsReadInTheLayerPhaseOnly() {
        val g = code("ZoomGestures.kt")
        val layer = g.substringAfter("graphicsLayer {").substringBefore("},")
        assertTrue("state.scale" in layer && "state.offset" in layer)
    }

    @Test
    fun thePhotoKeepsItsDescriptionAndTheLimitsDoNotMove() {
        assertTrue("contentDescription = \"Photo\"" in code("ZoomGestures.kt"))
        val viewer = code("ViewerScreen.kt")
        assertTrue("MAX_ZOOM = 4f" in viewer)
        assertTrue("DOUBLE_TAP_ZOOM = 2.5f" in viewer)
        assertEquals(4f, MAX_ZOOM)
    }

    @Test
    fun theLockedCamerasPreviewDoesNotZoom() {
        // Plan B3 step 8: its page does not zoom, so it gets none of this.
        val locked = code("LockedCameraScreen.kt")
        assertFalse("ZoomableImage" in locked || "zoomGestures" in locked)
    }
}

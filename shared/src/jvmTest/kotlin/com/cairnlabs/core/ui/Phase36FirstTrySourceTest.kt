package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.16: what Owner's first try asked of Get started, the Pro page and the full page's window. */
class Phase36FirstTrySourceTest {

    private fun source(path: String) = File("src/$path").readText().replace("\r\n", "\n")
    private fun common(name: String) = source("commonMain/kotlin/com/cairnlabs/core/$name")

    @Test
    fun getStartedEndsForGoodOnceTheCatWasSeenAndPhotosIsLeft() {
        val card = common("ui/GetStarted.kt")
        // Leaving the screen (another tab, the camera, a lock, scrolled out of view) and a page over it.
        assertTrue("DisposableEffect(Unit) { onDispose { if (seen) current?.onAllSetOver?.invoke() } }" in card)
        assertTrue("if (!inFront) {\n                if (seen) current?.onAllSetOver?.invoke()" in card)
        assertTrue("model.guideAllSetShown()\n                    guide.finish()" in common("VaultApp.kt"))
    }

    @Test
    fun theProPageAlwaysPushesInFromTheRight() {
        assertTrue("EmberFullPage(onClosed = onDismiss) { close ->" in common("ui/ProSheet.kt"))
        val page = common("ui/FullPage.kt")
        assertFalse("GrowShape" in page || "origins" in page)
        assertTrue("translationX = (1f - p) * size.width" in page)
    }

    @Test
    fun theFullPagesWindowHasSeeThroughBars() {
        val window = source("androidMain/kotlin/com/cairnlabs/core/ui/FullPage.android.kt")
        assertTrue("window.navigationBarColor = Color.TRANSPARENT" in window)
        assertTrue("window.isNavigationBarContrastEnforced = false" in window)
        assertFalse("FLAG_SECURE)" in window || "securePolicy" in window, "the secure flag stays the activity's")
    }
}

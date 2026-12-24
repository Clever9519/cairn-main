package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.24: the iPhone grid's pinch zoom, read as text (Swift cannot be compiled on a PC). Its sums are `GridZoomTest`.
 * - The pictures the layers borrow are given back, the display link is invalidated and the scroll view's pan is turned
 *   on again, at every end.
 * - The layers lie under the floating buttons and take no touch.
 * - The page is a plain stack and each month has its exact height.
 * - The step is written nowhere; with Reduce Motion there are no layers.
 */
class IosGridZoomSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val photos = root.resolve("iosApp/Cairn/Photos")

    private fun code(name: String): String {
        val noBlock = photos.resolve(name).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val pinch = code("GridPinch.swift")
    private val screen = code("PhotosScreen.swift")

    private fun body(start: String) = pinch.substringAfter(start).substringBefore("\n    }\n")

    @Test
    fun everyEndGivesEverythingBack() {
        val clear = body("private func clear() {")
        assertTrue("halt()" in clear && "lease.cancel()" in clear && "removeFromSuperview()" in clear)
        assertTrue("link?.invalidate()" in body("private func halt() {"))
        val stop = body("func stop() {")
        assertTrue("panGestureRecognizer.isEnabled = true" in stop && "clear()" in stop)
        assertTrue("panGestureRecognizer.isEnabled = true" in body("private func release(speed: Double) {"))
        assertTrue("case .cancelled, .failed:\n            release(speed: 0)" in pinch)
        assertTrue("view.controller?.stop()" in pinch, "dismantled with the page")
        assertTrue(".onDisappear { pinch.stop() }" in screen)
    }

    @Test
    fun theLayersLieUnderTheButtonsAndTakeNoTouch() {
        val layers = screen.indexOf(".overlay { pinchLayers }")
        assertTrue(layers in 0 until screen.indexOf(".overlay(alignment: .bottomTrailing) {\n            if !selecting"))
        val after = screen.substringAfter("private var pinchLayers: some View {").substringBefore("\n    }\n")
        assertTrue(".allowsHitTesting(false)" in after && ".accessibilityHidden(true)" in after)
        assertTrue("GridPinchGesture(controller: pinch, enabled: drag == nil)" in screen)
        assertFalse("MagnifyGesture" in screen)
    }

    @Test
    fun everyPlaceInTheGridIsKnown() {
        assertFalse("LazyVStack(alignment: .leading" in screen)
        assertTrue("VStack(alignment: .leading, spacing: 0) {" in screen)
        assertTrue("sums.map { CGFloat(\$0.gridHeight(month: Int32(index), step: Int32(step))) }" in screen)
        assertTrue(".frame(height: height, alignment: .top)" in screen)
    }

    @Test
    fun theStepIsWrittenNowhereAndReduceMotionHasNoLayers() {
        assertFalse("UserDefaults" in pinch || "@AppStorage" in pinch)
        assertTrue("static let shared = GridSteps()" in pinch)
        assertTrue("setup?.reduceMotion != true else { return }" in body("private func draw() {"))
        assertTrue("hand(to: target, fade: true)" in body("private func release(speed: Double) {"))
    }

    /** Found in review: a blink with Reduce Motion, a pinch that also selected, a menu taken for the grid, a page skipped. */
    @Test
    fun whatTheReviewFoundStaysFixed() {
        assertTrue("if target == GridSteps.shared.step {" in body("private func release(speed: Double) {"))
        assertTrue("other is UIPanGestureRecognizer && !(other is SidewaysPan)" in pinch)
        assertTrue("found.bounds.width > window.bounds.width * 0.9" in pinch)
        val editor = java.io.File(System.getProperty("user.dir")).let { if (it.name == "shared") it.parentFile else it }
            .resolve("iosApp/Cairn/Camera/ScanEditor.swift").readText()
        assertTrue("guard scan.pageId == open else { return }\n                scan.selectNeighbour(by: by)" in editor)
    }
}

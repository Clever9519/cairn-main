package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B10: the scanner's motion, read as text. */
class ScanMotionSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private val screens = ui.resolve("ScanScreens.kt").readText()

    @Test
    fun theStepsSlideAndNothingAnimatesAway() {
        assertTrue("StepSlide(from)" in screens)
        assertTrue("scanSlide(trail.last, step)" in screens)
        // P36.9: the one window's Mark up is the same step as its editor, so it does not slide.
        assertTrue("val step = if (one) ScanStep.EDIT else model.step" in screens)
        val motion = ui.resolve("ScanMotion.kt").readText()
        for (term in listOf("AnimatedVisibility", "AnimatedContent", "Crossfade", "fadeOut", "ExitTransition", "exit =", "animateItem")) {
            assertFalse(term in motion, term)
        }
    }

    @Test
    fun theHandlesGrowTheTurnSettlesAndTheTickDraws() {
        val corners = screens.substringAfter("private fun CornerEditor(").substringBefore("/** Where a held edge handle counts")
        assertTrue("turnSettle(turns, iw, ih, page.id)" in corners)
        assertTrue("HANDLE_HELD" in corners && "VaultMotion.snappy" in corners)
        assertTrue("val r = 10.dp.toPx() * grow" in corners)
        val saved = screens.substringAfter("private fun SavedStep(").substringBefore("/* ---- In the camera")
        assertTrue("DrawnTick(true" in saved && "bare = true" in saved && "drawIn = true" in saved)
        assertTrue("VaultMotion.settle" in ui.resolve("ScanMotion.kt").readText())
    }

    @Test
    fun aNewPageDropsOnTheStackAndTheCountTicksOnlyWhenItGrows() {
        val stack = screens.substringAfter("internal fun ScanStack(").substringBefore("/** \"Done ›\"")
        assertTrue("val grew = count > before" in stack)
        assertTrue("if (!grew) return@LaunchedEffect" in stack)
        assertEquals(1, Regex("STACK_DROP_DP").findAll(stack).count())
        assertTrue("COUNT_TICK_FROM" in stack)
    }
}

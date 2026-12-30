package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P32.8: the crop editor's edge handles and its fixed loupe, read as text. */
class ScanEdgeHandlesSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val screens = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ScanScreens.kt").readText()
    private val editor = screens.substringAfter("private fun CornerEditor(").substringBefore("/** Where a held edge handle counts")
    private val loupe = screens.substringAfter("private fun Magnifier(").substringBefore("/* ---- Save as PDF")

    @Test
    fun everyEdgeHasA56DpHandleThatShiftsItAcrossItself() {
        assertTrue("for (e in 0..3)" in editor)
        assertTrue("val hit = 56.dp" in editor)
        assertTrue("model.dragEdge(e, start, total.x / scale, total.y / scale)" in editor)
        assertTrue("unturnedDelta(drag, turns)" in editor)
        assertTrue("edgeName(e)" in editor)
        assertTrue("HANDLE_HELD" in editor.substringAfter("for (e in 0..3)").substringBefore("for (i in 0..3)"))
        // The edge handles are made before the corners' so a corner wins where they meet.
        assertTrue(editor.indexOf("for (e in 0..3)") < editor.indexOf("for (i in 0..3)"))
    }

    @Test
    fun theLoupeIsFixedInATopCornerAndNoLongerFollowsTheFinger() {
        assertTrue("loupeOrigin(" in loupe)
        assertTrue("val zoom = 3f" in loupe)
        assertTrue("val gap" !in loupe && "anchor.y + gap" !in loupe)
        assertTrue("LOUPE_DIAMETER_DP = 120" in screens)
        // The side is judged on screen: the mean of the four corners as drawn.
        assertTrue("toScreen(quad.corner(it))" in editor)
        assertEquals(1, editor.split("Magnifier(image, focus").size - 1)
        assertTrue("Drag the corners or edges" in screens)
    }
}

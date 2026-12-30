package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Faults Owner found on the phone, 2026-12-28, read as text. */
class MenuAndDetailsMotionSourceTest {
    private val ui = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
        .resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    private fun code(name: String) = ui.resolve(name).readText()

    /** A bar that is not drawn has no height limit, so its scroll behaviour takes every pull up and the list stands still. */
    @Test
    fun theLeftMenuDoesNotGiveItsScrollToABarThatIsNotThere() {
        val s = code("SettingsScreens.kt")
        assertTrue("if (onTab && emberUi()) Modifier else Modifier.nestedScroll(appBar.nestedScrollConnection)" in s)
        assertFalse(Regex("""\n\s*\.nestedScroll\(appBar\.nestedScrollConnection\)""").containsMatchIn(s.substringAfter("EmberMenuHead").substringBefore("glassSource()")))
    }

    /** The menu's card stands past the window's end: uncut, the picture of the menu was drawn over the page that came. */
    @Test
    fun thePictureOfThePageThatLeavesIsCutToThatPage() {
        assertTrue("translate(left = emberShiftOut(move, p, rtl) * size.width) { clipRect { drawLayer(left) } }" in code("ember/EmberStage.kt"))
    }

    /** Details of the new look are in the viewer's window: another window cannot follow the finger that is down in this one. */
    @Test
    fun detailsComeUpInTheViewersOwnWindow() {
        val sheet = code("ViewerDetailsSheet.kt")
        assertFalse("ModalBottomSheet(" in sheet || "Dialog(" in sheet || "Popup(" in sheet)
        assertTrue("holdBack { sheet.close() }" in sheet)
        val viewer = code("ViewerScreen.kt")
        assertTrue("if (details != null && sheet.isOpen) Modifier.clearAndSetSemantics" in viewer)
        // The editor and the text view can arrive late: Details go first, or closing them would take Back from the editor.
        assertTrue(Regex("""dropDetails\(\)\s+editing = make""").containsMatchIn(viewer))
        assertTrue(Regex("""dropDetails\(\)\s+textOf = item to lines""").containsMatchIn(viewer))
    }
}

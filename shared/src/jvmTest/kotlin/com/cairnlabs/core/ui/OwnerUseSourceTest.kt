package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import com.cairnlabs.core.session.OwnerUse
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Lock after no touch" must see the owner in every window of the app (`ui/OwnerUse.kt`): the rule for a menu's
 * touches, run; and the wiring, read as text, since it needs Android:
 * - every dialog, sheet, menu and page window is one of the four shared ones, and each of those reports its touches;
 * - typing is reported once, around the whole app;
 * - neither says what was touched or typed, and `onUserInteraction()` is not used.
 */
class OwnerUseSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(file: File): String {
        assertTrue(file.isFile, "${file.path} was not found")
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun common(path: String) = code(root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/$path"))
    private fun android(path: String) = code(root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/$path"))
    private val mainActivity get() = code(root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt"))

    private fun change(pressed: Boolean, before: Boolean, consumed: Boolean = false) = PointerInputChange(
        id = PointerId(1), uptimeMillis = 0, position = Offset.Zero, pressed = pressed,
        previousUptimeMillis = 0, previousPosition = Offset.Zero, previousPressed = before, isInitiallyConsumed = consumed,
    )

    @Test
    fun aFirstFingerIsATouchAndTheRestOfItOnlyKeepsTheIdleLockAway() {
        val down = change(pressed = true, before = false)
        val held = change(pressed = true, before = true)
        assertEquals(OwnerUse.TOUCH, pointerUse(PointerEventType.Press, listOf(down)))
        assertEquals(OwnerUse.ACTIVE, pointerUse(PointerEventType.Press, listOf(held, down)), "a second finger")
        assertEquals(OwnerUse.ACTIVE, pointerUse(PointerEventType.Move, listOf(held)), "a drag")
        assertEquals(OwnerUse.ACTIVE, pointerUse(PointerEventType.Release, listOf(change(pressed = false, before = true))))
    }

    @Test
    fun whatTheOwnerDidNotDoIsNotUse() {
        val over = change(pressed = false, before = false)
        assertNull(pointerUse(PointerEventType.Move, listOf(over)), "a mouse passing over")
        assertNull(pointerUse(PointerEventType.Enter, listOf(over)))
        assertNull(pointerUse(PointerEventType.Exit, listOf(over)))
        assertNull(pointerUse(PointerEventType.Release, listOf(change(pressed = false, before = true, consumed = true))), "a gesture the system took away")
    }

    @Test
    fun everyWindowOfTheAppIsOneOfTheSharedOnes() {
        val opens = Regex(
            "\\b(Dialog|AlertDialog|BasicAlertDialog|DatePickerDialog|TimePickerDialog|ModalBottomSheet|BottomSheetDialog|ComponentDialog|" +
                "Popup|PopupWindow|PopupMenu|DropdownMenu|DropdownMenuPopup|ExposedDropdownMenu|ExposedDropdownMenuBox|TooltipBox|Presentation|" +
                "ModalWideNavigationRail|ExpandedFullScreenSearchBar|ExpandedDockedSearchBar)\\s*[({]|\\bAlertDialog\\.Builder\\b|\\.addView\\(",
        )
        val found = listOf("shared/src/commonMain", "shared/src/androidMain", "androidApp/src/main").flatMap { dir ->
            root.resolve(dir).walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
                opens.findAll(code(file)).map { "${file.name}: ${it.value.trim()}" }
            }.toList()
        }
        assertEquals(
            listOf("Components.kt: AlertDialog(", "Components.kt: DropdownMenu(", "Components.kt: ModalBottomSheet(", "FullPage.android.kt: Dialog("),
            found.sorted(),
            "use VaultDialog, VaultSheet, VaultMenu or EmberFullPage: a touch in any other window would not restart the idle lock",
        )
    }

    @Test
    fun eachSharedWindowReportsItsTouches() {
        val ui = common("ui/Components.kt")
        val sheet = ui.substringAfter("fun VaultSheet(").substringBefore("\n}\n")
        assertTrue(sheet.indexOf("WindowCountsAsUse()") > sheet.indexOf("ModalBottomSheet("), "inside the sheet's window")
        val dialog = ui.substringAfter("fun VaultDialog(").substringBefore("\n}\n")
        assertTrue(dialog.indexOf("WindowCountsAsUse()") > dialog.indexOf("AlertDialog("), "inside the dialog's window")
        val menu = ui.substringAfter("fun VaultMenu(").substringBefore("\n}\n")
        assertTrue("modifier = Modifier.countsAsUse(used)" in menu)
        assertTrue("used(com.cairnlabs.core.session.OwnerUse.ACTIVE)" in menu.substringAfter("onDismissRequest = {"), "a tap outside the menu")
        val page = common("ui/FullPage.kt").substringAfter("fun EmberFullPage(")
        assertTrue(page.indexOf("WindowCountsAsUse()") > page.indexOf("FullPageWindow("), "inside the page's window")
    }

    @Test
    fun useReachesTheLockFromTheRootAndTypingIsWatchedOnce() {
        val app = common("VaultApp.kt").substringAfter("fun VaultApp(").substringBefore("\n}\n")
        assertTrue("LocalOwnerUse provides used" in app)
        assertTrue("TypingCountsAsUse { VaultAppContent(host, app, drawnElsewhere, tabsElsewhere) }" in app)
        assertTrue("override fun ownerUsed(use: com.cairnlabs.core.session.OwnerUse) = lock.used(use)" in android("AndroidAppHost.kt"))
        val driver = android("session/AndroidLockDriver.kt")
        assertTrue("OwnerUse.TOUCH -> manager.onUserInteraction()" in driver)
        assertTrue("OwnerUse.ACTIVE -> manager.onUserActive()" in driver)
    }

    @Test
    fun typingMovesTheIdleLockOnlyAndTheTextIsNeverRead() {
        val text = android("ui/OwnerUse.android.kt")
        val typing = text.substringAfter("fun TypingCountsAsUse(")
        assertTrue("val typed = { used(OwnerUse.ACTIVE) }" in typing)
        assertFalse("OwnerUse.TOUCH" in typing)
        for (own in listOf("finishComposingText", "setComposingRegion", "getTextBeforeCursor", "getExtractedText", "beginBatchEdit")) {
            assertFalse("override fun $own" in typing, "a keyboard calls $own by itself")
        }
        assertFalse(Regex("\\bLog\\.|println|text\\.|text\\?\\.|event\\.(x|y|rawX|rawY|keyCode)").containsMatchIn(text), "only that it happened, never what")
    }

    @Test
    fun theActivityReportsTheSameWayAndTheTapjackingCheckStays() {
        val touch = mainActivity.substringAfter("override fun dispatchTouchEvent(").substringBefore("\n    }\n")
        assertTrue("touchUse(ev.actionMasked)?.let((application as App).lock::used)" in touch)
        assertTrue(
            Regex("if \\(ev\\.actionMasked == android\\.view\\.MotionEvent\\.ACTION_DOWN\\) \\{\\s+if \\(\\(application as App\\)\\.host\\.lockedShare\\.dropsObscuredTap\\(ev\\.x, ev\\.y, obscured\\(ev\\)\\)\\) return true")
                .containsMatchIn(touch),
        )
        assertFalse("override fun onUserInteraction" in mainActivity, "Android calls it when the app starts another screen too")
        val rule = android("session/TouchUse.kt")
        assertTrue("MotionEvent.ACTION_DOWN -> OwnerUse.TOUCH" in rule)
        assertFalse("ACTION_CANCEL" in rule || "HOVER" in rule)
    }
}

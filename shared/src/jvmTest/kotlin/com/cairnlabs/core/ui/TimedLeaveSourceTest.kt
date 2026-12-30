package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P32.14, read as text: the toast and the Undo bar fade out quickly when their time is up, and only then. A lock or
 * anything else that removes them still does so in the same frame, with their parent (DESIGN principle 3).
 */
class TimedLeaveSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val components by lazy {
        root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/Components.kt").readText().replace("\r\n", "\n")
            .replace(Regex("/[*].*?[*]/", RegexOption.DOT_MATCHES_ALL), "")
    }

    private fun body(name: String) = components.substringAfter(name).substringBefore("\n}\n")

    @Test
    fun theFadeIsQuickReadsTheMotionSettingAndComesOnlyFromTheTimer() {
        val leave = body("internal fun rememberTimedLeave(")
        assertTrue("delay(afterMs)" in leave, "only the time running out starts the fade")
        assertTrue("if (moving) alpha.animateTo(0f, spec)" in leave && "animationsOn()" in leave, "Remove animations: gone at once")
        assertTrue("VaultMotion.fadeOut<Float>()" in leave, "leaving is quicker than arriving")
        assertFalse("DisposableEffect" in leave || "onDispose" in leave, "nothing keeps it alive once its parent goes")
    }

    @Test
    fun theToastAndTheUndoBarUseIt() {
        val toast = body("fun Toast(")
        assertTrue("rememberTimedLeave(TOAST_MS)" in toast && "alpha = leaving.value" in toast)
        assertTrue("UndoPill(" in body("internal fun UndoBar("))
        val undo = body("internal fun UndoPill(")
        assertTrue("rememberTimedLeave(countdown.remainingMs, key = countdown)" in undo && "alpha = leaving.value" in undo)
        assertFalse("AnimatedVisibility" in toast || "AnimatedVisibility" in undo, "an exit transition would outlive a lock")
    }
}

package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.theme.BAR_FONT_SCALE
import com.cairnlabs.core.ui.theme.LARGE_TEXT
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.cappedFontScale
import com.cairnlabs.core.ui.theme.isLargeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.9: the logic of the access pass. The screens' wiring is read by `MotionAccessSourceTest`. */
class MotionAccessTest {

    @Test
    fun layoutsMakeRoomFromTheLargerTextSizes() {
        for (scale in listOf(0.85f, 1f, 1.15f, 1.29f)) assertFalse(isLargeText(scale), "$scale")
        for (scale in listOf(LARGE_TEXT, 1.5f, 1.8f, 2f)) assertTrue(isLargeText(scale), "$scale")
    }

    @Test
    fun onlyABarCapsTheTextAndNeverBelowTheNormalSize() {
        for (most in listOf(TAB_FONT_SCALE, BAR_FONT_SCALE)) {
            assertTrue(most > 1f, "a bar still grows with the setting")
            assertEquals(0.85f, cappedFontScale(0.85f, most))
            assertEquals(1f, cappedFontScale(1f, most))
            assertEquals(most, cappedFontScale(2f, most))
        }
        // The viewer's bar has five words side by side, the tab bar a whole screen's width for five.
        assertTrue(BAR_FONT_SCALE <= TAB_FONT_SCALE)
    }
}

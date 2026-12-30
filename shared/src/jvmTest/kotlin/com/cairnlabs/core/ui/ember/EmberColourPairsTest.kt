package com.cairnlabs.core.ui.ember

import androidx.compose.ui.graphics.Color
import com.cairnlabs.core.ui.emberUndoInk
import com.cairnlabs.core.ui.tabMarker
import com.cairnlabs.core.ui.theme.Brand
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P36.3: the new design's colour pairs stay readable (4.5:1) in both themes, no interface colour is blue. */
class EmberColourPairsTest {
    private fun channel(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    private fun contrast(a: Color, b: Color): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    private val themes = listOf("dark" to EmberDarkColors, "light" to EmberLightColors)

    private fun readable(what: String, ink: Color, on: Color) =
        assertTrue(contrast(ink, on) >= 4.5, "$what: ${contrast(ink, on)}")

    @Test
    fun theCreateButtonsDarkTextReadsAcrossTheWholeGradient() {
        readable("gradient start", Brand.OnEmber, Brand.GradientStart)
        readable("gradient end", Brand.OnEmber, Brand.GradientEnd)
    }

    @Test
    fun coralTextPicksAndLinksOnEverySurface() {
        for ((name, c) in themes) {
            val grounds = listOf("bg" to c.bg, "sheet" to c.bgSheet, "card" to c.surface1, "surface2" to c.surface2, "raised" to c.surface3)
            for ((ground, fill) in grounds) {
                readable("$name link on $ground", c.link, fill)
                readable("$name text on $ground", c.textPrimary, fill)
                readable("$name soft text on $ground", c.textSecondary, fill)
            }
        }
    }

    @Test
    fun theInversePillTheUndoWordAndTheTabOnItsMarker() {
        for ((name, c) in themes) {
            readable("$name inverse pill", c.onInverse, c.inverse)
            readable("$name Undo", emberUndoInk(c), c.inverse)
            readable("$name picked tab", c.coralText, c.indicator)
        }
    }

    @Test
    fun materialsThirdRoleIsAWarningAndNeverBlue() {
        for ((name, c) in themes) {
            val s = c.toScheme()
            readable("$name tertiary", s.onTertiary, s.tertiary)
            readable("$name tertiary text", s.tertiary, s.background)
            readable("$name tertiary container", s.onTertiaryContainer, s.tertiaryContainer)
            for ((role, colour) in listOf("tertiary" to s.tertiary, "tertiaryContainer" to s.tertiaryContainer, "link" to c.link, "focus" to c.focus)) {
                assertTrue(colour.red > colour.blue, "$name $role is not blue")
            }
        }
    }

    /** The marker sits on each tab's own slot, and on the Vault's circle beside the track. */
    @Test
    fun theMarkerLandsOnEachTab() {
        // A 360 px bar, 64 high: a track of 288 with 6 at each end, four slots of 69.
        fun at(place: Float) = tabMarker(place, width = 360f, height = 64f, gap = 8f, trackPad = 6f, inset = 4f)
        assertEquals(6f to 69f, at(0f))
        assertEquals(213f to 69f, at(3f))
        assertEquals(300f to 56f, at(4f))
    }
}

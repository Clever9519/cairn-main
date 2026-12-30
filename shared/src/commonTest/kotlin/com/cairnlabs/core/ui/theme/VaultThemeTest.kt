package com.cairnlabs.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Ember theme (P21.1) stays readable in both schemes: every text-on-colour pair meets
 * WCAG AA (4.5:1). The type scale and the motion timings are the ones DESIGN.md names.
 */
class VaultThemeTest {

    private val NO_ACCENT_TEXT = setOf("surfaceContainerHighest", "surfaceVariant", "surfaceDim")

    private fun channel(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Role name to (background, text on it). */
    private fun pairs(s: ColorScheme) = listOf(
        "primary" to (s.primary to s.onPrimary),
        "primaryContainer" to (s.primaryContainer to s.onPrimaryContainer),
        "secondary" to (s.secondary to s.onSecondary),
        "secondaryContainer" to (s.secondaryContainer to s.onSecondaryContainer),
        "tertiary" to (s.tertiary to s.onTertiary),
        "tertiaryContainer" to (s.tertiaryContainer to s.onTertiaryContainer),
        "error" to (s.error to s.onError),
        "errorContainer" to (s.errorContainer to s.onErrorContainer),
        "background" to (s.background to s.onBackground),
        "surface" to (s.surface to s.onSurface),
        "surfaceVariant" to (s.surfaceVariant to s.onSurfaceVariant),
        "inverseSurface" to (s.inverseSurface to s.inverseOnSurface),
        // The action on a snackbar.
        "inversePrimary on inverseSurface" to (s.inverseSurface to s.inversePrimary),
        "primaryFixed" to (s.primaryFixed to s.onPrimaryFixed),
        "primaryFixedDim" to (s.primaryFixedDim to s.onPrimaryFixed),
        "primaryFixed variant" to (s.primaryFixed to s.onPrimaryFixedVariant),
        "secondaryFixed" to (s.secondaryFixed to s.onSecondaryFixed),
        "secondaryFixedDim" to (s.secondaryFixedDim to s.onSecondaryFixed),
        "secondaryFixed variant" to (s.secondaryFixed to s.onSecondaryFixedVariant),
        "tertiaryFixed" to (s.tertiaryFixed to s.onTertiaryFixed),
        "tertiaryFixedDim" to (s.tertiaryFixedDim to s.onTertiaryFixed),
        "tertiaryFixed variant" to (s.tertiaryFixed to s.onTertiaryFixedVariant),
    ) + surfaces(s).flatMap { (name, surface) ->
        listOf(
            "onSurface on $name" to (surface to s.onSurface),
            "onSurfaceVariant on $name" to (surface to s.onSurfaceVariant),
        )
    } + surfaces(s).filter { it.first !in NO_ACCENT_TEXT }.flatMap { (name, surface) ->
        // Accent text straight on the page, a card, a sheet or a dialog: links, labels, rose and amber warnings.
        // Not on the raised or dim colours, where light Ember's deep orange falls short (DESIGN.md).
        listOf(
            "primary on $name" to (surface to s.primary),
            "error on $name" to (surface to s.error),
            "tertiary on $name" to (surface to s.tertiary),
        )
    }

    private fun surfaces(s: ColorScheme) = listOf(
        "surface" to s.surface,
        "surfaceDim" to s.surfaceDim,
        "surfaceBright" to s.surfaceBright,
        "surfaceContainerLowest" to s.surfaceContainerLowest,
        "surfaceContainerLow" to s.surfaceContainerLow,
        "surfaceContainer" to s.surfaceContainer,
        "surfaceContainerHigh" to s.surfaceContainerHigh,
        "surfaceContainerHighest" to s.surfaceContainerHighest,
        "surfaceVariant" to s.surfaceVariant,
    )

    private fun assertReadable(name: String, list: List<Pair<String, Pair<Color, Color>>>) {
        val low = list.mapNotNull { (role, pair) ->
            val ratio = contrast(pair.first, pair.second)
            if (ratio >= 4.5) null else "$role is $ratio:1"
        }
        assertTrue(low.isEmpty(), "$name, below 4.5:1: $low")
    }

    @Test
    fun darkSchemeIsReadable() = assertReadable("VaultDark", pairs(VaultDark))

    @Test
    fun lightSchemeIsReadable() = assertReadable("VaultLight", pairs(VaultLight))

    @Test
    fun successReadsOnBothSchemes() {
        for ((name, scheme, accents) in listOf(
            Triple("dark", VaultDark, VaultAccentsDark),
            Triple("light", VaultLight, VaultAccentsLight),
        )) {
            assertReadable(
                "$name accents",
                listOf(
                    "okContainer" to (accents.okContainer to accents.onOkContainer),
                    "ok on surface" to (scheme.surface to accents.ok),
                    "ok on surfaceContainer" to (scheme.surfaceContainer to accents.ok),
                    "ok on surfaceContainerHigh" to (scheme.surfaceContainerHigh to accents.ok),
                ),
            )
        }
    }

    @Test
    fun darkTextReadsAcrossTheWholeGradient() {
        // The gradient button's text, in both themes. White on orange would fail.
        for (end in listOf(Brand.GradientStart, Brand.GradientEnd, Brand.Ember)) {
            assertTrue(contrast(end, Brand.OnEmber) >= 4.5, "$end")
        }
        assertTrue(contrast(Brand.Ember, Color.White) < 4.5)
    }

    @Test
    fun cameraAccentsReadOnTheCameraBars() {
        // The camera draws on black (55% over the preview at the top); its selected mode is Ember. The recording
        // pill is rose with dark text.
        assertTrue(contrast(Brand.Ember, Color.Black) >= 4.5)
        assertTrue(contrast(Brand.Signal, Color.Black) >= 4.5)
        assertTrue(contrast(Brand.Signal, Brand.OnEmber) >= 4.5)
    }

    @Test
    fun darkThemeIsTheBrandKitsEmber() {
        assertEquals(Color(0xFF0E0B0A), VaultDark.background)
        assertEquals(Color(0xFF211A17), VaultDark.surfaceContainer)
        assertEquals(Color(0xFF302622), VaultDark.surfaceContainerHighest)
        assertEquals(Color(0xFFFBF5F0), VaultDark.onSurface)
        assertEquals(Color(0xFFB9ACA3), VaultDark.onSurfaceVariant)
        assertEquals(Color(0xFFFF6A2B), VaultDark.primary)
        assertEquals(Color(0xFF1A0E07), VaultDark.onPrimary)
        assertEquals(Color(0xFFFFD166), VaultDark.tertiary)
        assertEquals(Color(0xFFFF6B8B), VaultDark.error)
        assertEquals(Color(0xFFFF6B8B), Brand.Signal)
        assertEquals(Color(0xFF7BD88F), VaultAccentsDark.ok)
        assertEquals(Color(0xFFFF5A1F) to Color(0xFFFFA53A), Brand.GradientStart to Brand.GradientEnd)
    }

    @Test
    fun lightThemeIsTheBrandKitsEmber() {
        assertEquals(Color(0xFFFBF5F0), VaultLight.background)
        assertEquals(Color(0xFFFFFFFF), VaultLight.surfaceContainer)
        assertEquals(Color(0xFFF1E8E1), VaultLight.surfaceContainerHighest)
        assertEquals(Color(0xFF1F1612), VaultLight.onSurface)
        assertEquals(Color(0xFF6E5F56), VaultLight.onSurfaceVariant)
        assertEquals(Color(0xFFC2410C), VaultLight.primary)
        assertEquals(Color(0xFFC81E4A), VaultLight.error)
        assertEquals(Color(0xFF8A5A00), VaultLight.tertiary)
    }

    @Test
    fun everyTextStyleUsesTheOneFont() {
        val font = FontFamily.Monospace
        val t = vaultTypography(font)
        val all = listOf(
            t.displayLarge, t.displayMedium, t.displaySmall, t.headlineLarge, t.headlineMedium, t.headlineSmall,
            t.titleLarge, t.titleMedium, t.titleSmall, t.bodyLarge, t.bodyMedium, t.bodySmall,
            t.labelLarge, t.labelMedium, t.labelSmall,
            t.displayLargeEmphasized, t.displayMediumEmphasized, t.displaySmallEmphasized,
            t.headlineLargeEmphasized, t.headlineMediumEmphasized, t.headlineSmallEmphasized,
            t.titleLargeEmphasized, t.titleMediumEmphasized, t.titleSmallEmphasized,
            t.bodyLargeEmphasized, t.bodyMediumEmphasized, t.bodySmallEmphasized,
            t.labelLargeEmphasized, t.labelMediumEmphasized, t.labelSmallEmphasized,
        )
        for (style in all) {
            assertEquals(font, style.fontFamily)
            // Only the four bundled weights, so the phone never fakes one.
            assertTrue(style.fontWeight in listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold), "${style.fontWeight}")
        }
    }

    @Test
    fun theScaleIsDesignMds() {
        val t = vaultTypography(FontFamily.Default)
        for (display in listOf(t.displaySmall, t.headlineLarge)) {
            assertTrue(display.fontSize.value in 30f..32f)
            assertEquals(FontWeight.Bold, display.fontWeight)
            assertTrue(display.letterSpacing.value < 0f, "tight tracking")
        }
        for (title in listOf(t.titleLarge, t.titleMedium)) assertTrue(title.fontSize.value in 17f..20f)
        for (body in listOf(t.bodyLarge, t.bodyMedium)) assertTrue(body.fontSize.value in 14.5f..15f)
        assertEquals(12f, t.labelSmall.fontSize.value)
        assertTrue(t.labelSmall.letterSpacing.value > 0f, "the capitals label is tracked out")
        for (counting in listOf(t.displayLarge, t.labelLarge, t.labelMedium)) assertEquals("tnum", counting.fontFeatureSettings)
        assertEquals("tnum", t.bodyMedium.tabular().fontFeatureSettings)
    }

    @Test
    fun theRiseStaggersFortyMillisecondsAndStopsAtEight() {
        assertEquals(listOf(0L, 40L, 80L, 120L), (0..3).map(RiseIn::delayMs))
        assertEquals(280L, RiseIn.delayMs(7))
        assertEquals(280L, RiseIn.delayMs(8))
        assertEquals(280L, RiseIn.delayMs(500))
        assertEquals(0L, RiseIn.delayMs(-1))
        assertEquals(12f, RiseIn.Distance.value)
    }
}

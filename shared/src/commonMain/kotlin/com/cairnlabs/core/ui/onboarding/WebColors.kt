package com.cairnlabs.core.ui.onboarding

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** The website's colours (`src/styles/tokens.css`; the ones without a hex there are its oklch values converted). */
internal object WebColors {
    val night = Color(0xFF0E0B0A)
    val night2 = Color(0xFF211A17)
    val night3 = Color(0xFF302622)
    val nightRule = Color(0xFF3D332E)
    val cream = Color(0xFFFBF5F0)
    val cream2 = Color(0xFFF1E8E1)
    val creamRule = Color(0xFFD5C8BE)
    val umber = Color(0xFF1F1612)
    val umber2 = Color(0xFF6E5F56)
    val sand = Color(0xFFB9ACA3)
    val ember = Color(0xFFFF6A2B)
    val emberFrom = Color(0xFFFF5A1F)
    val emberTo = Color(0xFFFFA53A)
    val emberDeep = Color(0xFFC2410C)
    val emberRule = Color(0xFFB3491B)
    val onEmber = Color(0xFF1A0E07)
    val onEmber2 = Color(0xFF371809)
    val amber = Color(0xFFFFD166)
    val signalDeep = Color(0xFFC81E4A)
    val eyeLight = Color(0xFFFFE08A)
    val eyeDark = Color(0xFFFFB13B)
    val badge = Color(0xFF080605)
    val badgeInk = Color(0xFFFDF9F7)
    val hoodie = Color(0xFF3B2A22)
    val hood = Color(0xFF2A1D17)
    val skin = Color(0xFFF1C6A4)
    val mouth = Color(0xFF7A3E3E)
    val dusk = Color(0xFF36456B)
    val glow = Color(0xFFE6A272)
    val desk = Color(0xFF8A5A3C)
    val rim = Color(0xFFFFBE8D)
}

/**
 * The scene colours that carry the accent, or sit straight on the page: the website's by default. Android's Ember look
 * provides its own (its accent, the colour on it, its text colours), so the drawings keep their shapes and timing.
 */
internal data class ScenePalette(
    val accent: Color,
    val accentFrom: Color,
    val accentTo: Color,
    /** What is drawn on the accent: a tick, a shield, a lock. */
    val onAccent: Color,
    /** Words and lines drawn straight on the page (the backup's captions and dashed ways). */
    val onGround: Color,
    /** Quiet line drawings on the page (the vault's photo and cloud marks). */
    val quietOnGround: Color,
)

internal val WEB_SCENE = ScenePalette(WebColors.ember, WebColors.emberFrom, WebColors.emberTo, WebColors.onEmber, WebColors.onEmber, WebColors.umber2)

/** The palette the scenes draw with; the website's unless the screen provides another. */
internal val LocalScenePalette = staticCompositionLocalOf { WEB_SCENE }

/** What a welcome page stands on, and the words' colours on it. */
internal data class Ground(val paper: Color, val ink: Color, val ink2: Color)

internal val EMBER_GROUND = Ground(WebColors.ember, WebColors.onEmber, WebColors.onEmber2)
internal val CREAM_GROUND = Ground(WebColors.cream, WebColors.umber, WebColors.umber2)

/** The ground at the pager's [position] (`currentPage + offsetFraction`): neighbours blend as the finger moves. */
internal fun groundAt(grounds: List<Ground>, position: Float): Ground {
    val p = position.coerceIn(0f, grounds.lastIndex.toFloat())
    val i = p.toInt().coerceAtMost(grounds.lastIndex - 1).coerceAtLeast(0)
    val f = p - i
    val a = grounds[i]
    val b = grounds[(i + 1).coerceAtMost(grounds.lastIndex)]
    return Ground(lerp(a.paper, b.paper, f), lerp(a.ink, b.ink, f), lerp(a.ink2, b.ink2, f))
}

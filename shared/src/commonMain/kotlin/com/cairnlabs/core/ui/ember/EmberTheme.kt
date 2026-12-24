package com.cairnlabs.core.ui.ember

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The Ember design system's tokens (the ember-ui skill, references/tokens.md), Android only.
 *
 * Everything here is reached through [emberUi]: it is true only inside `VaultTheme(ember = true)`,
 * which only the Android host asks for (`AppHost.emberUi`). Every other platform, and every test,
 * keeps the original Cairn look, because each Ember branch in the UI reads
 * `if (emberUi()) { Ember } else { the old code, unchanged }`.
 */

/** True while the Ember redesign draws the screen (Android only). */
val LocalEmberUi = staticCompositionLocalOf { false }

/** True while the calmer Ember motion is chosen: 150 ms fades in place of slides and transforms. */
val LocalEmberReduced = staticCompositionLocalOf { false }

/** Whether the Ember redesign is on for this screen. */
@Composable
fun emberUi(): Boolean = LocalEmberUi.current

/** Whether the calmer Ember motion is on (Settings > Appearance > Reduce motion). */
@Composable
fun emberReduced(): Boolean = LocalEmberReduced.current

/** The Light / Dark / System choice in Settings > Appearance. Stored by the Android host. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** What Settings needs to show and change the appearance; provided at the app's root. */
@Immutable
class AppearanceChoice(
    val mode: ThemeMode,
    val reduceMotion: Boolean,
    val setMode: (ThemeMode) -> Unit,
    val setReduceMotion: (Boolean) -> Unit,
)

/** Null outside the Ember app (iOS, tests): Settings then shows no Appearance section. */
val LocalAppearance = staticCompositionLocalOf<AppearanceChoice?> { null }

/** A content-type tint: circle fill + icon color. */
@Immutable
data class EmberTint(val container: Color, val content: Color)

@Immutable
data class EmberTintSet(
    val coral: EmberTint,
    val violet: EmberTint,
    val green: EmberTint,
    val amber: EmberTint,
    val blue: EmberTint,
    val code: EmberTint,
)

@Immutable
data class EmberColors(
    val isDark: Boolean,
    // neutrals
    val bg: Color,
    val bgSheet: Color,
    val surface1: Color,
    val surface2: Color,
    val surface3: Color,
    val surface4: Color,
    val placeholder: Color,
    val hairline: Color,
    val outline: Color,
    val handle: Color,
    // floating chrome
    val chrome: Color,          // nav track, detached circle
    val chromeRaised: Color,    // icon buttons, header cluster, speed-dial chips, dial close button
    val indicator: Color,       // selected nav pill
    val indicatorEdge: Color,
    val chromeShadow: Boolean,  // light theme uses a soft shadow instead of relying on the hairline
    // text
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textLabel: Color,
    val textDisabled: Color,
    // primary action = inverse of the canvas
    val inverse: Color,
    val onInverse: Color,
    val inverseDisabled: Color,
    // accent
    val coral: Color,
    val unread: Color,
    val coralText: Color,
    val coralChip: Color,
    val coralLine: Color,
    val emberTop: Color,
    val emberBottom: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    // status (text only)
    val success: Color,
    val attention: Color,
    val warning: Color,
    val danger: Color,
    /** A picked choice and a text link: coral text, not blue (P36.3). */
    val link: Color,
    val focus: Color,
    // toggles
    val toggleOnTrack: Color,
    val toggleOnThumb: Color,
    val toggleOffTrack: Color,
    val toggleOffThumb: Color,
    val toggleOffEdge: Color,
    // scrims
    val scrimDial: Color,
    val scrimSheet: Color,
    val scrimDialog: Color,
    val drawerDim: Float,
    // timeline zones
    val night: Color,
    val day: Color,
    val dayPill: Color,
    val tints: EmberTintSet,
    /** Text and icons on [coral]: Cairn's dark ink on its orange in dark (white on orange fails contrast). */
    val onCoral: Color = Color.White,
) {
    val emberGradient: Brush get() = Brush.verticalGradient(listOf(emberTop, emberBottom))
}

/*
 * Cairn's Ember (Android): the ember-ui skill's structure and steps, with Cairn's own colours worked in quietly
 * (adapting.md, "derive"): the one accent is Cairn's orange instead of the reference coral, the neutrals carry a
 * trace of Cairn's warm night (hue ~20°, very low saturation) instead of pure grey, and status colours are Cairn's
 * own (Ok green, Amber, Signal rose). Every text and interactive colour keeps the skill's contrast (4.5:1 for text,
 * 3:1 for edges) on its background.
 */
val EmberDarkColors = EmberColors(
    isDark = true,
    bg = Color(0xFF0E0B0A), bgSheet = Color(0xFF110D0C),
    surface1 = Color(0xFF1E1815), surface2 = Color(0xFF221D1B), surface3 = Color(0xFF302926), surface4 = Color(0xFF39312D),
    placeholder = Color(0xFF221D1B), hairline = Color(0x14FFF3EA), outline = Color(0xFF302926), handle = Color(0xFF5E5550),
    chrome = Color(0xFF1E1815), chromeRaised = Color(0xFF302926), indicator = Color(0xFF3A2F29), indicatorEdge = Color(0x1AFFF3EA), chromeShadow = false,
    textPrimary = Color(0xFFFBF5F0), textSecondary = Color(0xFFD3C9C2), textTertiary = Color(0xFF958981), textLabel = Color(0xFFD3C9C2), textDisabled = Color(0xFF5A514C),
    inverse = Color(0xFFFBF5F0), onInverse = Color(0xFF120D0B), inverseDisabled = Color(0xFF302926),
    coral = Color(0xFFFF6A2B), unread = Color(0xFFF0622A), coralText = Color(0xFFFF8A57), coralChip = Color(0x24FF8A57), coralLine = Color(0xFFE2602A),
    emberTop = Color(0xFF2E140A), emberBottom = Color(0xFF1C0D07), userBubble = Color(0xFF5A2410), onUserBubble = Color(0xFFFBF5F0),
    success = Color(0xFF7BD88F), attention = Color(0xFFFF8A57), warning = Color(0xFFFFD166), danger = Color(0xFFFF6B8B), link = Color(0xFFFF8A57), focus = Color(0xFFD3C9C2),
    toggleOnTrack = Color(0xFFFBF5F0), toggleOnThumb = Color(0xFF171312), toggleOffTrack = Color(0xFF302926), toggleOffThumb = Color(0xFF958981), toggleOffEdge = Color(0xFF6E6560),
    scrimDial = Color(0x9E000000), scrimSheet = Color(0x9E000000), scrimDialog = Color(0x9E000000), drawerDim = 0.35f,
    night = Color(0xFF1C2633), day = Color(0xFF3A2A0E), dayPill = Color(0xFF4A3815),
    tints = EmberTintSet(
        coral = EmberTint(Color(0xFF3A1508), Color(0xFFFF8A57)),
        violet = EmberTint(Color(0xFF1E1840), Color(0xFFA59BEE)),
        green = EmberTint(Color(0xFF0F2A18), Color(0xFF7BD88F)),
        amber = EmberTint(Color(0xFF33260A), Color(0xFFFFD166)),
        blue = EmberTint(Color(0xFF0C1F36), Color(0xFF6FAEF5)),
        code = EmberTint(Color(0xFF0C1F38), Color(0xFF7EA6E2)),
    ),
    onCoral = Color(0xFF1A0E07),
)

val EmberLightColors = EmberColors(
    isDark = false,
    bg = Color(0xFFFAF7F4), bgSheet = Color(0xFFF8F4F0),
    surface1 = Color.White, surface2 = Color.White, surface3 = Color(0xFFF1EBE6), surface4 = Color(0xFFE6DFD9),
    placeholder = Color(0xFFF1EBE6), hairline = Color(0x0F1F1612), outline = Color(0xFFE0D6CF), handle = Color(0xFF7A6E66),
    chrome = Color(0xFFFDFBF9), chromeRaised = Color.White, indicator = Color(0xFFEAE2DC), indicatorEdge = Color(0x2E1F1612), chromeShadow = true,
    textPrimary = Color(0xFF1F1612), textSecondary = Color(0xFF4F4540), textTertiary = Color(0xFF6E5F56), textLabel = Color(0xFF4A403B), textDisabled = Color(0xFFA2968E),
    inverse = Color(0xFF1F1612), onInverse = Color.White, inverseDisabled = Color(0xFFE2D9D2),
    coral = Color(0xFFC2410C), unread = Color(0xFFC2410C), coralText = Color(0xFF9A3412), coralChip = Color(0xFFFFE2D4), coralLine = Color(0xFFC2410C),
    emberTop = Color(0xFFFCEBE1), emberBottom = Color(0xFFF9DCCD), userBubble = Color(0xFFFFE2D4), onUserBubble = Color(0xFF1F1612),
    success = Color(0xFF2B7F2B), attention = Color(0xFFB4441A), warning = Color(0xFF8A5A00), danger = Color(0xFFC81E4A), link = Color(0xFF9A3412), focus = Color(0xFF4F4540),
    toggleOnTrack = Color(0xFF3A302B), toggleOnThumb = Color.White, toggleOffTrack = Color(0xFFEAE2DC), toggleOffThumb = Color.White, toggleOffEdge = Color(0xFF8C8079),
    scrimDial = Color(0xE0FAF7F4), scrimSheet = Color(0x52000000), scrimDialog = Color(0x73000000), drawerDim = 0.20f,
    night = Color(0xFFBAC8D6), day = Color(0xFFF8E0B6), dayPill = Color(0xFFE0CCA4),
    tints = EmberTintSet(
        coral = EmberTint(Color(0xFFFFE2D4), Color(0xFF9A3412)),
        violet = EmberTint(Color(0xFFE3DEFF), Color(0xFF4A3AA0)),
        green = EmberTint(Color(0xFFD4F1DB), Color(0xFF1E6B33)),
        amber = EmberTint(Color(0xFFFFF0C9), Color(0xFF7A4C00)),
        blue = EmberTint(Color(0xFFD6E6FA), Color(0xFF1F5196)),
        code = EmberTint(Color(0xFFD7E6FA), Color(0xFF1C417F)),
    ),
    onCoral = Color.White,
)

val LocalEmberColors = staticCompositionLocalOf { EmberDarkColors }


/** The Ember tokens of the current theme. */
object Ember {
    val colors: EmberColors
        @Composable get() = LocalEmberColors.current
    val type: EmberType
        @Composable get() = LocalEmberType.current
}

// Typography -------------------------------------------------------------

/**
 * Ember's type roles (tokens.md "Type", with P36.3's weights). [font] is the app's bundled Inter, for everything:
 * headlines and page titles are 800 with tight tracking, small headings 700.
 */
@Immutable
data class EmberType(
    val font: FontFamily = FontFamily.Default,
    val headline: TextStyle = TextStyle(fontFamily = font, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp),
    val pageTitle: TextStyle = TextStyle(fontFamily = font, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp),
    val screenTitle: TextStyle = TextStyle(fontFamily = font, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    val sectionTitle: TextStyle = TextStyle(fontFamily = font, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
    val count: TextStyle = TextStyle(fontFamily = font, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    val listTitle: TextStyle = TextStyle(fontFamily = font, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    val rowTitle: TextStyle = TextStyle(fontFamily = font, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
    val body: TextStyle = TextStyle(fontFamily = font, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
    val meta: TextStyle = TextStyle(fontFamily = font, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal),
    val help: TextStyle = TextStyle(fontFamily = font, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    val sectionLabel: TextStyle = TextStyle(fontFamily = font, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    val label: TextStyle = TextStyle(fontFamily = font, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    val caption: TextStyle = TextStyle(fontFamily = font, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.1.sp),
    val mono: TextStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
)

val LocalEmberType = staticCompositionLocalOf { EmberType() }

private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Every Material role mapped to an Ember role, so screens that ask Material for a style
 * (titleLarge, bodyMedium...) get Ember's sizes and weights without changing a line.
 * Numbers that change (timers, counters, sizes) keep tabular digits, as in the old type.
 */
fun emberTypography(t: EmberType): Typography {
    val base = Typography()
    fun TextStyle.set(size: Float, line: Float, weight: FontWeight, tracking: Float = 0f) =
        copy(fontFamily = t.font, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.sp)

    val displayLarge = base.displayLarge.set(57f, 64f, FontWeight.Medium, -0.5f).tnum()
    val displayMedium = base.displayMedium.set(40f, 46f, FontWeight.Medium, -0.4f).tnum()
    // Material's large flexible app bar sets its title in displaySmall: Ember's page title, 28/600 (tokens.md).
    val displaySmall = t.pageTitle
    val headlineLarge = t.pageTitle.copy(fontSize = 30.sp, lineHeight = 36.sp)
    val headlineMedium = t.pageTitle
    val headlineSmall = base.headlineSmall.set(22f, 28f, FontWeight.ExtraBold, -0.3f)
    val titleLarge = t.screenTitle
    val titleMedium = t.listTitle
    val titleSmall = base.titleSmall.set(15f, 20f, FontWeight.Medium)
    val bodyLarge = t.body
    val bodyMedium = t.meta
    val bodySmall = t.help
    val labelLarge = t.label.tnum()
    val labelMedium = base.labelMedium.set(13f, 17f, FontWeight.Medium).tnum()
    val labelSmall = base.labelSmall.set(12f, 16f, FontWeight.Medium, 0.4f).tnum()
    // One step heavier, and never lighter than the role already is (800 headlines stay 800).
    fun TextStyle.emphasized() = copy(
        fontWeight = when (val w = fontWeight ?: FontWeight.Normal) {
            FontWeight.Normal -> FontWeight.Medium
            else -> if (w.weight < FontWeight.SemiBold.weight) FontWeight.SemiBold else w
        },
    )
    return base.copy(
        displayLarge = displayLarge, displayMedium = displayMedium, displaySmall = displaySmall,
        headlineLarge = headlineLarge, headlineMedium = headlineMedium, headlineSmall = headlineSmall,
        titleLarge = titleLarge, titleMedium = titleMedium, titleSmall = titleSmall,
        bodyLarge = bodyLarge, bodyMedium = bodyMedium, bodySmall = bodySmall,
        labelLarge = labelLarge, labelMedium = labelMedium, labelSmall = labelSmall,
        displayLargeEmphasized = displayLarge.emphasized(),
        displayMediumEmphasized = displayMedium.emphasized(),
        displaySmallEmphasized = displaySmall.emphasized(),
        headlineLargeEmphasized = headlineLarge.emphasized(),
        headlineMediumEmphasized = headlineMedium.emphasized(),
        headlineSmallEmphasized = headlineSmall.emphasized(),
        titleLargeEmphasized = titleLarge.emphasized(),
        titleMediumEmphasized = titleMedium.emphasized(),
        titleSmallEmphasized = titleSmall.emphasized(),
        bodyLargeEmphasized = bodyLarge.emphasized(),
        bodyMediumEmphasized = bodyMedium.emphasized(),
        bodySmallEmphasized = bodySmall.emphasized(),
        labelLargeEmphasized = labelLarge.emphasized(),
        labelMediumEmphasized = labelMedium.emphasized(),
        labelSmallEmphasized = labelSmall.emphasized(),
    )
}

// Space and shapes -------------------------------------------------------

/** Spacing scale and keylines. Every gap is one of these (principles.md 1-2). */
object EmberSpace {
    val s0 = 2.dp
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s5 = 20.dp
    val s6 = 24.dp
    val s8 = 32.dp
    val s12 = 48.dp
    val margin = 16.dp
    val inner = 32.dp
    val content = 72.dp
    val maxContentWidth = 600.dp
    val minTouch = 48.dp
}

object EmberShapes {
    val Xl = RoundedCornerShape(28.dp)
    val Lg = RoundedCornerShape(24.dp)
    val Md = RoundedCornerShape(16.dp)
    val Sm = RoundedCornerShape(12.dp)
    val Xs = RoundedCornerShape(8.dp)
    val SheetTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

/** Material's shape roles in Ember sizes. */
val EmberM3Shapes = Shapes(
    extraSmall = EmberShapes.Xs,
    small = EmberShapes.Sm,
    medium = EmberShapes.Md,
    large = EmberShapes.Lg,
    extraLarge = EmberShapes.Xl,
    largeIncreased = EmberShapes.Lg,
    extraLargeIncreased = RoundedCornerShape(32.dp),
)

// Material mapping -------------------------------------------------------

/** Material's colour roles from Ember's tokens (tokens.md "Mapping onto Material 3"). */
fun EmberColors.toScheme(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = coral, onPrimary = onCoral,
        primaryContainer = emberTop, onPrimaryContainer = coralText,
        inversePrimary = coralText,
        secondary = surface3, onSecondary = textPrimary,
        secondaryContainer = surface3, onSecondaryContainer = textPrimary,
        // Material's third role is the warning, as in the old look (VaultTheme): never blue.
        tertiary = warning, onTertiary = onInverse,
        tertiaryContainer = tints.amber.container, onTertiaryContainer = tints.amber.content,
        background = bg, onBackground = textPrimary,
        surface = bg, onSurface = textPrimary,
        surfaceVariant = surface3, onSurfaceVariant = textSecondary,
        surfaceTint = Color.Transparent,
        surfaceBright = surface2, surfaceDim = bg,
        surfaceContainerLowest = bg, surfaceContainerLow = surface1,
        surfaceContainer = surface2, surfaceContainerHigh = surface3, surfaceContainerHighest = surface4,
        inverseSurface = inverse, inverseOnSurface = onInverse,
        outline = outline, outlineVariant = hairline,
        error = danger, onError = onInverse,
        errorContainer = if (isDark) Color(0xFF3A1318) else Color(0xFFFADBDE),
        onErrorContainer = if (isDark) Color(0xFFFFD9DC) else Color(0xFF5C0B14),
        scrim = Color.Black,
    )
}

/** The scrim behind sheets, dialogs and a growing container, from the current theme. */
@Composable
fun emberScrim(): Color = Ember.colors.scrimSheet

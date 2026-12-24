package com.cairnlabs.core.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.ui.VaultMotion
import com.cairnlabs.core.ui.ember.emberThemeFade
import com.cairnlabs.core.ui.ember.toScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Cairn's brand colours (the Ember look, `docs/design/prototype/Brand.dc.html`).
 * Ember is the one accent; Signal (rose) marks recording and anything that can't be
 * undone, so it never looks like the orange action. These are the fixed values; screens
 * take theme colours from [MaterialTheme] unless they draw their own dark chrome
 * (camera, scan).
 */
object Brand {
    /** The dark theme's page, the launch screen and the camera's dark text. */
    val Night = Color(0xFF0E0B0A)

    /** Cards, sheets and list groups on [Night]. */
    val Surface = Color(0xFF211A17)

    /** Raised items, chips and inputs on [Night]. */
    val Surface2 = Color(0xFF302622)

    val Text = Color(0xFFFBF5F0)
    val Muted = Color(0xFFB9ACA3)
    val Ember = Color(0xFFFF6A2B)

    /** Text and icons on Ember and on the gradient: white on orange fails contrast. */
    val OnEmber = Color(0xFF1A0E07)

    val GradientStart = Color(0xFFFF5A1F)
    val GradientEnd = Color(0xFFFFA53A)

    /** Warnings that can wait, and the cat's eyes. */
    val Amber = Color(0xFFFFD166)

    /** Rose: delete, errors and recording. */
    val Signal = Color(0xFFFF6B8B)

    /** Success, only after something really succeeded. */
    val Ok = Color(0xFF7BD88F)

    /** The cat's fur: the logo and the character only. */
    val Cat = Color(0xFF120D0B)

    /** The Ember gradient, top left to bottom right: the one main action of a screen (DESIGN.md principle 2). */
    val Gradient: Brush = Brush.linearGradient(listOf(GradientStart, GradientEnd))
}

/** Dark Ember (brand kit §2): surfaces step up by lightness, with no shadows. */
val VaultDark = darkColorScheme(
    primary = Brand.Ember,
    onPrimary = Brand.OnEmber,
    primaryContainer = Color(0xFF5A2410),
    onPrimaryContainer = Color(0xFFFFDBCB),
    inversePrimary = Color(0xFFC2410C),
    secondary = Color(0xFFDCC8BC),
    onSecondary = Color(0xFF2E211B),
    secondaryContainer = Color(0xFF45332B),
    onSecondaryContainer = Brand.Text,
    tertiary = Brand.Amber,
    onTertiary = Color(0xFF2B1D00),
    tertiaryContainer = Color(0xFF4A3708),
    onTertiaryContainer = Color(0xFFFFE7AD),
    background = Brand.Night,
    onBackground = Brand.Text,
    surface = Brand.Night,
    onSurface = Brand.Text,
    surfaceVariant = Brand.Surface2,
    onSurfaceVariant = Brand.Muted,
    surfaceTint = Brand.Ember,
    surfaceDim = Brand.Night,
    surfaceBright = Color(0xFF3A2F2A),
    surfaceContainerLowest = Color(0xFF080605),
    surfaceContainerLow = Color(0xFF1B1614),
    surfaceContainer = Brand.Surface,
    surfaceContainerHigh = Color(0xFF29201C),
    surfaceContainerHighest = Brand.Surface2,
    inverseSurface = Brand.Text,
    inverseOnSurface = Brand.Surface,
    error = Brand.Signal,
    onError = Color(0xFF2B0610),
    errorContainer = Color(0xFF5C1A2A),
    onErrorContainer = Color(0xFFFFD9E0),
    outline = Color(0xFF8B7C73),
    outlineVariant = Color(0xFF3D322D),
    scrim = Color(0xFF000000),
    primaryFixed = Color(0xFFFFDBCB),
    primaryFixedDim = Color(0xFFFFB59A),
    onPrimaryFixed = Color(0xFF370E00),
    onPrimaryFixedVariant = Color(0xFF7C2C06),
    secondaryFixed = Color(0xFFF8DDD0),
    secondaryFixedDim = Color(0xFFDCC8BC),
    onSecondaryFixed = Color(0xFF26180F),
    onSecondaryFixedVariant = Color(0xFF544138),
    tertiaryFixed = Color(0xFFFFE7AD),
    tertiaryFixedDim = Brand.Amber,
    onTertiaryFixed = Color(0xFF261900),
    onTertiaryFixedVariant = Color(0xFF5C4200),
)

/**
 * Light Ember (brand kit §2b): the same family on warm paper. Orange text and icons use a
 * deeper orange to pass contrast; it is not for text on the raised colour (surfaceContainerHighest,
 * surfaceVariant) or on surfaceDim.
 */
val VaultLight = lightColorScheme(
    primary = Color(0xFFC2410C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBCB),
    onPrimaryContainer = Color(0xFF370E00),
    inversePrimary = Color(0xFFFF8A57),
    secondary = Color(0xFF6E5F56),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF8DDD0),
    onSecondaryContainer = Color(0xFF1F1612),
    tertiary = Color(0xFF8A5A00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFF4D6),
    onTertiaryContainer = Color(0xFF8A5A00),
    background = Color(0xFFFBF5F0),
    onBackground = Color(0xFF1F1612),
    surface = Color(0xFFFBF5F0),
    onSurface = Color(0xFF1F1612),
    surfaceVariant = Color(0xFFF1E8E1),
    onSurfaceVariant = Color(0xFF6E5F56),
    surfaceTint = Color(0xFFC2410C),
    surfaceDim = Color(0xFFEADFD6),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF7EFEA),
    surfaceContainerHighest = Color(0xFFF1E8E1),
    inverseSurface = Color(0xFF302622),
    inverseOnSurface = Color(0xFFFBF5F0),
    error = Color(0xFFC81E4A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFD9E0),
    onErrorContainer = Color(0xFF7A0A2A),
    outline = Color(0xFF8A7A70),
    outlineVariant = Color(0xFFE0D2C9),
    scrim = Color(0xFF000000),
    primaryFixed = Color(0xFFFFDBCB),
    primaryFixedDim = Color(0xFFFFB59A),
    onPrimaryFixed = Color(0xFF370E00),
    onPrimaryFixedVariant = Color(0xFF7C2C06),
    secondaryFixed = Color(0xFFF8DDD0),
    secondaryFixedDim = Color(0xFFDCC8BC),
    onSecondaryFixed = Color(0xFF26180F),
    onSecondaryFixedVariant = Color(0xFF544138),
    tertiaryFixed = Color(0xFFFFE7AD),
    tertiaryFixedDim = Brand.Amber,
    onTertiaryFixed = Color(0xFF261900),
    onTertiaryFixedVariant = Color(0xFF5C4200),
)

/**
 * The colour Material has no role for: success. Warnings use `tertiary` (amber) and
 * "can't undo" uses `error` (rose).
 */
@Immutable
data class VaultAccents(val ok: Color, val okContainer: Color, val onOkContainer: Color)

val VaultAccentsDark = VaultAccents(ok = Brand.Ok, okContainer = Color(0xFF16381F), onOkContainer = Color(0xFFBFF0CA))

val VaultAccentsLight = VaultAccents(ok = Color(0xFF1C7038), okContainer = Color(0xFFDDF3E2), onOkContainer = Color(0xFF14522A))

val LocalVaultAccents = staticCompositionLocalOf { VaultAccentsDark }

/** Digits of one width, so counters, timers and sizes don't jiggle as they change. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Inter for everything (P21.1). Display and headline are bold with tight tracking,
 * titles 15–20, body 13–15. `labelSmall` is the section label: write it in capitals.
 * Display and label styles, where timers and counters live, have [tabular] digits;
 * use `tabular()` on another style that shows a changing number or a size.
 */
fun vaultTypography(font: FontFamily): Typography {
    val base = Typography()
    fun TextStyle.inter(size: Float, line: Float, weight: FontWeight, trackingEm: Float = 0f) =
        copy(fontFamily = font, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = (size * trackingEm).sp)

    val displayLarge = base.displayLarge.inter(57f, 64f, FontWeight.Bold, -0.025f).tabular()
    val displayMedium = base.displayMedium.inter(40f, 44f, FontWeight.Bold, -0.025f).tabular()
    val displaySmall = base.displaySmall.inter(32f, 36f, FontWeight.Bold, -0.025f).tabular()
    val headlineLarge = base.headlineLarge.inter(30f, 35f, FontWeight.Bold, -0.025f)
    val headlineMedium = base.headlineMedium.inter(28f, 32f, FontWeight.Bold, -0.022f)
    val headlineSmall = base.headlineSmall.inter(22f, 27f, FontWeight.Bold, -0.015f)
    val titleLarge = base.titleLarge.inter(20f, 26f, FontWeight.Bold, -0.012f)
    val titleMedium = base.titleMedium.inter(17f, 23f, FontWeight.SemiBold)
    val titleSmall = base.titleSmall.inter(15f, 20f, FontWeight.SemiBold)
    val bodyLarge = base.bodyLarge.inter(15f, 22f, FontWeight.Normal)
    val bodyMedium = base.bodyMedium.inter(14.5f, 21f, FontWeight.Normal)
    val bodySmall = base.bodySmall.inter(13f, 19f, FontWeight.Normal)
    val labelLarge = base.labelLarge.inter(15f, 20f, FontWeight.SemiBold).tabular()
    val labelMedium = base.labelMedium.inter(12.5f, 16f, FontWeight.SemiBold, 0.01f).tabular()
    val labelSmall = base.labelSmall.inter(12f, 16f, FontWeight.SemiBold, 0.07f).tabular()

    // The expressive components ask for these; the same sizes, one step heavier where there is one.
    fun TextStyle.emphasized() = copy(
        fontWeight = if (fontWeight == FontWeight.Normal) FontWeight.Medium else FontWeight.Bold,
    )
    return base.copy(
        displayLarge = displayLarge,
        displayMedium = displayMedium,
        displaySmall = displaySmall,
        headlineLarge = headlineLarge,
        headlineMedium = headlineMedium,
        headlineSmall = headlineSmall,
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        titleSmall = titleSmall,
        bodyLarge = bodyLarge,
        bodyMedium = bodyMedium,
        bodySmall = bodySmall,
        labelLarge = labelLarge,
        labelMedium = labelMedium,
        labelSmall = labelSmall,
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

/**
 * Rows and chips 12, cards 20–24, sheets 28 at the top; buttons are pills. Photo tiles are 4,
 * 18 when selected (set where the grid draws them).
 */
val VaultShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
    largeIncreased = RoundedCornerShape(24.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
)

/**
 * Whether endless motion may run, from the system's animation scale: it is zero
 * when "Remove animations" is on.
 */
internal fun motionAllowed(durationScale: Float?): Boolean = durationScale == null || durationScale > 0f

/**
 * [motionAllowed] for the running screen; it changes if the setting does.
 * **Every endless animation reads this** (blink, tail, bob, float, the recording
 * dot, spinners and the wave of a progress bar), and so do the arrivals, which
 * then show at once (`MotionAccessSourceTest`).
 */
@Composable
internal fun animationsOn(): Boolean {
    val scope = rememberCoroutineScope()
    return motionAllowed(scope.coroutineContext[MotionDurationScale]?.scaleFactor)
}

/** From this system text size on, a layout makes room: a row's value moves under its title, two columns become one. */
const val LARGE_TEXT = 1.3f

fun isLargeText(fontScale: Float): Boolean = fontScale >= LARGE_TEXT

/** [isLargeText] for the running screen. */
@Composable
fun largeText(): Boolean = isLargeText(LocalDensity.current.fontScale)

/** The most the tab bar's words grow: five of them share the screen's width, and past this they break mid-word. */
const val TAB_FONT_SCALE = 1.3f

/** The most the words under a bar's icons grow (the selection bar has four, the viewer's five). */
const val BAR_FONT_SCALE = 1.15f

fun cappedFontScale(fontScale: Float, most: Float): Float = fontScale.coerceAtMost(most)

/**
 * Text inside [content] grows with the system's text size only up to [most]. **Only for a bar of fixed width** whose
 * every word is also an icon (and read in full by a screen reader). Everything else follows the setting all the way.
 */
@Composable
fun CappedText(most: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, cappedFontScale(density.fontScale, most)), content = content)
}

/** [Modifier.pressScale]'s size while a finger is down. */
const val PRESSED_SCALE = 0.96f

/** A photo tile's or an album cover's [Modifier.pressScale]: smaller, since the picture is large (P22 B2). */
const val TILE_PRESSED_SCALE = 0.98f

/** How long a finger must stay on a tile before it shrinks, so a quick tap or the start of a scroll shows nothing. */
const val TILE_PRESS_DELAY_MS = 80L

/**
 * Shrinks a little while pressed and springs back (P21.1). It only watches the touch, so
 * it goes on anything that already handles its own click.
 *
 * With [delayMs], the press shows only if after that long the finger is still down and no
 * scroll has taken the touch (P22 B2: things in a scrolling list).
 */
@Composable
fun Modifier.pressScale(enabled: Boolean = true, delayMs: Long = 0, pressed: Float = PRESSED_SCALE): Modifier {
    var down by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (down && enabled) pressed else 1f,
        VaultMotion.snappy(),
        label = "press",
    )
    // The touch is watched outside the layer, so shrinking never moves its edge from under the finger.
    return pointerInput(delayMs) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (delayMs > 0) {
                // Not null: the touch ended, or was taken, before the wait did.
                val ended = withTimeoutOrNull(delayMs) {
                    waitForUpOrCancellation(PointerEventPass.Initial)
                    Unit
                }
                if (ended != null) return@awaitEachGesture
            }
            down = true
            try {
                // Ends on release, or when a scroll takes the touch over.
                waitForUpOrCancellation(PointerEventPass.Initial)
            } finally {
                down = false
            }
        }
    }.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** The timing of [Modifier.riseIn]. */
object RiseIn {
    const val STEP_MS = 40L

    /** The stagger stops growing here, so a long list never keeps its end waiting. */
    const val MAX_ITEMS = 8

    val Distance = 12.dp

    fun delayMs(index: Int): Long = index.coerceIn(0, MAX_ITEMS - 1) * STEP_MS
}

/**
 * Rises 12 dp and fades in the first time it is shown, 40 ms after the item before it
 * ([index]), with no further stagger past the eighth. Leaving is never animated. With
 * "Remove animations" on it is simply there, with no wait.
 *
 * **Not for secret screens** (DESIGN.md principles 3 and 4): never on a PIN or pattern pad,
 * the recovery words, the photo grid, the viewer or the camera. Those show in one frame.
 */
@Composable
fun Modifier.riseIn(index: Int): Modifier {
    val moving = animationsOn() && !com.cairnlabs.core.ui.LocalInSlidingPage.current
    val progress = remember { Animatable(if (moving) 0f else 1f) }
    val fade = remember { Animatable(if (moving) 0f else 1f) }
    // Ember (Android): a list item's arrival, 300 ms `ease` (motion.md 10).
    val spec = if (com.cairnlabs.core.ui.ember.EmberMotion.active) com.cairnlabs.core.ui.ember.EmberMotion.ease<Float>(300, reduced = com.cairnlabs.core.ui.ember.EmberMotion.reduced) else VaultMotion.hero<Float>()
    val fadeSpec = VaultMotion.fadeIn<Float>()
    LaunchedEffect(Unit) {
        if (progress.value == 1f) return@LaunchedEffect
        // Ember (Android): the skill's 30 ms stagger and 8 dp arrival (motion.md 1, 10); else the old 40 ms and 12 dp.
        delay(if (com.cairnlabs.core.ui.ember.EmberMotion.active) index.coerceIn(0, RiseIn.MAX_ITEMS - 1) * com.cairnlabs.core.ui.ember.EmberMotion.StaggerMs.toLong() else RiseIn.delayMs(index))
        launch { fade.animateTo(1f, fadeSpec) }
        progress.animateTo(1f, spec)
    }
    val distance = if (com.cairnlabs.core.ui.ember.EmberMotion.active) 8.dp else RiseIn.Distance
    return graphicsLayer {
        val p = progress.value
        alpha = fade.value.coerceIn(0f, 1f)
        translationY = (1f - p) * distance.toPx()
    }
}

/**
 * The viewer's and the photo editor's bars sit on black in both themes, so they
 * take the dark scheme. Dialogs and sheets opened from them stay outside it and
 * follow the phone. Text and icons with no colour of their own take the dark
 * scheme's onSurface: the outer theme's content colour would be dark on dark
 * (P32.10: the doc scan's "Saved" title in the light theme).
 */
@Composable
fun DarkChrome(content: @Composable () -> Unit) {
    if (com.cairnlabs.core.ui.ember.emberUi()) {
        EmberDarkChrome(content)
        return
    }
    CompositionLocalProvider(LocalVaultAccents provides VaultAccentsDark, LocalContentColor provides VaultDark.onSurface) {
        MaterialExpressiveTheme(
            colorScheme = VaultDark,
            motionScheme = MaterialTheme.motionScheme,
            shapes = MaterialTheme.shapes,
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}

/**
 * Follows the phone's dark setting. The camera and viewer draw their own dark
 * chrome either way. Expressive motion (P8.3): springs from the motion scheme.
 * [font] is the bundled Inter; null (tests, previews) uses the system face.
 */
@Composable
fun VaultTheme(
    dark: Boolean = isSystemInDarkTheme(),
    font: FontFamily? = null,
    ember: Boolean = com.cairnlabs.core.ui.ember.LocalEmberUi.current,
    reduceMotion: Boolean = com.cairnlabs.core.ui.ember.LocalEmberReduced.current,
    content: @Composable () -> Unit,
) {
    if (ember) {
        EmberVaultTheme(dark, font, reduceMotion, content)
        return
    }
    val typography = remember(font) { vaultTypography(font ?: FontFamily.Default) }
    CompositionLocalProvider(LocalVaultAccents provides if (dark) VaultAccentsDark else VaultAccentsLight) {
        MaterialExpressiveTheme(
            colorScheme = if (dark) VaultDark else VaultLight,
            motionScheme = MotionScheme.expressive(),
            shapes = VaultShapes,
            typography = typography,
            content = content,
        )
    }
}

// ---- Ember (Android only) ----

/** Ember's accents in VaultAccents terms: "ok" is Ember's success green. */
private fun emberAccents(c: com.cairnlabs.core.ui.ember.EmberColors) = VaultAccents(
    ok = c.success,
    okContainer = c.tints.green.container,
    onOkContainer = c.tints.green.content,
)

/**
 * The Ember redesign's theme (docs/android-ember-plan.md): Ember's tokens, type, shapes and motion, with
 * [com.cairnlabs.core.ui.ember.LocalEmberUi] true so every Ember branch in the UI draws. Only the Android
 * host asks for it (`VaultTheme(ember = true)`); every other caller keeps the theme above unchanged.
 */
@Composable
private fun EmberVaultTheme(dark: Boolean, font: FontFamily?, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) com.cairnlabs.core.ui.ember.EmberDarkColors else com.cairnlabs.core.ui.ember.EmberLightColors
    val type = remember(font) { com.cairnlabs.core.ui.ember.EmberType(font = font ?: FontFamily.Default) }
    val typography = remember(type) { com.cairnlabs.core.ui.ember.emberTypography(type) }
    val scheme = remember(colors) { colors.toScheme() }
    CompositionLocalProvider(
        LocalVaultAccents provides emberAccents(colors),
        com.cairnlabs.core.ui.ember.LocalEmberUi provides true,
        com.cairnlabs.core.ui.ember.LocalEmberReduced provides reduceMotion,
        com.cairnlabs.core.ui.ember.LocalEmberColors provides colors,
        com.cairnlabs.core.ui.ember.LocalEmberType provides type,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = com.cairnlabs.core.ui.ember.EmberMotionScheme,
            shapes = com.cairnlabs.core.ui.ember.EmberM3Shapes,
            typography = typography,
        ) {
            androidx.compose.foundation.layout.Box(Modifier.emberThemeFade(dark)) { content() }
        }
    }
}

/** [DarkChrome] in Ember: the camera's and viewer's bars take Ember's dark tokens in both themes. */
@Composable
private fun EmberDarkChrome(content: @Composable () -> Unit) {
    val colors = com.cairnlabs.core.ui.ember.EmberDarkColors
    val scheme = remember { colors.toScheme() }
    CompositionLocalProvider(
        LocalVaultAccents provides emberAccents(colors),
        LocalContentColor provides colors.textPrimary,
        com.cairnlabs.core.ui.ember.LocalEmberColors provides colors,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MaterialTheme.motionScheme,
            shapes = MaterialTheme.shapes,
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}

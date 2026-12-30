package com.cairnlabs.core.ui.ember

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color

/*
 * The Ember app's root: the Light / Dark / System choice, Reduce motion and the container origins.
 * Only the Android host turns it on (`AppHost.emberUi`); with it off [EmberRoot] only draws its content.
 */

/** The appearance the person chose, kept by the host and changed from Settings > Appearance. */
@Stable
class AppearanceState(
    mode: ThemeMode,
    reduce: Boolean,
    private val saveMode: (ThemeMode) -> Unit,
    private val saveReduce: (Boolean) -> Unit,
) {
    var mode by mutableStateOf(mode)
        private set
    var reduce by mutableStateOf(reduce)
        private set

    /** Dark or light, given whether the phone is dark. */
    fun dark(phoneDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> phoneDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    fun choice(): AppearanceChoice = AppearanceChoice(
        mode = mode,
        reduceMotion = reduce,
        setMode = { if (it != mode) { mode = it; saveMode(it) } },
        setReduceMotion = { if (it != reduce) { reduce = it; saveReduce(it) } },
    )
}

/** The host's appearance, or null when the Ember redesign is off (iOS, tests). */
@Composable
fun rememberAppearance(host: com.cairnlabs.core.AppHost): AppearanceState? {
    if (!host.emberUi) return null
    // The app's one motion vocabulary hands out Ember's specs from here on (EmberMotion.active).
    EmberMotion.active = true
    return remember(host) { AppearanceState(host.themeMode(), host.reduceMotion(), host::setThemeMode, host::setReduceMotion) }
}

/**
 * Provides what the Ember screens need above the theme: the flag (so `VaultTheme` picks Ember),
 * Reduce motion, the appearance choice for Settings, and the window's container origins.
 */
@Composable
fun EmberRoot(appearance: AppearanceState?, content: @Composable () -> Unit) {
    if (appearance == null) {
        content()
        return
    }
    val origins = remember { EmberOrigins() }
    // The springs read the calm-motion choice outside composition (EmberMotion.reduced).
    SideEffect { EmberMotion.reduced = appearance.reduce }
    CompositionLocalProvider(
        LocalEmberUi provides true,
        LocalEmberReduced provides appearance.reduce,
        LocalAppearance provides appearance.choice(),
        LocalEmberOrigins provides origins,
        content = content,
    )
}

/**
 * When the theme changes, the old canvas colour fades off the new screen in 300 ms (motion.md "Theme change":
 * a crossfade, never a flash). No snapshot of the screen is taken, so nothing of the vault is copied.
 */
@Composable
fun Modifier.emberThemeFade(dark: Boolean): Modifier {
    val cover = remember { ThemeCover(dark) }
    cover.follow(dark)
    val calm = emberCalm()
    LaunchedEffect(cover, dark) { cover.lift(EmberMotion.quick(EmberMotion.ms(EmberMotion.ThemeMs, calm)), calm) }
    return drawWithContent {
        drawContent()
        cover.shade()?.let { drawRect(it) }
    }
}

/**
 * The old theme's canvas colour over the new screen, and its fade.
 *
 * P36.4, the blank screen after changing Light or Dark: the first frame used to draw the cover solid without reading
 * the fade, so nothing told that drawing when the fade moved, and the cover stayed until something else happened to
 * redraw the whole window. [shade] therefore always reads [alpha], and [lift] always ends with none: when the fade is
 * done, when it is cancelled, and after half a second with no frame at all.
 */
internal class ThemeCover(private var dark: Boolean) {
    private var color = Color.Transparent
    private var turn = 0
    private var alpha by mutableFloatStateOf(0f)

    /** The theme now shown; on a change the old canvas covers the new screen from its first frame. */
    fun follow(now: Boolean) {
        if (now == dark) return
        color = if (dark) EmberDarkColors.bg else EmberLightColors.bg
        dark = now
        turn++
        alpha = 1f
    }

    /** What to draw over the screen, or null. */
    fun shade(): Color? {
        val a = alpha
        return if (a > 0f) color.copy(alpha = a) else null
    }

    suspend fun lift(spec: AnimationSpec<Float>, calm: Boolean) {
        if (alpha <= 0f) return
        // A later change has its own cover, which this one must not take away.
        val mine = turn
        emberRun(0f, spec, calm) { if (turn == mine) alpha = (1f - it).coerceIn(0f, 1f) }
    }
}

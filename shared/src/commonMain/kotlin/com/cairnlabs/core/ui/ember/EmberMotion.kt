package com.cairnlabs.core.ui.ember

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Stable

/*
 * Ember's motion (the ember-ui skill, references/motion.md), Android only.
 *
 * This is the one Ember file that may call `tween(`, `fadeIn()` and the like directly
 * (MotionVocabularySourceTest lists it beside VaultMotion.kt): every other Ember screen
 * asks this object for a spec, so timing lives in one place.
 *
 * Two motion levels: full Ember motion, and the calmer variant (Settings > Appearance >
 * Reduce motion) where every transform becomes a short fade. With the phone's own "Remove
 * animations" the pages take the same short fade (P36.4, emberRun); the system finishes every
 * other animation at once.
 */
object EmberMotion {
    /** Pages moving, as in the prototype (P36.4): off at once, then settling. */
    val Page: Easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1.0f)

    /** Other big moves: the camera out of its button, a lens turning. */
    val Nav: Easing = CubicBezierEasing(0.45f, 0.0f, 0.55f, 1.0f)

    /** Sheets, dialogs, menus. */
    val Ease: Easing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)

    /** Long glides. */
    val Glide: Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1.0f)

    /** Small property changes: colour, press, icon swaps. */
    val Standard: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    /** Out of the button, and back in. */
    const val ContainerOpenMs = 380
    const val ContainerCloseMs = 300

    /** Both pages together: deeper pages and tabs, and back. */
    const val PushMs = 300
    const val PopMs = 300

    /** Photos opening out of the cat's circle after an unlock. */
    const val UnlockMs = 420
    const val SheetMs = 360
    const val SheetCloseMs = 300
    const val DialogMs = 390
    const val DialogCloseMs = 220
    const val DialMs = 300
    const val FadeMs = 150
    const val PressMs = 120
    const val StaggerMs = 30
    const val ThemeMs = 300

    /** A container transform's content fades in between these fractions of the open. */
    const val ContentFadeFrom = 90f / 420f
    const val ContentFadeTo = 330f / 420f

    /** Content starts this small inside a growing container or a dialog. */
    const val ContentFromScale = 0.92f

    /** A dialog closes to this scale. */
    const val DialogCloseScale = 0.96f

    /** The darkest a growing container's scrim gets. */
    const val ContainerScrim = 0.6f

    /** Pressed elements shrink to this. */
    const val PressedScale = 0.96f

    /** A duration, capped at [FadeMs] in the calmer variant. */
    fun ms(base: Int, reduced: Boolean): Int = if (reduced) minOf(base, FadeMs) else base

    fun <T> nav(base: Int = PushMs, delay: Int = 0, reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(ms(base, reduced), if (reduced) 0 else delay, if (reduced) Standard else Nav)

    fun <T> ease(base: Int = SheetMs, delay: Int = 0, reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(ms(base, reduced), if (reduced) 0 else delay, if (reduced) Standard else Ease)

    fun <T> glide(base: Int = SheetMs, reduced: Boolean = false): FiniteAnimationSpec<T> =
        tween(ms(base, reduced), 0, if (reduced) Standard else Glide)

    /** A page moving; [calm] makes it the short fade. */
    fun <T> page(base: Int, calm: Boolean = false): FiniteAnimationSpec<T> =
        tween(ms(base, calm), 0, if (calm) Standard else Page)

    /** The spec of one page change (P36.4). */
    internal fun pageMove(move: EmberMove, calm: Boolean): FiniteAnimationSpec<Float> = page(
        when (move) {
            EmberMove.GROW -> ContainerOpenMs
            EmberMove.SHRINK -> ContainerCloseMs
            EmberMove.BACK -> PopMs
            else -> PushMs
        },
        calm,
    )

    /** Colour and small property changes. */
    fun <T> clock(ms: Int): FiniteAnimationSpec<T> = tween(ms, 0, androidx.compose.animation.core.LinearEasing)
    fun <T> quick(base: Int = FadeMs): FiniteAnimationSpec<T> = tween(base, 0, Standard)

    /** The press going down; [springPress] brings it back. */
    fun <T> pressDown(): FiniteAnimationSpec<T> = tween(PressMs, 0, Standard)

    /**
     * The app's own calm-motion choice (Settings > Reduce motion), kept here so the springs can follow it (motion.md 12:
     * every spring becomes a plain tween with no overshoot). [EmberRoot] keeps it up to date.
     */
    @kotlin.concurrent.Volatile
    var reduced: Boolean = false

    /**
     * True on Android, where Ember is on: the app's one motion vocabulary ([com.cairnlabs.core.ui.VaultMotion]) then
     * hands out Ember's specs, so every screen moves the same way without a transition of its own. Set once by
     * [rememberAppearance]; never on iOS.
     */
    @kotlin.concurrent.Volatile
    var active: Boolean = false

    /** Nav indicator, toggles: settles in about 340 ms with a barely visible overshoot. Reduced: a 150 ms tween. */
    fun <T> springIndicator(): FiniteAnimationSpec<T> =
        if (reduced) tween(FadeMs, 0, Standard) else spring(dampingRatio = 0.8f, stiffness = 220f)

    /** Menus and popovers: a small overshoot. Reduced: a 150 ms tween. */
    fun <T> springMenu(): FiniteAnimationSpec<T> =
        if (reduced) tween(FadeMs, 0, Standard) else spring(dampingRatio = 0.75f, stiffness = 260f)

    /** Large surfaces settling: no bounce. Reduced: a 150 ms tween. */
    fun <T> springSurface(): FiniteAnimationSpec<T> =
        if (reduced) tween(FadeMs, 0, Standard) else spring(dampingRatio = 1f, stiffness = 200f)

    /** Release after a press. Reduced: a 100 ms tween. */
    fun <T> springPress(): FiniteAnimationSpec<T> =
        if (reduced) tween(100, 0, Standard) else spring(dampingRatio = 0.6f, stiffness = 700f)

    // ---- Enter and exit transitions for AnimatedVisibility / AnimatedContent ----

    /** Appearing in place: a short fade. */
    fun appear(reduced: Boolean = false): EnterTransition = fadeIn(tween(ms(FadeMs, reduced), 0, Standard))

    /** Leaving in place: a short fade. */
    fun vanish(): ExitTransition = fadeOut(tween(FadeMs, 0, Standard))

    /** Something appearing in place, as a dialog does (motion.md 16): alpha in 150 ms, scale 0.92 to 1 over 390 ms `ease`. */
    fun popIn(reduced: Boolean = false): EnterTransition =
        if (reduced) appear(true)
        else fadeIn(tween(FadeMs, 0, Standard)) + scaleIn(tween(DialogMs, 0, Ease), initialScale = ContentFromScale)

    /** Going in place, as a dialog closes (motion.md 16): alpha and scale to 0.96, 220 ms `ease`. */
    fun popOut(): ExitTransition =
        fadeOut(tween(DialogCloseMs, 0, Ease)) + scaleOut(tween(DialogCloseMs, 0, Ease), targetScale = DialogCloseScale)

    /** A bar or panel rising from the bottom edge (multi-select bar, snackbar). */
    fun riseUp(reduced: Boolean = false): EnterTransition =
        if (reduced) appear(true)
        else slideInVertically(tween(SheetMs, 0, Ease)) { it } + fadeIn(tween(FadeMs, 0, Standard))

    fun dropDown(): ExitTransition =
        slideOutVertically(tween(SheetCloseMs, 0, Ease)) { it } + fadeOut(tween(FadeMs, 0, Standard))

    /** A bar sliding in from the top edge (selection header). */
    fun fromTop(reduced: Boolean = false): EnterTransition =
        if (reduced) appear(true)
        else slideInVertically(tween(SheetMs, 0, Ease)) { -it } + fadeIn(tween(FadeMs, 0, Standard))

    fun toTop(): ExitTransition =
        slideOutVertically(tween(SheetCloseMs, 0, Ease)) { -it } + fadeOut(tween(FadeMs, 0, Standard))
}

/**
 * Material's motion scheme in Ember's terms, so Material components (sheets, switches,
 * the loading indicator) move like the rest of Ember: no bouncy expressive springs.
 * Spatial specs are Ember's springs; effects (colour, alpha) are short Standard tweens.
 */
@Stable
object EmberMotionScheme : MotionScheme {
    // Reduce motion (motion.md 12): the spatial springs become 150 ms tweens with no overshoot.
    // Sheets and other large surfaces: 360 ms on `ease`, never an overshoot (motion.md 15); smaller moves 300 ms;
    // slow ones as a container transform. Reduce motion (motion.md 12): 150 ms.
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = EmberMotion.ease(EmberMotion.SheetMs, reduced = EmberMotion.reduced)
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = EmberMotion.ease(EmberMotion.DialMs, reduced = EmberMotion.reduced)
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = EmberMotion.nav(EmberMotion.ContainerOpenMs, reduced = EmberMotion.reduced)
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(EmberMotion.FadeMs, 0, EmberMotion.Standard)
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = tween(EmberMotion.FadeMs, 0, EmberMotion.Standard)
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = tween(EmberMotion.ThemeMs, 0, EmberMotion.Standard)
}

package com.cairnlabs.core.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn as alphaIn
import androidx.compose.animation.fadeOut as alphaOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import com.cairnlabs.core.ui.ember.EmberMotion

/** How something comes in and how it goes, for `AnimatedVisibility` and the like. */
class VaultTransition(val enter: EnterTransition, val exit: ExitTransition) {
    /** For `AnimatedContent`: the new content comes in as the old one goes. */
    val together: ContentTransform get() = enter togetherWith exit
}

/**
 * On Android, where Ember is on ([EmberMotion.active]), each name below hands out the ember-ui skill's own spec
 * (motion.md 1, 10, 15, 16), so every screen moves the one way the skill sets out: pops as a dialog does, swaps as a
 * 150 ms crossfade, bars as a sheet, big moves on the `nav` curve. iOS keeps the specs below unchanged.
 *
 * The app's springs and transitions, in one place (P22 B1; docs/DESIGN.md, Motion).
 * Things with the same job move the same way: screens take a name from here and pick
 * no timing of their own. A **spatial** spring (size, position) may bounce a little
 * and never drives alpha or colour; those follow [fadeIn] and [fadeOut].
 */
object VaultMotion {
    /** The one scheme that hardly bounces, whatever the theme's scheme is. */
    private val standard = MotionScheme.standard()

    /** The big movements: the photo's flight, the unlock arrival, the favourite star, the tab marker. */
    @Composable
    fun <T> hero(): FiniteAnimationSpec<T> =
        if (EmberMotion.active) EmberMotion.nav(EmberMotion.ContainerOpenMs, reduced = EmberMotion.reduced) else MaterialTheme.motionScheme.defaultSpatialSpec()

    /** Small and quick: press, pops, badges, icons. */
    fun <T> snappy(): FiniteAnimationSpec<T> = if (EmberMotion.active) EmberMotion.quick() else standard.fastSpatialSpec()

    /**
     * A playful pop that may overshoot a little: the tab icon, the favourite star, a PIN dot filling, the cat's paws
     * (P32.13: they had taken the theme's spring by hand). Never for something seen at every tap of a bar or a list.
     */
    @Composable
    fun <T> bounce(): FiniteAnimationSpec<T> = if (EmberMotion.active) EmberMotion.springIndicator() else MaterialTheme.motionScheme.fastSpatialSpec()

    /** The lock mark opening and closing: slow, a character's movement more than a control's (P32.13). */
    @Composable
    fun <T> mark(): FiniteAnimationSpec<T> = if (EmberMotion.active) EmberMotion.springSurface() else MaterialTheme.motionScheme.slowSpatialSpec()

    /** Bars, pages, selected tiles. */
    fun <T> move(): FiniteAnimationSpec<T> =
        if (EmberMotion.active) EmberMotion.ease(EmberMotion.DialMs, reduced = EmberMotion.reduced) else standard.defaultSpatialSpec()

    /**
     * Zoom, pan and swipe coming to rest, always given the finger's velocity. Made by
     * hand, because it must not bounce and Material's schemes have no such spring.
     */
    fun <T> settle(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(dampingRatio = SETTLE_DAMPING, stiffness = SETTLE_STIFFNESS, visibilityThreshold = visibilityThreshold)

    const val SETTLE_DAMPING = 1f
    const val SETTLE_STIFFNESS = 380f

    /**
     * A progress bar or ring catching up with the work (P32.13). Even and never past its value: a bouncing bar would
     * show 101 % and come back. Critically damped, and slower than [settle], so small steps blend into one movement.
     */
    fun <T> progress(): FiniteAnimationSpec<T> = spring(dampingRatio = PROGRESS_DAMPING, stiffness = PROGRESS_STIFFNESS)

    const val PROGRESS_DAMPING = 1f
    const val PROGRESS_STIFFNESS = 200f

    /** Alpha and colour, coming in. */
    @Composable
    fun <T> fadeIn(): FiniteAnimationSpec<T> = if (EmberMotion.active) EmberMotion.quick() else MaterialTheme.motionScheme.defaultEffectsSpec()

    /** Alpha and colour, going. */
    @Composable
    fun <T> fadeOut(): FiniteAnimationSpec<T> = if (EmberMotion.active) EmberMotion.quick() else MaterialTheme.motionScheme.fastEffectsSpec()

    /** Appears and goes in place, a little smaller. [origin]: the point it grows from, for what hangs from an edge. */
    @Composable
    fun pop(origin: TransformOrigin = TransformOrigin.Center): VaultTransition = if (EmberMotion.active) {
        VaultTransition(EmberMotion.popIn(EmberMotion.reduced), EmberMotion.popOut())
    } else VaultTransition(
        alphaIn(fadeIn<Float>()) + scaleIn(snappy(), initialScale = POP_SCALE, transformOrigin = origin),
        alphaOut(fadeOut<Float>()) + scaleOut(snappy(), targetScale = POP_SCALE, transformOrigin = origin),
    )

    /** One icon or control taking another's place. */
    @Composable
    fun swap(): VaultTransition = if (EmberMotion.active) {
        VaultTransition(EmberMotion.appear(EmberMotion.reduced), EmberMotion.vanish())
    } else VaultTransition(
        alphaIn(fadeIn<Float>()) + scaleIn(snappy(), initialScale = SWAP_SCALE),
        alphaOut(fadeOut<Float>()),
    )

    /** A bar from the bottom edge. */
    @Composable
    fun bar(): VaultTransition = if (EmberMotion.active) {
        VaultTransition(EmberMotion.riseUp(EmberMotion.reduced), EmberMotion.dropDown())
    } else VaultTransition(
        slideInVertically(move<IntOffset>()) { it },
        slideOutVertically(move<IntOffset>()) { it },
    )

    /** Alpha only. */
    @Composable
    fun fade(): VaultTransition = VaultTransition(alphaIn(fadeIn<Float>()), alphaOut(fadeOut<Float>()))

    const val POP_SCALE = 0.9f
    const val SWAP_SCALE = 0.85f
}

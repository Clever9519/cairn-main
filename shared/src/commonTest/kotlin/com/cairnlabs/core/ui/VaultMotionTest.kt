package com.cairnlabs.core.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.material3.MotionScheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** P22 B1: the springs' numbers (docs/DESIGN.md, Motion). A material3 change that moves them fails here. */
class VaultMotionTest {

    private fun assertSpring(damping: Float, stiffness: Float, spec: FiniteAnimationSpec<Float>) {
        val spring = assertIs<SpringSpec<Float>>(spec)
        assertEquals(damping, spring.dampingRatio)
        assertEquals(stiffness, spring.stiffness)
    }

    /** `hero` is the theme's scheme, which `VaultTheme` sets to the expressive one. */
    @Test
    fun heroIsTheExpressiveDefaultSpring() = assertSpring(0.8f, 380f, MotionScheme.expressive().defaultSpatialSpec())

    @Test
    fun snappy() = assertSpring(0.9f, 1400f, VaultMotion.snappy())

    @Test
    fun move() = assertSpring(0.9f, 700f, VaultMotion.move())

    @Test
    fun settleDoesNotBounce() {
        assertSpring(1f, 380f, VaultMotion.settle())
        assertEquals(0.5f, assertIs<SpringSpec<Float>>(VaultMotion.settle(0.5f)).visibilityThreshold)
    }

    @Test
    fun transitionsStartCloseToFullSize() {
        assertEquals(0.9f, VaultMotion.POP_SCALE)
        assertEquals(0.85f, VaultMotion.SWAP_SCALE)
    }
}

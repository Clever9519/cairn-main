package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.theme.motionAllowed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.2: the cat's paws know only whether something is being typed, and "Remove animations" stills it. */
class CatTest {

    @Test
    fun thePawsTakeOnlyABoolean() {
        // These two references stop compiling if the pose or the paws ever ask for more than yes or no,
        // such as the number of digits typed (DESIGN.md principle 4).
        val pose: (Boolean) -> CatPose.CoveringEyes = CatPose::CoveringEyes
        val lift: (Boolean) -> Float = ::pawsLift
        assertTrue(pose(true).covering)
        assertEquals(1f, lift(true))
        assertEquals(0f, lift(false))
        assertEquals(pose(true), pose(true), "one covering cat is the same as any other")
    }

    @Test
    fun removeAnimationsStillsTheCat() {
        assertFalse(motionAllowed(0f))
        assertTrue(motionAllowed(1f))
        assertTrue(motionAllowed(0.5f))
        assertTrue(motionAllowed(null), "a host that says nothing animates")
    }
}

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

/** P36.5: the eight moods. */
class CatMoodTest {

    @Test
    fun aMoodTakesOnlyItsName() {
        // Stops compiling if a mood ever asks for more, such as a count, the area or what is typed.
        val pose: (CatMood) -> CatPose.Mood = CatPose::Mood
        assertEquals(8, CatMood.entries.size)
        for (mood in CatMood.entries) assertEquals(pose(mood), pose(mood))
    }

    @Test
    fun everyMoodIsOnTheOrangeCircle() {
        for (mood in CatMood.entries) {
            val first = catDrawing(mood).first()
            assertEquals(CatNode.Shape(CatGeom.Circle(50f, 50f, 48f), CatInk.DISC), first, "$mood")
        }
    }

    @Test
    fun lessMovementOffScreenAndSleepAreStill() {
        for (mood in CatMood.entries) {
            assertFalse(catMoves(mood, animationsOn = false, reduced = false, onScreen = true), "the phone's setting")
            assertFalse(catMoves(mood, animationsOn = true, reduced = true, onScreen = true), "the app's setting")
            assertFalse(catMoves(mood, animationsOn = true, reduced = false, onScreen = false), "off screen")
            assertEquals(mood != CatMood.ASLEEP, catMoves(mood, animationsOn = true, reduced = false, onScreen = true))
        }
        for (ms in 0L..8_000L step 50) assertEquals(CatFrame(), catFrame(CatMood.ASLEEP, ms))
    }

    @Test
    fun savedJumpsOnceAndOnlyHelloWaves() {
        assertTrue((0L..1_500L step 20).any { catFrame(CatMood.SAVED, it).jump < -2f })
        for (ms in 1_500L..20_000L step 50) assertEquals(0f, catFrame(CatMood.SAVED, ms).jump)
        for (mood in CatMood.entries) {
            val waves = (0L..4_000L step 20).any { catFrame(mood, it).paw != 0f }
            val looks = (0L..4_000L step 20).any { catFrame(mood, it).lookShift != 0f }
            assertEquals(mood == CatMood.HELLO, waves, "$mood")
            assertEquals(mood == CatMood.NOTHING_FOUND, looks, "$mood")
        }
    }
}

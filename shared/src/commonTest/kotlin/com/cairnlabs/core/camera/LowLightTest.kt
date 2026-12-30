package com.cairnlabs.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P8.16: when the scene counts as dark, and what the Zero lag shutter does
 * then. The camera's frames are faked as a list of ISO values.
 */
class LowLightTest {

    private fun DarkScene.feed(iso: Int, frames: Int): Int {
        var changes = 0
        repeat(frames) { if (frame(iso)) changes++ }
        return changes
    }

    @Test
    fun aBrightSceneIsNeverDark() {
        val scene = DarkScene()
        assertEquals(0, scene.feed(iso = 100, frames = 200))
        assertFalse(scene.dark)
    }

    @Test
    fun aSceneIsDarkOnceItsIsoHasStayedHigh() {
        val scene = DarkScene()
        assertEquals(0, scene.feed(iso = DarkScene.ENTER_ISO, frames = DarkScene.FRAMES - 1), "not before it has lasted")
        assertFalse(scene.dark)
        assertTrue(scene.frame(DarkScene.ENTER_ISO), "the frame that makes it dark reports the change")
        assertTrue(scene.dark)
        assertEquals(0, scene.feed(iso = 6400, frames = 100), "and it is reported once")
    }

    @Test
    fun aFewDarkFramesChangeNothing() {
        val scene = DarkScene()
        scene.feed(iso = 3200, frames = DarkScene.FRAMES - 1)
        scene.frame(100) // a light went on
        scene.feed(iso = 3200, frames = DarkScene.FRAMES - 1)
        assertFalse(scene.dark, "the count starts again after a bright frame")
    }

    @Test
    fun itIsBrightAgainOnlyWellBelowWhereItWentDark() {
        val scene = DarkScene()
        scene.feed(iso = 1600, frames = DarkScene.FRAMES)
        assertTrue(scene.dark)
        assertEquals(0, scene.feed(iso = (DarkScene.ENTER_ISO + DarkScene.LEAVE_ISO) / 2, frames = 200), "between the two marks it stays as it is")
        assertTrue(scene.dark)
        assertEquals(0, scene.feed(iso = DarkScene.LEAVE_ISO, frames = DarkScene.FRAMES - 1))
        assertTrue(scene.frame(DarkScene.LEAVE_ISO))
        assertFalse(scene.dark)
    }

    @Test
    fun betweenTheMarksABrightSceneStaysBright() {
        val scene = DarkScene()
        assertEquals(0, scene.feed(iso = (DarkScene.ENTER_ISO + DarkScene.LEAVE_ISO) / 2, frames = 200))
        assertFalse(scene.dark)
    }

    @Test
    fun zeroLagIsUsedOnlyWhereTheLensHasItAndTheSceneIsBright() {
        assertTrue(shootsZeroLag(ShutterMode.ZERO_LAG, zslSupported = true, dark = false))
        assertFalse(shootsZeroLag(ShutterMode.ZERO_LAG, zslSupported = true, dark = true), "in the dark it shoots as Fast")
        assertFalse(shootsZeroLag(ShutterMode.ZERO_LAG, zslSupported = false, dark = false))
    }

    @Test
    fun zeroLagIsOfferedOnTheBackCameraOnly() {
        assertTrue(offersZeroLag(Lens.BACK, cameraReportsIt = true))
        assertFalse(offersZeroLag(Lens.BACK, cameraReportsIt = false))
        assertFalse(offersZeroLag(Lens.FRONT, cameraReportsIt = true), "the S25's front camera reports it and cannot start with it")
        assertFalse(offersZeroLag(Lens.FRONT, cameraReportsIt = false))
    }

    @Test
    fun theOtherShuttersNeverUseZeroLag() {
        for (dark in listOf(false, true)) {
            assertFalse(shootsZeroLag(ShutterMode.FAST, zslSupported = true, dark = dark))
            assertFalse(shootsZeroLag(ShutterMode.FOCUSED, zslSupported = true, dark = dark))
        }
    }

    @Test
    fun theSceneIsWatchedOnlyWhileZeroLagIsChosenOnALensThatHasIt() {
        assertTrue(watchesTheScene(ShutterMode.ZERO_LAG, zslSupported = true, makerMode = null))
        assertFalse(watchesTheScene(ShutterMode.ZERO_LAG, zslSupported = false, makerMode = null))
        assertFalse(watchesTheScene(ShutterMode.FAST, zslSupported = true, makerMode = null), "the default shutter is left exactly as it was")
        assertFalse(watchesTheScene(ShutterMode.FOCUSED, zslSupported = true, makerMode = null))
        assertFalse(watchesTheScene(ShutterMode.ZERO_LAG, zslSupported = true, makerMode = MakerMode.NIGHT), "a maker mode does its own capture")
    }
}

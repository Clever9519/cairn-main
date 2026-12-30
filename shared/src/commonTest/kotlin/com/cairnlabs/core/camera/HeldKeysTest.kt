package com.cairnlabs.core.camera

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P8.8: a held volume key is one press, however many "down" events the phone repeats. */
class HeldKeysTest {

    @Test
    fun aHeldKeyIsOnePressUntilItIsReleased() {
        val keys = HeldKeys<String>()
        assertTrue(keys.down("volume up", 0), "the first down is the press")
        // Android's repeats: the first after the long-press time, then every 50 ms.
        var at = 500L
        repeat(60) {
            assertFalse(keys.down("volume up", at), "a repeat at $at ms is not a press")
            at += 50
        }
        keys.up("volume up")
        assertTrue(keys.down("volume up", at + 10), "after a release, the next down is a new press")
    }

    @Test
    fun theSlowestLongPressSettingStillCountsAsHeld() {
        val keys = HeldKeys<String>()
        assertTrue(keys.down("volume up", 0))
        assertFalse(keys.down("volume up", 1_500), "the first repeat with Android's longest touch-and-hold delay")
    }

    @Test
    fun eachKeyIsHeldOnItsOwn() {
        val keys = HeldKeys<String>()
        assertTrue(keys.down("volume up", 0))
        assertTrue(keys.down("volume down", 100))
        assertFalse(keys.down("volume up", 550))
        keys.up("volume up")
        assertFalse(keys.down("volume down", 600), "releasing one does not release the other")
    }

    @Test
    fun aMissedReleaseDoesNotLeaveTheKeyDead() {
        // The window lost focus while the key was down, so its "up" never came.
        val keys = HeldKeys<String>()
        assertTrue(keys.down("volume up", 0))
        assertFalse(keys.down("volume up", 500))
        assertTrue(keys.down("volume up", 500 + 2_001), "no down for longer than any repeat gap: a new press")
    }
}

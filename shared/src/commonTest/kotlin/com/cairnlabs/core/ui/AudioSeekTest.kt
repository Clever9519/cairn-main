package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** The Audio player's scroll bar, the same for recordings and imported sound files (P22.10). */
class AudioSeekTest {

    @Test
    fun aFingerOnTheBarIsThatShareOfTheRecording() {
        assertEquals(0L, seekAt(0f, 200f, 60_000))
        assertEquals(30_000L, seekAt(100f, 200f, 60_000))
        assertEquals(60_000L, seekAt(200f, 200f, 60_000))
    }

    @Test
    fun pastTheEndsStaysInside() {
        assertEquals(0L, seekAt(-40f, 200f, 60_000))
        assertEquals(60_000L, seekAt(900f, 200f, 60_000))
    }

    @Test
    fun anUnknownLengthOrWidthIsTheStart() {
        assertEquals(0L, seekAt(100f, 200f, 0))
        assertEquals(0L, seekAt(100f, 0f, 60_000))
    }
}

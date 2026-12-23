package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** §26.6: the hybrid logical clock. */
class HlcTest {
    private fun id(b: Int) = ObjectId.of(ByteArray(16) { if (it == 0) b.toByte() else 0 })

    @Test
    fun nextIsPhoneTimeOrOneMoreThanTheHighestSeen() {
        assertEquals(Hlc.of(1000), Hlc.next(0, 1000))
        val ahead = Hlc.of(5000, 3)
        assertEquals(Hlc.of(5000, 4), Hlc.next(ahead, 1000)) // the phone's time went back: still goes up
        assertEquals(Hlc.of(6000), Hlc.next(ahead, 6000))
        assertEquals(6000, Hlc.msOf(Hlc.of(6000, 9)))
    }

    @Test
    fun ties_areBrokenByDeviceIdUnsigned() {
        assertTrue(Hlc.wins(5, id(1), 4, id(9)))
        assertTrue(Hlc.wins(5, id(0xF0), 5, id(0x10))) // 0xF0 is negative as a signed byte
        assertFalse(Hlc.wins(5, id(1), 5, id(1)))
    }

    @Test
    fun moreThanADayAheadIsRefused() {
        assertFalse(Hlc.isTooFarAhead(Hlc.of(1000 + 86_400_000), 1000))
        assertTrue(Hlc.isTooFarAhead(Hlc.of(1001 + 86_400_000), 1000))
    }
}

package com.cairnlabs.core.smart

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.session.IdleHold
import com.cairnlabs.core.smart.IosSmartPause.BATTERY_CHARGING
import com.cairnlabs.core.smart.IosSmartPause.BATTERY_FULL
import com.cairnlabs.core.smart.IosSmartPause.BATTERY_UNKNOWN
import com.cairnlabs.core.smart.IosSmartPause.BATTERY_UNPLUGGED
import com.cairnlabs.core.smart.IosSmartPause.THERMAL_CRITICAL
import com.cairnlabs.core.smart.IosSmartPause.THERMAL_FAIR
import com.cairnlabs.core.smart.IosSmartPause.THERMAL_NOMINAL
import com.cairnlabs.core.smart.IosSmartPause.THERMAL_SERIOUS
import com.cairnlabs.core.smart.IosSmartPause.decide
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Smart features on iPhone (Owner 2026-12-24): when reading waits, Read now's holds, and the pixels it reads. */
class IosSmartTest {

    @Test
    fun hotOnlyFromSerious() {
        assertNull(decide(THERMAL_NOMINAL, 0.9f, BATTERY_UNPLUGGED, false))
        assertNull(decide(THERMAL_FAIR, 0.9f, BATTERY_UNPLUGGED, false), "fair is ordinary warm use")
        assertEquals(SmartPause.HOT, decide(THERMAL_SERIOUS, 0.9f, BATTERY_CHARGING, false))
        assertEquals(SmartPause.HOT, decide(THERMAL_CRITICAL, 0.1f, BATTERY_UNPLUGGED, true), "hot wins")
    }

    @Test
    fun lowOnlyWhenUnpluggedAtTwentyOrLessOrLowPowerMode() {
        assertEquals(SmartPause.BATTERY_LOW, decide(THERMAL_NOMINAL, 0.20f, BATTERY_UNPLUGGED, false))
        assertEquals(SmartPause.BATTERY_LOW, decide(THERMAL_NOMINAL, 0.05f, BATTERY_UNPLUGGED, false))
        assertNull(decide(THERMAL_NOMINAL, 0.21f, BATTERY_UNPLUGGED, false))
        assertNull(decide(THERMAL_NOMINAL, 0.05f, BATTERY_CHARGING, false))
        assertNull(decide(THERMAL_NOMINAL, 0.05f, BATTERY_FULL, false))
        assertNull(decide(THERMAL_NOMINAL, 0.05f, BATTERY_UNKNOWN, false))
        assertNull(decide(THERMAL_NOMINAL, -1f, BATTERY_UNPLUGGED, false), "level unknown")
        assertEquals(SmartPause.BATTERY_LOW, decide(THERMAL_NOMINAL, 0.9f, BATTERY_CHARGING, true))
    }

    private class Phone {
        var unlocked = true
        var holds = 0
        var timerDisabled = false
        val timerCalls = mutableListOf<Boolean>()
        val readNow = IosReadNow(
            unlocked = { unlocked },
            holdIdle = {
                holds++
                object : IdleHold {
                    override fun release() {
                        holds--
                    }
                }
            },
            setIdleTimerDisabled = {
                timerDisabled = it
                timerCalls += it
            },
        )
    }

    @Test
    fun readNowHoldsBothOnceAndLetsGoOfBoth() {
        val p = Phone()
        p.readNow.set(true)
        p.readNow.set(true)
        assertEquals(1, p.holds)
        assertTrue(p.timerDisabled)
        assertEquals(listOf(true), p.timerCalls)
        p.readNow.off()
        assertEquals(0, p.holds)
        assertFalse(p.timerDisabled)
        assertFalse(p.readNow.isOn)
    }

    @Test
    fun offTouchesTheIdleTimerOnlyIfReadNowTurnedItOff() {
        val p = Phone()
        p.readNow.off()
        p.readNow.set(false)
        assertTrue(p.timerCalls.isEmpty(), "another screen's keep-screen-on is left alone")
    }

    @Test
    fun nothingIsHeldWhileLocked() {
        val p = Phone()
        p.unlocked = false
        p.readNow.set(true)
        assertEquals(0, p.holds)
        assertTrue(p.timerCalls.isEmpty())
        assertFalse(p.readNow.isOn)
    }

    @Test
    fun theIdleTimerComesBackEvenIfReleasingTheHoldFails() {
        var timer = false
        val readNow = IosReadNow({ true }, { object : IdleHold { override fun release() = error("boom") } }, { timer = it })
        readNow.set(true)
        assertTrue(timer)
        assertFailsWith<IllegalStateException> { readNow.off() }
        assertFalse(timer)
        assertFalse(readNow.isOn)
    }

    @Test
    fun pixelsAreStraightArgbRowByRow() {
        // 2 × 2 with 3 bytes of row padding: opaque red, half-transparent white (premultiplied), transparent, opaque blue.
        val rowBytes = 11
        val rgba = ByteArray(rowBytes * 2)
        fun put(i: Int, r: Int, g: Int, b: Int, a: Int) {
            rgba[i] = r.toByte(); rgba[i + 1] = g.toByte(); rgba[i + 2] = b.toByte(); rgba[i + 3] = a.toByte()
        }
        put(0, 255, 0, 0, 255)
        put(4, 128, 128, 128, 128)
        put(rowBytes, 9, 9, 9, 0)
        put(rowBytes + 4, 0, 0, 255, 255)
        val img = IosPixels.fromPremultipliedRgba(rgba, 2, 2, rowBytes)
        assertEquals(2, img.width)
        assertEquals(2, img.height)
        assertContentEquals(intArrayOf(0xFFFF0000.toInt(), 0x80FFFFFF.toInt(), 0, 0xFF0000FF.toInt()), img.px)
    }

    @Test
    fun aShortBufferIsRefused() {
        assertFailsWith<IllegalArgumentException> { IosPixels.fromPremultipliedRgba(ByteArray(15), 2, 2, 8) }
        assertFailsWith<IllegalArgumentException> { IosPixels.fromPremultipliedRgba(ByteArray(64), 2, 2, 7) }
    }
}

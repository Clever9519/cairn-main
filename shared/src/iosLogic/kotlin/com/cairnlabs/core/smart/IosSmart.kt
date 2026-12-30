package com.cairnlabs.core.smart

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.scan.ScanArgb
import com.cairnlabs.core.session.IdleHold

/**
 * Why Smart features' reading waits on iPhone (AppHost.smartPause; Owner 2026-12-24), from what iOS reports. The host
 * reads the numbers on the main thread and passes them in, so the rule is tested on the PC.
 *
 * - **Hot:** `ProcessInfo.thermalState` is `.serious` or `.critical`. iOS's `.fair` is ordinary warm use (a call, the
 *   camera, charging), so reading goes on through it; Android pauses one step earlier (MODERATE). To be measured.
 * - **Battery low:** 20% or less and unplugged, or Low Power Mode is on. An unknown level (-1, monitoring off) or an
 *   unknown state is not low.
 */
object IosSmartPause {
    /** `NSProcessInfoThermalState` raw values (stable ABI). */
    const val THERMAL_NOMINAL = 0
    const val THERMAL_FAIR = 1
    const val THERMAL_SERIOUS = 2
    const val THERMAL_CRITICAL = 3

    /** `UIDeviceBatteryState` raw values (stable ABI). */
    const val BATTERY_UNKNOWN = 0
    const val BATTERY_UNPLUGGED = 1
    const val BATTERY_CHARGING = 2
    const val BATTERY_FULL = 3

    /** As Android's LOW_BATTERY_PERCENT. */
    const val LOW_LEVEL = 0.20f

    fun decide(thermalState: Int, batteryLevel: Float, batteryState: Int, lowPowerMode: Boolean): SmartPause? = when {
        thermalState >= THERMAL_SERIOUS -> SmartPause.HOT
        batteryLow(batteryLevel, batteryState, lowPowerMode) -> SmartPause.BATTERY_LOW
        else -> null
    }

    /**
     * The battery half alone: also what holds back the backups and syncs the app starts by itself (Owner 2026-12-24,
     * both phones), which a hot phone does not.
     */
    fun batteryLow(batteryLevel: Float, batteryState: Int, lowPowerMode: Boolean): Boolean =
        lowPowerMode || (batteryState == BATTERY_UNPLUGGED && batteryLevel >= 0f && batteryLevel <= LOW_LEVEL)
}

/**
 * Read now on iPhone (AppHost.setReadNow): while on, the app's own idle lock is held off and iOS's auto-lock is too
 * (`UIApplication.isIdleTimerDisabled`). The idle timer is turned back on only if this turned it off, so another screen
 * that keeps the screen on is left alone. [off] at every lock. Rule 5 on iPhone still locks the vault when the app goes
 * to the background: an idle hold never holds that off. **Main thread only.**
 */
class IosReadNow(
    private val unlocked: () -> Boolean,
    private val holdIdle: () -> IdleHold,
    private val setIdleTimerDisabled: (Boolean) -> Unit,
) {
    private var hold: IdleHold? = null
    private var timerOff = false

    val isOn: Boolean get() = hold != null || timerOff

    fun set(on: Boolean) = if (on) turnOn() else off()

    private fun turnOn() {
        if (!unlocked()) return
        if (hold == null) hold = holdIdle()
        if (!timerOff) {
            setIdleTimerDisabled(true)
            timerOff = true
        }
    }

    /** Lets go of both, whatever happens to either. */
    fun off() {
        val h = hold
        hold = null
        try {
            h?.release()
        } finally {
            if (timerOff) {
                timerOff = false
                setIdleTimerDisabled(false)
            }
        }
    }
}

/** Pixels for Smart features' reading on iPhone: a Core Graphics buffer turned into [ScanArgb]. */
object IosPixels {
    /**
     * [rgba] is a bitmap context's memory (`kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big`: R, G, B, A in
     * that order, colour premultiplied), its first row the top of the picture, [rowBytes] apart. Returns 0xAARRGGBB,
     * not premultiplied, row by row; a fully transparent pixel is 0 (not counted by `Colours.measure`). [rgba] is left
     * for the caller to wipe.
     */
    fun fromPremultipliedRgba(rgba: ByteArray, width: Int, height: Int, rowBytes: Int): ScanArgb {
        require(width > 0 && height > 0 && rowBytes >= width * 4 && rgba.size.toLong() >= rowBytes.toLong() * height) { "bad buffer" }
        val px = IntArray(width * height)
        for (y in 0 until height) {
            var i = y * rowBytes
            val row = y * width
            for (x in 0 until width) {
                val a = rgba[i + 3].toInt() and 0xFF
                px[row + x] = if (a == 0) {
                    0
                } else {
                    (a shl 24) or (straight(rgba[i], a) shl 16) or (straight(rgba[i + 1], a) shl 8) or straight(rgba[i + 2], a)
                }
                i += 4
            }
        }
        return ScanArgb(px, width, height)
    }

    private fun straight(c: Byte, a: Int): Int {
        val v = c.toInt() and 0xFF
        return if (a == 0xFF) v else minOf(0xFF, (v * 0xFF + a / 2) / a)
    }
}

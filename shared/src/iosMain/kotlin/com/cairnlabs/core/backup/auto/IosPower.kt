@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.cairnlabs.core.backup.auto

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.Foundation.lowPowerModeEnabled
import platform.Foundation.valueForKey
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryLevelDidChangeNotification
import platform.UIKit.UIDeviceBatteryStateDidChangeNotification
import platform.darwin.NSObjectProtocol

/**
 * UIKit's battery monitoring, shared by Smart features' pause and the backups' [PowerWait]: on while either needs it, so
 * neither turns it off under the other. **Main thread only.**
 */
internal object IosPowerMonitor {
    private var users = 0

    fun begin() {
        if (users++ == 0) UIDevice.currentDevice.batteryMonitoringEnabled = true
    }

    fun end() {
        if (users == 0) return
        if (--users == 0) UIDevice.currentDevice.batteryMonitoringEnabled = false
    }

    /**
     * The battery half of Smart features' rule ([com.cairnlabs.core.smart.IosSmartPause.batteryLow]), read now. The states
     * are read by key-value coding as plain numbers, as the host's own reading. Main thread.
     */
    fun batteryLow(): Boolean {
        begin()
        try {
            val device = UIDevice.currentDevice
            return com.cairnlabs.core.smart.IosSmartPause.batteryLow(
                batteryLevel = device.batteryLevel,
                batteryState = (device.valueForKey("batteryState") as? NSNumber)?.intValue ?: 0,
                lowPowerMode = NSProcessInfo.processInfo.lowPowerModeEnabled,
            )
        } finally {
            end()
        }
    }

    /**
     * The backups' wait for the battery: iOS's power and battery notifications are watched only while something waits.
     * [main] runs a block on the main thread (power notifications come on any thread).
     */
    fun powerWait(main: (() -> Unit) -> Unit): PowerWait {
        val observers = mutableListOf<NSObjectProtocol>()
        lateinit var wait: PowerWait
        wait = PowerWait(low = ::batteryLow, watch = { on ->
            val center = NSNotificationCenter.defaultCenter
            if (on) {
                begin()
                for (name in listOf(
                    NSProcessInfoPowerStateDidChangeNotification,
                    UIDeviceBatteryLevelDidChangeNotification,
                    UIDeviceBatteryStateDidChangeNotification,
                )) {
                    observers += center.addObserverForName(name, null, null) { main { wait.changed() } }
                }
            } else {
                for (observer in observers) center.removeObserver(observer)
                observers.clear()
                end()
            }
        })
        return wait
    }
}

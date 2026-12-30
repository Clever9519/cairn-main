@file:OptIn(ExperimentalForeignApi::class)

package com.cairnlabs.core.backup.drive.net

import com.cairnlabs.core.backup.auto.PhoneConditions
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import platform.darwin.dispatch_queue_create

/**
 * The phone's network as Drive's rules and the question before a model download need it (build 22): connected, and whether it costs (mobile data or a hotspot, or
 * Low Data Mode), from Apple's path monitor. It opens no connection. One for the app, started once; then any thread.
 * [onChange] is told on the monitor's own queue, so an owed sync can go when Wi-Fi comes back.
 */
internal class IosNetworkWatch {
    @kotlin.concurrent.Volatile
    private var connected = true

    @kotlin.concurrent.Volatile
    private var costs = false

    /** Mobile data, or another phone's hotspot; not Low Data Mode on Wi-Fi. For the question before a model download. */
    @kotlin.concurrent.Volatile
    var onMobileData = false
        private set

    @kotlin.concurrent.Volatile
    var onChange: (() -> Unit)? = null

    private val monitor = nw_path_monitor_create()

    init {
        // Made on the main thread at launch; read from the Drive queue after. Never ended: battery monitoring stays on for
        // the app's life, so Smart features' pause turning its own watch off does not turn it off under this.
        com.cairnlabs.core.backup.auto.IosPowerMonitor.begin()
        nw_path_monitor_set_update_handler(monitor) { path ->
            connected = nw_path_get_status(path) == nw_path_status_satisfied
            costs = nw_path_is_expensive(path) || nw_path_is_constrained(path)
            onMobileData = nw_path_uses_interface_type(path, nw_interface_type_cellular) || nw_path_is_expensive(path)
            onChange?.invoke()
        }
        nw_path_monitor_set_queue(monitor, dispatch_queue_create("network-watch", null))
        nw_path_monitor_start(monitor)
    }

    /** Battery low: under 20 % and not charging, as Android's "battery not low". */
    fun conditions(): PhoneConditions {
        val device = UIDevice.currentDevice
        val charging = device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateCharging ||
            device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateFull
        val level = device.batteryLevel
        return PhoneConditions(connected = connected, unmetered = connected && !costs, batteryLow = !charging && level >= 0f && level < 0.2f)
    }
}

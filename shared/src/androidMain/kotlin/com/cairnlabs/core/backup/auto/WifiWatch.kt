package com.cairnlabs.core.backup.auto

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * P35.18: tells [onWifi] when the phone's network becomes an unmetered one that reaches the internet, while a Drive sync
 * is owed ([DeviceSync.waiting]) and the vault is open. It only listens to the system; it opens no connection and stores
 * nothing. [onWifi] may be called more than once and on any thread.
 */
class WifiWatch(context: Context, private val onWifi: () -> Unit) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Does nothing if already listening. The system first reports the network as it is now. Never throws. */
    @Synchronized
    fun start() {
        if (callback != null) return
        val made = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                // Validated: Wi-Fi that has just connected, or wants a login page, reaches nothing yet.
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ) onWifi()
            }
        }
        if (runCatching { connectivity.registerDefaultNetworkCallback(made) }.isSuccess) callback = made
    }

    @Synchronized
    fun stop() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
    }
}

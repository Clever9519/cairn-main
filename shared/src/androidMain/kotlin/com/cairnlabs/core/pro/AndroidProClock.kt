package com.cairnlabs.core.pro

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

/** The phone's clocks for [TrialClock] (P11.1c, plan §3.2). No permission and no connection of the app's own. */
class AndroidProClock(context: Context) : ProClock {

    private val resolver = context.applicationContext.contentResolver

    override fun wallMs(): Long = System.currentTimeMillis()

    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Long =
        runCatching { Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0).toLong() }.getOrDefault(0L)

    /**
     * The system's own network time (Android 13+). It throws after a restart until the network is back (P11.1a),
     * which is the same as having none.
     */
    override fun networkMs(): Long? =
        if (Build.VERSION.SDK_INT >= 33) runCatching { SystemClock.currentNetworkTimeClock().millis() }.getOrNull() else null
}

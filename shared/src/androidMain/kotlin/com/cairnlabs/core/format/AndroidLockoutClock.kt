package com.cairnlabs.core.format

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings

/**
 * [LockoutClock] on Android (spec §8, N-6). `SystemClock.elapsedRealtime()`
 * counts from boot, including deep sleep, and the clock in Settings does not
 * move it. `Settings.Global.BOOT_COUNT` (API 24+, no permission) tells one
 * boot from the next; writing it needs `WRITE_SECURE_SETTINGS`, which a thief
 * with a locked phone does not have.
 */
class AndroidLockoutClock(private val resolver: ContentResolver) : LockoutClock {

    override fun sinceBootMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Long? =
        Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0).takeIf { it > 0 }?.toLong()
}

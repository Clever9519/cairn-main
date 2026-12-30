package com.cairnlabs.core.unlock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P15.3: the platform's boot count is the lockout clock's, which Android reads from `Settings.Global.BOOT_COUNT`. */
class UnlockPlatformBootCountTest {
    @Test
    fun theBootCountIsTheLockoutClocksAndNullWhenThePhoneWillNotSay() {
        val platform = FakeUnlockPlatform()
        assertEquals(7L, platform.bootCount())
        platform.lockoutClock.boot = 12
        assertEquals(12L, platform.bootCount())
        platform.lockoutClock.boot = null
        assertNull(platform.bootCount())
    }
}

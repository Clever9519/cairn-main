package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P17.2 (review M7): the locked camera never keeps the vault open behind it. */
class ForegroundCountTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun theLockedCameraIsNotCountedAsTheAppOnScreen() {
        val count = ForegroundCount()
        assertTrue(count.started(outsideTheVault = false), "Main: the app comes to the foreground")
        assertFalse(count.started(outsideTheVault = true), "the locked camera starts: not counted")
        assertTrue(count.stopped(outsideTheVault = false, changingConfigurations = false), "Main stops: the app is in the background")
        assertFalse(count.stopped(outsideTheVault = true, changingConfigurations = false), "the locked camera stops: nothing more")
        assertTrue(count.started(outsideTheVault = false))
        assertFalse(count.stopped(outsideTheVault = false, changingConfigurations = true), "a rotation is not leaving")
    }

    /** P11.1c: with only Play's proxy left started, the app is in the background and the grace alone decides. */
    @Test
    fun playsProxyActivitiesAreNotCountedAsTheAppOnScreen() {
        assertEquals(
            setOf("com.android.billingclient.api.ProxyBillingActivity", "com.android.billingclient.api.ProxyBillingActivityV2"),
            PLAY_PROXY_ACTIVITIES,
        )
        for (proxy in PLAY_PROXY_ACTIVITIES) {
            val count = ForegroundCount()
            val uncounted = proxy in PLAY_PROXY_ACTIVITIES
            assertTrue(count.started(outsideTheVault = false))
            assertFalse(count.started(uncounted), proxy)
            assertTrue(count.stopped(outsideTheVault = false, changingConfigurations = false), "$proxy keeps nothing on screen")
            assertFalse(count.stopped(uncounted, changingConfigurations = false), proxy)
        }
    }

    /** Wired as `AndroidLockDriver` wires it: the vault open in Main, then the Capture tile. */
    @Test
    fun anOpenVaultLocksWhenOnlyTheLockedCameraIsOnScreen() {
        val fs = MemoryFileSystem().also { AppVaults.create(it).close() }
        val locks = mutableListOf<LockReason>()
        val manager = LockManager(clock = { 0L }, background = { it() }, asleepMs = { 0L }).also { it.addLockListener { r -> locks += r } }
        val count = ForegroundCount()
        if (count.started(false)) manager.onForeground()
        manager.unlocked(AppVaults.open(fs))
        if (count.started(outsideTheVault = true)) manager.onForeground()
        if (count.stopped(outsideTheVault = false, changingConfigurations = false)) manager.onBackground()
        assertNull(manager.vault, "locked, though an activity of the app is on screen")
        assertEquals(listOf(LockReason.BACKGROUND), locks)
    }
}

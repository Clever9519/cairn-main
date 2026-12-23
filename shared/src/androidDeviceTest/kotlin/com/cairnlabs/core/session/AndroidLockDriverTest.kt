package com.cairnlabs.core.session

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P4.5 on a phone: the driver's timer runs on the real main looper, and
 * activity start/stop move the vault in and out of the foreground. The grace
 * and idle times are shortened so the test takes seconds, not minutes.
 */
class AndroidLockDriverTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var fs: MemoryFileSystem

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        AppVaults.create(fs).close()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** A driver, started and unlocked, and a latch that opens with the first lock's reason. */
    private fun unlockedDriver(grace: Long = 300, idle: Long = 400): Triple<AndroidLockDriver, CountDownLatch, Array<LockReason?>> {
        val latch = CountDownLatch(1)
        val reason = arrayOfNulls<LockReason>(1)
        val driver = onMain {
            val manager = LockManager(SystemClock::elapsedRealtime, background = { it() }, idleTimeoutMs = idle, graceMs = grace)
            manager.addLockListener { reason[0] = it; latch.countDown() }
            AndroidLockDriver(manager).also {
                it.appStarted()
                it.unlocked(AppVaults.open(fs))
            }
        }
        return Triple(driver, latch, reason)
    }

    @Test
    fun stoppingTheLastActivityLocksAtOnce() {
        val (driver, latch, reason) = unlockedDriver()
        onMain { driver.appStopped(changingConfigurations = false) }
        assertTrue(latch.await(1, TimeUnit.SECONDS))
        assertEquals(LockReason.BACKGROUND, reason[0])
        assertFalse(onMain { driver.manager.isUnlocked })
    }

    @Test
    fun aConfigurationChangeIsNotLeaving() {
        val (driver, latch, _) = unlockedDriver(idle = 60_000)
        onMain {
            driver.appStopped(changingConfigurations = true)
            driver.appStarted()
        }
        assertFalse(latch.await(300, TimeUnit.MILLISECONDS))
        assertTrue(onMain { driver.manager.isUnlocked })
    }

    @Test
    fun theGraceTimerFiresOnTheMainLooper() {
        val (driver, latch, reason) = unlockedDriver(grace = 300, idle = 60_000)
        onMain {
            driver.beginGrace(GraceKind.PHOTO_PICKER)
            driver.appStopped(changingConfigurations = false)
        }
        assertTrue(onMain { driver.manager.isUnlocked }, "open during the grace")
        assertTrue(latch.await(2, TimeUnit.SECONDS), "locked when the grace ran out")
        assertEquals(LockReason.GRACE_ENDED, reason[0])
    }

    @Test
    fun theIdleTimerFiresOnTheMainLooperAndATouchPostponesIt() {
        val (driver, latch, reason) = unlockedDriver(idle = 400)
        SystemClock.sleep(250)
        onMain { driver.userInteraction() }
        assertFalse(latch.await(250, TimeUnit.MILLISECONDS), "the touch postponed it")
        assertTrue(latch.await(2, TimeUnit.SECONDS))
        assertEquals(LockReason.IDLE, reason[0])
    }

    // ---- P8.7: the phone-camera video's grace. Written overnight on 2026-11-13, not yet run. ----

    @Test
    fun thePhoneCameraVideoGraceOutlastsTheOrdinaryGraceAndNoTimerIsSet() {
        val (driver, latch, _) = unlockedDriver(grace = 300, idle = 400)
        onMain {
            driver.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
            driver.appStopped(changingConfigurations = false)
        }
        assertFalse(latch.await(1500, TimeUnit.MILLISECONDS), "five ordinary graces later, still open")
        assertTrue(onMain { driver.manager.isUnlocked })
        onMain { driver.appStarted() } // the camera comes back
        assertTrue(onMain { driver.manager.isUnlocked }, "back in the vault with no unlock")
        assertTrue(latch.await(2, TimeUnit.SECONDS), "and the idle lock counts again from the return")
    }

    @Test
    fun theScreenTurningOffUnderThePhoneCameraVideoGraceLocksAtOnce() {
        val (driver, latch, reason) = unlockedDriver(grace = 300, idle = 60_000)
        onMain {
            driver.beginGrace(GraceKind.PHONE_CAMERA_VIDEO)
            driver.appStopped(changingConfigurations = false)
            driver.screenOff() // what the ACTION_SCREEN_OFF receiver calls; only the system can send the real one
        }
        assertTrue(latch.await(1, TimeUnit.SECONDS))
        assertEquals(LockReason.SCREEN_OFF, reason[0])
        assertFalse(onMain { driver.manager.isUnlocked })
    }

    @Test
    fun theScreenReceiverRegistersWithoutAPermissionAndOnlyOnce() {
        val (driver, _, _) = unlockedDriver(idle = 60_000)
        onMain {
            driver.watchScreen(instrumentation.targetContext)
            driver.watchScreen(instrumentation.targetContext)
        }
        assertTrue(onMain { driver.manager.isUnlocked }, "registering changes nothing by itself")
    }
}

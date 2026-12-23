package com.cairnlabs.core.crypto

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Spec §3.2 and §3.3, finding N-3, on a real phone.
 *
 * **[theKeyWorksOnlyWhileThePhoneIsUnlocked] is meant to be run three times**:
 * with the phone unlocked; with it locked (start the run over adb with
 * `-e waitForLock 1`, then press the power button within 15 s); and on a phone
 * with no screen lock at all. It
 * checks whichever case it finds and prints which one that was, so the log is
 * the record. [hmacLatency] prints the figures §3.2 asks for.
 */
class KeystoreLockAndLatencyTest {

    private val alias = "vault.test.lock"
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val keyguard: KeyguardManager get() = context.getSystemService(KeyguardManager::class.java)

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AndroidKeystoreHardwareSecret.delete(alias)
    }

    @AfterTest
    fun tearDown() = AndroidKeystoreHardwareSecret.delete(alias)

    @Test
    fun theKeyWorksOnlyWhileThePhoneIsUnlocked() {
        val secret = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        // `am instrument -e waitForLock 1 ...` gives a tester 15 s to lock the phone.
        if (InstrumentationRegistry.getArguments().getString("waitForLock") != null) SystemClock.sleep(15_000)
        val secure = keyguard.isDeviceSecure
        val locked = keyguard.isDeviceLocked
        println("N-3 device: API ${Build.VERSION.SDK_INT}, screen lock set = $secure, locked now = $locked")
        if (locked && Build.VERSION.SDK_INT >= 28) {
            assertFailsWith<HardwareSecretTemporarilyUnavailableException>("a locked phone must refuse the key") {
                secret.compute(byteArrayOf(1, 2, 3))
            }
            println("N-3 device: locked phone refused the key, as required")
        } else {
            secret.compute(byteArrayOf(1, 2, 3)).close()
            println("N-3 device: key usable (unlocked, or no screen lock)")
        }
    }

    @Test
    fun hmacLatency() {
        val secret = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val input = ByteArray(29 + 16 + 32) { it.toByte() } // the §3.2 input's size
        repeat(20) { secret.compute(input).close() }
        val times = LongArray(200) {
            val start = System.nanoTime()
            secret.compute(input).close()
            System.nanoTime() - start
        }.sorted()
        val median = times[times.size / 2] / 1_000_000.0
        val p90 = times[times.size * 9 / 10] / 1_000_000.0
        println(
            "N-3 device: Keystore HMAC on ${Build.MANUFACTURER} ${Build.MODEL}, API ${Build.VERSION.SDK_INT}, " +
                "${secret.securityLevel}: median %.2f ms, p90 %.2f ms over ${times.size} calls".format(median, p90),
        )
        assertTrue(median > 0)
    }
}

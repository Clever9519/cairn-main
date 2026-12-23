package com.cairnlabs.core.crypto

import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The biometric slot's Keystore key (spec §2.2, P4.7) on a phone. A key that
 * needs a fingerprint can only be made once one is enrolled, so every test
 * here returns early, saying so, on a phone without one; enrol a fingerprint
 * (on the emulator: Settings, then `adb emu finger touch 1`) to run them.
 * A real fingerprint unlock is checked by hand on the emulator.
 */
class BiometricKeyTest {

    private val alias = "vault.test.bio"
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        BiometricKey.delete(alias)
    }

    @AfterTest
    fun tearDown() = BiometricKey.delete(alias)

    private fun available(): Boolean {
        val ok = Build.VERSION.SDK_INT >= 28 && BiometricKey.isAvailable(context)
        if (!ok) println("P4.7 device: no strong biometric enrolled on API ${Build.VERSION.SDK_INT}; biometric key tests skipped")
        return ok
    }

    @Test
    fun theKeyHasTheSettingsTheSpecRequires() {
        if (!available()) return
        BiometricKey.create(alias)
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null) as SecretKey
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
        assertTrue(info.isUserAuthenticationRequired, "needs a fingerprint")
        assertTrue(info.isInvalidatedByBiometricEnrollment, "invalidated when a fingerprint is enrolled")
        if (Build.VERSION.SDK_INT >= 30) {
            assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType, "strong biometrics only")
            assertEquals(0, info.userAuthenticationValidityDurationSeconds, "every use")
        } else {
            @Suppress("DEPRECATION")
            assertEquals(-1, info.userAuthenticationValidityDurationSeconds, "every use")
        }
        val level = if (Build.VERSION.SDK_INT >= 31) info.securityLevel.toString() else "inside secure hardware = ${@Suppress("DEPRECATION") info.isInsideSecureHardware}"
        println("P4.7 device: biometric key on API ${Build.VERSION.SDK_INT}, security level $level")
    }

    @Test
    fun theKeyCannotBeUsedWithoutAFingerprint() {
        if (!available()) return
        BiometricKey.create(alias)
        val cipher = BiometricKey.encryptCipher(alias) // setting up needs no prompt
        assertFails("using it does") { cipher.doFinal(ByteArray(32)) }
        assertFalse(BiometricKey.isInvalidated(alias))
    }

    @Test
    fun createReplacesAnyOldKeyAndDeleteRemovesIt() {
        if (!available()) return
        BiometricKey.create(alias)
        BiometricKey.create(alias) // a fresh key per enable
        assertTrue(BiometricKey.exists(alias))
        BiometricKey.delete(alias)
        assertFalse(BiometricKey.exists(alias))
        assertFalse(BiometricKey.isInvalidated(alias), "a missing key is not an invalidated one")
    }

    @Test
    fun afterAFailedBiometricAttemptThePatternUnlockClearsTheSlotAndTheKey() {
        if (!available()) return
        BiometricKey.create(alias)
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { vault ->
            assertFalse(BiometricKey.afterPatternUnlock(vault, biometricFailedThisSession = false, alias = alias), "nothing to clean")
            assertTrue(BiometricKey.exists(alias))
            assertTrue(BiometricKey.afterPatternUnlock(vault, biometricFailedThisSession = true, alias = alias))
            assertFalse(BiometricKey.exists(alias))
        }
        AppVaults.open(fs).close() // the header commit left a vault that opens
    }
}

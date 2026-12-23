package com.cairnlabs.core.crypto

import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertSame

/** Spec §3.3, finding N-13: "the key is gone" only when the Keystore says so. */
class KeystoreFailuresTest {

    /** Stands in for Android's KeyPermanentlyInvalidatedException. */
    private class Invalidated : InvalidKeyException("permanently invalidated")

    /** Stands in for Android's "Device locked" Keystore error, which a locked phone causes. */
    private class DeviceLocked : Exception("Device locked (internal Keystore code: -72)")

    private fun classify(e: Throwable) = KeystoreFailures.classify(e, isTemporary = { it is DeviceLocked }, isPermanent = { it is Invalidated })

    @Test
    fun anUnrecoverableOrInvalidatedKeyIsGone() {
        assertIs<HardwareSecretUnavailableException>(classify(UnrecoverableKeyException("gone")))
        assertIs<HardwareSecretUnavailableException>(classify(Invalidated()))
        assertIs<HardwareSecretUnavailableException>(
            classify(ProviderException("keystore", Invalidated())),
            "the real error is often wrapped",
        )
    }

    /** What both test phones actually threw with the screen locked (P4.7 device run). */
    @Test
    fun aLockedPhoneIsTemporaryEvenWrappedInAPlainInvalidKeyException() {
        assertIs<HardwareSecretTemporarilyUnavailableException>(
            classify(InvalidKeyException("Keystore operation failed", DeviceLocked())),
        )
    }

    @Test
    fun aPlainInvalidKeyExceptionIsNotPermanent() {
        assertIs<HardwareSecretTemporarilyUnavailableException>(classify(InvalidKeyException("Keystore operation failed")))
    }

    @Test
    fun anythingNotKnownToBePermanentIsTemporary() {
        assertIs<HardwareSecretTemporarilyUnavailableException>(classify(ProviderException("StrongBox busy")))
        assertIs<HardwareSecretTemporarilyUnavailableException>(classify(KeyStoreException("system error")))
        assertIs<HardwareSecretTemporarilyUnavailableException>(classify(IllegalStateException("odd")))
    }

    @Test
    fun theOriginalFailureIsKeptAsTheCause() {
        val failure = ProviderException("busy")
        assertSame(failure, classify(failure).cause)
    }
}

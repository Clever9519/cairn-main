package com.cairnlabs.core.unlock

import com.cairnlabs.core.FINGERPRINT_PROMPT_TITLE
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.VaultFileSystem
import platform.Foundation.NSError
import platform.LocalAuthentication.LABiometryTypeTouchID
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAErrorDomain
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.LocalAuthentication.kLAErrorAppCancel
import platform.LocalAuthentication.kLAErrorAuthenticationFailed
import platform.LocalAuthentication.kLAErrorBiometryLockout
import platform.LocalAuthentication.kLAErrorBiometryNotEnrolled
import platform.LocalAuthentication.kLAErrorNotInteractive
import platform.LocalAuthentication.kLAErrorPasscodeNotSet
import platform.LocalAuthentication.kLAErrorSystemCancel
import platform.LocalAuthentication.kLAErrorUserCancel
import platform.LocalAuthentication.kLAErrorUserFallback
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * [Fingerprint] on iPhone: Face ID or Touch ID through LocalAuthentication (VAULT_FORMAT §25.3; P33.4 plan §2). The
 * Keychain and AES-GCM work after a good face is [IosFaceIdSlot]'s, on the vault's [worker]; the prompt and every
 * callback are on the main thread, as the shared [Fingerprint] says.
 *
 * - **Prompt:** `evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics)`, biometrics only, **no passcode fallback**.
 *   At unlock the fallback button is the label the screen gives ("Use PIN"), which answers
 *   [FingerprintResult.UsePattern]; turning it on shows no fallback button.
 * - **Unlock:** the same `LAContext` that passed is handed to the Keychain read, so iOS asks for no second face, then
 *   invalidated.
 * - **Turning it on** asks for a face once (P33.4 decision 4), as Android asks for a finger, then makes the key.
 * - Face ID attempts never touch `vault.attempts` (spec §2.2).
 */
internal class IosFaceId(
    private val files: VaultFileSystem,
    private val slot: IosFaceIdSlot,
    private val worker: (() -> Unit) -> Unit,
) : Fingerprint {

    override fun isAvailable(): Boolean {
        val context = LAContext()
        return try {
            context.canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)
        } finally {
            context.invalidate()
        }
    }

    override fun isOn(): Boolean = runCatching { slot.isOn() }.getOrDefault(false)

    /** P33.6: Face ID starts from its button, never by itself as the unlock screen opens ([Fingerprint.promptsAtOpen]). */
    override val promptsAtOpen: Boolean get() = false

    override fun unlock(usePatternLabel: String, onResult: (FingerprintResult) -> Unit): () -> Unit {
        val session = Session()
        worker {
            // No item (a new face enrolled, the passcode removed, or turned off): no prompt for a face that opens nothing.
            if (!isOn()) return@worker session.post { onResult(FingerprintResult.TurnedOff) }
            session.post { prompt(session, usePatternLabel, onResult) }
        }
        return session::cancel
    }

    /** Main thread, from [unlock]. */
    private fun prompt(session: Session, usePatternLabel: String, onResult: (FingerprintResult) -> Unit) {
        val context = LAContext()
        context.localizedFallbackTitle = usePatternLabel
        session.context = context
        context.evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, FINGERPRINT_PROMPT_TITLE) { passed, error ->
            if (!passed) {
                val result = refused(error)
                context.invalidate()
                session.post { onResult(result) }
            } else {
                worker {
                    val result = slot.open(VaultStoreV2(files), context)
                    context.invalidate()
                    onMain {
                        if (session.cancelled) {
                            // The screen went away while the vault was opening: close it again.
                            (result as? FingerprintResult.Opened)?.vault?.lock()
                        } else {
                            onResult(result)
                        }
                    }
                }
            }
        }
    }

    override fun turnOn(vault: UnlockedVaultV2, onResult: (FingerprintSetup) -> Unit): () -> Unit {
        val session = Session()
        val context = LAContext()
        if (!context.canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)) {
            context.invalidate()
            onResult(FingerprintSetup.FAILED)
            return session::cancel
        }
        context.localizedFallbackTitle = "" // no fallback button
        session.context = context
        val reason = if (context.biometryType == LABiometryTypeTouchID) "Turn on Touch ID" else "Turn on Face ID"
        context.evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, reason) { passed, error ->
            context.invalidate()
            if (!passed) {
                val cancelled = codeOf(error) in CANCELLED_CODES
                session.post { onResult(if (cancelled) FingerprintSetup.CANCELLED else FingerprintSetup.FAILED) }
            } else {
                // P4.7's order, in IosFaceIdSlot: the key first, then the slot; a failure removes the key.
                worker {
                    val result = slot.turnOn(vault)
                    onMain { onResult(result) }
                }
            }
        }
        return session::cancel
    }

    override fun turnOff(vault: UnlockedVaultV2, onDone: () -> Unit) {
        worker {
            // Slot first, then the key. If the slot cannot be cleared (the vault locked), deleting the key still leaves
            // it unopenable.
            slot.turnOff(vault)
            onMain(onDone)
        }
    }

    override fun lockdown() {
        // The key first, here: from then on the face opens nothing and is not offered, whatever the worker is busy
        // with. Then slot 2 random, with no vault open (the lock does not wait for it).
        slot.deleteKey()
        worker { runCatching { VaultStoreV2(files).clearFingerprintSlot() } }
    }

    /** A prompt that did not pass. */
    private fun refused(error: NSError?): FingerprintResult = when (codeOf(error)) {
        kLAErrorUserFallback.toLong() -> FingerprintResult.UsePattern
        in CANCELLED_CODES, kLAErrorAuthenticationFailed.toLong(), kLAErrorBiometryLockout.toLong() -> FingerprintResult.Ended
        // No face or finger enrolled any more, or no passcode: the key is gone or can never be released.
        kLAErrorBiometryNotEnrolled.toLong(), kLAErrorPasscodeNotSet.toLong() -> FingerprintResult.TurnedOff
        else -> FingerprintResult.Failed
    }

    /** The `LAError` code, or null for another domain or no error. */
    private fun codeOf(error: NSError?): Long? = error?.takeIf { it.domain == LAErrorDomain }?.code

    private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)

    /** One prompt's life: cancelled by the screen, or not. [cancel] on the main thread. */
    private inner class Session {
        @kotlin.concurrent.Volatile
        var cancelled = false

        @kotlin.concurrent.Volatile
        var context: LAContext? = null

        fun post(block: () -> Unit) = onMain { if (!cancelled) block() }

        fun cancel() {
            cancelled = true
            context?.invalidate() // dismisses a prompt still up; its reply is then ignored
        }
    }

    private companion object {
        /** The owner, iOS or the app closed the prompt. */
        val CANCELLED_CODES = setOf(
            kLAErrorUserCancel.toLong(),
            kLAErrorSystemCancel.toLong(),
            kLAErrorAppCancel.toLong(),
            kLAErrorNotInteractive.toLong(),
        )
    }
}

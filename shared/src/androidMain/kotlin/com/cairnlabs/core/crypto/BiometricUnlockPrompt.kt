package com.cairnlabs.core.crypto

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import javax.crypto.Cipher

/**
 * The platform fingerprint prompt around a [BiometricKey] cipher (spec §2.2,
 * P4.7). Strong biometrics only, no device-PIN fallback: the negative button
 * is the way back to the pattern. The screens that show it are P5.3's and
 * P5.4's; this only wires the platform call.
 *
 * The prompt is a system dialog over the app, so the activity is paused, not
 * stopped, and the lock manager does not lock (P4.5).
 */
@RequiresApi(28)
class BiometricUnlockPrompt(private val context: Context) {

    /** How a prompt ended without authorising the cipher. */
    sealed interface Outcome {
        /** The user chose the negative button ("Use pattern"). */
        data object UsePattern : Outcome

        /** The platform ended it: too many tries, cancelled, no hardware. [code] is a `BiometricPrompt.BIOMETRIC_ERROR_*`. */
        data class Error(val code: Int, val message: CharSequence) : Outcome
    }

    /**
     * Shows the prompt for [cipher]. [onAuthorised] gets the same cipher, now
     * usable for one operation; [onEnded] gets why it was not. Both run on
     * the main thread. Cancel the returned signal if the screen goes away.
     * A single rejected fingerprint is not reported: the prompt stays up and
     * Android counts the tries itself.
     */
    fun show(
        cipher: Cipher,
        title: CharSequence,
        usePatternLabel: CharSequence,
        onAuthorised: (Cipher) -> Unit,
        onEnded: (Outcome) -> Unit,
    ): CancellationSignal {
        val executor = context.mainExecutor
        val prompt = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setNegativeButton(usePatternLabel, executor) { _, _ -> onEnded(Outcome.UsePattern) }
            .apply {
                if (Build.VERSION.SDK_INT >= 29) setConfirmationRequired(false)
                if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            }
            .build()
        val cancel = CancellationSignal()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            cancel,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onAuthorised(result.cryptoObject?.cipher ?: cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onEnded(Outcome.Error(errorCode, errString))
                }
            },
        )
        return cancel
    }
}

package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.KeyCheck
import com.cairnlabs.core.crypto.KeyCheckResult
import com.cairnlabs.core.media.IosPhotoTiming
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSError
import platform.Foundation.NSThread
import platform.LocalAuthentication.LABiometryType
import platform.LocalAuthentication.LABiometryTypeFaceID
import platform.LocalAuthentication.LABiometryTypeOpticID
import platform.LocalAuthentication.LABiometryTypeTouchID
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAErrorDomain
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.LocalAuthentication.kLAErrorAppCancel
import platform.LocalAuthentication.kLAErrorAuthenticationFailed
import platform.LocalAuthentication.kLAErrorBiometryLockout
import platform.LocalAuthentication.kLAErrorBiometryNotAvailable
import platform.LocalAuthentication.kLAErrorBiometryNotEnrolled
import platform.LocalAuthentication.kLAErrorInvalidContext
import platform.LocalAuthentication.kLAErrorNotInteractive
import platform.LocalAuthentication.kLAErrorPasscodeNotSet
import platform.LocalAuthentication.kLAErrorSystemCancel
import platform.LocalAuthentication.kLAErrorUserCancel
import platform.LocalAuthentication.kLAErrorUserFallback
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The debug check page's calls (P33.0b plan §1.B; the page is in Debug builds only, `iosApp/Cairn/DebugCheckView.swift`).
 * Names and numbers only, never a value or a key byte (rule 2). **Main thread only**; every answer comes back on it.
 *
 * - [runKeyChecks]: [KeyCheck] on the vault's worker, with the Keychain and the Enclave shim `IosStartup.launch` made,
 *   then [IosPhotoTiming]'s two photo timings and the scanner's two (made-up pictures; the number is milliseconds).
 * - [biometry]: what the phone has, with no prompt.
 * - [askForFace]: one Face ID or Touch ID prompt, answered "accepted", "cancelled" or the error's name. It opens no key
 *   and touches no Keychain item.
 * - [BridgeProbe]: P33.7's check of the Swift bridge: Swift watches it through `KotlinWatch`, bumps it once, and the
 *   key checks' answer (which comes later, from the worker) says whether Swift saw exactly one change.
 */
object IosDebugCheck {

    /** The Keychain and Enclave checks, in order. [onDone] gets one line per check, on the main thread. */
    fun runKeyChecks(onDone: (List<KeyCheckResult>) -> Unit) {
        check(NSThread.isMainThread) { "main thread only" }
        val keys = IosStartup.keys
        if (keys == null) {
            onDone(listOf(KeyCheckResult("Started", false, KeyCheck.NOT_RUN)))
            return
        }
        keys.worker {
            val results = KeyCheck(keys.keychain, keys.enclave).run() + IosPhotoTiming.run() + com.cairnlabs.core.scan.IosScanCheck.run()
            onMain { onDone(results) }
        }
    }

    /** "Face ID", "Touch ID", "Optic ID", "Face ID not enrolled" (or Touch ID), "No passcode", "Locked out" or "None". */
    @OptIn(BetaInteropApi::class) // reading the NSError out-parameter
    fun biometry(): String {
        check(NSThread.isMainThread) { "main thread only" }
        val context = LAContext()
        try {
            return memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                val can = context.canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, error.ptr)
                val kind = kindName(context.biometryType) // set by canEvaluatePolicy
                if (can) {
                    kind ?: "Other biometry"
                } else {
                    when (val code = codeOf(error.value)) {
                        kLAErrorBiometryNotEnrolled.toLong() -> "${kind ?: "Biometry"} not enrolled"
                        kLAErrorPasscodeNotSet.toLong() -> "No passcode"
                        kLAErrorBiometryLockout.toLong() -> "Locked out"
                        kLAErrorBiometryNotAvailable.toLong() -> "None"
                        null -> "None"
                        else -> "None (error $code)"
                    }
                }
            }
        } finally {
            context.invalidate()
        }
    }

    /** Asks for a face (or finger) once, with no passcode fallback. [onDone] on the main thread. */
    fun askForFace(onDone: (String) -> Unit) {
        check(NSThread.isMainThread) { "main thread only" }
        val context = LAContext()
        context.localizedFallbackTitle = "" // no fallback button
        context.evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, "Check Face ID") { passed, error ->
            context.invalidate()
            val answer = if (passed) "accepted" else refusal(error)
            onMain { onDone(answer) }
        }
    }

    private fun kindName(type: LABiometryType): String? = when (type) {
        LABiometryTypeFaceID -> "Face ID"
        LABiometryTypeTouchID -> "Touch ID"
        LABiometryTypeOpticID -> "Optic ID"
        else -> null
    }

    private fun refusal(error: NSError?): String = when (val code = codeOf(error)) {
        kLAErrorUserCancel.toLong(), kLAErrorSystemCancel.toLong(), kLAErrorAppCancel.toLong() -> "cancelled"
        kLAErrorAuthenticationFailed.toLong() -> "authenticationFailed"
        kLAErrorUserFallback.toLong() -> "userFallback"
        kLAErrorPasscodeNotSet.toLong() -> "passcodeNotSet"
        kLAErrorBiometryNotAvailable.toLong() -> "biometryNotAvailable"
        kLAErrorBiometryNotEnrolled.toLong() -> "biometryNotEnrolled"
        kLAErrorBiometryLockout.toLong() -> "biometryLockout"
        kLAErrorInvalidContext.toLong() -> "invalidContext"
        kLAErrorNotInteractive.toLong() -> "notInteractive"
        null -> if (error == null) "failed" else "error ${error.code}"
        else -> "error $code"
    }

    /** The `LAError` code, or null for another domain or no error. */
    private fun codeOf(error: NSError?): Long? = error?.takeIf { it.domain == LAErrorDomain }?.code

    private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)
}

/**
 * P33.7: one piece of snapshot state for the debug page's bridge check (`DebugCheckView.swift`): no vault, no key,
 * just a number. **Main thread.**
 */
class BridgeProbe {
    var count by mutableIntStateOf(0)
        private set

    fun bump() {
        count++
    }

    /** The page's line: Swift saw [ticks] changes for one bump, and reads [count] as 1. */
    fun result(ticks: Int): KeyCheckResult = KeyCheckResult("Swift watch", ticks == 1 && count == 1, ticks)
}

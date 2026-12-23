package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.SecretBytes

/**
 * A screen that asks for the current pattern or PIN inside the open vault, counted and delayed exactly as on the
 * unlock screen ([AttemptCounter]), never the fingerprint: Change PIN (P5.4) and Recovery words (P19.4) share its pad.
 */
interface CurrentSecretAsk {
    /** The pad on screen: first the one `unlock.kind` names, which need not be this area's (spec v2 §2, W-15). */
    val currentPad: UnlockKind
    val checking: Boolean
    val wrong: Boolean
    val tryAgain: Boolean
    val failedAttempts: Long

    fun remainingMs(): Long

    /** The other pad, always offered while the current secret is asked. */
    fun switchCurrentPad()

    /** Takes ownership of [secret]. */
    fun submitCurrent(secret: SecretBytes)
}

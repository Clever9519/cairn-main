package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.SecretBytes

/**
 * Choosing a new pattern or PIN: enter it, see its warnings, enter it again.
 * Shared by first-run setup (P5.2) and the recovery-phrase reset (P5.3), and
 * the screens draw from it directly.
 *
 * Holds the first entry as [SecretBytes] until [take] or [drop]. Compose state
 * holds only the kind, the verdict (lengths and warnings, never the bytes) and
 * whether the second entry matched. Main thread only.
 */
class SecretChoice {

    enum class Entered {
        /** The pads never hand one of these over; refused rather than trusted. */
        REFUSED,
        WARNINGS,
        CONFIRM,
    }

    var kind by mutableStateOf(UnlockKind.PATTERN)

    /** The verdict on the first entry, for the warnings step. */
    var assessment by mutableStateOf<Assessment?>(null)
        private set

    /** The second entry did not match the first. Cleared by the next first entry. */
    var mismatch by mutableStateOf(false)
        private set

    private var first: SecretBytes? = null

    val hasFirst: Boolean get() = first != null

    /** The first entry. Takes ownership of [secret]. */
    fun enter(secret: SecretBytes): Entered {
        val verdict = secret.use { if (kind == UnlockKind.PATTERN) PatternRules.assess(it) else PinRules.assess(it) }
        if (!verdict.acceptable) {
            secret.close()
            return Entered.REFUSED
        }
        drop()
        first = secret
        assessment = verdict
        return if (verdict.warnings.isEmpty()) Entered.CONFIRM else Entered.WARNINGS
    }

    /**
     * The second entry, compared in constant time. Takes ownership of [secret].
     * On a match the verdict is dropped, since it narrows the secret (P5.1).
     */
    fun confirm(secret: SecretBytes): Boolean {
        val f = first
        if (f == null) {
            secret.close()
            return false
        }
        val same = secret.contentEquals(f)
        secret.close()
        mismatch = !same
        if (same) assessment = null
        return same
    }

    /** The confirmed secret, for the receiver to own and close. Null if none. */
    fun take(): SecretBytes? = first.also {
        first = null
        assessment = null
    }

    /** Wipes the first entry and forgets the verdict. */
    fun drop() {
        first?.close()
        first = null
        assessment = null
        mismatch = false
    }
}
